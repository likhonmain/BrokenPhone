using System.Diagnostics;
using System.IO;
using System.Threading;
using System.Windows;
using System.Windows.Interop;
using BrokenPhone.App.Services;
using BrokenPhone.Core.Clipboard;
using BrokenPhone.Core.Config;
using BrokenPhone.Core.Files;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;
using Microsoft.Win32;

namespace BrokenPhone.App;

public partial class App : System.Windows.Application
{
    private const string SingleInstanceMutexName = "BrokenPhone_SingleInstance_Mutex";
    private const string ShowWindowEventName = "BrokenPhone_ShowWindow_Event";

    private Mutex? _singleInstanceMutex;
    private EventWaitHandle? _showWindowEvent;
    private CancellationTokenSource? _wakeCts;

    private ThemeManager? _themeManager;
    private TransportOrchestrator? _orchestrator;
    private ClipboardSyncEngine? _clipEngine;
    private WindowsClipboardBridge? _clipBridge;
    private FileTransferEngine? _fileEngine;
    private WindowsHotspotClient? _hotspotClient;
    private SmartPasteHelper? _smartPaste;
    private ShellIntegrationService? _shellIntegration;
    private FloatingDropCardWindow? _dropCard;
    private EdgeDropPortalWindow? _edgePortal;
    private TrayController? _tray;
    private MainWindow? _mainWindow;
    private LiveHudWindow? _hudWindow;
    private HwndSource? _hotkeyHost;

    protected override async void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        NativeMethods.SetProcessAppUserModelId();

        // Fast non-UI installer post-hook: repairs Taskbar pins, Start Menu/Desktop/SendTo shortcuts,
        // HKCU Run & Explorer context menu paths, Sparse MSIX ExternalLocation, and legacy AppData leftovers.
        if (e.Args.Any(a => a.Equals("--repair-integration", StringComparison.OrdinalIgnoreCase)))
        {
            RunPostInstallIntegrationRepair();
            Shutdown(0);
            return;
        }

        DispatcherUnhandledException += (_, args) =>
        {
            args.Handled = true;
            try
            {
                File.WriteAllText(
                    Path.Combine(Path.GetTempPath(), "brokenphone_ui_err.txt"),
                    args.Exception.ToString());
                _tray?.ShowAlertToast("BrokenPhone Notice", args.Exception.Message, true);
            }
            catch { }
        };

        var cliSendPaths = ParseSendArgs(e.Args);

        _singleInstanceMutex = new Mutex(true, SingleInstanceMutexName, out bool isNew);
        if (!isNew)
        {
            // Forward --send file paths from Explorer right-click or CLI to running instance cleanly!
            if (cliSendPaths.Count > 0)
            {
                ShellIntegrationService.TryForwardToRunningInstance(cliSendPaths, requestShowWindow: false);
            }
            else
            {
                if (!ShellIntegrationService.TryForwardToRunningInstance(Array.Empty<string>(), requestShowWindow: true))
                {
                    try
                    {
                        using var wake = EventWaitHandle.OpenExisting(ShowWindowEventName);
                        wake.Set();
                    }
                    catch { }
                }
            }
            Shutdown();
            return;
        }

