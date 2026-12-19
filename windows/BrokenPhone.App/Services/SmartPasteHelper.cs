using System.Collections.Specialized;
using System.IO;
using System.Windows;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace BrokenPhone.App.Services;

/// <summary>
/// Implements Secret Smart Paste (Ctrl+Alt+V):
/// - Preserves the user's normal clipboard (text, image, or file drop)
/// - Pastes the latest phone-dropped file(s) directly into WhatsApp, Telegram, Facebook, Antigravity, Explorer, etc.
/// - Also detects standard Windows File Open/Upload dialogs (#32770) and injects the exact path(s) + Enter!
/// </summary>
public sealed class SmartPasteHelper
{
    private readonly WindowsClipboardBridge _clipBridge;
    private readonly Dispatcher _dispatcher;

    private sealed class ClipboardBackup
    {
        public string? Text { get; init; }
        public BitmapSource? Image { get; init; }
        public StringCollection? Files { get; init; }
    }

    public SmartPasteHelper(WindowsClipboardBridge clipBridge, Dispatcher dispatcher)
    {
        _clipBridge = clipBridge;
        _dispatcher = dispatcher;
    }

    public async Task<(bool Ok, string Summary)> ExecuteSmartPasteAsync(IReadOnlyList<string> phoneDropPaths)
    {
        var valid = phoneDropPaths.Where(p => !string.IsNullOrWhiteSpace(p) && File.Exists(p)).ToList();
        if (valid.Count == 0)
            return (false, "No recent file received from phone yet.");

        IntPtr fgHwnd = NativeMethods.GetForegroundWindow();
        string clsName = NativeMethods.GetWindowClassName(fgHwnd);
        bool isFileDialog = string.Equals(clsName, "#32770", StringComparison.OrdinalIgnoreCase);

        ClipboardBackup? backup = null;
        _clipBridge.SetTemporarySuppression(true);

        try
        {
            backup = _dispatcher.Invoke(CaptureBackup);

            _dispatcher.Invoke(() =>
            {
                if (isFileDialog)
                {
                    string dialogInput = valid.Count == 1
                        ? valid[0]
                        : string.Join(" ", valid.Select(p => $"\"{p}\""));
                    RetryClipboard(() => System.Windows.Clipboard.SetText(dialogInput));
                }
                else
                {
                    var sc = new StringCollection();
                    foreach (var p in valid) sc.Add(p);
                    RetryClipboard(() => System.Windows.Clipboard.SetFileDropList(sc));
                }
            });

            // Release Alt & Shift so synthetic Ctrl+V doesn't become Ctrl+Alt+V
            await Task.Delay(55).ConfigureAwait(false);
            ReleaseModifiers();
            await Task.Delay(25).ConfigureAwait(false);
            SendCtrlV();

            if (isFileDialog)
            {
                await Task.Delay(120).ConfigureAwait(false);
                SendEnter();
            }

            // Wait for target app to finish reading CF_HDROP / text from clipboard, then restore original clipboard!
            await Task.Delay(420).ConfigureAwait(false);

            if (backup != null)
            {
                _dispatcher.Invoke(() => RestoreBackup(backup));
            }

            string label = valid.Count == 1 ? Path.GetFileName(valid[0]) : $"{valid.Count} files";
            string targetHint = isFileDialog ? "selected in file dialog" : "pasted (clipboard preserved)";
            return (true, $"{label} {targetHint}");
        }
        catch (Exception ex)
        {
            return (false, $"Smart Paste failed: {ex.Message}");
        }
        finally
        {
            await Task.Delay(250).ConfigureAwait(false);
            _clipBridge.SetTemporarySuppression(false);
        }
    }

    private static ClipboardBackup CaptureBackup()
    {
        try
        {
            if (System.Windows.Clipboard.ContainsText())
                return new ClipboardBackup { Text = System.Windows.Clipboard.GetText() };
            if (System.Windows.Clipboard.ContainsImage())
                return new ClipboardBackup { Image = System.Windows.Clipboard.GetImage() };
            if (System.Windows.Clipboard.ContainsFileDropList())
            {
                var sc = new StringCollection();
                foreach (string? f in System.Windows.Clipboard.GetFileDropList())
                    if (f != null) sc.Add(f);
                return new ClipboardBackup { Files = sc };
            }
        }
        catch { }
        return new ClipboardBackup();
    }

    private static void RestoreBackup(ClipboardBackup backup)
    {
        try
        {
            if (backup.Text != null)
                RetryClipboard(() => System.Windows.Clipboard.SetText(backup.Text));
            else if (backup.Image != null)
                RetryClipboard(() => System.Windows.Clipboard.SetImage(backup.Image));
            else if (backup.Files is { Count: > 0 })
                RetryClipboard(() => System.Windows.Clipboard.SetFileDropList(backup.Files));
        }
        catch { }
    }

    private static void ReleaseModifiers()
    {
        NativeMethods.keybd_event(NativeMethods.VK_LALT_BYTE, 0, NativeMethods.KEYEVENTF_KEYUP, UIntPtr.Zero);
        NativeMethods.keybd_event(NativeMethods.VK_LSHIFT_BYTE, 0, NativeMethods.KEYEVENTF_KEYUP, UIntPtr.Zero);
        NativeMethods.keybd_event(NativeMethods.VK_LCONTROL_BYTE, 0, NativeMethods.KEYEVENTF_KEYUP, UIntPtr.Zero);
    }

    private static void SendCtrlV()
    {
        NativeMethods.keybd_event(NativeMethods.VK_LCONTROL_BYTE, 0, 0, UIntPtr.Zero);
        NativeMethods.keybd_event(NativeMethods.VK_V_BYTE, 0, 0, UIntPtr.Zero);
        NativeMethods.keybd_event(NativeMethods.VK_V_BYTE, 0, NativeMethods.KEYEVENTF_KEYUP, UIntPtr.Zero);
        NativeMethods.keybd_event(NativeMethods.VK_LCONTROL_BYTE, 0, NativeMethods.KEYEVENTF_KEYUP, UIntPtr.Zero);
    }

    private static void SendEnter()
    {
        NativeMethods.keybd_event(NativeMethods.VK_RETURN_BYTE, 0, 0, UIntPtr.Zero);
        NativeMethods.keybd_event(NativeMethods.VK_RETURN_BYTE, 0, NativeMethods.KEYEVENTF_KEYUP, UIntPtr.Zero);
    }

    private static void RetryClipboard(Action act)
    {
        for (int i = 0; i < 6; i++)
        {
            try { act(); return; }
            catch { Thread.Sleep(22); }
        }
    }
}
