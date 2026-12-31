using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Effects;
using System.Windows.Media.Imaging;
using System.Windows.Shapes;
using System.Windows.Threading;
using BrokenPhone.App.Services;
using BrokenPhone.Core.Audio;
using BrokenPhone.Core.Clipboard;
using BrokenPhone.Core.Files;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;
using QRCoder;
using WpfBrush = System.Windows.Media.Brush;
using WpfBrushes = System.Windows.Media.Brushes;
using WpfButton = System.Windows.Controls.Button;
using WpfColor = System.Windows.Media.Color;
using WpfColorConverter = System.Windows.Media.ColorConverter;
using WpfDragEventArgs = System.Windows.DragEventArgs;
using WpfPoint = System.Windows.Point;
using WpfRect = System.Windows.Shapes.Rectangle;
using MicCaptureMode = BrokenPhone.Core.Protocol.CaptureMode;

namespace BrokenPhone.App;

public partial class MainWindow : Window
{
    public const string GitHubRepoUrl = "https://github.com/likhonmain/BrokenPhone";

    private readonly TransportOrchestrator _orchestrator;
    private readonly ClipboardSyncEngine _clipEngine;
    private readonly WindowsClipboardBridge _clipBridge;
    private readonly FileTransferEngine _fileEngine;
    private readonly WindowsHotspotClient _hotspotClient;
    private readonly ThemeManager _themeManager;
    private readonly FloatingDropCardWindow _dropCard;
    private readonly EdgeDropPortalWindow _edgePortal;
    private readonly Action<string, string, bool> _toast;
    private readonly Action<string, string, MicIndicatorState> _quickBanner;
    private readonly Action _exitApp;
    private bool _hotspotBusy;
    private string _lastFileTargetSig = "";

    private readonly WpfRect[] _heroBars = new WpfRect[30];
    private readonly double[] _barDisplay = new double[30];
    private readonly double[] _barTarget = new double[30];
    private readonly DispatcherTimer _barAnimTimer;
    private readonly DispatcherTimer _boundsSaveTimer;

    // Persistent Apple-style Sliding Segmented Controls (single gliding thumb — never recreated on click!)
    private SlidingSegmentedControl<MicCaptureMode>? _segCaptureMode;
    private SlidingSegmentedControl<string>? _segMicCodec;
    private SlidingSegmentedControl<int>? _segClipMaxMb;
    private SlidingSegmentedControl<int>? _segStagingHours;
    private SlidingSegmentedControl<bool>? _segEdgeSide;
    private SlidingSegmentedControl<string>? _segFont;

    private bool _suppressUiEvents = true;
    private bool _forceExit;
    private bool _hasInitializedBounds;
    private string _lastPhonesSignature = "";
    private string _lastPairingJson = "";
    private MicIndicatorState _lastState = MicIndicatorState.Disconnected;
    private DateTime _lastHealthCheckUtc = DateTime.MinValue;

    public MainWindow(
        TransportOrchestrator orchestrator,
        ClipboardSyncEngine clipEngine,
        WindowsClipboardBridge clipBridge,
        FileTransferEngine fileEngine,
        WindowsHotspotClient hotspotClient,
        ThemeManager themeManager,
        FloatingDropCardWindow dropCard,
        EdgeDropPortalWindow edgePortal,
        Action<string, string, bool> toast,
        Action<string, string, MicIndicatorState> quickBanner,
        Action exitApp)
    {
        InitializeComponent();
        var asmVer = typeof(MainWindow).Assembly.GetName().Version;
        string verText = asmVer != null ? $"v{asmVer.Major}.{asmVer.Minor}.{asmVer.Build}" : "v3.0.0";
        SidebarVersionText.Text = verText;
        AboutVersionText.Text = verText;
        _orchestrator = orchestrator;
        _clipEngine = clipEngine;
        _clipBridge = clipBridge;
        _fileEngine = fileEngine;
        _hotspotClient = hotspotClient;
        _themeManager = themeManager;
        _dropCard = dropCard;
        _edgePortal = edgePortal;
        _toast = toast;
        _quickBanner = quickBanner;
        _exitApp = exitApp;

        _hotspotClient.StatusChanged += st => Dispatcher.BeginInvoke(() => UpdateHotspotQuickButton(st));

        InitVisualizerBars();
        InitSlidingSegmentedControls();
        LoadConfigToUi();
        BuildAppearanceControls();
        RefreshClipboardHistoryUi();
        RefreshRecentDropsUi();
        RefreshEndpointsAndQr();
        RefreshVirtualMicHealth();
        RefreshWin11MenuStatus();

        _barAnimTimer = new DispatcherTimer(DispatcherPriority.Render)
        {
            Interval = TimeSpan.FromMilliseconds(16)
        };
        _barAnimTimer.Tick += (_, _) => StepHeroBars();

        _boundsSaveTimer = new DispatcherTimer
        {
            Interval = TimeSpan.FromMilliseconds(400)
        };
        _boundsSaveTimer.Tick += (_, _) =>
        {
            _boundsSaveTimer.Stop();
            PersistCurrentWindowBounds();
        };

        SourceInitialized += (_, _) => ApplyNativeChromeTheme();

        IsVisibleChanged += (_, _) =>
        {
            if (IsVisible)
            {
                BodyScrollViewer?.ScrollToTop();
                Dispatcher.BeginInvoke(() => BodyScrollViewer?.ScrollToTop(), DispatcherPriority.Loaded);
                _barAnimTimer.Start();
                RefreshClipboardHistoryUi();
                RefreshRecentDropsUi();
                RefreshWin11MenuStatus();
                if ((DateTime.UtcNow - _lastHealthCheckUtc).TotalSeconds > 5)
                    RefreshVirtualMicHealth();
            }
            else
            {
                _barAnimTimer.Stop();
            }
        };

        _clipEngine.HistoryUpdated += _ => Dispatcher.BeginInvoke(RefreshClipboardHistoryUi);
        _fileEngine.TransferProgressUpdated += _ => Dispatcher.BeginInvoke(RefreshActiveTransfersUi);
        _fileEngine.BatchReceivedFromPhone += _ => Dispatcher.BeginInvoke(RefreshRecentDropsUi);
        _orchestrator.FeatureStateChanged += _ => Dispatcher.BeginInvoke(SyncFeatureCheckboxesFromConfig);
        _orchestrator.AppearanceChanged += _ => Dispatcher.BeginInvoke(() =>
        {
            _themeManager.ApplyFromConfig(_orchestrator.Config);
            BuildAppearanceControls();
            _segFont?.SetSelected(_orchestrator.Config.FontId, animate: true);
        });
        _themeManager.ThemeApplied += () => Dispatcher.BeginInvoke(() =>
        {
            ApplyNativeChromeTheme();
            BuildAppearanceControls();
            _lastPhonesSignature = "";
            RefreshClipboardHistoryUi();
            RefreshRecentDropsUi();
        });

        _suppressUiEvents = false;
    }

    private void ApplyNativeChromeTheme()
    {
        var hwnd = new WindowInteropHelper(this).Handle;
        if (hwnd != IntPtr.Zero)
            NativeMethods.ApplyNativeWindowFrame(hwnd, _themeManager.IsCurrentlyLight, _themeManager.CurrentBorderColorRef);
    }

    public static void PreloadQrAssembly()
    {
        try
        {
            using var gen = new QRCodeGenerator();
            using var data = gen.CreateQrCode("brokenphone", QRCodeGenerator.ECCLevel.L);
            using var png = new PngByteQRCode(data);
            _ = png.GetGraphic(2);
        }
        catch { }
    }

    public void RefreshSyncedSettingsUi()
    {
        LoadConfigToUi();
    }

    private void InitVisualizerBars()
    {
        HeroBarsPanel.Children.Clear();
        for (int i = 0; i < _heroBars.Length; i++)
        {
            var r = new WpfRect
            {
                Width = 4,
                Height = 5,
                RadiusX = 2,
                RadiusY = 2,
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(2.2, 0, 2.2, 0)
            };
            r.SetResourceReference(WpfRect.FillProperty, "BrushHairline");
            _heroBars[i] = r;
            _barDisplay[i] = 0.08;
            _barTarget[i] = 0.08;
            HeroBarsPanel.Children.Add(r);
        }
    }

