using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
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
    private readonly ThemeManager _themeManager;
    private readonly FloatingDropCardWindow _dropCard;
    private readonly EdgeDropPortalWindow _edgePortal;
    private readonly Action<string, string, bool> _toast;
    private readonly Action<string, string, MicIndicatorState> _quickBanner;

    private readonly WpfRect[] _heroBars = new WpfRect[28];
    private readonly double[] _barDisplay = new double[28];
    private readonly double[] _barTarget = new double[28];
    private readonly DispatcherTimer _barAnimTimer;

    private bool _suppressUiEvents = true;
    private bool _forceExit;
    private string _lastPhonesSignature = "";
    private string _lastPairingJson = "";
    private MicIndicatorState _lastState = MicIndicatorState.Disconnected;
    private DateTime _lastHealthCheckUtc = DateTime.MinValue;

    public MainWindow(
        TransportOrchestrator orchestrator,
        ClipboardSyncEngine clipEngine,
        WindowsClipboardBridge clipBridge,
        FileTransferEngine fileEngine,
        ThemeManager themeManager,
        FloatingDropCardWindow dropCard,
        EdgeDropPortalWindow edgePortal,
        Action<string, string, bool> toast,
        Action<string, string, MicIndicatorState> quickBanner)
    {
        InitializeComponent();
        _orchestrator = orchestrator;
        _clipEngine = clipEngine;
        _clipBridge = clipBridge;
        _fileEngine = fileEngine;
        _themeManager = themeManager;
        _dropCard = dropCard;
        _edgePortal = edgePortal;
        _toast = toast;
        _quickBanner = quickBanner;

        InitVisualizerBars();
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

        IsVisibleChanged += (_, _) =>
        {
            if (IsVisible)
            {
                BodyScrollViewer?.ScrollToTop();
                Dispatcher.BeginInvoke(() => BodyScrollViewer?.ScrollToTop(), System.Windows.Threading.DispatcherPriority.Loaded);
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
        });
        _themeManager.ThemeApplied += () => Dispatcher.BeginInvoke(() =>
        {
            BuildAppearanceControls();
            RebuildMinimalOptionPills();
        });

        _suppressUiEvents = false;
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

    private void LoadConfigToUi()
    {
        bool prev = _suppressUiEvents;
        _suppressUiEvents = true;
        var c = _orchestrator.Config;

        MasterPowerToggle.IsChecked = c.MasterEnabled;
        SyncFeatureCheckboxesFromConfig();

        // Core Tailscale button + settings checkbox
        TailscaleQuickBtn.Content = c.TailscaleEnabled ? "Tailscale: ON" : "Tailscale: OFF";
        TailscaleQuickBtn.BorderBrush = (WpfBrush)FindResource(c.TailscaleEnabled ? "BrushBrandBorder" : "BrushHairline");
        ChkTailscaleEnabled.IsChecked = c.TailscaleEnabled;

        // Mic settings
        ModeAutoBtn.IsChecked = c.CaptureMode == MicCaptureMode.AutoOnDemand;
        ModeAlwaysBtn.IsChecked = c.CaptureMode == MicCaptureMode.AlwaysActive;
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

        // File transfer settings
        DefaultPcFolderText.Text = c.GetEffectiveDefaultPcSaveFolder();
        ChkFloatingDropCard.IsChecked = c.EnableFloatingDropCard;
        ChkEdgeDropPortal.IsChecked = c.EnableEdgeDropPortal;
        ChkContextMenu.IsChecked = c.EnableContextMenuIntegration;
        ChkAutoCopyDrops.IsChecked = c.AutoCopyTempDropsToClipboard;
        RebuildMinimalOptionPills();

        // System settings
        ChkStartWithWindows.IsChecked = c.StartWithWindows;
        ChkStartMinimized.IsChecked = c.StartMinimizedToTray;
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

        ModMicToggle.IsChecked = c.MicEnabled;
        MicSectionToggle.IsChecked = c.MicEnabled;
        ModClipToggle.IsChecked = c.ClipboardEnabled;
        ClipSectionToggle.IsChecked = c.ClipboardEnabled;
        ModFilesToggle.IsChecked = c.FilesEnabled;
        FilesSectionToggle.IsChecked = c.FilesEnabled;

        ClipStatusTitle.Text = c.ClipboardEnabled ? "Two-way sync active" : "Clipboard sync paused";
        FilesStatusTitle.Text = c.FilesEnabled ? "Ready to send & receive" : "File transfer paused";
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

    public void PositionWindowForDisplay()
    {
        var wa = SystemParameters.WorkArea;
        if (_orchestrator.Config.DockNearTray)
        {
            Left = wa.Right - Width - 10;
            Top = wa.Bottom - Height - 6;
        }
        else
        {
            Left = wa.Left + (wa.Width - Width) / 2;
            Top = wa.Top + (wa.Height - Height) / 2;
        }
    }

    public void ForceExit()
    {
        _forceExit = true;
        Close();
    }

    private void Window_Closing(object? sender, System.ComponentModel.CancelEventArgs e)
    {
        if (!_forceExit)
        {
            e.Cancel = true;
            Hide();
        }
    }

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

    private void TitleBar_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        if (e.LeftButton == MouseButtonState.Pressed)
        {
            try { DragMove(); } catch { }
        }
    }

    private void HideToTrayBtn_Click(object sender, RoutedEventArgs e) => Hide();

    private void NavTab_Checked(object sender, RoutedEventArgs e)
    {
        if (PanelOverview == null) return;
        PanelOverview.Visibility = TabOverview.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PanelMic.Visibility = TabMic.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PanelClipboard.Visibility = TabClipboard.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PanelFiles.Visibility = TabFiles.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PanelSettings.Visibility = TabSettings.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        BodyScrollViewer?.ScrollToTop();

        if (TabOverview.IsChecked == true) RefreshEndpointsAndQr();
        if (TabMic.IsChecked == true) RefreshVirtualMicHealth();
        if (TabClipboard.IsChecked == true) RefreshClipboardHistoryUi();
        if (TabFiles.IsChecked == true)
        {
            RefreshRecentDropsUi();
            RefreshWin11MenuStatus();
        }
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

        HeaderStatusDot.Fill = snap.IndicatorState switch
        {
            MicIndicatorState.Live => (WpfBrush)FindResource("BrushBrand"),
            MicIndicatorState.Standby => (WpfBrush)FindResource("BrushSecondaryAccent"),
            MicIndicatorState.Muted or MicIndicatorState.PausedYielded => (WpfBrush)FindResource("BrushAmber"),
            MicIndicatorState.Error => (WpfBrush)FindResource("BrushCrimson"),
            _ => (WpfBrush)FindResource("BrushTextMuted")
        };

        // Core Hero + 4-Tile Transport Mesh live highlight!
        OverviewTitle.Text = !snap.MasterEnabled
            ? "BrokenPhone is Off"
            : connected ? snap.ActivePhoneName : "Waiting for phone";

        string lanes = connected
            ? $"Audio: {tShort} · Data: {(snap.ActiveHasDataLane ? "Ready" : "Connecting")} · Files: {(snap.ActiveHasFileLane ? "Ready" : "Connecting")}"
            : "Open BrokenPhone on your phone on USB, Wi-Fi, Tailscale, or Bluetooth.";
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
                ? $"LIVE → {(string.IsNullOrWhiteSpace(snap.ActiveWindowsApp) ? "Always Active" : snap.ActiveWindowsApp)}"
                : "On-demand 48 kHz Opus · Phone mic free when idle";

        // Mic Section telemetry
        MicStatusTitle.Text = !snap.MicEnabled ? "Mic module disabled" : snap.StatusText;
        MicStatusSub.Text = snap.IndicatorState == MicIndicatorState.Live
            ? $"Streaming via {tShort} · RTT {snap.RttMs:F0} ms · Jitter {snap.JitterMs:F1} ms · Loss {snap.PacketLossPct:F1}%"
            : "Activates automatically when Discord, Meet, Zoom, OBS, or Antigravity opens the mic.";

        MuteBtn.Content = snap.PcMuted ? "Unmute" : "Mute";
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
        tile.Background = (WpfBrush)FindResource(active ? "BrushBrandSoft" : "BrushWellRecessed");
        tile.BorderBrush = (WpfBrush)FindResource(active ? "BrushBrandBorder" : "BrushHairline");
        sub.Text = active ? "Active" : idleLabel;
        sub.Foreground = (WpfBrush)FindResource(active ? "BrushBrand" : "BrushTextSecondary");
    }

    private void StepHeroBars()
    {
        bool isLive = _lastState == MicIndicatorState.Live && _orchestrator.Config.MicEnabled;
        var brandBrush = (WpfBrush)FindResource("BrushBrand");
        var secBrush = (WpfBrush)FindResource("BrushSecondaryAccent");
        var dimBrush = (WpfBrush)FindResource("BrushHairline");

        for (int i = 0; i < _heroBars.Length; i++)
        {
            double target = _barTarget[i];
            double cur = _barDisplay[i];
            cur += (target - cur) * (target > cur ? 0.34 : 0.16);
            _barDisplay[i] = cur;
            _heroBars[i].Height = Math.Max(4, cur * 40.0);
            _heroBars[i].Fill = !isLive ? dimBrush : (cur > 0.55 ? brandBrush : secBrush);
        }
    }

    private void UpdateConnectedPhonesList(List<ConnectedPhoneInfo> phones)
    {
        PhoneCountText.Text = $"{phones.Count} online";
        NoPhonesHint.Visibility = phones.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

        string sig = string.Join("|", phones.Select(p =>
            $"{p.DeviceId}:{p.DeviceName}:{p.Transport}:{p.IsActive}:{p.IsPrimary}:{p.BatteryPct}:{p.HasReliableDataLane}"));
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
            string roleTag = phone.IsActive ? "Active" : "Standby";
            left.Children.Add(new TextBlock
            {
                Text = phone.DeviceName,
                FontSize = 12.5,
                FontWeight = FontWeights.SemiBold,
                Foreground = (WpfBrush)FindResource("BrushTextPrimary")
            });
            left.Children.Add(new TextBlock
            {
                Text = $"{ProtocolConstants.TransportShortName(phone.Transport)} · {roleTag}{bat}",
                FontSize = 10.5,
                FontFamily = (System.Windows.Media.FontFamily)FindResource("FontMono"),
                Foreground = (WpfBrush)FindResource("BrushTextSecondary"),
                Margin = new Thickness(0, 2, 0, 0)
            });
            Grid.SetColumn(left, 0);
            grid.Children.Add(left);

            var actions = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
            string devId = phone.DeviceId;

            if (!phone.IsActive)
            {
                var useBtn = new WpfButton
                {
                    Style = (Style)FindResource("PrimaryBtn"),
                    Content = "Use Now",
                    Padding = new Thickness(10, 4, 10, 4),
                    FontSize = 11,
                    Margin = new Thickness(0, 0, 5, 0)
                };
                useBtn.Click += (_, _) => _orchestrator.SwitchActivePhone(devId);
                actions.Children.Add(useBtn);
            }

            var priBtn = new WpfButton
            {
                Style = (Style)FindResource("QuietBtn"),
                Content = phone.IsPrimary ? "★ Primary" : "☆ Primary",
                Padding = new Thickness(9, 4, 9, 4),
                FontSize = 11
            };
            priBtn.Click += (_, _) => _orchestrator.SetPrimaryPhone(devId);
            actions.Children.Add(priBtn);

            Grid.SetColumn(actions, 1);
            grid.Children.Add(actions);
            card.Child = grid;
            PhonesListPanel.Children.Add(card);
        }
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
                    ? "Active ✓ 'Send to BrokenPhone' appears directly on Windows 11's top-level right-click menu."
                    : "Click Enable to add 'Send to BrokenPhone' directly to Windows 11's top-level right-click menu (Send To & Quick-Drop Dock are already active).";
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
            var row = new Border { Style = (Style)FindResource("MinimalWell"), Margin = new Thickness(0, 0, 0, 6) };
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
                FontSize = 12,
                Foreground = (WpfBrush)FindResource("BrushTextPrimary"),
                TextTrimming = TextTrimming.CharacterEllipsis,
                Margin = new Thickness(0, 2, 10, 0)
            });
            Grid.SetColumn(left, 0);
            grid.Children.Add(left);

            var copyBtn = new WpfButton
            {
                Style = (Style)FindResource("QuietBtn"),
                Content = "Copy",
                Padding = new Thickness(10, 4, 10, 4),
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
                FontSize = 11.5,
                FontWeight = FontWeights.Medium,
                Foreground = (WpfBrush)FindResource("BrushTextPrimary"),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            top.Children.Add(new TextBlock
            {
                Text = $"{tr.Status} ({tr.ProgressPct:F0}%)",
                FontFamily = (System.Windows.Media.FontFamily)FindResource("FontMono"),
                FontSize = 10,
                Foreground = (WpfBrush)FindResource("BrushBrand"),
                HorizontalAlignment = System.Windows.HorizontalAlignment.Right
            });
            sp.Children.Add(top);

            var pb = new System.Windows.Controls.ProgressBar
            {
                Minimum = 0,
                Maximum = 100,
                Value = tr.ProgressPct,
                Height = 4,
                Margin = new Thickness(0, 6, 0, 0),
                Foreground = (WpfBrush)FindResource("BrushBrand"),
                Background = (WpfBrush)FindResource("BrushHairline"),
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
        RecentDropsPanel.Children.Clear();

        foreach (var batch in batches.Take(8))
        {
            if (batch.Files.Count == 0) continue;
            var card = new Border { Style = (Style)FindResource("MinimalWell"), Margin = new Thickness(0, 0, 0, 6) };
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
                Margin = new Thickness(0, 2, 0, 7)
            });

            var actions = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal };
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
            Margin = new Thickness(0, 0, 5, 0)
        };
        btn.Click += (_, _) => onClick();
        return btn;
    }

    // =========================================================================
    //  APPEARANCE STUDIO (Themes, Fonts, Accent Swatches — Synced to Phone!)
    // =========================================================================
    private void BuildAppearanceControls()
    {
        if (ThemePresetsGrid == null) return;
        var cfg = _orchestrator.Config;

        ThemePresetsGrid.Children.Clear();
        foreach (var preset in ThemeManager.Presets)
        {
            bool selected = string.Equals(cfg.ThemeId, preset.Id, StringComparison.OrdinalIgnoreCase);
            var btn = new WpfButton
            {
                Cursor = System.Windows.Input.Cursors.Hand,
                Margin = new Thickness(3),
                HorizontalContentAlignment = System.Windows.HorizontalAlignment.Stretch,
                Background = WpfBrushes.Transparent,
                BorderThickness = new Thickness(0)
            };

            var card = new Border
            {
                CornerRadius = new CornerRadius(11),
                Padding = new Thickness(11, 9, 11, 9),
                Background = (WpfBrush)FindResource(selected ? "BrushBrandSoft" : "BrushWellRecessed"),
                BorderBrush = (WpfBrush)FindResource(selected ? "BrushBrand" : "BrushHairline"),
                BorderThickness = new Thickness(selected ? 1.5 : 1)
            };

            var sp = new StackPanel();
            var top = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal };
            top.Children.Add(new System.Windows.Shapes.Ellipse
            {
                Width = 10, Height = 10,
                Fill = new SolidColorBrush((WpfColor)WpfColorConverter.ConvertFromString(preset.BgHex)),
                Stroke = (WpfBrush)FindResource("BrushHairline"),
                StrokeThickness = 1,
                Margin = new Thickness(0, 0, 4, 0)
            });
            top.Children.Add(new System.Windows.Shapes.Ellipse
            {
                Width = 10, Height = 10,
                Fill = new SolidColorBrush((WpfColor)WpfColorConverter.ConvertFromString(preset.DefaultAccentHex)),
                Margin = new Thickness(0, 0, 8, 0)
            });
            top.Children.Add(new TextBlock
            {
                Text = preset.Name,
                FontSize = 12,
                FontWeight = selected ? FontWeights.SemiBold : FontWeights.Medium,
                Foreground = (WpfBrush)FindResource("BrushTextPrimary")
            });
            sp.Children.Add(top);
            sp.Children.Add(new TextBlock
            {
                Text = preset.Subtitle,
                FontSize = 10,
                Foreground = (WpfBrush)FindResource("BrushTextMuted"),
                TextTrimming = TextTrimming.CharacterEllipsis,
                Margin = new Thickness(0, 4, 0, 0)
            });

            card.Child = sp;
            btn.Content = card;
            string tid = preset.Id;
            btn.Click += (_, _) =>
            {
                _orchestrator.SetAppearance(tid, _orchestrator.Config.FontId, _orchestrator.Config.AccentHex);
                _themeManager.ApplyFromConfig(_orchestrator.Config);
            };
            ThemePresetsGrid.Children.Add(btn);
        }

        FontPresetsGrid.Children.Clear();
        foreach (var fp in ThemeManager.Fonts)
        {
            bool selected = string.Equals(cfg.FontId, fp.Id, StringComparison.OrdinalIgnoreCase);
            var btn = new WpfButton
            {
                Style = (Style)FindResource(selected ? "PrimaryBtn" : "QuietBtn"),
                Content = fp.Name,
                Margin = new Thickness(3),
                Padding = new Thickness(8, 7, 8, 7),
                FontSize = 11,
                ToolTip = fp.Description
            };
            string fid = fp.Id;
            btn.Click += (_, _) =>
            {
                _orchestrator.SetAppearance(_orchestrator.Config.ThemeId, fid, _orchestrator.Config.AccentHex);
                _themeManager.ApplyFromConfig(_orchestrator.Config);
            };
            FontPresetsGrid.Children.Add(btn);
        }

        AccentSwatchesPanel.Children.Clear();
        foreach (var (name, hex) in ThemeManager.AccentSwatches)
        {
            bool selected = string.Equals(cfg.AccentHex ?? "", hex, StringComparison.OrdinalIgnoreCase);
            var btn = new WpfButton
            {
                Style = (Style)FindResource("QuietBtn"),
                Margin = new Thickness(0, 0, 6, 6),
                Padding = new Thickness(9, 5, 9, 5),
                BorderBrush = (WpfBrush)FindResource(selected ? "BrushBrand" : "BrushHairline"),
                BorderThickness = new Thickness(selected ? 1.5 : 1)
            };
            var row = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal };
            if (!string.IsNullOrEmpty(hex))
            {
                row.Children.Add(new System.Windows.Shapes.Ellipse
                {
                    Width = 10, Height = 10,
                    Fill = new SolidColorBrush((WpfColor)WpfColorConverter.ConvertFromString(hex)),
                    Margin = new Thickness(0, 0, 6, 0),
                    VerticalAlignment = VerticalAlignment.Center
                });
            }
            row.Children.Add(new TextBlock
            {
                Text = name,
                FontSize = 11,
                Foreground = (WpfBrush)FindResource("BrushTextPrimary")
            });
            btn.Content = row;
            string pickedHex = hex;
            btn.Click += (_, _) =>
            {
                _orchestrator.SetAppearance(_orchestrator.Config.ThemeId, _orchestrator.Config.FontId, pickedHex);
                _themeManager.ApplyFromConfig(_orchestrator.Config);
            };
            AccentSwatchesPanel.Children.Add(btn);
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
            _orchestrator.SetFeatureToggles(mic: next);
        }
        else if (sender == ModClipToggle || sender == ClipSectionToggle)
        {
            bool next = (sender as System.Windows.Controls.CheckBox)?.IsChecked == true;
            _orchestrator.SetFeatureToggles(clipboard: next);
        }
        else if (sender == ModFilesToggle || sender == FilesSectionToggle)
        {
            bool next = (sender as System.Windows.Controls.CheckBox)?.IsChecked == true;
            _orchestrator.SetFeatureToggles(files: next);
        }
        SyncFeatureCheckboxesFromConfig();
    }

    private void CaptureMode_Checked(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        var mode = ModeAlwaysBtn.IsChecked == true ? MicCaptureMode.AlwaysActive : MicCaptureMode.AutoOnDemand;
        _orchestrator.SetCaptureMode(mode);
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
        VbCableBannerDetail.Text = "Downloading and installing VB-CABLE...";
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
        EnableWin11MenuBtn.Content = "Enabling...";
        string dir = Path.GetDirectoryName(Environment.ProcessPath ?? AppContext.BaseDirectory) ?? AppContext.BaseDirectory;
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
        string tmp = Path.Combine(_fileEngine.StagingRoot, "_clip_send");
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

    private void RebuildMinimalOptionPills()
    {
        if (ClipMaxMbPanel == null || StagingCleanHoursPanel == null || EdgeSidePanel == null || MicCodecPanel == null) return;
        var c = _orchestrator.Config;

        MicCodecPanel.Children.Clear();
        foreach (var (code, lbl) in new[] { ("OPUS", "Opus 48k"), ("PCM16", "PCM16") })
        {
            string val = code;
            bool sel = string.Equals(c.MicCodec, val, StringComparison.OrdinalIgnoreCase);
            var btn = new WpfButton
            {
                Style = (Style)FindResource(sel ? "PrimaryBtn" : "QuietBtn"),
                Content = lbl,
                Padding = new Thickness(10, 4, 10, 4),
                FontSize = 10.5,
                Margin = new Thickness(4, 0, 0, 0)
            };
            btn.Click += (_, _) =>
            {
                _orchestrator.UpdateSyncedSettings(micCodec: val);
                RebuildMinimalOptionPills();
            };
            MicCodecPanel.Children.Add(btn);
        }

        ClipMaxMbPanel.Children.Clear();
        foreach (int mb in new[] { 5, 10, 15, 25 })
        {
            int val = mb;
            bool sel = c.ClipMaxImageMb == val;
            var btn = new WpfButton
            {
                Style = (Style)FindResource(sel ? "PrimaryBtn" : "QuietBtn"),
                Content = $"{val}M",
                Padding = new Thickness(9, 4, 9, 4),
                FontSize = 10.5,
                Margin = new Thickness(4, 0, 0, 0)
            };
            btn.Click += (_, _) =>
            {
                _orchestrator.UpdateSyncedSettings(clipMaxImageMb: val);
                RebuildMinimalOptionPills();
            };
            ClipMaxMbPanel.Children.Add(btn);
        }

        StagingCleanHoursPanel.Children.Clear();
        foreach (var (h, lbl) in new[] { (12, "12h"), (24, "24h"), (48, "48h"), (168, "7d") })
        {
            int val = h;
            bool sel = c.StagingAutoCleanHours == val;
            var btn = new WpfButton
            {
                Style = (Style)FindResource(sel ? "PrimaryBtn" : "QuietBtn"),
                Content = lbl,
                Padding = new Thickness(8, 4, 8, 4),
                FontSize = 10.5,
                Margin = new Thickness(4, 0, 0, 0)
            };
            btn.Click += (_, _) =>
            {
                _orchestrator.UpdateSyncedSettings(stagingAutoCleanHours: val);
                RebuildMinimalOptionPills();
            };
            StagingCleanHoursPanel.Children.Add(btn);
        }

        EdgeSidePanel.Children.Clear();
        foreach (var (isRight, lbl) in new[] { (true, "Right"), (false, "Left") })
        {
            bool side = isRight;
            bool sel = c.EdgePortalRightSide == side;
            var btn = new WpfButton
            {
                Style = (Style)FindResource(sel ? "PrimaryBtn" : "QuietBtn"),
                Content = lbl,
                Padding = new Thickness(11, 4, 11, 4),
                FontSize = 10.5,
                Margin = new Thickness(4, 0, 0, 0)
            };
            btn.Click += (_, _) =>
            {
                _orchestrator.Config.EdgePortalRightSide = side;
                _orchestrator.Config.Save();
                _edgePortal.ApplyConfigLayout();
                RebuildMinimalOptionPills();
            };
            EdgeSidePanel.Children.Add(btn);
        }
    }

    private void SystemSettings_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents) return;
        var c = _orchestrator.Config;
        c.StartWithWindows = ChkStartWithWindows.IsChecked == true;
        c.StartMinimizedToTray = ChkStartMinimized.IsChecked == true;
        c.DockNearTray = ChkDockNearTray.IsChecked == true;
        c.Save();
        NativeMethods.SetStartWithWindows(c.StartWithWindows);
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