        _showWindowEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ShowWindowEventName);
        _wakeCts = new CancellationTokenSource();
        StartWakeListener(_wakeCts.Token);

        var config = AppConfig.Load();
        if (!AppConfig.IsPortableMode)
        {
            NativeMethods.SetStartWithWindows(config.StartWithWindows);
            ShellIntegrationService.SetExplorerContextMenu(config.EnableContextMenuIntegration);

            if (!config.StartMenuShortcutInitialized)
            {
                if (NativeMethods.EnsureStartMenuShortcutUpToDate(autoCreateIfFirstRun: true))
                {
                    config.StartMenuShortcutInitialized = true;
                    config.Save();
                }
            }
            else
            {
                NativeMethods.EnsureStartMenuShortcutUpToDate(autoCreateIfFirstRun: false);
            }
        }

        _ = Task.Run(BrokenPhone.App.MainWindow.PreloadQrAssembly);

        _themeManager = new ThemeManager();
        _themeManager.ApplyFromConfig(config);

        _orchestrator = new TransportOrchestrator(config);
        _clipEngine = new ClipboardSyncEngine(_orchestrator);
        _clipBridge = new WindowsClipboardBridge(_orchestrator, _clipEngine, Dispatcher);
        _fileEngine = new FileTransferEngine(_orchestrator);
        _hotspotClient = new WindowsHotspotClient(_orchestrator);
        _smartPaste = new SmartPasteHelper(_clipBridge, Dispatcher);
        _shellIntegration = new ShellIntegrationService();

        _tray = new TrayController(
            _orchestrator,
            toggleDashboard: () => Dispatcher.Invoke(ToggleDashboard),
            showDashboard: () => Dispatcher.Invoke(ShowDashboard),
            sendFilesAction: () => Dispatcher.Invoke(() => _mainWindow?.PromptAndSendFilesToPhone()),
            smartPasteAction: () => _ = TriggerSmartPasteAsync(),
            toggleDropDockAction: () => Dispatcher.Invoke(() =>
            {
                _orchestrator.Config.EnableEdgeDropPortal = !_orchestrator.Config.EnableEdgeDropPortal;
                _orchestrator.Config.Save();
                _edgePortal?.ApplyConfigLayout();
                _mainWindow?.RefreshSyncedSettingsUi();
            }),
            instantHotspotAction: () => _ = _mainWindow?.TriggerInstantHotspotAsync(),
            exitApp: () => Dispatcher.Invoke(ExitCleanly));

        _hudWindow = new LiveHudWindow(_orchestrator);
        _dropCard = new FloatingDropCardWindow(
            _orchestrator,
            _fileEngine,
            _clipBridge,
            notify: (title, msg) => _tray.ShowAlertToast(title, msg, isError: false));

        _edgePortal = new EdgeDropPortalWindow(
            _orchestrator,
            _fileEngine,
            _clipEngine,
            toast: (t, m, err) => _tray.ShowAlertToast(t, m, err),
            pickFilesAction: () => Dispatcher.Invoke(() => _mainWindow?.PromptAndSendFilesToPhone()),
            openDashboardAction: () => Dispatcher.Invoke(ShowDashboard));

        _mainWindow = new MainWindow(
            _orchestrator,
            _clipEngine,
            _clipBridge,
            _fileEngine,
            _hotspotClient,
            _themeManager,
            _dropCard,
            _edgePortal,
            toast: (t, m, err) => _tray.ShowAlertToast(t, m, err),
            quickBanner: (title, sub, state) => _hudWindow.ShowQuickBanner(title, sub, state),
            exitApp: () => Dispatcher.BeginInvoke(ExitCleanly));

        // Wire incoming phone clipboard banner (only when enabled in settings)
        _clipBridge.RemoteClipApplied += msg =>
        {
            if (_orchestrator.Config.ClipShowSyncBanner)
                _hudWindow.ShowQuickBanner("Clipboard Synced", msg, MicIndicatorState.Standby, 1500);
        };
        _clipBridge.ClipboardLockContentionDetected += blocker =>
        {
            _tray?.ShowAlertToast(
                "Clipboard Locked by Another App",
                $"'{blocker}' is holding the Windows clipboard lock. Retrying automatically...",
                isError: true);
        };

        // Wire Phone -> PC smart action routing!
        _fileEngine.BatchReceivedFromPhone += batch => Dispatcher.BeginInvoke(() => HandleIncomingPhoneBatch(batch));
        _fileEngine.StatusToast += (title, msg) => Dispatcher.BeginInvoke(() => _tray?.ShowAlertToast(title, msg, isError: false));

        // Wire Explorer right-click & CLI IPC pipe
        _shellIntegration.ShowWindowRequested += () => Dispatcher.BeginInvoke(ShowDashboard);
        _shellIntegration.SendPathsRequested += paths => _ = HandleSendPathsAsync(paths);
        _shellIntegration.StartPipeServer();

        _clipBridge.Start();
        RegisterGlobalHotkeys();

        _orchestrator.TelemetryUpdated += snap =>
        {
            Dispatcher.BeginInvoke(() =>
            {
                _tray?.Update(snap);
                _hudWindow?.Update(snap);
                _edgePortal?.UpdateLiveStatus(!string.IsNullOrWhiteSpace(snap.ActivePhoneId));
                if (_mainWindow is { IsVisible: true })
                    _mainWindow.UpdateFromSnapshot(snap);
            });
        };

        _orchestrator.SettingsSynced += _ =>
        {
            Dispatcher.BeginInvoke(() => _mainWindow?.RefreshSyncedSettingsUi());
        };

        _orchestrator.AlertRaised += (title, msg) =>
        {
            Dispatcher.BeginInvoke(() => _tray?.ShowAlertToast(title, msg, isError: true));
        };

        _orchestrator.AppearanceChanged += _ =>
        {
            Dispatcher.BeginInvoke(() => _themeManager?.ApplyFromConfig(_orchestrator.Config));
        };

        SystemEvents.PowerModeChanged += OnPowerModeChanged;

        await _orchestrator.StartAsync();
        _edgePortal.ApplyConfigLayout();

        bool startMinimized = e.Args.Any(a => a.Equals("--minimized", StringComparison.OrdinalIgnoreCase))
                              || config.StartMinimizedToTray
                              || cliSendPaths.Count > 0;
        if (!startMinimized)
            ShowDashboard();

        string? tabArg = e.Args.FirstOrDefault(a => a.StartsWith("--tab=", StringComparison.OrdinalIgnoreCase));
        if (tabArg != null)
            _mainWindow.SelectTabByName(tabArg.Split('=')[1]);

        if (cliSendPaths.Count > 0)
        {
            _ = Task.Run(async () =>
            {
                // Give phone up to 4 seconds to connect if app was cold-started by Explorer right-click
                for (int i = 0; i < 20 && _orchestrator.GetTargetDeviceId() == null; i++)
                    await Task.Delay(200);
                await HandleSendPathsAsync(cliSendPaths);
            });
        }
    }

    private void HandleIncomingPhoneBatch(ReceivedFileBatch batch)
    {
        if (batch.Files.Count == 0 || _orchestrator == null || _clipBridge == null || _dropCard == null)
            return;

        string action = (batch.Action ?? FileTransferActions.FloatingCard).Trim().ToUpperInvariant();
        var paths = batch.Files.Select(f => f.LocalPath).Where(File.Exists).ToList();

        switch (action)
        {
            case FileTransferActions.SaveDefault:
                // Already saved into DefaultPcSaveFolder inside FileTransferEngine!
                if (_orchestrator.Config.EnableFloatingDropCard)
                    _dropCard.ShowBatch(batch, "Saved to PC Default Folder");
                else
                    _tray?.ShowAlertToast("Saved Permanently", $"Saved {batch.Files.Count} file(s) to default folder.", false);
                break;

            case FileTransferActions.SaveAs:
                _dropCard.RunSaveAsDialogForBatch(batch);
                break;

            case FileTransferActions.CopyClipboard:
                if (_clipBridge.CopyFilesToWindowsClipboard(paths))
                {
                    string lbl = batch.Files.Count == 1 ? batch.Files[0].FileName : $"{batch.Files.Count} files";
                    _hudWindow?.ShowQuickBanner("Copied to PC Clipboard", $"{lbl} · Press Ctrl+V in Explorer or any app", MicIndicatorState.Standby, 2400);
                }
                break;

            case FileTransferActions.OpenDirect:
                foreach (var p in paths.Take(3))
                {
                    try { Process.Start(new ProcessStartInfo(p) { UseShellExecute = true }); } catch { }
                }
                if (_orchestrator.Config.EnableFloatingDropCard)
                    _dropCard.ShowBatch(batch, "Opened on PC · Save or drag anytime");
                break;

            default: // FLOATING_CARD (Hybrid default!)
                if (_orchestrator.Config.AutoCopyTempDropsToClipboard)
                    _clipBridge.CopyFilesToWindowsClipboard(paths);

                if (_orchestrator.Config.EnableFloatingDropCard)
                    _dropCard.ShowBatch(batch);
                else
                    _hudWindow?.ShowQuickBanner("File Ready from Phone", "Press Ctrl+Alt+V to Smart Paste", MicIndicatorState.Standby, 2200);
                break;
        }
    }

    private async Task HandleSendPathsAsync(List<string> paths)
    {
        if (_fileEngine == null || paths.Count == 0) return;
        var (ok, msg) = await _fileEngine.SendFilesToPhoneAsync(paths);
        _ = Dispatcher.BeginInvoke(() =>
        {
            _hudWindow?.ShowQuickBanner(
                ok ? "Sent to Phone" : "Send Failed",
                msg,
                ok ? MicIndicatorState.Standby : MicIndicatorState.Error,
                2200);
        });
    }

    private async Task TriggerSmartPasteAsync()
    {
        if (_smartPaste == null || _fileEngine == null) return;
        var (ok, summary) = await _smartPaste.ExecuteSmartPasteAsync(_fileEngine.LastPhoneDropPaths);
        _ = Dispatcher.BeginInvoke(() =>
        {
            _hudWindow?.ShowQuickBanner(
                ok ? "Smart Pasted" : "Smart Paste",
                summary,
                ok ? MicIndicatorState.Live : MicIndicatorState.PausedYielded,
                1800);
        });
    }

    private static void RunPostInstallIntegrationRepair()
    {
        try
        {
            if (AppConfig.IsPortableMode) return;
            string? exePath = Environment.ProcessPath;
            if (string.IsNullOrWhiteSpace(exePath)) return;
            string installDir = Path.GetFullPath(Path.GetDirectoryName(exePath) ?? "")
                .TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);

            var config = AppConfig.Load();
            NativeMethods.RepairInstalledShortcuts(exePath, removeDuplicateUserShortcuts: true);
            if (config.StartWithWindows)
                NativeMethods.SetStartWithWindows(true);
            if (config.EnableContextMenuIntegration)
                ShellIntegrationService.SetExplorerContextMenu(true, exePath, synchronousSparseMsix: true);

            // Clean any leftover legacy per-user AppData install directory & ARP keys (strictly only when different from current installDir)
            try
            {
                string legacyDir = Path.GetFullPath(Path.Combine(
                    Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                    "Programs",
                    "BrokenPhone")).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);

                if (!string.Equals(legacyDir, installDir, StringComparison.OrdinalIgnoreCase))
                {
                    if (Directory.Exists(legacyDir))
                    {
                        try { Directory.Delete(legacyDir, recursive: true); } catch { }
                    }
                    try { Registry.CurrentUser.DeleteSubKeyTree(@"Software\Microsoft\Windows\CurrentVersion\Uninstall\{9F3E7A12-4C8B-4E21-9A63-5D2B1F80C4E1}_is1", false); } catch { }
                    try { Registry.CurrentUser.DeleteSubKeyTree(@"Software\Microsoft\Windows\CurrentVersion\Uninstall\BrokenPhone", false); } catch { }
                }
            }
            catch { }
        }
        catch { }
    }

    private static List<string> ParseSendArgs(string[] args)
    {
        var paths = new List<string>();
        for (int i = 0; i < args.Length; i++)
        {
            if (args[i].Equals("--send", StringComparison.OrdinalIgnoreCase))
            {
                for (int j = i + 1; j < args.Length; j++)
                {
                    if (args[j].StartsWith("--")) break;
                    paths.Add(args[j]);
                    i = j;
                }
            }
            else if (!args[i].StartsWith("--") && (File.Exists(args[i]) || Directory.Exists(args[i])))
            {
                // Supports Windows "Send to -> BrokenPhone" shortcut and drag-onto-EXE!
                paths.Add(args[i]);
            }
        }
        return paths;
    }

    private void StartWakeListener(CancellationToken ct)
    {
        ThreadPool.QueueUserWorkItem(_ =>
        {
            WaitHandle[] handles = [_showWindowEvent!, ct.WaitHandle];
            while (!ct.IsCancellationRequested)
            {
                int idx = WaitHandle.WaitAny(handles);
                if (idx == 0)
                {
                    try { Dispatcher.BeginInvoke(ShowDashboard); } catch { }
                }
                else break;
            }
        });
    }

    private void OnPowerModeChanged(object? sender, PowerModeChangedEventArgs e)
    {
        if (e.Mode == PowerModes.Suspend)
            _orchestrator?.HandlePcSuspend();
        else if (e.Mode == PowerModes.Resume)
        {
            _orchestrator?.HandlePcResume();
            Dispatcher.BeginInvoke(() => _edgePortal?.ApplyConfigLayout());
        }
    }

    private void ToggleDashboard()
    {
        if (_mainWindow == null) return;
        if (_mainWindow.IsVisible && _mainWindow.WindowState != WindowState.Minimized)
            _mainWindow.Hide();
        else
            ShowDashboard();
    }

    private void ShowDashboard()
    {
        if (_mainWindow == null) return;
        _mainWindow.EnsureInitialPosition();
        _mainWindow.Show();
        if (_mainWindow.WindowState == WindowState.Minimized)
            _mainWindow.WindowState = _orchestrator?.Config.WindowMaximized == true
                ? WindowState.Maximized
                : WindowState.Normal;
        _mainWindow.Activate();
        _mainWindow.Focus();
        if (_orchestrator != null)
            _mainWindow.UpdateFromSnapshot(_orchestrator.GetSnapshot());
    }

    private void RegisterGlobalHotkeys()
    {
        try
        {
            var p = new HwndSourceParameters("BrokenPhone_HotkeyHost")
            {
                Width = 0,
                Height = 0,
                WindowStyle = 0
            };
            _hotkeyHost = new HwndSource(p);
            _hotkeyHost.AddHook(HotkeyWndProc);
            uint ctrlAlt = NativeMethods.MOD_CONTROL | NativeMethods.MOD_ALT | NativeMethods.MOD_NOREPEAT;
            uint ctrlAltShift = ctrlAlt | NativeMethods.MOD_SHIFT;

            NativeMethods.RegisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_MUTE_ID, ctrlAlt, NativeMethods.VK_M);
            NativeMethods.RegisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_POWER_ID, ctrlAlt, NativeMethods.VK_P);
            NativeMethods.RegisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_TOGGLE_WIN_ID, ctrlAlt, NativeMethods.VK_B);
            NativeMethods.RegisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_SMART_PASTE_ID, ctrlAlt, NativeMethods.VK_V);
            NativeMethods.RegisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_SEND_SELECTED_ID, ctrlAlt, NativeMethods.VK_S);
            NativeMethods.RegisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_SEND_CLIP_ID, ctrlAltShift, NativeMethods.VK_S);
        }
        catch { }
    }

    private IntPtr HotkeyWndProc(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if (msg == NativeMethods.WM_HOTKEY && _orchestrator != null)
        {
            int id = wParam.ToInt32();
            if (id == NativeMethods.HOTKEY_MUTE_ID)
            {
                bool nextMute = !_orchestrator.PcMuted;
                _orchestrator.SetPcMuted(nextMute);
                _hudWindow?.ShowQuickBanner(
                    nextMute ? "BrokenPhone MUTED" : "BrokenPhone Unmuted",
                    nextMute ? "Press Ctrl+Alt+M to unmute" : "Microphone audio active",
                    nextMute ? MicIndicatorState.Muted : MicIndicatorState.Live);
                handled = true;
            }
            else if (id == NativeMethods.HOTKEY_POWER_ID)
            {
                bool nextPower = !_orchestrator.MasterEnabled;
                _orchestrator.SetMasterEnabled(nextPower);
                _edgePortal?.ApplyConfigLayout();
                _hudWindow?.ShowQuickBanner(
                    nextPower ? "BrokenPhone ON" : "BrokenPhone OFF",
                    nextPower ? "Ready across Mic, Clipboard & Files" : "All phone bridges paused",
                    nextPower ? MicIndicatorState.Standby : MicIndicatorState.MasterOff);
                handled = true;
            }
            else if (id == NativeMethods.HOTKEY_TOGGLE_WIN_ID)
            {
                ToggleDashboard();
                handled = true;
            }
            else if (id == NativeMethods.HOTKEY_SMART_PASTE_ID)
            {
                _ = TriggerSmartPasteAsync();
                handled = true;
            }
            else if (id == NativeMethods.HOTKEY_SEND_SELECTED_ID)
            {
                var selected = ExplorerSelectionHelper.GetSelectedExplorerPaths();
                if (selected.Count > 0)
                    _ = HandleSendPathsAsync(selected);
                else
                    _hudWindow?.ShowQuickBanner("Send to Phone", "Select a file in File Explorer first", MicIndicatorState.PausedYielded, 1600);
                handled = true;
            }
            else if (id == NativeMethods.HOTKEY_SEND_CLIP_ID && _clipBridge != null && _fileEngine != null)
            {
                string tmp = Path.Combine(_fileEngine.StagingRoot, "_clip_send");
                var files = _clipBridge.ExtractSendableFilesFromClipboard(tmp);
                if (files.Count > 0)
                    _ = HandleSendPathsAsync(files);
                else
                    _hudWindow?.ShowQuickBanner("Send Clipboard", "Copy a file or screenshot first", MicIndicatorState.PausedYielded, 1600);
                handled = true;
            }
        }
        return IntPtr.Zero;
    }

    private void ExitCleanly()
    {
        SystemEvents.PowerModeChanged -= OnPowerModeChanged;
        try
        {
            if (_hotkeyHost != null)
            {
                NativeMethods.UnregisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_MUTE_ID);
                NativeMethods.UnregisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_POWER_ID);
                NativeMethods.UnregisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_TOGGLE_WIN_ID);
                NativeMethods.UnregisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_SMART_PASTE_ID);
                NativeMethods.UnregisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_SEND_SELECTED_ID);
                NativeMethods.UnregisterHotKey(_hotkeyHost.Handle, NativeMethods.HOTKEY_SEND_CLIP_ID);
                _hotkeyHost.Dispose();
                _hotkeyHost = null;
            }
        }
        catch { }
        try { _wakeCts?.Cancel(); } catch { }
        try { _showWindowEvent?.Dispose(); } catch { }
        _shellIntegration?.Dispose();
        _clipBridge?.Dispose();
        _fileEngine?.Dispose();
        _themeManager?.Dispose();
        _dropCard?.Close();
        _edgePortal?.Close();
        _hudWindow?.Close();
        _mainWindow?.ForceExit();
        _orchestrator?.Dispose();
        _tray?.Dispose();
        _singleInstanceMutex?.Dispose();
        Shutdown();
    }
}