    private void InitSlidingSegmentedControls()
    {
        // 1. Capture Mode (Auto On-Demand | Always Active)
        _segCaptureMode = new SlidingSegmentedControl<MicCaptureMode>(
            new[]
            {
                (MicCaptureMode.AutoOnDemand, "Auto On-Demand"),
                (MicCaptureMode.AlwaysActive, "Always Active")
            },
            mode =>
            {
                if (_suppressUiEvents) return;
                _orchestrator.SetCaptureMode(mode);
            });
        MicCaptureModeHost.Children.Clear();
        MicCaptureModeHost.Children.Add(_segCaptureMode.Root);

        // 2. Audio Codec (Opus 48 kHz | PCM16)
        _segMicCodec = new SlidingSegmentedControl<string>(
            new[] { ("OPUS", "Opus 48 kHz"), ("PCM16", "PCM16") },
            code =>
            {
                if (_suppressUiEvents) return;
                _orchestrator.UpdateSyncedSettings(micCodec: code);
            },
            StringComparer.OrdinalIgnoreCase);
        MicCodecPanel.Children.Clear();
        MicCodecPanel.Children.Add(_segMicCodec.Root);

        // 3. Max Synced Image Size (5 MB | 10 MB | 15 MB | 25 MB)
        _segClipMaxMb = new SlidingSegmentedControl<int>(
            new[] { (5, "5 MB"), (10, "10 MB"), (15, "15 MB"), (25, "25 MB") },
            mb =>
            {
                if (_suppressUiEvents) return;
                _orchestrator.UpdateSyncedSettings(clipMaxImageMb: mb);
            });
        ClipMaxMbPanel.Children.Clear();
        ClipMaxMbPanel.Children.Add(_segClipMaxMb.Root);

        // 4. Temp Staging Auto-Clean (12h | 24h | 48h | 7d)
        _segStagingHours = new SlidingSegmentedControl<int>(
            new[] { (12, "12h"), (24, "24h"), (48, "48h"), (168, "7d") },
            hours =>
            {
                if (_suppressUiEvents) return;
                _orchestrator.UpdateSyncedSettings(stagingAutoCleanHours: hours);
            });
        StagingCleanHoursPanel.Children.Clear();
        StagingCleanHoursPanel.Children.Add(_segStagingHours.Root);

        // 5. Edge Dock Side (Left | Right)
        _segEdgeSide = new SlidingSegmentedControl<bool>(
            new[] { (false, "Left"), (true, "Right") },
            rightSide =>
            {
                if (_suppressUiEvents) return;
                _orchestrator.Config.EdgePortalRightSide = rightSide;
                _orchestrator.Config.Save();
                _edgePortal.ApplyConfigLayout();
            });
        EdgeSidePanel.Children.Clear();
        EdgeSidePanel.Children.Add(_segEdgeSide.Root);

        // 6. Typography (Clean Sans | System | Jakarta | Mono)
        _segFont = new SlidingSegmentedControl<string>(
            ThemeManager.Fonts.Select(f => (f.Id, f.Name)).ToArray(),
            fontId =>
            {
                if (_suppressUiEvents) return;
                _orchestrator.SetAppearance(_orchestrator.Config.ThemeId, fontId, _orchestrator.Config.AccentHex);
                _themeManager.ApplyFromConfig(_orchestrator.Config);
            },
            StringComparer.OrdinalIgnoreCase);
        FontPresetsHost.Children.Clear();
        FontPresetsHost.Children.Add(_segFont.Root);
    }

    private void LoadConfigToUi()
    {
        bool prev = _suppressUiEvents;
        _suppressUiEvents = true;
        var c = _orchestrator.Config;

        MasterPowerToggle.IsChecked = c.MasterEnabled;
        SyncFeatureCheckboxesFromConfig();

        // Core Tailscale button + settings checkbox (dynamic resources so live Light/Dark switch repaints immediately)
        TailscaleQuickBtn.Content = c.TailscaleEnabled ? "Tailscale: ON" : "Tailscale: OFF";
        TailscaleQuickBtn.SetResourceReference(System.Windows.Controls.Control.BackgroundProperty, c.TailscaleEnabled ? "BrushTealSoft" : "BrushSurfaceRaised");
        TailscaleQuickBtn.SetResourceReference(System.Windows.Controls.Control.ForegroundProperty, c.TailscaleEnabled ? "BrushTealText" : "BrushTextSecondary");
        TailscaleQuickBtn.SetResourceReference(System.Windows.Controls.Control.BorderBrushProperty, c.TailscaleEnabled ? "BrushTealSoft" : "BrushHairline");
        ChkTailscaleEnabled.IsChecked = c.TailscaleEnabled;

        // Mic settings
        _segCaptureMode?.SetSelected(c.CaptureMode, animate: !prev);
        _segMicCodec?.SetSelected(c.MicCodec, animate: !prev);
        GainSlider.Value = Math.Clamp(c.InputGain, 0.2f, 4.0f);
        GainValueText.Text = $"{c.InputGain:F1}x";
        ChkHighPass.IsChecked = c.EnableHighPassFilter;
        ChkNoiseGate.IsChecked = c.EnableNoiseGate;
        ChkRnNoise.IsChecked = c.EnableNoiseSuppression;
        ChkFloatingHud.IsChecked = c.EnableFloatingHud;

        // Clipboard settings
        ChkClipSyncImages.IsChecked = c.ClipSyncImages;
        ChkClipIgnoreSensitive.IsChecked = c.ClipIgnoreSensitive;
        ChkClipCompressBt.IsChecked = c.ClipCompressOnBluetooth;
        ChkClipShowBanner.IsChecked = c.ClipShowSyncBanner;
        _segClipMaxMb?.SetSelected(c.ClipMaxImageMb, animate: !prev);

        // File transfer settings
        DefaultPcFolderText.Text = c.GetEffectiveDefaultPcSaveFolder();
        ChkFloatingDropCard.IsChecked = c.EnableFloatingDropCard;
        ChkEdgeDropPortal.IsChecked = c.EnableEdgeDropPortal;
        ChkContextMenu.IsChecked = c.EnableContextMenuIntegration;
        ChkAutoCopyDrops.IsChecked = c.AutoCopyTempDropsToClipboard;
        _segStagingHours?.SetSelected(c.StagingAutoCleanHours, animate: !prev);
        _segEdgeSide?.SetSelected(c.EdgePortalRightSide, animate: !prev);

        // Typography
        _segFont?.SetSelected(c.FontId, animate: !prev);

        // System settings
        ChkStartWithWindows.IsChecked = c.StartWithWindows;
        ChkStartMinimized.IsChecked = c.StartMinimizedToTray;
        ChkCloseToTray.IsChecked = c.CloseToTray;
        ChkDockNearTray.IsChecked = c.DockNearTray;
        ChkStartMenuShortcut.IsChecked = NativeMethods.IsStartMenuShortcutPresent();
        ChkUsbAdb.IsChecked = c.EnableUsbAdbBridge;
        ChkLanDiscovery.IsChecked = c.EnableLanDiscovery;
        ChkBleBeacon.IsChecked = c.EnableBleBeacon;
        ChkBtRfcomm.IsChecked = c.EnableBluetoothRfcomm;

        _suppressUiEvents = prev;
    }

    private void SyncFeatureCheckboxesFromConfig()
    {
        bool prev = _suppressUiEvents;
        _suppressUiEvents = true;
        var c = _orchestrator.Config;

        ModMicToggle.IsChecked = c.RecvMic;
        MicSectionToggle.IsChecked = c.RecvMic;
        ModClipToggle.IsChecked = c.RecvClipboard;
        ModSendClipToggle.IsChecked = c.SendClipboard;
        ClipSectionToggle.IsChecked = c.SendClipboard || c.RecvClipboard;
        ModFilesToggle.IsChecked = c.RecvFiles;
        ModSendFilesToggle.IsChecked = c.SendFiles;
        FilesSectionToggle.IsChecked = c.SendFiles || c.RecvFiles;
        ModRecvHotspotToggle.IsChecked = c.RecvHotspot;
        HotspotQuickBtn.IsEnabled = c.RecvHotspot && !_hotspotBusy;

        ClipStatusTitle.Text = (c.SendClipboard, c.RecvClipboard) switch
        {
            (true, true) => "Two-way sync active (Send + Receive)",
            (true, false) => "Send-only active (Receive OFF)",
            (false, true) => "Receive-only active (Send OFF)",
            _ => "Clipboard sync paused on this PC"
        };
        FilesStatusTitle.Text = (c.SendFiles, c.RecvFiles) switch
        {
            (true, true) => "Ready to send & receive",
            (true, false) => "Send-only (Receive Files OFF)",
            (false, true) => "Receive-only (Send Files OFF)",
            _ => "File transfer paused on this PC"
        };
        _edgePortal.ApplyConfigLayout();

        _suppressUiEvents = prev;
    }

    public void SelectTabByName(string name)
    {
        switch ((name ?? "").Trim().ToLowerInvariant())
        {
            case "mic": TabMic.IsChecked = true; break;
            case "clipboard": case "clip": TabClipboard.IsChecked = true; break;
            case "files": case "file": TabFiles.IsChecked = true; break;
            case "settings": case "appearance": TabSettings.IsChecked = true; break;
            default: TabOverview.IsChecked = true; break;
        }
    }

    public void EnsureInitialPosition()
    {
        if (_hasInitializedBounds) return;
        _hasInitializedBounds = true;

        var wa = SystemParameters.WorkArea;
        var cfg = _orchestrator.Config;

        double targetW = cfg.WindowWidth is double cw && cw >= MinWidth ? cw : 860;
        double targetH = cfg.WindowHeight is double ch && ch >= MinHeight ? ch : 620;
        Width = Math.Clamp(targetW, MinWidth, Math.Max(MinWidth, wa.Width - 32));
        Height = Math.Clamp(targetH, MinHeight, Math.Max(MinHeight, wa.Height - 36));

        if (!cfg.DockNearTray && cfg.WindowLeft.HasValue && cfg.WindowTop.HasValue &&
            IsPointOnVirtualScreen(cfg.WindowLeft.Value, cfg.WindowTop.Value, Width, Height))
        {
            Left = cfg.WindowLeft.Value;
            Top = cfg.WindowTop.Value;
        }
        else
        {
            PositionWindowForDisplay();
        }

        if (cfg.WindowMaximized)
        {
            WindowState = WindowState.Maximized;
        }
        UpdateMaximizeChromeState();
    }

    private static bool IsPointOnVirtualScreen(double left, double top, double width, double height)
    {
        double vsLeft = SystemParameters.VirtualScreenLeft;
        double vsTop = SystemParameters.VirtualScreenTop;
        double vsRight = vsLeft + SystemParameters.VirtualScreenWidth;
        double vsBottom = vsTop + SystemParameters.VirtualScreenHeight;
        return left + width > vsLeft + 60 && left < vsRight - 60
            && top + 40 > vsTop && top < vsBottom - 60;
    }

