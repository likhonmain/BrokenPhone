using System.Collections.Specialized;
using System.IO;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using BrokenPhone.Core.Clipboard;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;

namespace BrokenPhone.App.Services;

/// <summary>
/// Event-driven Win32 clipboard bridge using AddClipboardFormatListener (zero polling!).
/// - Syncs text, URLs, and images (PNG preserving transparency + CF_DIB fallback)
/// - Respects Windows sensitive clipboard hints (password managers)
/// - Auto-compresses images to JPEG when connected over slow Bluetooth RFCOMM
/// - Exposes safe STA helpers for copying files (CF_HDROP) and reading clipboard screenshots
/// </summary>
public sealed class WindowsClipboardBridge : IDisposable
{
    private readonly TransportOrchestrator _orchestrator;
    private readonly ClipboardSyncEngine _engine;
    private readonly Dispatcher _dispatcher;
    private HwndSource? _listenerHost;
    private DispatcherTimer? _suppressTimer;
    private DispatcherTimer? _localChangeTimer;
    private DispatcherTimer? _remoteRetryTimer;
    private DispatcherTimer? _remoteImageRetryTimer;
    private string? _pendingRemoteText;
    private int _pendingRemoteAttempts;
    private long _pendingRemoteStartTick;
    private byte[]? _pendingRemoteImageBytes;
    private string _pendingRemoteImageMime = "image/png";
    private int _pendingRemoteImageAttempts;
    private long _pendingRemoteImageStartTick;
    private long _remoteWriteGen;
    private long _lastBlockerAlertTick;
    private uint _lastAppliedClipboardSeq;
    private volatile bool _suppressLocalEvent;

    public event Action<string>? RemoteClipApplied;
    public event Action<string>? ClipboardLockContentionDetected;

    public WindowsClipboardBridge(TransportOrchestrator orchestrator, ClipboardSyncEngine engine, Dispatcher dispatcher)
    {
        _orchestrator = orchestrator;
        _engine = engine;
        _dispatcher = dispatcher;

        _engine.RemoteTextReceived += OnRemoteTextReceived;
        _engine.RemoteImageReceived += OnRemoteImageReceived;
    }

    public void Start()
    {
        if (_listenerHost != null) return;
        _dispatcher.Invoke(() =>
        {
            var p = new HwndSourceParameters("BrokenPhone_ClipboardHost")
            {
                Width = 0,
                Height = 0,
                WindowStyle = 0
            };
            _listenerHost = new HwndSource(p);
            _listenerHost.AddHook(WndProc);
            NativeMethods.AddClipboardFormatListener(_listenerHost.Handle);

            _suppressTimer = new DispatcherTimer(DispatcherPriority.Normal, _dispatcher)
            {
                Interval = TimeSpan.FromMilliseconds(260)
            };
            _suppressTimer.Tick += (_, _) =>
            {
                _suppressTimer.Stop();
                _suppressLocalEvent = false;
            };

            // Trailing-edge 45ms coalesce: apps like Terminal, Chrome, and Electron often fire two
            // WM_CLIPBOARDUPDATE events 10-30ms apart (clear -> write); coalescing guarantees we always
            // read the final settled clipboard without dropping rapid updates!
            _localChangeTimer = new DispatcherTimer(DispatcherPriority.Normal, _dispatcher)
            {
                Interval = TimeSpan.FromMilliseconds(45)
            };
            _localChangeTimer.Tick += (_, _) =>
            {
                _localChangeTimer.Stop();
                HandleLocalClipboardChanged();
            };

            _remoteRetryTimer = new DispatcherTimer(DispatcherPriority.Send, _dispatcher);
            _remoteRetryTimer.Tick += (_, _) => RetryPendingRemoteTextTick();

            _remoteImageRetryTimer = new DispatcherTimer(DispatcherPriority.Send, _dispatcher);
            _remoteImageRetryTimer.Tick += (_, _) => RetryPendingRemoteImageTick();
        });
    }

    public void SetTemporarySuppression(bool suppressed) => _suppressLocalEvent = suppressed;

