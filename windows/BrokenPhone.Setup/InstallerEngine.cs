using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.Win32;

namespace BrokenPhone.Setup;

internal sealed record InstallOptions(
    string InstallDirectory,
    bool CreateDesktopShortcut,
    bool CreateStartMenuShortcut,
    bool EnableAutoStart,
    bool LaunchAfterInstall);

internal static class InstallerEngine
{
    public const string AppName = "BrokenPhone";
    public const string AppVersion = "2.0.0";
    public const string Publisher = "Tanvir Ahamed Likhon";
    public const string PayloadResourceName = "BrokenPhone.Payload.zip";
    private const string SparsePackageName = "Likhon.BrokenPhone.ShellExt";

    private const string UninstallRegPath = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\BrokenPhone";
    private const string RunRegPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string FileShellKey = @"Software\Classes\*\shell\BrokenPhoneSend";
    private const string DirShellKey = @"Software\Classes\Directory\shell\BrokenPhoneSend";
    private const string UninstallerFileName = "Uninstall-BrokenPhone.exe";

    public static string DefaultInstallDirectory =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", AppName);

    public static string DesktopShortcutPath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), $"{AppName}.lnk");

    public static string StartMenuFolderPath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), AppName);

    public static string StartMenuShortcutPath =>
        Path.Combine(StartMenuFolderPath, $"{AppName}.lnk");

    public static string LegacyRootStartMenuShortcutPath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), $"{AppName}.lnk");

    public static string SendToShortcutPath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.SendTo), $"{AppName}.lnk");

    public static string? GetExistingInstallDirectory()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(UninstallRegPath, writable: false);
            return key?.GetValue("InstallLocation") as string;
        }
        catch
        {
            return null;
        }
    }

    public static async Task InstallAsync(InstallOptions options, IProgress<(int Percent, string Status)> progress)
    {
        progress.Report((8, "Stopping any running BrokenPhone instance..."));
        await StopRunningAppProcessesAsync();

        progress.Report((20, "Preparing installation directory..."));
        Directory.CreateDirectory(options.InstallDirectory);

        progress.Report((35, "Extracting BrokenPhone files..."));
        using (Stream? payload = Assembly.GetExecutingAssembly().GetManifestResourceStream(PayloadResourceName))
        {
            if (payload is null)
                throw new InvalidOperationException("Installer payload is missing. Rebuild using build-all.ps1 -Release -PublishWindows.");

            using var archive = new ZipArchive(payload, ZipArchiveMode.Read);
            int total = Math.Max(1, archive.Entries.Count);
            int idx = 0;

            string fullInstallRoot = Path.GetFullPath(options.InstallDirectory);
            if (!fullInstallRoot.EndsWith(Path.DirectorySeparatorChar))
                fullInstallRoot += Path.DirectorySeparatorChar;

            foreach (var entry in archive.Entries)
            {
                idx++;
                string destPath = Path.GetFullPath(Path.Combine(options.InstallDirectory, entry.FullName));
                if (!destPath.StartsWith(fullInstallRoot, StringComparison.OrdinalIgnoreCase))
                    continue; // Zip-slip safety guard

                if (string.IsNullOrEmpty(entry.Name))
                {
                    Directory.CreateDirectory(destPath);
                    continue;
                }

                var parent = Path.GetDirectoryName(destPath);
                if (!string.IsNullOrWhiteSpace(parent))
                    Directory.CreateDirectory(parent);

                entry.ExtractToFile(destPath, overwrite: true);
                int pct = 35 + (int)(40.0 * idx / total);
                progress.Report((pct, $"Installing {entry.Name}..."));
            }
        }

        string installedExe = Path.Combine(options.InstallDirectory, "BrokenPhone.exe");
        if (!File.Exists(installedExe))
            throw new FileNotFoundException("BrokenPhone.exe was not found after extraction.", installedExe);

        // Copy Setup exe as the registered Uninstaller
        progress.Report((78, "Configuring uninstaller..."));
        string uninstallerPath = Path.Combine(options.InstallDirectory, UninstallerFileName);
        string? currentExe = Environment.ProcessPath;
        if (!string.IsNullOrWhiteSpace(currentExe) &&
            File.Exists(currentExe) &&
            !string.Equals(Path.GetFullPath(currentExe), Path.GetFullPath(uninstallerPath), StringComparison.OrdinalIgnoreCase))
        {
            File.Copy(currentExe, uninstallerPath, overwrite: true);
        }

        // Desktop Shortcut
        if (options.CreateDesktopShortcut)
        {
            progress.Report((84, "Creating Desktop shortcut..."));
            ShortcutHelper.CreateShortcut(
                DesktopShortcutPath,
                installedExe,
                options.InstallDirectory,
                "BrokenPhone — Wireless Mic, Clipboard & File Bridge for Windows");
        }

        // Start Menu Shortcut (and clean legacy duplicate root shortcut if any)
        if (options.CreateStartMenuShortcut)
        {
            progress.Report((89, "Creating Start Menu shortcut..."));
            ShortcutHelper.CreateShortcut(
                StartMenuShortcutPath,
                installedExe,
                options.InstallDirectory,
                "BrokenPhone — Wireless Mic, Clipboard & File Bridge for Windows");
            TryDeleteFile(LegacyRootStartMenuShortcutPath);
        }

        // Auto-start with Windows
        progress.Report((93, options.EnableAutoStart ? "Enabling Windows auto-start..." : "Updating startup settings..."));
        using (var runKey = Registry.CurrentUser.CreateSubKey(RunRegPath, writable: true))
        {
            if (options.EnableAutoStart)
                runKey?.SetValue(AppName, $"\"{installedExe}\" --minimized", RegistryValueKind.String);
            else
                runKey?.DeleteValue(AppName, throwOnMissingValue: false);
        }
        SyncAppConfigPreferences(options.EnableAutoStart, options.CreateStartMenuShortcut);

        // Register Windows Explorer right-click 'Send to BrokenPhone' menu, SendTo shortcut & Win11 Sparse MSIX
        progress.Report((95, "Adding Windows Explorer & Send To integration..."));
        RegisterContextMenuKey(FileShellKey, installedExe);
        RegisterContextMenuKey(DirShellKey, installedExe);
        ShortcutHelper.CreateShortcut(
            SendToShortcutPath,
            installedExe,
            options.InstallDirectory,
            "Send selected files wirelessly to your phone via BrokenPhone");
        TryRegisterWin11ShellExtQuiet(options.InstallDirectory);

        // Register in Windows Installed Apps / Add or Remove Programs
        progress.Report((97, "Registering in Windows Installed Apps..."));
        long sizeKb = CalculateDirectorySizeKb(options.InstallDirectory);
        using (var uninstKey = Registry.CurrentUser.CreateSubKey(UninstallRegPath, writable: true))
        {
            if (uninstKey is not null)
            {
                uninstKey.SetValue("DisplayName", AppName);
                uninstKey.SetValue("DisplayVersion", AppVersion);
                uninstKey.SetValue("Publisher", Publisher);
                uninstKey.SetValue("DisplayIcon", $"{installedExe},0");
                uninstKey.SetValue("InstallLocation", options.InstallDirectory);
                uninstKey.SetValue("UninstallString", $"\"{uninstallerPath}\" --uninstall");
                uninstKey.SetValue("QuietUninstallString", $"\"{uninstallerPath}\" --uninstall --quiet");
                uninstKey.SetValue("NoModify", 1, RegistryValueKind.DWord);
                uninstKey.SetValue("NoRepair", 1, RegistryValueKind.DWord);
                uninstKey.SetValue("EstimatedSize", (int)Math.Clamp(sizeKb, 1, int.MaxValue), RegistryValueKind.DWord);
            }
        }

        progress.Report((100, "Installation complete!"));

        if (options.LaunchAfterInstall)
        {
            Process.Start(new ProcessStartInfo(installedExe)
            {
                WorkingDirectory = options.InstallDirectory,
                UseShellExecute = true
            });
        }
    }

    public static async Task UninstallAsync(string installDirectory, IProgress<(int Percent, string Status)> progress)
    {
        progress.Report((15, "Stopping BrokenPhone..."));
        await StopRunningAppProcessesAsync();

        progress.Report((35, "Removing Desktop, Start Menu and Send To shortcuts..."));
        TryDeleteFile(DesktopShortcutPath);
        TryDeleteFile(StartMenuShortcutPath);
        TryDeleteFile(LegacyRootStartMenuShortcutPath);
        TryDeleteFile(SendToShortcutPath);
        TryDeleteDirectory(StartMenuFolderPath);
        TryUnregisterWin11ShellExtQuiet();

        progress.Report((55, "Removing Windows startup and registry entries..."));
        try
        {
            using var runKey = Registry.CurrentUser.OpenSubKey(RunRegPath, writable: true);
            runKey?.DeleteValue(AppName, throwOnMissingValue: false);
        }
        catch { }

        try
        {
            Registry.CurrentUser.DeleteSubKeyTree(UninstallRegPath, throwOnMissingSubKey: false);
            Registry.CurrentUser.DeleteSubKeyTree(FileShellKey, throwOnMissingSubKey: false);
            Registry.CurrentUser.DeleteSubKeyTree(DirShellKey, throwOnMissingSubKey: false);
        }
        catch { }

        progress.Report((75, "Removing application files (your settings stay safe)..."));
        string? currentExe = Environment.ProcessPath;
        if (!string.IsNullOrWhiteSpace(installDirectory) && Directory.Exists(installDirectory))
        {
            foreach (var file in Directory.EnumerateFiles(installDirectory, "*", SearchOption.AllDirectories))
            {
                if (!string.IsNullOrWhiteSpace(currentExe) &&
                    string.Equals(Path.GetFullPath(file), Path.GetFullPath(currentExe), StringComparison.OrdinalIgnoreCase))
                {
                    continue;
                }
                TryDeleteFile(file);
            }

            if (!string.IsNullOrWhiteSpace(currentExe) &&
                Path.GetFullPath(currentExe).StartsWith(Path.GetFullPath(installDirectory), StringComparison.OrdinalIgnoreCase))
            {
                try
                {
                    Process.Start(new ProcessStartInfo
                    {
                        FileName = "cmd.exe",
                        Arguments = $"/c ping 127.0.0.1 -n 3 > nul & rmdir /s /q \"{installDirectory}\"",
                        CreateNoWindow = true,
                        UseShellExecute = false,
                        WindowStyle = ProcessWindowStyle.Hidden
                    });
                }
                catch { }
            }
            else
            {
                TryDeleteDirectory(installDirectory);
            }
        }

        progress.Report((100, "BrokenPhone has been uninstalled."));
    }

    private static void SyncAppConfigPreferences(bool enableAutoStart, bool createdStartMenuShortcut)
    {
        try
        {
            string appData = Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData);
            string dir = Path.Combine(appData, AppName);
            Directory.CreateDirectory(dir);
            string configPath = Path.Combine(dir, "config.json");

            JsonObject root;
            if (File.Exists(configPath))
                root = JsonNode.Parse(File.ReadAllText(configPath)) as JsonObject ?? new JsonObject();
            else
                root = new JsonObject();

            root["StartWithWindows"] = enableAutoStart;
            root["AutoStartInitialized"] = true;
            root["StartMenuShortcutInitialized"] = true;
            if (!createdStartMenuShortcut)
            {
                TryDeleteFile(StartMenuShortcutPath);
                TryDeleteFile(LegacyRootStartMenuShortcutPath);
            }

            string tmp = configPath + ".tmp";
            File.WriteAllText(tmp, root.ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
            File.Move(tmp, configPath, overwrite: true);
        }
        catch { }
    }

    private static async Task StopRunningAppProcessesAsync()
    {
        int selfPid = Environment.ProcessId;
        var targets = new List<Process>();
        try
        {
            foreach (var p in Process.GetProcesses())
            {
                try
                {
                    if (p.Id == selfPid) { p.Dispose(); continue; }
                    string name = p.ProcessName;
                    bool isBrokenPhoneApp =
                        name.Equals("BrokenPhone", StringComparison.OrdinalIgnoreCase) ||
                        (name.StartsWith("BrokenPhone-", StringComparison.OrdinalIgnoreCase) &&
                         !name.Contains("Setup", StringComparison.OrdinalIgnoreCase));
                    if (isBrokenPhoneApp)
                        targets.Add(p);
                    else
                        p.Dispose();
                }
                catch
                {
                    p.Dispose();
                }
            }
        }
        catch { }

        if (targets.Count == 0) return;

        foreach (var p in targets)
        {
            try { if (!p.HasExited) p.CloseMainWindow(); }
            catch { }
        }

        await Task.Delay(700);

        foreach (var p in targets)
        {
            try
            {
                if (!p.HasExited)
                {
                    p.Kill(entireProcessTree: true);
                    p.WaitForExit(2000);
                }
            }
            catch { }
            finally { p.Dispose(); }
        }
    }

    private static long CalculateDirectorySizeKb(string dir)
    {
        try
        {
            long bytes = Directory.EnumerateFiles(dir, "*", SearchOption.AllDirectories)
                .Sum(f => new FileInfo(f).Length);
            return Math.Max(1, bytes / 1024);
        }
        catch
        {
            return 1024;
        }
    }

    private static void RegisterContextMenuKey(string keyPath, string exePath)
    {
        try
        {
            using var root = Registry.CurrentUser.CreateSubKey(keyPath, writable: true);
            if (root == null) return;
            root.SetValue(null, "Send to BrokenPhone");
            root.SetValue("Icon", $"\"{exePath}\",0");
            using var cmd = root.CreateSubKey("command", writable: true);
            cmd?.SetValue(null, $"\"{exePath}\" --send \"%1\"");
        }
        catch { }
    }

    private static void TryRegisterWin11ShellExtQuiet(string installDir)
    {
        try
        {
            string msix = Path.Combine(installDir, "BrokenPhone.ShellExt.msix");
            string manifest = Path.Combine(installDir, "AppxManifest.xml");
            string escDir = installDir.Replace("'", "''");
            if (File.Exists(msix))
            {
                if (RunPsQuiet($"Add-AppxPackage -Path '{msix.Replace("'", "''")}' -ExternalLocation '{escDir}' -ErrorAction Stop"))
                    return;
            }
            if (File.Exists(manifest))
            {
                RunPsQuiet($"Add-AppxPackage -Register '{manifest.Replace("'", "''")}' -ExternalLocation '{escDir}' -ErrorAction Stop");
            }
        }
        catch { }
    }

    private static void TryUnregisterWin11ShellExtQuiet()
    {
        try
        {
            RunPsQuiet($"Get-AppxPackage -Name '{SparsePackageName}' | Remove-AppxPackage -ErrorAction SilentlyContinue");
        }
        catch { }
    }

    private static bool RunPsQuiet(string script)
    {
        try
        {
            using var p = Process.Start(new ProcessStartInfo
            {
                FileName = "powershell.exe",
                Arguments = $"-NoProfile -NonInteractive -ExecutionPolicy Bypass -Command \"{script.Replace("\"", "\\\"")}\"",
                CreateNoWindow = true,
                UseShellExecute = false
            });
            if (p == null) return false;
            p.WaitForExit(10_000);
            return p.ExitCode == 0;
        }
        catch
        {
            return false;
        }
    }

    private static void TryDeleteFile(string path)
    {
        try { if (File.Exists(path)) File.Delete(path); }
        catch { }
    }

    private static void TryDeleteDirectory(string path)
    {
        try { if (Directory.Exists(path)) Directory.Delete(path, recursive: true); }
        catch { }
    }
}