    public void PositionWindowForDisplay()
    {
        var wa = SystemParameters.WorkArea;
        Width = Math.Clamp(Width, MinWidth, Math.Max(MinWidth, wa.Width - 32));
        Height = Math.Clamp(Height, MinHeight, Math.Max(MinHeight, wa.Height - 36));
        if (_orchestrator.Config.DockNearTray)
        {
            Left = Math.Max(wa.Left + 10, wa.Right - Width - 10);
            Top = Math.Max(wa.Top + 10, wa.Bottom - Height - 10);
        }
        else
        {
            Left = wa.Left + Math.Max(0, (wa.Width - Width) / 2);
            Top = wa.Top + Math.Max(0, (wa.Height - Height) / 2);
        }
    }

    private void Window_StateChanged(object? sender, EventArgs e)
    {
        UpdateMaximizeChromeState();
        if (_hasInitializedBounds && WindowState != WindowState.Minimized)
        {
            _orchestrator.Config.WindowMaximized = WindowState == WindowState.Maximized;
            _boundsSaveTimer.Stop();
            _boundsSaveTimer.Start();
        }
    }

    private void UpdateMaximizeChromeState()
    {
        bool maximized = WindowState == WindowState.Maximized;
        RootFrame.Margin = maximized ? new Thickness(7) : new Thickness(0);
        MaximizeIconPath.Data = Geometry.Parse(maximized
            ? "M7,4 H19 V16 M5,8 H16 V19 H5 Z"
            : "M5,5 H19 V19 H5 Z");
        MaximizeRestoreBtn.ToolTip = maximized ? "Restore Down" : "Maximize";
    }

    private void Window_BoundsChanged(object? sender, EventArgs e)
    {
        if (!_hasInitializedBounds || !IsVisible || WindowState != WindowState.Normal) return;
        _boundsSaveTimer.Stop();
        _boundsSaveTimer.Start();
    }

    private void PersistCurrentWindowBounds()
    {
        if (!_hasInitializedBounds) return;
        var cfg = _orchestrator.Config;
        if (WindowState == WindowState.Normal && !double.IsNaN(Left) && !double.IsNaN(Top) && ActualWidth >= MinWidth && ActualHeight >= MinHeight)
        {
            cfg.WindowLeft = Left;
            cfg.WindowTop = Top;
            cfg.WindowWidth = ActualWidth;
            cfg.WindowHeight = ActualHeight;
        }
        if (WindowState != WindowState.Minimized)
            cfg.WindowMaximized = WindowState == WindowState.Maximized;
        cfg.Save();
    }

    public void ForceExit()
    {
        _boundsSaveTimer.Stop();
        PersistCurrentWindowBounds();
        _forceExit = true;
        Close();
    }

    private void Window_Closing(object? sender, System.ComponentModel.CancelEventArgs e)
    {
        _boundsSaveTimer.Stop();
        PersistCurrentWindowBounds();
        if (!_forceExit)
        {
            e.Cancel = true;
            if (_orchestrator.Config.CloseToTray)
            {
                Hide();
            }
            else
            {
                _exitApp();
            }
        }
    }

    private void MinimizeBtn_Click(object sender, RoutedEventArgs e) => WindowState = WindowState.Minimized;

    private void MaximizeRestoreBtn_Click(object sender, RoutedEventArgs e)
        => WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;

    private void CloseBtn_Click(object sender, RoutedEventArgs e) => Close();

    private void Window_DragOver(object sender, WpfDragEventArgs e)
    {
        if (e.Data.GetDataPresent(System.Windows.DataFormats.FileDrop))
        {
            e.Effects = System.Windows.DragDropEffects.Copy;
            e.Handled = true;
        }
    }

    private async void Window_Drop(object sender, WpfDragEventArgs e)
    {
        if (e.Handled) return;
        if (e.Data.GetDataPresent(System.Windows.DataFormats.FileDrop) &&
            e.Data.GetData(System.Windows.DataFormats.FileDrop) is string[] files && files.Length > 0)
        {
            e.Handled = true;
            var (ok, msg) = await _fileEngine.SendFilesToPhoneAsync(files);
            _toast(ok ? "Sent to Phone" : "Send Failed", msg, !ok);
        }
    }

    private void NavTab_Checked(object sender, RoutedEventArgs e)
    {
        if (PanelOverview == null) return;

        PanelOverview.Visibility = TabOverview.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PanelMic.Visibility = TabMic.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PanelClipboard.Visibility = TabClipboard.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PanelFiles.Visibility = TabFiles.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PanelSettings.Visibility = TabSettings.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        BodyScrollViewer?.ScrollToTop();

        UIElement activePanel = PanelOverview;
        if (TabOverview.IsChecked == true)
        {
            ToolbarTitleText.Text = "Core";
            activePanel = PanelOverview;
            RefreshEndpointsAndQr();
        }
        else if (TabMic.IsChecked == true)
        {
            ToolbarTitleText.Text = "Microphone";
            activePanel = PanelMic;
            RefreshVirtualMicHealth();
        }
        else if (TabClipboard.IsChecked == true)
        {
            ToolbarTitleText.Text = "Clipboard";
            activePanel = PanelClipboard;
            RefreshClipboardHistoryUi();
        }
        else if (TabFiles.IsChecked == true)
        {
            ToolbarTitleText.Text = "Files";
            activePanel = PanelFiles;
            RefreshRecentDropsUi();
            RefreshWin11MenuStatus();
        }
        else if (TabSettings.IsChecked == true)
        {
            ToolbarTitleText.Text = "Settings";
            activePanel = PanelSettings;
        }

        AnimatePanelIn(activePanel);
    }