    private IntPtr WndProc(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if (msg == NativeMethods.WM_CLIPBOARDUPDATE)
        {
            // Exact Win32 sequence-number match: guarantees our own remote write NEVER re-triggers local send,
            // even if WM_CLIPBOARDUPDATE arrives seconds late or clipboard content is re-encoded!
            uint currentSeq = NativeMethods.GetClipboardSequenceNumber();
            if (currentSeq != 0 && currentSeq == _lastAppliedClipboardSeq)
                return IntPtr.Zero;

            if (!_suppressLocalEvent && _orchestrator.MasterEnabled && _orchestrator.Config.SendClipboard)
            {
                _localChangeTimer?.Stop();
                _localChangeTimer?.Start();
            }
        }
        return IntPtr.Zero;
    }

    private void HandleLocalClipboardChanged()
    {
        if (_suppressLocalEvent || !_orchestrator.MasterEnabled || !_orchestrator.Config.SendClipboard)
            return;
        uint currentSeq = NativeMethods.GetClipboardSequenceNumber();
        if (currentSeq != 0 && currentSeq == _lastAppliedClipboardSeq)
            return;

        try
        {
            var dataObj = RetrySta(() => System.Windows.Clipboard.GetDataObject());
            if (dataObj == null) return;

            bool isSensitive = false;
            try
            {
                if (dataObj.GetDataPresent("ExcludeClipboardContentFromMonitorProcessing"))
                    isSensitive = true;
                else if (dataObj.GetDataPresent("CanIncludeInClipboardHistory"))
                {
                    object? v = dataObj.GetData("CanIncludeInClipboardHistory");
                    if (v is MemoryStream ms && ms.Length >= 4)
                    {
                        byte[] b = ms.ToArray();
                        if (BitConverter.ToInt32(b, 0) == 0) isSensitive = true;
                    }
                }
            }
            catch { }

            if (isSensitive && _orchestrator.Config.ClipIgnoreSensitive)
                return;

            // 1. Plain Text / URLs
            if (dataObj.GetDataPresent(System.Windows.DataFormats.UnicodeText))
            {
                string? text = dataObj.GetData(System.Windows.DataFormats.UnicodeText) as string;
                if (!string.IsNullOrEmpty(text))
                {
                    _ = _engine.SendLocalTextAsync(text, isSensitive);
                    return;
                }
            }

            // 2. Images (PNG format first for alpha transparency, fallback to WPF BitmapSource)
            if (_orchestrator.Config.ClipSyncImages)
            {
                byte[]? imgBytes = null;
                string mime = "image/png";

                if (dataObj.GetDataPresent("PNG"))
                {
                    object? rawPng = dataObj.GetData("PNG");
                    if (rawPng is MemoryStream pngMs && pngMs.Length > 0)
                        imgBytes = pngMs.ToArray();
                }

                if (imgBytes == null && System.Windows.Clipboard.ContainsImage())
                {
                    var bmp = System.Windows.Clipboard.GetImage();
                    if (bmp != null)
                    {
                        bool useJpeg = _orchestrator.GetPeerTransport() == TransportKind.Bluetooth
                                       && _orchestrator.Config.ClipCompressOnBluetooth;
                        imgBytes = EncodeBitmapSource(bmp, useJpeg, out mime);
                    }
                }

                if (imgBytes != null && imgBytes.Length > 0)
                {
                    // If PNG is large over Bluetooth, transcode down cleanly to JPEG
                    if (_orchestrator.GetPeerTransport() == TransportKind.Bluetooth &&
                        _orchestrator.Config.ClipCompressOnBluetooth &&
                        imgBytes.Length > 600 * 1024 &&
                        mime == "image/png")
                    {
                        try
                        {
                            var dec = BitmapFrame.Create(new MemoryStream(imgBytes), BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
                            imgBytes = EncodeBitmapSource(dec, jpeg: true, out mime);
                        }
                        catch { }
                    }
                    _ = _engine.SendLocalImageAsync(imgBytes, mime, isSensitive);
                }
            }
        }
        catch { }
    }

    private void OnRemoteTextReceived(string text)
    {
        long gen = Interlocked.Increment(ref _remoteWriteGen);
        _dispatcher.BeginInvoke(DispatcherPriority.Send, () =>
        {
            if (gen != Volatile.Read(ref _remoteWriteGen))
                return;

            CancelPendingRemoteWrites();

            if (TryApplyRemoteTextImmediate(text))
            {
                RemoteClipApplied?.Invoke("Synced text from phone");
            }
            else
            {
                // Another app (e.g. emulator clipboard bridge, download manager, Terminal, or Win+V)
                // currently holds the Win32 clipboard lock: retry asynchronously for up to 8s without
                // blocking the UI thread so the phone copy is never dropped!
                _pendingRemoteText = text;
                _pendingRemoteAttempts = 0;
                _pendingRemoteStartTick = Environment.TickCount64;
                if (_remoteRetryTimer != null)
                {
                    _remoteRetryTimer.Interval = TimeSpan.FromMilliseconds(20);
                    _remoteRetryTimer.Start();
                }
            }
        });
    }

    private void CancelPendingRemoteWrites()
    {
        _remoteRetryTimer?.Stop();
        _pendingRemoteText = null;
        _pendingRemoteAttempts = 0;
        _remoteImageRetryTimer?.Stop();
        _pendingRemoteImageBytes = null;
        _pendingRemoteImageAttempts = 0;
    }

    private void NotifyIfClipboardHeldByExternalApp(long startTick)
    {
        long now = Environment.TickCount64;
        if (now - startTick < 600 || now - _lastBlockerAlertTick < 30_000) return;
        string blocker = NativeMethods.GetOpenClipboardBlockerName();
        if (!string.IsNullOrWhiteSpace(blocker))
        {
            _lastBlockerAlertTick = now;
            ClipboardLockContentionDetected?.Invoke(blocker);
        }
    }

    private bool TryApplyRemoteTextImmediate(string text)
    {
        _suppressLocalEvent = true;
        _suppressTimer?.Stop();
        try
        {
            // Pass IntPtr.Zero so Windows owns the global CF_UNICODETEXT memory directly:
            // zero OLE/COM callback into BrokenPhone, zero hidden-window lifetime coupling,
            // and immediate [Locale,Text] recording in Windows 11 Win+V Clipboard History.
            for (int i = 0; i < 5; i++)
            {
                if (NativeMethods.TrySetClipboardTextNative(IntPtr.Zero, text))
                {
                    _lastAppliedClipboardSeq = NativeMethods.GetClipboardSequenceNumber();
                    return true;
                }
                if (i < 4) Thread.Sleep(5);
            }
            return false;
        }
        finally
        {
            ReleaseSuppressionLater();
        }
    }

    private void RetryPendingRemoteTextTick()
    {
        _remoteRetryTimer?.Stop();
        string? text = _pendingRemoteText;
        if (text == null) return;

        if (TryApplyRemoteTextImmediate(text))
        {
            _pendingRemoteText = null;
            _pendingRemoteAttempts = 0;
            RemoteClipApplied?.Invoke("Synced text from phone");
            return;
        }

        _pendingRemoteAttempts++;
        NotifyIfClipboardHeldByExternalApp(_pendingRemoteStartTick);
        long elapsedMs = Environment.TickCount64 - _pendingRemoteStartTick;

        if (elapsedMs >= 8000 || _pendingRemoteAttempts >= 50)
        {
            // Final fallback via WPF OLE Clipboard API
            _pendingRemoteText = null;
            _pendingRemoteAttempts = 0;
            _suppressLocalEvent = true;
            _suppressTimer?.Stop();
            try
            {
                bool ok = RetrySta(() =>
                {
                    System.Windows.Clipboard.SetText(text);
                    return true;
                });
                if (ok)
                {
                    _lastAppliedClipboardSeq = NativeMethods.GetClipboardSequenceNumber();
                    RemoteClipApplied?.Invoke("Synced text from phone");
                }
            }
            finally
            {
                ReleaseSuppressionLater();
            }
            return;
        }

        if (_remoteRetryTimer != null)
        {
            int nextMs = _pendingRemoteAttempts switch
            {
                <= 3 => 25,
                <= 8 => 50,
                <= 18 => 100,
                _ => 250
            };
            _remoteRetryTimer.Interval = TimeSpan.FromMilliseconds(nextMs);
            _remoteRetryTimer.Start();
        }
    }

    private void OnRemoteImageReceived(byte[] bytes, string mimeType)
    {
        long gen = Interlocked.Increment(ref _remoteWriteGen);
        _dispatcher.BeginInvoke(DispatcherPriority.Send, () =>
        {
            if (gen != Volatile.Read(ref _remoteWriteGen))
                return;

            CancelPendingRemoteWrites();

            if (TryApplyRemoteImageOnce(bytes, mimeType, retries: 3))
            {
                RemoteClipApplied?.Invoke($"Synced image ({ClipboardSyncEngine.FormatBytes(bytes.Length)}) from phone");
            }
            else
            {
                _pendingRemoteImageBytes = bytes;
                _pendingRemoteImageMime = mimeType;
                _pendingRemoteImageAttempts = 0;
                _pendingRemoteImageStartTick = Environment.TickCount64;
                if (_remoteImageRetryTimer != null)
                {
                    _remoteImageRetryTimer.Interval = TimeSpan.FromMilliseconds(30);
                    _remoteImageRetryTimer.Start();
                }
            }
        });
    }

    private bool TryApplyRemoteImageOnce(byte[] bytes, string mimeType, int retries)
    {
        _suppressLocalEvent = true;
        _suppressTimer?.Stop();
        try
        {
            using var ms = new MemoryStream(bytes);
            var bmp = new BitmapImage();
            bmp.BeginInit();
            bmp.CacheOption = BitmapCacheOption.OnLoad;
            bmp.StreamSource = ms;
            bmp.EndInit();
            bmp.Freeze();

            var dataObj = new System.Windows.DataObject();
            dataObj.SetImage(bmp);
            if (mimeType.Contains("png", StringComparison.OrdinalIgnoreCase))
            {
                dataObj.SetData("PNG", new MemoryStream(bytes));
            }

            for (int i = 0; i < retries; i++)
            {
                try
                {
                    System.Windows.Clipboard.SetDataObject(dataObj, true);
                    _lastAppliedClipboardSeq = NativeMethods.GetClipboardSequenceNumber();
                    return true;
                }
                catch
                {
                    if (i + 1 < retries) Thread.Sleep(10);
                }
            }
            return false;
        }
        catch
        {
            return false;
        }
        finally
        {
            ReleaseSuppressionLater();
        }
    }

    private void RetryPendingRemoteImageTick()
    {
        _remoteImageRetryTimer?.Stop();
        byte[]? bytes = _pendingRemoteImageBytes;
        if (bytes == null) return;

        if (TryApplyRemoteImageOnce(bytes, _pendingRemoteImageMime, retries: 2))
        {
            _pendingRemoteImageBytes = null;
            _pendingRemoteImageAttempts = 0;
            RemoteClipApplied?.Invoke($"Synced image ({ClipboardSyncEngine.FormatBytes(bytes.Length)}) from phone");
            return;
        }

        _pendingRemoteImageAttempts++;
        NotifyIfClipboardHeldByExternalApp(_pendingRemoteImageStartTick);
        long elapsedMs = Environment.TickCount64 - _pendingRemoteImageStartTick;

        if (elapsedMs >= 8000 || _pendingRemoteImageAttempts >= 45)
        {
            _pendingRemoteImageBytes = null;
            _pendingRemoteImageAttempts = 0;
            return;
        }

        if (_remoteImageRetryTimer != null)
        {
            int nextMs = _pendingRemoteImageAttempts switch
            {
                <= 3 => 35,
                <= 8 => 70,
                <= 18 => 140,
                _ => 250
            };
            _remoteImageRetryTimer.Interval = TimeSpan.FromMilliseconds(nextMs);
            _remoteImageRetryTimer.Start();
        }
    }

    public bool CopyFilesToWindowsClipboard(IEnumerable<string> paths)
    {
        var list = new StringCollection();
        foreach (var p in paths)
        {
            if (!string.IsNullOrWhiteSpace(p) && (File.Exists(p) || Directory.Exists(p)))
                list.Add(p);
        }
        if (list.Count == 0) return false;

        return _dispatcher.Invoke(() =>
        {
            _suppressLocalEvent = true;
            try
            {
                return RetrySta(() =>
                {
                    System.Windows.Clipboard.SetFileDropList(list);
                    return true;
                });
            }
            finally
            {
                ReleaseSuppressionLater();
            }
        });
    }

    public bool CopyTextDirectly(string text)
    {
        if (string.IsNullOrEmpty(text)) return false;
        return _dispatcher.Invoke(() =>
        {
            if (TryApplyRemoteTextImmediate(text))
                return true;
            _suppressLocalEvent = true;
            _suppressTimer?.Stop();
            try
            {
                return RetrySta(() =>
                {
                    System.Windows.Clipboard.SetText(text);
                    return true;
                });
            }
            finally
            {
                ReleaseSuppressionLater();
            }
        });
    }

    public bool CopyImageDirectly(byte[] bytes, string mimeType = "image/png")
    {
        if (bytes == null || bytes.Length == 0) return false;
        OnRemoteImageReceived(bytes, mimeType);
        return true;
    }

    /// <summary>Reads either CF_HDROP files OR a screenshot/bitmap saved to a temp PNG from Windows clipboard.</summary>
    public List<string> ExtractSendableFilesFromClipboard(string tempDir)
    {
        return _dispatcher.Invoke(() =>
        {
            var outPaths = new List<string>();
            try
            {
                if (System.Windows.Clipboard.ContainsFileDropList())
                {
                    var files = System.Windows.Clipboard.GetFileDropList();
                    foreach (string? f in files)
                    {
                        if (!string.IsNullOrWhiteSpace(f) && (File.Exists(f) || Directory.Exists(f)))
                            outPaths.Add(f);
                    }
                    if (outPaths.Count > 0) return outPaths;
                }

                if (System.Windows.Clipboard.ContainsImage())
                {
                    var bmp = System.Windows.Clipboard.GetImage();
                    if (bmp != null)
                    {
                        Directory.CreateDirectory(tempDir);
                        string pngPath = Path.Combine(tempDir, $"Screenshot_{DateTime.Now:yyyyMMdd_HHmmss}.png");
                        byte[] bytes = EncodeBitmapSource(bmp, jpeg: false, out _);
                        File.WriteAllBytes(pngPath, bytes);
                        outPaths.Add(pngPath);
                    }
                }
            }
            catch { }
            return outPaths;
        });
    }

    private void ReleaseSuppressionLater()
    {
        if (_suppressTimer != null)
        {
            _suppressTimer.Stop();
            _suppressTimer.Start();
            return;
        }
        var t = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(260) };
        t.Tick += (_, _) =>
        {
            t.Stop();
            _suppressLocalEvent = false;
        };
        t.Start();
    }

