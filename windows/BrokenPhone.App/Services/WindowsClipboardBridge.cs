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
    private volatile bool _suppressLocalEvent;
    private long _lastLocalEventTick;

    public event Action<string>? RemoteClipApplied;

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
        });
    }

    public void SetTemporarySuppression(bool suppressed) => _suppressLocalEvent = suppressed;

    private IntPtr WndProc(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if (msg == NativeMethods.WM_CLIPBOARDUPDATE)
        {
            if (!_suppressLocalEvent && _orchestrator.MasterEnabled && _orchestrator.Config.ClipboardEnabled)
            {
                long now = Environment.TickCount64;
                if (now - _lastLocalEventTick >= 120)
                {
                    _lastLocalEventTick = now;
                    _dispatcher.BeginInvoke(DispatcherPriority.Background, HandleLocalClipboardChanged);
                }
            }
        }
        return IntPtr.Zero;
    }

    private void HandleLocalClipboardChanged()
    {
        if (_suppressLocalEvent || !_orchestrator.MasterEnabled || !_orchestrator.Config.ClipboardEnabled)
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
        _dispatcher.BeginInvoke(() =>
        {
            _suppressLocalEvent = true;
            try
            {
                RetrySta(() =>
                {
                    System.Windows.Clipboard.SetText(text);
                    return true;
                });
                RemoteClipApplied?.Invoke("Synced text from phone");
            }
            finally
            {
                ReleaseSuppressionLater();
            }
        });
    }

    private void OnRemoteImageReceived(byte[] bytes, string mimeType)
    {
        _dispatcher.BeginInvoke(() =>
        {
            _suppressLocalEvent = true;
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

                RetrySta(() =>
                {
                    System.Windows.Clipboard.SetDataObject(dataObj, true);
                    return true;
                });
                RemoteClipApplied?.Invoke($"Synced image ({ClipboardSyncEngine.FormatBytes(bytes.Length)}) from phone");
            }
            catch { }
            finally
            {
                ReleaseSuppressionLater();
            }
        });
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
            _suppressLocalEvent = true;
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
        var t = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(350) };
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
                    NativeMethods.RemoveClipboardFormatListener(_listenerHost.Handle);
                    _listenerHost.Dispose();
                    _listenerHost = null;
                });
            }
        }
        catch { }
    }
}