    private static void AnimatePanelIn(UIElement panel)
    {
        try
        {
            var ease = new CubicEase { EasingMode = EasingMode.EaseOut };
            panel.BeginAnimation(OpacityProperty, new DoubleAnimation(0.0, 1.0, TimeSpan.FromMilliseconds(200)) { EasingFunction = ease });
            if (panel.RenderTransform is TranslateTransform tx)
            {
                tx.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(10.0, 0.0, TimeSpan.FromMilliseconds(240)) { EasingFunction = ease });
            }
        }
        catch { }
    }

    public void UpdateFromSnapshot(LiveTelemetrySnapshot snap)
    {
        _lastState = snap.IndicatorState;

        bool prev = _suppressUiEvents;
        _suppressUiEvents = true;
        MasterPowerToggle.IsChecked = snap.MasterEnabled;
        _suppressUiEvents = prev;

        bool connected = !string.IsNullOrWhiteSpace(snap.ActivePhoneId);
        string tShort = ProtocolConstants.TransportShortName(snap.ActiveTransport);
        HeaderStatusText.Text = !snap.MasterEnabled
            ? "Paused"
            : connected ? $"{snap.ActivePhoneName} · {tShort} {snap.RttMs:F0}ms" : "Waiting for phone";

        string dotKey = snap.IndicatorState switch
        {
            MicIndicatorState.Live => "BrushCrimson",
            MicIndicatorState.Standby => "BrushGreen",
            MicIndicatorState.Muted or MicIndicatorState.PausedYielded => "BrushAmber",
            MicIndicatorState.Error => "BrushCrimson",
            _ => "BrushTextMuted"
        };
        HeaderStatusDot.SetResourceReference(Shape.FillProperty, dotKey);

        // Sidebar Mini Phone Card + Live Mic Indicator Dot
        SidebarPhoneDot.SetResourceReference(Shape.FillProperty, connected ? "BrushGreen" : "BrushTextMuted");
        SidebarPhoneName.Text = connected ? snap.ActivePhoneName : "No Phone Linked";
        SidebarPhoneSub.Text = !snap.MasterEnabled
            ? "Bridge paused"
            : connected ? $"{tShort} · {snap.RttMs:F0} ms" : "Waiting for phone…";
        SidebarMicLiveDot.Visibility = snap.IndicatorState == MicIndicatorState.Live ? Visibility.Visible : Visibility.Collapsed;

        // Core Hero + Transport Mesh
        OverviewTitle.Text = !snap.MasterEnabled
            ? "BrokenPhone is Off"
            : connected ? snap.ActivePhoneName : "Waiting for phone";

        string lanes = connected
            ? $"Audio: {tShort} · Data: {(snap.ActiveHasDataLane ? "Ready" : "Connecting")} · Files: {(snap.ActiveHasFileLane ? "Ready" : "Connecting")}"
            : "Open BrokenPhone on your phone over USB, Wi-Fi, Tailscale, or Bluetooth.";
        OverviewSubtitle.Text = !snap.MasterEnabled ? "Press Ctrl+Alt+P or flip the top switch to reconnect." : lanes;
        OverviewTransportText.Text = connected ? tShort : "Offline";
        OverviewRttText.Text = connected ? $"{snap.RttMs:F0} ms" : "— ms";

        UpdateMeshTile(MeshUsbTile, MeshUsbSub, snap.ActiveTransport == TransportKind.Usb, _orchestrator.Config.EnableUsbAdbBridge ? "ADB Bridge" : "Off");
        UpdateMeshTile(MeshWifiTile, MeshWifiSub, snap.ActiveTransport == TransportKind.Lan, string.IsNullOrWhiteSpace(_orchestrator.CurrentLanIp) ? "No Wi-Fi" : "LAN Ready");
        UpdateMeshTile(MeshTsTile, MeshTsSub, snap.ActiveTransport == TransportKind.Tailscale,
            !_orchestrator.Config.TailscaleEnabled ? "Off"
            : string.IsNullOrWhiteSpace(_orchestrator.CurrentTailscaleIp) ? "No IP" : "Ready");
        UpdateMeshTile(MeshBtTile, MeshBtSub, snap.ActiveTransport == TransportKind.Bluetooth,
            snap.BtServerRunning ? "Listening" : "Off");

        ModMicSub.Text = !snap.MicEnabled
            ? "Disabled on PC & Phone"
            : snap.IndicatorState == MicIndicatorState.Live
                ? $"Live → {(string.IsNullOrWhiteSpace(snap.ActiveWindowsApp) ? "Always Active" : snap.ActiveWindowsApp)}"
                : "On-demand 48 kHz Opus · Mic free when idle";

        // Mic Section telemetry
        MicStatusTitle.Text = !snap.MicEnabled ? "Mic module disabled" : snap.StatusText;
        MicStatusSub.Text = snap.IndicatorState == MicIndicatorState.Live
            ? $"Streaming via {tShort} · RTT {snap.RttMs:F0} ms · Jitter {snap.JitterMs:F1} ms · Loss {snap.PacketLossPct:F1}%"
            : "Activates automatically when Discord, Meet, Zoom, OBS, or Antigravity opens the mic.";

        MuteBtn.Content = snap.PcMuted ? "Unmute" : "Mute";
        MuteBtn.SetResourceReference(System.Windows.Controls.Control.BackgroundProperty, snap.PcMuted ? "BrushAmberSoft" : "BrushSurfaceRaised");
        MuteBtn.SetResourceReference(System.Windows.Controls.Control.ForegroundProperty, snap.PcMuted ? "BrushAmberText" : "BrushTextPrimary");

        HeroDbText.Text = snap.IndicatorState == MicIndicatorState.Live && snap.DbFs > -85f
            ? $"{snap.DbFs:F1} dBFS"
            : "-inf dB";
        HeroJitterText.Text = $"{snap.ActiveCodec} 48kHz · {snap.JitterMs:F1} ms jitter";

        bool isLive = snap.IndicatorState == MicIndicatorState.Live && snap.MicEnabled;
        var src = snap.SpectrumBars;
        for (int i = 0; i < _barTarget.Length; i++)
        {
            if (!isLive || src.Length == 0)
            {
                _barTarget[i] = 0.08;
            }
            else
            {
                int idx = Math.Min(src.Length - 1, (int)((double)i / _barTarget.Length * src.Length));
                _barTarget[i] = Math.Clamp(0.10 + src[idx] * 0.96, 0.08, 1.0);
            }
        }

        UpdateConnectedPhonesList(snap.ConnectedPhones);
    }

    private void UpdateMeshTile(Border tile, TextBlock sub, bool active, string idleLabel)
    {
        tile.SetResourceReference(Border.BackgroundProperty, active ? "BrushBrandSoft" : "BrushWellRecessed");
        tile.SetResourceReference(Border.BorderBrushProperty, active ? "BrushBrandBorder" : "BrushHairline");
        sub.Text = active ? "Active" : idleLabel;
        sub.SetResourceReference(TextBlock.ForegroundProperty, active ? "BrushBrandLink" : "BrushTextSecondary");
    }

    private void StepHeroBars()
    {
        bool isLive = _lastState == MicIndicatorState.Live && _orchestrator.Config.MicEnabled;
        var redBrush = (WpfBrush)FindResource("BrushCrimson");
        var coralBrush = (WpfBrush)FindResource("BrushCoral");
        var dimBrush = (WpfBrush)FindResource("BrushHairline");

        for (int i = 0; i < _heroBars.Length; i++)
        {
            double target = _barTarget[i];
            double cur = _barDisplay[i];
            cur += (target - cur) * (target > cur ? 0.34 : 0.16);
            _barDisplay[i] = cur;
            _heroBars[i].Height = Math.Max(4, cur * 42.0);
            _heroBars[i].Fill = !isLive ? dimBrush : (cur > 0.52 ? redBrush : coralBrush);
        }
    }

    private void UpdateConnectedPhonesList(List<ConnectedPhoneInfo> phones)
    {
        PhoneCountText.Text = $"{phones.Count} online";
        NoPhonesHint.Visibility = phones.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

        string sig = string.Join("|", phones.Select(p =>
            $"{p.DeviceId}:{p.DeviceName}:{p.DeviceType}:{p.Transport}:{p.IsActive}:{p.IsPrimary}:{p.BatteryPct}:{p.SendMic}:{p.RecvClipboard}:{p.RecvFiles}:{p.ShareHotspot}:{p.HotspotActive}"));
        UpdateFileTargetCombo(phones);
        if (sig == _lastPhonesSignature) return;
        _lastPhonesSignature = sig;

        PhonesListPanel.Children.Clear();
        foreach (var phone in phones)
        {
            var card = new Border { Style = (Style)FindResource("MinimalWell"), Margin = new Thickness(0, 0, 0, 6) };
            var grid = new Grid();
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var left = new StackPanel();
            string bat = phone.BatteryPct >= 0 ? $" · {phone.BatteryPct}%" : "";
            string typeTag = string.Equals(phone.DeviceType, "TABLET", StringComparison.OrdinalIgnoreCase) ? "Tablet" : "Phone";
            string roleTag = !phone.SendMic ? "Mic Off" : (phone.IsActive ? "Mic Active" : "Standby");
            var capsList = new List<string>();
            if (phone.SendMic) capsList.Add("Mic");
            if (phone.SendClipboard || phone.RecvClipboard) capsList.Add("Clip");
            if (phone.SendFiles || phone.RecvFiles) capsList.Add("Files");
            if (phone.ShareHotspot) capsList.Add(phone.HotspotActive ? "Hotspot ON" : "Hotspot");
            string capsText = capsList.Count > 0 ? $" · {string.Join("/", capsList)}" : "";

            left.Children.Add(new TextBlock
            {
                Text = $"{phone.DeviceName} ({typeTag})",
                FontSize = 12.5,
                FontWeight = FontWeights.SemiBold,
                Foreground = (WpfBrush)FindResource("BrushTextPrimary")
            });
            left.Children.Add(new TextBlock
            {
                Text = $"{ProtocolConstants.TransportShortName(phone.Transport)} · {roleTag}{bat}{capsText}",
                FontSize = 10.5,
                FontFamily = (System.Windows.Media.FontFamily)FindResource("FontMono"),
                Foreground = (WpfBrush)FindResource("BrushTextSecondary"),
                Margin = new Thickness(0, 2, 0, 0)
            });
            Grid.SetColumn(left, 0);
            grid.Children.Add(left);

            var actions = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
            string devId = phone.DeviceId;

            if (phone.ShareHotspot && _orchestrator.Config.RecvHotspot)
            {
                bool hsActive = phone.HotspotActive;
                var hsBtn = new WpfButton
                {
                    Style = (Style)FindResource(hsActive ? "QuietBtn" : "TintedBtn"),
                    Content = hsActive ? "Stop Hotspot" : "Hotspot",
                    Padding = new Thickness(9, 4, 9, 4),
                    FontSize = 11,
                    Margin = new Thickness(0, 0, 5, 0)
                };
                hsBtn.Click += (_, _) => _ = TriggerInstantHotspotAsync(devId, turnOn: !hsActive);
                actions.Children.Add(hsBtn);
            }

            if (phone.SendMic && !phone.IsActive)
            {
                var useBtn = new WpfButton
                {
                    Style = (Style)FindResource("PrimaryBtn"),
                    Content = "Use Mic",
                    Padding = new Thickness(10, 4, 10, 4),
                    FontSize = 11,
                    Margin = new Thickness(0, 0, 5, 0)
                };
                useBtn.Click += (_, _) => _orchestrator.SwitchActivePhone(devId);
                actions.Children.Add(useBtn);
            }

            if (phone.SendMic)
            {
                var priBtn = new WpfButton
                {
                    Style = (Style)FindResource("QuietBtn"),
                    Content = phone.IsPrimary ? "★ Primary" : "☆ Primary",
                    Padding = new Thickness(9, 4, 9, 4),
                    FontSize = 11
                };
                priBtn.Click += (_, _) => _orchestrator.SetPrimaryPhone(devId);
                actions.Children.Add(priBtn);
            }

            Grid.SetColumn(actions, 1);
            grid.Children.Add(actions);
            card.Child = grid;
            PhonesListPanel.Children.Add(card);
        }
    }

    private sealed record FileTargetOption(string Id, string Label)
    {
        public override string ToString() => Label;
    }

    private void UpdateFileTargetCombo(List<ConnectedPhoneInfo> phones)
    {
        if (FileTargetCombo == null) return;
        var eligible = phones.Where(p => p.RecvFiles).ToList();
        string sig = string.Join(",", eligible.Select(p => $"{p.DeviceId}:{p.DeviceName}")) + $"|{_orchestrator.Config.SelectedFileTargetDeviceId}";
        if (sig == _lastFileTargetSig) return;
        _lastFileTargetSig = sig;

        bool prev = _suppressUiEvents;
        _suppressUiEvents = true;
        FileTargetCombo.Items.Clear();
        FileTargetCombo.Items.Add(new FileTargetOption("", "Auto (Active Device)"));
        foreach (var p in eligible)
            FileTargetCombo.Items.Add(new FileTargetOption(p.DeviceId, p.DeviceName));
        if (eligible.Count > 1)
            FileTargetCombo.Items.Add(new FileTargetOption("ALL", $"All Devices ({eligible.Count})"));

        string saved = _orchestrator.Config.SelectedFileTargetDeviceId ?? "";
        int selIdx = 0;
        for (int i = 0; i < FileTargetCombo.Items.Count; i++)
        {
            if (FileTargetCombo.Items[i] is FileTargetOption opt &&
                string.Equals(opt.Id, saved, StringComparison.OrdinalIgnoreCase))
            {
                selIdx = i;
                break;
            }
        }
        FileTargetCombo.SelectedIndex = selIdx;
        _suppressUiEvents = prev;
    }

    private void FileTargetCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_suppressUiEvents) return;
        if (FileTargetCombo.SelectedItem is FileTargetOption opt)
        {
            _orchestrator.Config.SelectedFileTargetDeviceId = opt.Id;
            _orchestrator.Config.Save();
        }
    }

    private void UpdateHotspotQuickButton(HotspotStatusPayload? st)
    {
        if (HotspotQuickBtn == null) return;
        if (_hotspotBusy) return;
        bool active = st?.Active == true;
        HotspotQuickBtn.Content = active ? $"Hotspot ON ({st!.Ssid})" : "Instant Hotspot";
        ModHotspotSub.Text = active
            ? $"Active on {st!.HostDeviceName} · {st.Ssid}" + (st.BatteryPct >= 0 ? $" · {st.BatteryPct}%" : "")
            : "Wake phone via BT & auto-join hotspot Wi-Fi";
    }

    public async Task TriggerInstantHotspotAsync(string? hostDeviceId = null, bool? turnOn = null)
    {
        if (_hotspotBusy) return;
        if (!_orchestrator.Config.RecvHotspot)
        {
            _toast("Instant Hotspot Disabled", "Turn ON 'Instant Hotspot (Receive)' in Core first.", true);
            return;
        }
        _hotspotBusy = true;
        bool wantOn = turnOn ?? !(_hotspotClient.LastKnownStatus?.Active == true);
        Dispatcher.Invoke(() =>
        {
            HotspotQuickBtn.IsEnabled = false;
            HotspotQuickBtn.Content = wantOn ? "Connecting Hotspot…" : "Stopping Hotspot…";
        });
        try
        {
            var res = wantOn
                ? await _hotspotClient.ConnectInstantHotspotAsync(hostDeviceId)
                : await _hotspotClient.StopInstantHotspotAsync(hostDeviceId);
            _toast(wantOn ? "Instant Hotspot" : "Hotspot Stopped", res.Message, !res.Ok);
            Dispatcher.Invoke(() => UpdateHotspotQuickButton(res.Status));
        }
        finally
        {
            _hotspotBusy = false;
            Dispatcher.Invoke(() =>
            {
                HotspotQuickBtn.IsEnabled = _orchestrator.Config.RecvHotspot;
                UpdateHotspotQuickButton(_hotspotClient.LastKnownStatus);
            });
        }
    }

    private void HotspotQuickBtn_Click(object sender, RoutedEventArgs e)
        => _ = TriggerInstantHotspotAsync();

    private void DirectionalToggle_Click(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        _orchestrator.SetDirectionalPermissions(
            sendClipboard: ModSendClipToggle.IsChecked == true,
            recvClipboard: ModClipToggle.IsChecked == true,
            sendFiles: ModSendFilesToggle.IsChecked == true,
            recvFiles: ModFilesToggle.IsChecked == true,
            recvMic: ModMicToggle.IsChecked == true,
            recvHotspot: ModRecvHotspotToggle.IsChecked == true);
        SyncFeatureCheckboxesFromConfig();
    }

    private void RefreshEndpointsAndQr()
    {
        _ = Task.Run(() =>
        {
            string json = _orchestrator.BuildPairingPayloadJson();
            string lan = string.IsNullOrWhiteSpace(_orchestrator.CurrentLanIp) ? "Not connected" : $"{_orchestrator.CurrentLanIp}:{_orchestrator.Config.UdpPort}";
            string ts = string.IsNullOrWhiteSpace(_orchestrator.CurrentTailscaleIp) ? "Not detected" : _orchestrator.CurrentTailscaleIp;
            string bt = string.IsNullOrWhiteSpace(_orchestrator.CurrentBtMac) ? "Unavailable" : _orchestrator.CurrentBtMac;

            BitmapImage? qrBmp = null;
            if (!string.Equals(json, _lastPairingJson, StringComparison.Ordinal))
            {
                try
                {
                    using var gen = new QRCodeGenerator();
                    using var data = gen.CreateQrCode(json, QRCodeGenerator.ECCLevel.Q);
                    using var png = new PngByteQRCode(data);
                    byte[] bytes = png.GetGraphic(5);
                    var img = new BitmapImage();
                    img.BeginInit();
                    img.CacheOption = BitmapCacheOption.OnLoad;
                    img.StreamSource = new MemoryStream(bytes);
                    img.EndInit();
                    img.Freeze();
                    qrBmp = img;
                    _lastPairingJson = json;
                }
                catch { }
            }

            Dispatcher.BeginInvoke(() =>
            {
                EndpointLanText.Text = $"LAN: {lan}";
                EndpointTailscaleText.Text = $"Tailscale: {ts}";
                EndpointBtText.Text = $"Bluetooth: {bt}";
                if (qrBmp != null) PairingQrImage.Source = qrBmp;
            });
        });
    }

    private void RefreshWin11MenuStatus()
    {
        _ = Task.Run(() =>
        {
            bool active = ShellIntegrationService.IsWin11TopLevelMenuRegistered();
            Dispatcher.BeginInvoke(() =>
            {
                Win11MenuStatusText.Text = active
                    ? "Active ✓ 'Send to BrokenPhone' appears on Windows 11's top-level right-click menu."
                    : "Enable to add 'Send to BrokenPhone' directly to Windows 11's top-level right-click menu.";
                EnableWin11MenuBtn.Content = active ? "Active ✓" : "Enable";
                EnableWin11MenuBtn.IsEnabled = !active;
            });
        });
    }

    private void RefreshVirtualMicHealth()
    {
        _lastHealthCheckUtc = DateTime.UtcNow;
        _ = Task.Run(() =>
        {
            var health = VirtualCableHelper.GetVirtualMicHealth();
            Dispatcher.BeginInvoke(() =>
            {
                VbCableBanner.Visibility = health.DriverInstalled ? Visibility.Collapsed : Visibility.Visible;
                SpeakerWarnBanner.Visibility = health.WindowsDefaultOutputHijacked ? Visibility.Visible : Visibility.Collapsed;
                VirtualMicHealthText.Text = health.Summary;
                RenameVirtualMicBtn.IsEnabled = health.DriverInstalled && !health.RenamedToBrokenPhone;
                RenameVirtualMicBtn.Content = health.RenamedToBrokenPhone ? "Named 'Broken Mic'" : "Rename to 'Broken Mic'";
            });
        });
    }

    private void RefreshClipboardHistoryUi()
    {
        var items = _clipEngine.GetHistorySnapshot();
        NoClipsHint.Visibility = items.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        ClipHistoryPanel.Children.Clear();

        foreach (var item in items.Take(10))
        {
            var row = new Border { Style = (Style)FindResource("MinimalWell"), Margin = new Thickness(0, 0, 0, 7) };
            var grid = new Grid();
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var left = new StackPanel();
            string tag = item.Kind switch { ClipItemKind.Link => "LINK", ClipItemKind.Image => "IMAGE", _ => "TEXT" };
            left.Children.Add(new TextBlock
            {
                Text = $"{tag} · {item.Direction} · {item.TimestampLocal:HH:mm:ss}",
                FontFamily = (System.Windows.Media.FontFamily)FindResource("FontMono"),
                FontSize = 9.5,
                Foreground = (WpfBrush)FindResource("BrushTextMuted")
            });
            left.Children.Add(new TextBlock
            {
                Text = item.Preview,
                FontSize = 12.5,
                Foreground = (WpfBrush)FindResource("BrushTextPrimary"),
                TextTrimming = TextTrimming.CharacterEllipsis,
                Margin = new Thickness(0, 2, 10, 0)
            });
            Grid.SetColumn(left, 0);
            grid.Children.Add(left);

            var copyBtn = new WpfButton
            {
                Style = (Style)FindResource("TintedBtn"),
                Content = "Copy",
                Padding = new Thickness(10, 4.5, 10, 4.5),
                FontSize = 11,
                VerticalAlignment = VerticalAlignment.Center
            };
            var captured = item;
            copyBtn.Click += (_, _) =>
            {
                if (captured.Kind == ClipItemKind.Image && captured.ImageBytes != null)
                    _clipBridge.CopyImageDirectly(captured.ImageBytes, captured.MimeType);
                else if (!string.IsNullOrEmpty(captured.FullText))
                    _clipBridge.CopyTextDirectly(captured.FullText);
                copyBtn.Content = "Copied ✓";
            };
            Grid.SetColumn(copyBtn, 1);
            grid.Children.Add(copyBtn);

            row.Child = grid;
            ClipHistoryPanel.Children.Add(row);
        }
    }

    private void RefreshActiveTransfersUi()
    {
        var active = _fileEngine.GetActiveTransfersSnapshot();
        ActiveTransfersPanel.Children.Clear();
        ActiveTransfersPanel.Visibility = active.Count > 0 ? Visibility.Visible : Visibility.Collapsed;

        foreach (var tr in active)
        {
            var box = new Border { Style = (Style)FindResource("MinimalWell"), Margin = new Thickness(0, 0, 0, 6) };
            var sp = new StackPanel();
            var top = new Grid();
            top.Children.Add(new TextBlock
            {
                Text = $"{tr.Direction} · {tr.FileName}",
                FontSize = 12,
                FontWeight = FontWeights.Medium,
                Foreground = (WpfBrush)FindResource("BrushTextPrimary"),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            top.Children.Add(new TextBlock
            {
                Text = $"{tr.Status} ({tr.ProgressPct:F0}%)",
                FontFamily = (System.Windows.Media.FontFamily)FindResource("FontMono"),
                FontSize = 10,
                Foreground = (WpfBrush)FindResource("BrushBrandLink"),
                HorizontalAlignment = System.Windows.HorizontalAlignment.Right
            });
            sp.Children.Add(top);

            var pb = new System.Windows.Controls.ProgressBar
            {
                Minimum = 0,
                Maximum = 100,
                Value = tr.ProgressPct,
                Height = 4.5,
                Margin = new Thickness(0, 6, 0, 0),
                Foreground = (WpfBrush)FindResource("BrushBrand"),
                Background = (WpfBrush)FindResource("BrushSegTrack"),
                BorderThickness = new Thickness(0)
            };
            sp.Children.Add(pb);
            box.Child = sp;
            ActiveTransfersPanel.Children.Add(box);
        }
    }

    private void RefreshRecentDropsUi()
    {
        var batches = _fileEngine.GetRecentBatchesSnapshot();
        NoDropsHint.Visibility = batches.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        SidebarFilesBadge.Visibility = batches.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        SidebarFilesBadgeText.Text = batches.Count > 9 ? "9+" : batches.Count.ToString();
        RecentDropsPanel.Children.Clear();

        foreach (var batch in batches.Take(8))
        {
            if (batch.Files.Count == 0) continue;
            var card = new Border { Style = (Style)FindResource("MinimalWell"), Margin = new Thickness(0, 0, 0, 7) };
            var sp = new StackPanel();

            bool perm = batch.Files.All(f => f.IsSavedPermanently);
            string title = batch.Files.Count == 1 ? batch.Files[0].FileName : $"{batch.Files.Count} files";
            string sub = $"{ClipboardSyncEngine.FormatBytes(batch.TotalBytes)} · {(perm ? "Saved" : "Temporary")} · {batch.CompletedLocal:HH:mm}";

            sp.Children.Add(new TextBlock
            {
                Text = title,
                FontSize = 12.5,
                FontWeight = FontWeights.SemiBold,
                Foreground = (WpfBrush)FindResource("BrushTextPrimary"),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            sp.Children.Add(new TextBlock
            {
                Text = sub,
                FontFamily = (System.Windows.Media.FontFamily)FindResource("FontMono"),
                FontSize = 10,
                Foreground = (WpfBrush)FindResource("BrushTextSecondary"),
                Margin = new Thickness(0, 2, 0, 8)
            });

            var actions = new WrapPanel();
            var captured = batch;

            actions.Children.Add(MakeTinyBtn("Card", () => _dropCard.ShowBatch(captured)));
            actions.Children.Add(MakeTinyBtn("Copy", () =>
            {
                if (_clipBridge.CopyFilesToWindowsClipboard(captured.Files.Select(f => f.LocalPath)))
                    _toast("Copied", "Press Ctrl+V in Explorer or any app.", false);
            }));
            if (!perm)
            {
                actions.Children.Add(MakeTinyBtn("Save", () =>
                {
                    var saved = _fileEngine.SaveFilesToFolder(captured.Files, _orchestrator.Config.GetEffectiveDefaultPcSaveFolder());
                    if (saved.Count > 0)
                    {
                        RefreshRecentDropsUi();
                        _toast("Saved", $"Saved {saved.Count} file(s) to default folder.", false);
                    }
                }));
            }
            actions.Children.Add(MakeTinyBtn("Save As…", () =>
            {
                _dropCard.RunSaveAsDialogForBatch(captured);
                RefreshRecentDropsUi();
            }));
            actions.Children.Add(MakeTinyBtn("Open", () =>
            {
                string p = captured.Files[0].LocalPath;
                if (File.Exists(p))
                {
                    try { Process.Start(new ProcessStartInfo(p) { UseShellExecute = true }); } catch { }
                }
            }));

            sp.Children.Add(actions);
            card.Child = sp;
            RecentDropsPanel.Children.Add(card);
        }
    }

    private WpfButton MakeTinyBtn(string text, Action onClick)
    {
        var btn = new WpfButton
        {
            Style = (Style)FindResource("QuietBtn"),
            Content = text,
            Padding = new Thickness(9, 4, 9, 4),
            FontSize = 10.5,
            Margin = new Thickness(0, 0, 5, 4)
        };
        btn.Click += (_, _) => onClick();
        return btn;
    }

    // =========================================================================
    //  APPEARANCE STUDIO (Miniature Visual Theme Cards + Circular Accent Dots)
    // =========================================================================
    private void BuildAppearanceControls()
    {
        if (ThemePresetsGrid == null || AccentSwatchesPanel == null) return;
        var cfg = _orchestrator.Config;

        ThemePresetsGrid.Children.Clear();
        foreach (var preset in ThemeManager.Presets)
        {
            bool selected = string.Equals(cfg.ThemeId, preset.Id, StringComparison.OrdinalIgnoreCase)
                         || (string.IsNullOrWhiteSpace(cfg.ThemeId) && preset.Id == "system");

            var btn = new WpfButton
            {
                Cursor = System.Windows.Input.Cursors.Hand,
                Margin = new Thickness(0, 0, 8, 0),
                Background = WpfBrushes.Transparent,
                BorderThickness = new Thickness(0),
                Padding = new Thickness(0),
                ToolTip = preset.Subtitle
            };

            var stack = new StackPanel();
            var previewBorder = new Border
            {
                Height = 52,
                CornerRadius = new CornerRadius(11),
                BorderBrush = (WpfBrush)FindResource(selected ? "BrushBrand" : "BrushHairline"),
                BorderThickness = new Thickness(selected ? 2.2 : 1),
                ClipToBounds = true
            };

            if (preset.IsAdaptiveSplit)
            {
                var split = new Grid();
                split.ColumnDefinitions.Add(new ColumnDefinition());
                split.ColumnDefinitions.Add(new ColumnDefinition());
                var left = new Border { Background = new SolidColorBrush(WpfColor.FromRgb(242, 242, 247)) };
                var right = new Border { Background = new SolidColorBrush(WpfColor.FromRgb(20, 20, 24)) };
                Grid.SetColumn(left, 0);
                Grid.SetColumn(right, 1);
                split.Children.Add(left);
                split.Children.Add(right);
                var pill = new Border
                {
                    Width = 24, Height = 9, CornerRadius = new CornerRadius(4.5),
                    Background = new SolidColorBrush(WpfColor.FromRgb(0, 122, 255)),
                    HorizontalAlignment = System.Windows.HorizontalAlignment.Center,
                    VerticalAlignment = VerticalAlignment.Center
                };
                Grid.SetColumnSpan(pill, 2);
                split.Children.Add(pill);
                previewBorder.Child = split;
            }
            else
            {
                var mini = new Grid
                {
                    Background = new SolidColorBrush((WpfColor)WpfColorConverter.ConvertFromString(preset.BgHex))
                };
                mini.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(24) });
                mini.ColumnDefinitions.Add(new ColumnDefinition());
                var miniSide = new Border
                {
                    Background = new SolidColorBrush((WpfColor)WpfColorConverter.ConvertFromString(preset.SidebarHex))
                };
                Grid.SetColumn(miniSide, 0);
                mini.Children.Add(miniSide);

                var miniBody = new StackPanel { Margin = new Thickness(6, 7, 6, 6) };
                miniBody.Children.Add(new Border
                {
                    Height = 14, CornerRadius = new CornerRadius(4),
                    Background = new SolidColorBrush((WpfColor)WpfColorConverter.ConvertFromString(preset.SurfaceHex)),
                    Margin = new Thickness(0, 0, 0, 5)
                });
                miniBody.Children.Add(new Border
                {
                    Width = 26, Height = 7, CornerRadius = new CornerRadius(3.5),
                    HorizontalAlignment = System.Windows.HorizontalAlignment.Left,
                    Background = new SolidColorBrush((WpfColor)WpfColorConverter.ConvertFromString(preset.DefaultAccentHex))
                });
                Grid.SetColumn(miniBody, 1);
                mini.Children.Add(miniBody);
                previewBorder.Child = mini;
            }

            stack.Children.Add(previewBorder);
            stack.Children.Add(new TextBlock
            {
                Text = preset.ShortName,
                FontSize = 11.5,
                FontWeight = selected ? FontWeights.SemiBold : FontWeights.Normal,
                Foreground = (WpfBrush)FindResource(selected ? "BrushBrandLink" : "BrushTextSecondary"),
                HorizontalAlignment = System.Windows.HorizontalAlignment.Center,
                Margin = new Thickness(0, 5, 0, 0)
            });

            btn.Content = stack;
            btn.Template = MakeBareClickableTemplate();
            string tid = preset.Id;
            btn.Click += (_, _) =>
            {
                _orchestrator.SetAppearance(tid, _orchestrator.Config.FontId, _orchestrator.Config.AccentHex);
                _themeManager.ApplyFromConfig(_orchestrator.Config);
            };
            ThemePresetsGrid.Children.Add(btn);
        }

        AccentSwatchesPanel.Children.Clear();
        foreach (var (name, hex) in ThemeManager.AccentSwatches)
        {
            bool selected = string.Equals(cfg.AccentHex ?? "", hex, StringComparison.OrdinalIgnoreCase);
            var dotColor = string.IsNullOrEmpty(hex)
                ? WpfColor.FromRgb(0, 122, 255)
                : (WpfColor)WpfColorConverter.ConvertFromString(hex);
            var dotBrush = new SolidColorBrush(dotColor);

            var ring = new Border
            {
                Width = 30,
                Height = 30,
                CornerRadius = new CornerRadius(15),
                BorderBrush = selected ? dotBrush : WpfBrushes.Transparent,
                BorderThickness = new Thickness(selected ? 2 : 0),
                Padding = new Thickness(3),
                Margin = new Thickness(0, 0, 8, 6)
            };

            var inner = new Border
            {
                CornerRadius = new CornerRadius(12),
                Background = dotBrush
            };
            if (selected)
            {
                inner.Child = new System.Windows.Shapes.Path
                {
                    Data = Geometry.Parse("M4,10 L8,14 L16,5"),
                    Stroke = WpfBrushes.White,
                    StrokeThickness = 2.1,
                    StrokeStartLineCap = PenLineCap.Round,
                    StrokeEndLineCap = PenLineCap.Round,
                    StrokeLineJoin = PenLineJoin.Round,
                    Width = 11,
                    Height = 11,
                    Stretch = Stretch.Uniform,
                    HorizontalAlignment = System.Windows.HorizontalAlignment.Center,
                    VerticalAlignment = VerticalAlignment.Center
                };
            }
            ring.Child = inner;

            var btn = new WpfButton
            {
                Content = ring,
                Cursor = System.Windows.Input.Cursors.Hand,
                ToolTip = name,
                Template = MakeBareClickableTemplate()
            };
            string pickedHex = hex;
            btn.Click += (_, _) =>
            {
                _orchestrator.SetAppearance(_orchestrator.Config.ThemeId, _orchestrator.Config.FontId, pickedHex);
                _themeManager.ApplyFromConfig(_orchestrator.Config);
            };
            AccentSwatchesPanel.Children.Add(btn);
        }
    }

    private static ControlTemplate MakeBareClickableTemplate()
    {
        var tpl = new ControlTemplate(typeof(WpfButton));
        var cp = new FrameworkElementFactory(typeof(ContentPresenter));
        tpl.VisualTree = cp;
        return tpl;
    }

    // =========================================================================
    //  PERSISTENT APPLE SLIDING SEGMENTED CONTROL (Gliding Thumb Physics!)
    // =========================================================================
    private sealed class SlidingSegmentedControl<T> where T : notnull
    {
        public Border Root { get; }
        private readonly Grid _inner;
        private readonly Border _thumb;
        private readonly TranslateTransform _thumbTx;
        private readonly List<(T Value, WpfButton Btn)> _items = new();
        private readonly IEqualityComparer<T> _comparer;
        private int _selectedIndex;

        public SlidingSegmentedControl(
            IReadOnlyList<(T Value, string Label)> options,
            Action<T> onSelected,
            IEqualityComparer<T>? comparer = null)
        {
            _comparer = comparer ?? EqualityComparer<T>.Default;

            Root = new Border
            {
                Height = 34,
                CornerRadius = new CornerRadius(9.5),
                Padding = new Thickness(3)
            };
            Root.SetResourceReference(Border.BackgroundProperty, "BrushSegTrack");

            _inner = new Grid();
            _thumbTx = new TranslateTransform(0, 0);
            _thumb = new Border
            {
                CornerRadius = new CornerRadius(7),
                HorizontalAlignment = System.Windows.HorizontalAlignment.Left,
                VerticalAlignment = VerticalAlignment.Stretch,
                BorderThickness = new Thickness(0.8),
                RenderTransform = _thumbTx,
                Effect = new DropShadowEffect { BlurRadius = 5, ShadowDepth = 1, Opacity = 0.16, Color = Colors.Black }
            };
            _thumb.SetResourceReference(Border.BackgroundProperty, "BrushSegThumb");
            _thumb.SetResourceReference(Border.BorderBrushProperty, "BrushSegThumbBorder");
            _inner.Children.Add(_thumb);

            var row = new UniformGrid { Rows = 1, Columns = Math.Max(1, options.Count) };
            for (int i = 0; i < options.Count; i++)
            {
                int idx = i;
                T val = options[i].Value;
                var btn = new WpfButton
                {
                    Content = options[i].Label,
                    FontSize = 11.5,
                    Cursor = System.Windows.Input.Cursors.Hand,
                    Background = WpfBrushes.Transparent,
                    BorderThickness = new Thickness(0),
                    Template = MakeSegmentButtonTemplate()
                };
                btn.SetResourceReference(System.Windows.Controls.Control.FontFamilyProperty, "FontSans");
                btn.Click += (_, _) =>
                {
                    SelectIndex(idx, animate: true);
                    onSelected(val);
                };
                _items.Add((val, btn));
                row.Children.Add(btn);
            }

            _inner.Children.Add(row);
            _inner.SizeChanged += (_, _) => UpdateThumbGeometry(animate: false);
            Root.Child = _inner;
            ApplyLabelStyles();
        }

        public void SetSelected(T value, bool animate)
        {
            int idx = _items.FindIndex(x => _comparer.Equals(x.Value, value));
            if (idx < 0) idx = 0;
            SelectIndex(idx, animate);
        }

        private void SelectIndex(int index, bool animate)
        {
            _selectedIndex = Math.Clamp(index, 0, Math.Max(0, _items.Count - 1));
            ApplyLabelStyles();
            UpdateThumbGeometry(animate);
        }

        private void ApplyLabelStyles()
        {
            for (int i = 0; i < _items.Count; i++)
            {
                bool sel = i == _selectedIndex;
                var btn = _items[i].Btn;
                btn.FontWeight = sel ? FontWeights.SemiBold : FontWeights.Medium;
                btn.SetResourceReference(System.Windows.Controls.Control.ForegroundProperty, sel ? "BrushTextPrimary" : "BrushTextSecondary");
            }
        }

        private void UpdateThumbGeometry(bool animate)
        {
            if (_items.Count == 0 || _inner.ActualWidth <= 1) return;
            double slotW = _inner.ActualWidth / _items.Count;
            _thumb.Width = slotW;
            double targetX = slotW * _selectedIndex;

            if (animate)
            {
                var anim = new DoubleAnimation
                {
                    To = targetX,
                    Duration = TimeSpan.FromMilliseconds(240),
                    EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
                };
                _thumbTx.BeginAnimation(TranslateTransform.XProperty, anim);
            }
            else
            {
                _thumbTx.BeginAnimation(TranslateTransform.XProperty, null);
                _thumbTx.X = targetX;
            }
        }

        private static ControlTemplate MakeSegmentButtonTemplate()
        {
            var tpl = new ControlTemplate(typeof(WpfButton));
            var bd = new FrameworkElementFactory(typeof(Border));
            bd.SetValue(Border.BackgroundProperty, WpfBrushes.Transparent);
            var cp = new FrameworkElementFactory(typeof(ContentPresenter));
            cp.SetValue(FrameworkElement.HorizontalAlignmentProperty, System.Windows.HorizontalAlignment.Center);
            cp.SetValue(FrameworkElement.VerticalAlignmentProperty, VerticalAlignment.Center);
            bd.AppendChild(cp);
            tpl.VisualTree = bd;
            return tpl;
        }
    }

    // =========================================================================
    //  EVENT HANDLERS (ALL SHARED SETTINGS SYNC LIVE PC <-> PHONE!)
    // =========================================================================
    private void MasterPowerToggle_Click(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        bool on = MasterPowerToggle.IsChecked == true;
        _orchestrator.SetMasterEnabled(on);
        _edgePortal.ApplyConfigLayout();
        _quickBanner(on ? "BrokenPhone ON" : "BrokenPhone OFF",
            on ? "Ready across Mic, Clipboard & Files" : "All bridges paused",
            on ? MicIndicatorState.Standby : MicIndicatorState.MasterOff);
    }

    private void TailscaleQuickBtn_Click(object sender, RoutedEventArgs e)
    {
        bool next = !_orchestrator.Config.TailscaleEnabled;
        _orchestrator.UpdateSyncedSettings(tailscaleEnabled: next);
        LoadConfigToUi();
    }

    private void TailscaleSetting_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        _orchestrator.UpdateSyncedSettings(tailscaleEnabled: ChkTailscaleEnabled.IsChecked == true);
        LoadConfigToUi();
    }

    private void FeatureToggle_Click(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        if (sender == ModMicToggle || sender == MicSectionToggle)
        {
            bool next = (sender as System.Windows.Controls.CheckBox)?.IsChecked == true;
            _orchestrator.SetDirectionalPermissions(recvMic: next);
        }
        else if (sender == ModClipToggle || sender == ClipSectionToggle)
        {
            bool next = (sender as System.Windows.Controls.CheckBox)?.IsChecked == true;
            _orchestrator.SetDirectionalPermissions(sendClipboard: next, recvClipboard: next);
        }
        else if (sender == ModFilesToggle || sender == FilesSectionToggle)
        {
            bool next = (sender as System.Windows.Controls.CheckBox)?.IsChecked == true;
            _orchestrator.SetDirectionalPermissions(sendFiles: next, recvFiles: next);
        }
        SyncFeatureCheckboxesFromConfig();
    }

    private void MuteBtn_Click(object sender, RoutedEventArgs e)
        => _orchestrator.SetPcMuted(!_orchestrator.PcMuted);

    private void GainSlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (GainValueText == null) return;
        float gain = (float)Math.Round(e.NewValue, 2);
        GainValueText.Text = $"{gain:F1}x";
        if (_suppressUiEvents) return;
        _orchestrator.UpdateSyncedSettings(micInputGain: gain);
    }

    private void DspOption_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        _orchestrator.UpdateSyncedSettings(
            micHighPass: ChkHighPass.IsChecked == true,
            micNoiseGate: ChkNoiseGate.IsChecked == true,
            micNoiseSuppression: ChkRnNoise.IsChecked == true);
    }

    private void MicUiOption_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        _orchestrator.Config.EnableFloatingHud = ChkFloatingHud.IsChecked == true;
        _orchestrator.Config.Save();
    }

    private async void InstallVbCableBtn_Click(object sender, RoutedEventArgs e)
    {
        InstallVbCableBtn.IsEnabled = false;
        VbCableBannerDetail.Text = "Downloading and installing VB-CABLE…";
        var (ok, msg) = await VirtualCableHelper.DownloadAndLaunchVbCableInstallerAsync();
        VbCableBannerDetail.Text = msg;
        InstallVbCableBtn.IsEnabled = true;
        if (ok) _orchestrator.ReinitializeVirtualMic();
        RefreshVirtualMicHealth();
    }

    private void RenameVirtualMicBtn_Click(object sender, RoutedEventArgs e)
    {
        var (ok, msg) = VirtualCableHelper.RenameVirtualMicToBrokenPhone();
        _toast(ok ? "Virtual Mic Renamed" : "Rename Notice", msg, !ok);
        RefreshVirtualMicHealth();
    }

    private void ResyncVirtualMicBtn_Click(object sender, RoutedEventArgs e)
    {
        _orchestrator.ReinitializeVirtualMic();
        RefreshVirtualMicHealth();
        _toast("Virtual Mic Re-synced", "Rebound VB-CABLE capture & render pair.", false);
    }

    private void OpenSoundSettingsBtn_Click(object sender, RoutedEventArgs e)
    {
        try { Process.Start(new ProcessStartInfo("ms-settings:sound") { UseShellExecute = true }); } catch { }
    }

    private void CopyPairJsonBtn_Click(object sender, RoutedEventArgs e)
    {
        string json = _orchestrator.BuildPairingPayloadJson();
        _clipBridge.CopyTextDirectly(json);
        _toast("Pairing JSON Copied", "Paste or scan QR in BrokenPhone on Android.", false);
    }

    private void RefreshEndpointsBtn_Click(object sender, RoutedEventArgs e)
    {
        _lastPairingJson = "";
        RefreshEndpointsAndQr();
    }

    private void ClearClipHistoryBtn_Click(object sender, RoutedEventArgs e) => _clipEngine.ClearHistory();

    private void ClipSettings_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        _orchestrator.UpdateSyncedSettings(
            clipSyncImages: ChkClipSyncImages.IsChecked == true,
            clipIgnoreSensitive: ChkClipIgnoreSensitive.IsChecked == true,
            clipCompressOnBluetooth: ChkClipCompressBt.IsChecked == true);
    }

    private void ClipLocalBanner_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        _orchestrator.Config.ClipShowSyncBanner = ChkClipShowBanner.IsChecked == true;
        _orchestrator.Config.Save();
    }

    private void FilesDropBox_DragOver(object sender, WpfDragEventArgs e)
    {
        e.Effects = e.Data.GetDataPresent(System.Windows.DataFormats.FileDrop)
            ? System.Windows.DragDropEffects.Copy
            : System.Windows.DragDropEffects.None;
        e.Handled = true;
    }

    private async void FilesDropBox_Drop(object sender, WpfDragEventArgs e)
    {
        e.Handled = true;
        if (e.Data.GetData(System.Windows.DataFormats.FileDrop) is string[] files && files.Length > 0)
        {
            var (ok, msg) = await _fileEngine.SendFilesToPhoneAsync(files);
            _toast(ok ? "Sent to Phone" : "Send Failed", msg, !ok);
        }
    }

    private void FilesDropBox_Click(object sender, MouseButtonEventArgs e)
    {
        if (e.OriginalSource is DependencyObject dep)
        {
            DependencyObject? cur = dep;
            while (cur != null)
            {
                if (cur is WpfButton) return;
                cur = VisualTreeHelper.GetParent(cur);
            }
        }
        PromptAndSendFilesToPhone();
    }

    private void ChooseFilesToSendBtn_Click(object sender, RoutedEventArgs e) => PromptAndSendFilesToPhone();

    private void PreviewFloatingCardBtn_Click(object sender, RoutedEventArgs e) => _dropCard.ShowPreviewCard();

    private async void EnableWin11MenuBtn_Click(object sender, RoutedEventArgs e)
    {
        EnableWin11MenuBtn.IsEnabled = false;
        EnableWin11MenuBtn.Content = "Enabling…";
        string dir = System.IO.Path.GetDirectoryName(Environment.ProcessPath ?? AppContext.BaseDirectory) ?? AppContext.BaseDirectory;
        var (ok, msg) = await ShellIntegrationService.EnableWin11TopLevelMenuInteractiveAsync(dir);
        _toast(ok ? "Windows 11 Menu Ready" : "Shell Extension Notice", msg, !ok);
        RefreshWin11MenuStatus();
    }

    public async void PromptAndSendFilesToPhone()
    {
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "Send Files to Phone",
            Multiselect = true
        };
        if (dlg.ShowDialog() == true && dlg.FileNames.Length > 0)
        {
            var (ok, msg) = await _fileEngine.SendFilesToPhoneAsync(dlg.FileNames);
            _toast(ok ? "Sent to Phone" : "Send Failed", msg, !ok);
        }
    }

    private async void SendClipboardFileBtn_Click(object sender, RoutedEventArgs e)
    {
        string tmp = System.IO.Path.Combine(_fileEngine.StagingRoot, "_clip_send");
        var files = _clipBridge.ExtractSendableFilesFromClipboard(tmp);
        if (files.Count == 0)
        {
            _toast("Clipboard Empty", "Copy a file or take a screenshot first.", true);
            return;
        }
        var (ok, msg) = await _fileEngine.SendFilesToPhoneAsync(files);
        _toast(ok ? "Sent to Phone" : "Send Failed", msg, !ok);
    }

    private void ClearStagingBtn_Click(object sender, RoutedEventArgs e)
    {
        int n = _fileEngine.ClearAllStagingFiles();
        RefreshRecentDropsUi();
        _toast("Staging Cleaned", n == 0 ? "Temporary staging is already spotless." : $"Removed {n} temporary batch(es).", false);
    }

    private void BrowseDefaultPcFolderBtn_Click(object sender, RoutedEventArgs e)
    {
        using var fbd = new System.Windows.Forms.FolderBrowserDialog
        {
            Description = "Choose Default Permanent Save Folder for Phone Files",
            SelectedPath = _orchestrator.Config.GetEffectiveDefaultPcSaveFolder(),
            UseDescriptionForTitle = true
        };
        if (fbd.ShowDialog() == System.Windows.Forms.DialogResult.OK && !string.IsNullOrWhiteSpace(fbd.SelectedPath))
        {
            _orchestrator.Config.DefaultPcSaveFolder = fbd.SelectedPath;
            _orchestrator.Config.Save();
            DefaultPcFolderText.Text = fbd.SelectedPath;
        }
    }

    private void OpenDefaultPcFolderBtn_Click(object sender, RoutedEventArgs e)
    {
        string dir = _orchestrator.Config.GetEffectiveDefaultPcSaveFolder();
        try
        {
            Directory.CreateDirectory(dir);
            Process.Start("explorer.exe", $"\"{dir}\"");
        }
        catch { }
    }

    private void FileSettings_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        var c = _orchestrator.Config;
        c.EnableFloatingDropCard = ChkFloatingDropCard.IsChecked == true;
        c.EnableEdgeDropPortal = ChkEdgeDropPortal.IsChecked == true;
        c.EnableContextMenuIntegration = ChkContextMenu.IsChecked == true;
        c.Save();

        _orchestrator.UpdateSyncedSettings(autoCopyTempDropsToClipboard: ChkAutoCopyDrops.IsChecked == true);
        ShellIntegrationService.SetExplorerContextMenu(c.EnableContextMenuIntegration);
        _edgePortal.ApplyConfigLayout();
    }

    private void SystemSettings_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        var c = _orchestrator.Config;
        bool prevDock = c.DockNearTray;
        c.StartWithWindows = ChkStartWithWindows.IsChecked == true;
        c.StartMinimizedToTray = ChkStartMinimized.IsChecked == true;
        c.CloseToTray = ChkCloseToTray.IsChecked == true;
        c.DockNearTray = ChkDockNearTray.IsChecked == true;
        c.Save();
        NativeMethods.SetStartWithWindows(c.StartWithWindows);
        if (c.DockNearTray != prevDock)
            PositionWindowForDisplay();
    }

    private void StartMenuShortcut_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        bool want = ChkStartMenuShortcut.IsChecked == true;
        NativeMethods.SetStartMenuShortcut(want);
    }

    private async void TransportSettings_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        var c = _orchestrator.Config;
        c.EnableUsbAdbBridge = ChkUsbAdb.IsChecked == true;
        c.EnableLanDiscovery = ChkLanDiscovery.IsChecked == true;
        c.EnableBleBeacon = ChkBleBeacon.IsChecked == true;
        c.EnableBluetoothRfcomm = ChkBtRfcomm.IsChecked == true;
        c.Save();
        await _orchestrator.StartAsync();
    }

    private void OpenGitHubBtn_Click(object sender, RoutedEventArgs e)
    {
        try { Process.Start(new ProcessStartInfo(GitHubRepoUrl) { UseShellExecute = true }); } catch { }
    }

    private void RateGitHubBtn_Click(object sender, RoutedEventArgs e)
    {
        _toast("Thank You!", "Opening BrokenPhone on GitHub — leave a star ★", false);
        try { Process.Start(new ProcessStartInfo(GitHubRepoUrl) { UseShellExecute = true }); } catch { }
    }
}
