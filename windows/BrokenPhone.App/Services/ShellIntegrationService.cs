using System.Diagnostics;
using System.IO;
using System.IO.Pipes;
using System.Text;
using Microsoft.Win32;

namespace BrokenPhone.App.Services;

/// <summary>
/// Manages Windows Shell integration:
/// 1) Windows 11 Top-Level Right-Click Context Menu (Sparse MSIX + COM IExplorerCommand)
/// 2) Per-user Right-Click Classic Context Menu ("Send to BrokenPhone") under HKCU (zero UAC!)
/// 3) Windows "Send to -> BrokenPhone" shortcut in %APPDATA%\Microsoft\Windows\SendTo (zero UAC!)
/// 4) Named-Pipe IPC server so right-clicking multiple files batches them into one clean transfer.
/// </summary>
public sealed class ShellIntegrationService : IDisposable
{
    public const string PipeName = "BrokenPhone_SendIpc_Pipe_v1";
    public const string SparsePackageName = "Likhon.BrokenPhone.ShellExt";

    private const string FileShellKey = @"Software\Classes\*\shell\BrokenPhoneSend";
    private const string DirShellKey = @"Software\Classes\Directory\shell\BrokenPhoneSend";

    private readonly object _batchLock = new();
    private readonly List<string> _pendingPaths = new();
    private CancellationTokenSource? _cts;
    private System.Threading.Timer? _flushTimer;

    public event Action<List<string>>? SendPathsRequested;
    public event Action? ShowWindowRequested;

    public void StartPipeServer()
    {
        StopPipeServer();
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;
        _ = Task.Run(() => ListenLoopAsync(ct), ct);
    }

    public void StopPipeServer()
    {
        try { _cts?.Cancel(); } catch { }
        try { _flushTimer?.Dispose(); } catch { }
        _flushTimer = null;
        _cts?.Dispose();
        _cts = null;
    }