    private static byte[] EncodeBitmapSource(BitmapSource source, bool jpeg, out string mime)
    {
        using var outMs = new MemoryStream();
        if (jpeg)
        {
            var enc = new JpegBitmapEncoder { QualityLevel = 82 };
            enc.Frames.Add(BitmapFrame.Create(source));
            enc.Save(outMs);
            mime = "image/jpeg";
        }
        else
        {
            var enc = new PngBitmapEncoder();
            enc.Frames.Add(BitmapFrame.Create(source));
            enc.Save(outMs);
            mime = "image/png";
        }
        return outMs.ToArray();
    }

    private static T? RetrySta<T>(Func<T> action)
    {
        for (int i = 0; i < 6; i++)
        {
            try { return action(); }
            catch { Thread.Sleep(22); }
        }
        return default;
    }

    public void Dispose()
    {
        _engine.RemoteTextReceived -= OnRemoteTextReceived;
        _engine.RemoteImageReceived -= OnRemoteImageReceived;
        try
        {
            if (_listenerHost != null)
            {
                _dispatcher.Invoke(() =>
                {
                    _suppressTimer?.Stop();
                    _localChangeTimer?.Stop();
                    _remoteRetryTimer?.Stop();
                    _remoteImageRetryTimer?.Stop();
                    NativeMethods.RemoveClipboardFormatListener(_listenerHost.Handle);
                    _listenerHost.Dispose();
                    _listenerHost = null;
                });
            }
        }
        catch { }
    }
}