    private async Task ListenLoopAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            try
            {
                using var server = new NamedPipeServerStream(
                    PipeName,
                    PipeDirection.In,
                    NamedPipeServerStream.MaxAllowedServerInstances,
                    PipeTransmissionMode.Byte,
                    PipeOptions.Asynchronous);

                await server.WaitForConnectionAsync(ct).ConfigureAwait(false);
                using var reader = new StreamReader(server, Encoding.UTF8);
                string? line;
                var received = new List<string>();
                bool showWin = false;
                while ((line = await reader.ReadLineAsync(ct).ConfigureAwait(false)) != null)
                {
                    if (line == "__SHOW__")
                        showWin = true;
                    else if (!string.IsNullOrWhiteSpace(line))
                        received.Add(line.Trim());
                }

                if (showWin)
                    ShowWindowRequested?.Invoke();

                if (received.Count > 0)
                    QueueBatch(received);
            }
            catch (OperationCanceledException) { break; }
            catch
            {
                try { await Task.Delay(120, ct).ConfigureAwait(false); } catch { break; }
            }
        }
    }

    private void QueueBatch(IEnumerable<string> paths)
    {
        lock (_batchLock)
        {
            _pendingPaths.AddRange(paths);
            _flushTimer?.Dispose();
            // 240 ms collector smoothly groups multi-file Explorer right-clicks into 1 single batch!
            _flushTimer = new System.Threading.Timer(_ => FlushBatch(), null, 240, Timeout.Infinite);
        }
    }

    private void FlushBatch()
    {
        List<string> snapshot;
        lock (_batchLock)
        {
            if (_pendingPaths.Count == 0) return;
            snapshot = _pendingPaths.Distinct(StringComparer.OrdinalIgnoreCase).ToList();
            _pendingPaths.Clear();
            _flushTimer?.Dispose();
            _flushTimer = null;
        }
        SendPathsRequested?.Invoke(snapshot);
    }

    /// <summary>Used by a second process launched via Explorer right-click (`--send "path"`) to forward to the running app.</summary>
    public static bool TryForwardToRunningInstance(IEnumerable<string> sendPaths, bool requestShowWindow)
    {
        try
        {
            using var client = new NamedPipeClientStream(".", PipeName, PipeDirection.Out);
            client.Connect(800);
            using var writer = new StreamWriter(client, Encoding.UTF8) { AutoFlush = true };
            if (requestShowWindow)
                writer.WriteLine("__SHOW__");
            foreach (var p in sendPaths)
            {
                if (!string.IsNullOrWhiteSpace(p))
                    writer.WriteLine(p);
            }
            return true;
        }
        catch
        {
            return false;
        }
    }

    public static bool SetExplorerContextMenu(bool enable, string? customExePath = null, bool synchronousSparseMsix = false)
    {
        try
        {
            NativeMethods.SetSendToShortcut(enable, customExePath);

            if (!enable)
            {
                Registry.CurrentUser.DeleteSubKeyTree(FileShellKey, throwOnMissingSubKey: false);
                Registry.CurrentUser.DeleteSubKeyTree(DirShellKey, throwOnMissingSubKey: false);
                TryUnregisterWin11SparsePackageQuiet();
                return true;
            }

            string? exe = string.IsNullOrWhiteSpace(customExePath) ? Environment.ProcessPath : customExePath;
            if (string.IsNullOrWhiteSpace(exe)) return false;
            string fn = Path.GetFileName(exe);
            if (fn.Equals("dotnet.exe", StringComparison.OrdinalIgnoreCase) ||
                fn.StartsWith("testhost", StringComparison.OrdinalIgnoreCase))
            {
                return false;
            }

            RegisterKey(FileShellKey, exe);
            RegisterKey(DirShellKey, exe);

            // Opportunistically register or migrate the Windows 11 top-level Sparse MSIX silently if allowed
            string? dir = Path.GetDirectoryName(exe);
            if (!string.IsNullOrWhiteSpace(dir))
            {
                if (synchronousSparseMsix)
                    TryRegisterWin11SparsePackageQuiet(dir);
                else
                    _ = Task.Run(() => TryRegisterWin11SparsePackageQuiet(dir));
            }
            return true;
        }
        catch
        {
            return false;
        }
    }

    public static bool IsExplorerContextMenuRegistered()
    {
        try
        {
            using var k = Registry.CurrentUser.OpenSubKey(FileShellKey, false);
            return k != null;
        }
        catch { return false; }
    }

    public static bool IsWin11TopLevelMenuRegistered()
    {
        try
        {
            var pm = new Windows.Management.Deployment.PackageManager();
            return pm.FindPackagesForUser(string.Empty)
                .Any(p => string.Equals(p.Id.Name, SparsePackageName, StringComparison.OrdinalIgnoreCase));
        }
        catch
        {
            return false;
        }
    }

    private static bool IsWin11TopLevelMenuRegisteredForDirectory(string installDir)
    {
        try
        {
            string normTarget = Path.GetFullPath(installDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            var pm = new Windows.Management.Deployment.PackageManager();
            var pkg = pm.FindPackagesForUser(string.Empty)
                .FirstOrDefault(p => string.Equals(p.Id.Name, SparsePackageName, StringComparison.OrdinalIgnoreCase));
            if (pkg == null) return false;

            string? extPath = null;
            try { extPath = pkg.EffectiveExternalPath; } catch { }
            if (string.IsNullOrWhiteSpace(extPath)) return false;
            string normCurrent = Path.GetFullPath(extPath).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            return string.Equals(normCurrent, normTarget, StringComparison.OrdinalIgnoreCase);
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// Attempts silent per-user Sparse MSIX registration (succeeds automatically if Developer Mode is enabled
    /// or the BrokenPhone shell extension certificate is already trusted), and automatically re-registers
    /// when BrokenPhone moved from a legacy path (e.g. AppData -> Program Files).
    /// </summary>
    public static bool TryRegisterWin11SparsePackageQuiet(string installDir)
    {
        try
        {
            string dll = Path.Combine(installDir, "BrokenPhone.ShellExt.dll");
            string msix = Path.Combine(installDir, "BrokenPhone.ShellExt.msix");
            string manifest = Path.Combine(installDir, "AppxManifest.xml");
            if (!File.Exists(dll)) return false;

            if (IsWin11TopLevelMenuRegisteredForDirectory(installDir)) return true;

            // Try signed/packaged MSIX first if present, then manifest -Register (works cleanly with Developer Mode)
            if (File.Exists(msix))
            {
                if (RunPowerShellQuiet($"Add-AppxPackage -ForceUpdateFromAnyVersion -Path '{EscapePs(msix)}' -ExternalLocation '{EscapePs(installDir)}' -ErrorAction Stop")
                    || RunPowerShellQuiet($"Add-AppxPackage -Path '{EscapePs(msix)}' -ExternalLocation '{EscapePs(installDir)}' -ErrorAction Stop"))
                    return true;
            }
            if (File.Exists(manifest))
            {
                if (RunPowerShellQuiet($"Add-AppxPackage -Register '{EscapePs(manifest)}' -ExternalLocation '{EscapePs(installDir)}' -ErrorAction Stop"))
                    return true;
            }
            return false;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// User-triggered 1-click setup for Windows 11's Top-Level Right-Click Menu:
    /// 1) Tries zero-UAC registration first.
    /// 2) If Windows requires a trusted code-signing certificate for sideloaded Sparse MSIX,
    ///    generates a clean local cert (if missing), prompts standard Windows UAC to trust it in
    ///    LocalMachine\TrustedPeople, signs the Sparse MSIX, and registers it per-user.
    /// </summary>
    public static async Task<(bool Ok, string Message)> EnableWin11TopLevelMenuInteractiveAsync(string installDir)
    {
        if (string.IsNullOrWhiteSpace(installDir) || !Directory.Exists(installDir))
            return (false, "Install folder not found.");

        if (TryRegisterWin11SparsePackageQuiet(installDir))
            return (true, "Windows 11 top-level 'Send to BrokenPhone' menu is active!");

        string msix = Path.Combine(installDir, "BrokenPhone.ShellExt.msix");
        string manifest = Path.Combine(installDir, "AppxManifest.xml");
        if (!File.Exists(msix) && !File.Exists(manifest))
            return (false, "Shell extension package files are missing. Re-run BrokenPhone Setup.");

        // Check if signed MSIX + cert already ship inside installDir
        string cerPath = Path.Combine(installDir, "BrokenPhone-ShellExt.cer");
        if (File.Exists(cerPath) && File.Exists(msix))
        {
            bool certInstalled = await Task.Run(() =>
            {
                try
                {
                    var psi = new ProcessStartInfo
                    {
                        FileName = "certutil.exe",
                        Arguments = $"-addstore -f TrustedPeople \"{cerPath}\"",
                        UseShellExecute = true,
                        Verb = "runas",
                        WindowStyle = ProcessWindowStyle.Hidden
                    };
                    using var p = Process.Start(psi);
                    p?.WaitForExit(20_000);
                    return p != null && p.ExitCode == 0;
                }
                catch
                {
                    return false;
                }
            }).ConfigureAwait(false);

            if (!certInstalled)
                return (false, "Certificate trust prompt was cancelled. Classic 'Show more options' and 'Send to' menus still work!");

            bool regOk = await Task.Run(() =>
                RunPowerShellQuiet($"Add-AppxPackage -Path '{EscapePs(msix)}' -ExternalLocation '{EscapePs(installDir)}' -ErrorAction Stop")
            ).ConfigureAwait(false);

            return regOk
                ? (true, "Windows 11 top-level 'Send to BrokenPhone' menu enabled! Right-click any file to try it.")
                : (false, "Could not register Windows 11 sparse package. You can also enable Windows Developer Mode or use Send To / Quick-Drop Dock.");
        }

        return (false, "Enable Windows Developer Mode (Settings -> System -> For developers) or reinstall via BrokenPhone Setup v2.0 for top-level menu support.");
    }

    public static void TryUnregisterWin11SparsePackageQuiet()
    {
        try
        {
            RunPowerShellQuiet($"Get-AppxPackage -Name '{SparsePackageName}' | Remove-AppxPackage -ErrorAction SilentlyContinue");
        }
        catch { }
    }

    private static bool RunPowerShellQuiet(string script)
    {
        try
        {
            using var p = Process.Start(new ProcessStartInfo
            {
                FileName = "powershell.exe",
                Arguments = $"-NoProfile -NonInteractive -ExecutionPolicy Bypass -Command \"{script.Replace("\"", "\\\"")}\"",
                CreateNoWindow = true,
                UseShellExecute = false,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            });
            if (p == null) return false;
            p.WaitForExit(12_000);
            return p.ExitCode == 0;
        }
        catch
        {
            return false;
        }
    }

    private static string EscapePs(string path) => path.Replace("'", "''");

    private static void RegisterKey(string keyPath, string exePath)
    {
        using var root = Registry.CurrentUser.CreateSubKey(keyPath, writable: true);
        if (root == null) return;
        root.SetValue(null, "Send to BrokenPhone");
        root.SetValue("Icon", $"\"{exePath}\",0");
        using var cmd = root.CreateSubKey("command", writable: true);
        cmd?.SetValue(null, $"\"{exePath}\" --send \"%1\"");
    }

    public void Dispose() => StopPipeServer();
}
