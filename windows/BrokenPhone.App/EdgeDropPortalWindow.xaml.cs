using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Threading;
using BrokenPhone.Core.Clipboard;
using BrokenPhone.Core.Files;
using BrokenPhone.Core.Transports;
using Microsoft.Win32;
using WpfDragEventArgs = System.Windows.DragEventArgs;
using WpfMouseEventArgs = System.Windows.Input.MouseEventArgs;
using WpfPoint = System.Windows.Point;

namespace BrokenPhone.App;

/// <summary>
/// Clearly visible, sleek Liquid Glass Floating Quick-Drop Dock:
/// - Docks neatly at the right or left screen edge (32x92 px glass pill with phone-upload icon)
/// - Drag ANY file, folder, or browser link onto it -> smoothly expands to 246x134 px and shoots straight to your phone!
/// - Click to open file picker immediately · Drag vertically along the screen edge to reposition · Right-click for options.
/// </summary>
public partial class EdgeDropPortalWindow : Window
{
    private readonly TransportOrchestrator _orchestrator;
    private readonly FileTransferEngine _fileEngine;
    private readonly ClipboardSyncEngine _clipEngine;
    private readonly Action<string, string, bool> _toast;
    private readonly Action _pickFilesAction;
    private readonly Action _openDashboardAction;
    private readonly DispatcherTimer _topmostWatchdog;
    private readonly DispatcherTimer _collapseDelayTimer;

    private bool _expanded;
    private bool _isDraggingDock;
    private bool _didMoveDock;
    private WpfPoint _dragOriginScreen;
    private double _dragOriginTop;
    private Rect _lastWorkArea;

    public EdgeDropPortalWindow(
        TransportOrchestrator orchestrator,
        FileTransferEngine fileEngine,
        ClipboardSyncEngine clipEngine,
        Action<string, string, bool> toast,
        Action pickFilesAction,
        Action openDashboardAction)
    {
        InitializeComponent();
        _orchestrator = orchestrator;
        _fileEngine = fileEngine;
        _clipEngine = clipEngine;
        _toast = toast;
        _pickFilesAction = pickFilesAction;
        _openDashboardAction = openDashboardAction;

        _topmostWatchdog = new DispatcherTimer(DispatcherPriority.Background)
        {
            Interval = TimeSpan.FromMilliseconds(1500)
        };
        _topmostWatchdog.Tick += (_, _) => EnforceVisibilityWatchdog();

        _collapseDelayTimer = new DispatcherTimer(DispatcherPriority.Normal)
        {
            Interval = TimeSpan.FromMilliseconds(180)
        };
        _collapseDelayTimer.Tick += (_, _) =>
        {
            _collapseDelayTimer.Stop();
            if (!_expanded) return;
            var hwnd = new WindowInteropHelper(this).Handle;
            if (hwnd != IntPtr.Zero && NativeMethods.IsCursorInsideWindow(hwnd, marginPx: 8))
                return;
            SetExpanded(false);
        };

        SourceInitialized += (_, _) =>
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            NativeMethods.DetachOwnerAndEnforceTopmost(hwnd);
        };

        Loaded += (_, _) => ApplyConfigLayout();
        SystemEvents.DisplaySettingsChanged += OnDisplayOrSessionChanged;
        SystemEvents.SessionSwitch += OnSessionSwitch;
        Closed += (_, _) =>
        {
            _topmostWatchdog.Stop();
            _collapseDelayTimer.Stop();
            SystemEvents.DisplaySettingsChanged -= OnDisplayOrSessionChanged;
            SystemEvents.SessionSwitch -= OnSessionSwitch;
        };
    }

    private void OnDisplayOrSessionChanged(object? sender, EventArgs e)
        => Dispatcher.BeginInvoke(ApplyConfigLayout);

    private void OnSessionSwitch(object? sender, SessionSwitchEventArgs e)
    {
        if (e.Reason is SessionSwitchReason.SessionUnlock or SessionSwitchReason.ConsoleConnect or SessionSwitchReason.RemoteConnect)
            Dispatcher.BeginInvoke(ApplyConfigLayout);
    }

    public void UpdateLiveStatus(bool phoneConnected)
    {
        if (LiveDot == null) return;
        LiveDot.Opacity = phoneConnected ? 1.0 : 0.35;
    }

    public void ApplyConfigLayout()
    {
        bool shouldShow = _orchestrator.MasterEnabled &&
                          _orchestrator.Config.FilesEnabled &&
                          _orchestrator.Config.EnableEdgeDropPortal;

        if (!shouldShow)
        {
            _topmostWatchdog.Stop();
            _collapseDelayTimer.Stop();
            if (IsVisible) Hide();
            return;
        }

        _collapseDelayTimer.Stop();
        SetExpanded(false);
        if (!IsVisible) Show();
        EnsureTopmostVisible(forceRefresh: true);
        if (!_topmostWatchdog.IsEnabled)
            _topmostWatchdog.Start();
    }

    private void EnforceVisibilityWatchdog()
    {
        if (!IsVisible || _isDraggingDock) return;
        bool shouldShow = _orchestrator.MasterEnabled &&
                          _orchestrator.Config.FilesEnabled &&
                          _orchestrator.Config.EnableEdgeDropPortal;
        if (!shouldShow)
        {
            _topmostWatchdog.Stop();
            Hide();
            return;
        }

        try
        {
            var wa = SystemParameters.WorkArea;
            if (_lastWorkArea != wa)
            {
                _lastWorkArea = wa;
                if (!_expanded)
                    SetExpanded(false);
            }

            var hwnd = new WindowInteropHelper(this).Handle;
            if (hwnd == IntPtr.Zero) return;
            if (NativeMethods.IsForegroundExclusiveFullscreen(hwnd)) return;

            if (NativeMethods.IsBuriedBehindNormalWindow(hwnd))
            {
                NativeMethods.ForceRefreshTopmostNoActivate(hwnd);
            }
        }
        catch { }
    }

    private void EnsureTopmostVisible(bool forceRefresh = false)
    {
        try
        {
            Topmost = true;
            var hwnd = new WindowInteropHelper(this).Handle;
            if (hwnd != IntPtr.Zero)
            {
                if (forceRefresh)
                    NativeMethods.ForceRefreshTopmostNoActivate(hwnd);
                else
                    NativeMethods.EnsureTopmostNoActivate(hwnd);
            }
        }
        catch { }
    }

    private void SetExpanded(bool expanded)
    {
        _expanded = expanded;
        bool rightSide = _orchestrator.Config.EdgePortalRightSide;
        var wa = SystemParameters.WorkArea;
        _lastWorkArea = wa;

        double defaultTop = wa.Top + (wa.Height - 102) * 0.44;
        double savedTop = _orchestrator.Config.DropDockTop is double t && !double.IsNaN(t)
            ? Math.Clamp(t, wa.Top + 16, Math.Max(wa.Top + 16, wa.Bottom - 140))
            : defaultTop;

        if (expanded)
        {
            Width = 258;
            Height = 144;
            CollapsedDock.Visibility = Visibility.Collapsed;
            ExpandedCard.Visibility = Visibility.Visible;
            string target = _orchestrator.GetSnapshot().ActivePhoneName;
            PortalSub.Text = string.IsNullOrWhiteSpace(target) ? "Connect phone first" : $"Straight to {target}";
            Left = rightSide ? wa.Right - Width : wa.Left;
            Top = Math.Clamp(savedTop - 18, wa.Top + 12, Math.Max(wa.Top + 12, wa.Bottom - Height - 12));
            try
            {
                var ease = new CubicEase { EasingMode = EasingMode.EaseOut };
                ExpandedCard.BeginAnimation(OpacityProperty, new DoubleAnimation(0.0, 1.0, TimeSpan.FromMilliseconds(180)) { EasingFunction = ease });
                ExpandedScale.BeginAnimation(ScaleTransform.ScaleXProperty, new DoubleAnimation(0.92, 1.0, TimeSpan.FromMilliseconds(210)) { EasingFunction = ease });
                ExpandedScale.BeginAnimation(ScaleTransform.ScaleYProperty, new DoubleAnimation(0.92, 1.0, TimeSpan.FromMilliseconds(210)) { EasingFunction = ease });
            }
            catch { }
        }
        else
        {
            Width = 38;
            Height = 104;
            ExpandedCard.Visibility = Visibility.Collapsed;
            CollapsedDock.Visibility = Visibility.Visible;
            CollapsedDock.HorizontalAlignment = rightSide
                ? System.Windows.HorizontalAlignment.Right
                : System.Windows.HorizontalAlignment.Left;
            CollapsedDock.CornerRadius = rightSide
                ? new CornerRadius(15, 0, 0, 15)
                : new CornerRadius(0, 15, 15, 0);
            CollapsedDock.BorderThickness = rightSide
                ? new Thickness(1.2, 1.2, 0, 1.2)
                : new Thickness(0, 1.2, 1.2, 1.2);
            Left = rightSide ? wa.Right - Width : wa.Left;
            Top = savedTop;
        }
    }

    private void Dock_MouseDown(object sender, MouseButtonEventArgs e)
    {
        _isDraggingDock = true;
        _didMoveDock = false;
        _dragOriginScreen = PointToScreen(e.GetPosition(this));
        _dragOriginTop = Top;
        CollapsedDock.CaptureMouse();
    }

    private void Dock_MouseMove(object sender, WpfMouseEventArgs e)
    {
        if (!_isDraggingDock || e.LeftButton != MouseButtonState.Pressed) return;
        WpfPoint cur = PointToScreen(e.GetPosition(this));
        double dpiY = Math.Max(0.5, VisualTreeHelper.GetDpi(this).DpiScaleY);
        double dy = (cur.Y - _dragOriginScreen.Y) / dpiY;
        if (Math.Abs(dy) > 4)
        {
            _didMoveDock = true;
            var wa = SystemParameters.WorkArea;
            Top = Math.Clamp(_dragOriginTop + dy, wa.Top + 16, Math.Max(wa.Top + 16, wa.Bottom - Height - 16));
        }
    }

    private void Dock_MouseUp(object sender, MouseButtonEventArgs e)
    {
        if (!_isDraggingDock) return;
        _isDraggingDock = false;
        CollapsedDock.ReleaseMouseCapture();
        if (_didMoveDock)
        {
            _orchestrator.Config.DropDockTop = Top;
            _orchestrator.Config.Save();
        }
        else
        {
            _pickFilesAction();
        }
    }

    private void Dock_RightClick(object sender, MouseButtonEventArgs e)
    {
        var menu = new ContextMenu();

        var sendItem = new MenuItem { Header = "Send Files to Phone..." };
        sendItem.Click += (_, _) => _pickFilesAction();
        menu.Items.Add(sendItem);

        var openItem = new MenuItem { Header = "Open BrokenPhone" };
        openItem.Click += (_, _) => _openDashboardAction();
        menu.Items.Add(openItem);

        menu.Items.Add(new Separator());

        var flipItem = new MenuItem
        {
            Header = _orchestrator.Config.EdgePortalRightSide ? "Move Dock to Left Edge" : "Move Dock to Right Edge"
        };
        flipItem.Click += (_, _) =>
        {
            _orchestrator.Config.EdgePortalRightSide = !_orchestrator.Config.EdgePortalRightSide;
            _orchestrator.Config.Save();
            ApplyConfigLayout();
        };
        menu.Items.Add(flipItem);

        var hideItem = new MenuItem { Header = "Hide Quick-Drop Dock" };
        hideItem.Click += (_, _) =>
        {
            _orchestrator.Config.EnableEdgeDropPortal = false;
            _orchestrator.Config.Save();
            ApplyConfigLayout();
        };
        menu.Items.Add(hideItem);

        menu.IsOpen = true;
    }

    private void Portal_DragEnter(object sender, WpfDragEventArgs e)
    {
        _collapseDelayTimer.Stop();
        if (e.Data.GetDataPresent(System.Windows.DataFormats.FileDrop) ||
            e.Data.GetDataPresent(System.Windows.DataFormats.UnicodeText))
        {
            e.Effects = System.Windows.DragDropEffects.Copy;
            if (!_expanded)
                SetExpanded(true);
            EnsureTopmostVisible();
        }
        else
        {
            e.Effects = System.Windows.DragDropEffects.None;
        }
        e.Handled = true;
    }

    private void Portal_DragOver(object sender, WpfDragEventArgs e)
    {
        _collapseDelayTimer.Stop();
        if (e.Data.GetDataPresent(System.Windows.DataFormats.FileDrop) ||
            e.Data.GetDataPresent(System.Windows.DataFormats.UnicodeText))
        {
            e.Effects = System.Windows.DragDropEffects.Copy;
        }
        else
        {
            e.Effects = System.Windows.DragDropEffects.None;
        }
        e.Handled = true;
    }

    private void Portal_DragLeave(object sender, WpfDragEventArgs e)
    {
        if (_expanded)
        {
            _collapseDelayTimer.Stop();
            _collapseDelayTimer.Start();
        }
    }

    private async void Portal_Drop(object sender, WpfDragEventArgs e)
    {
        _collapseDelayTimer.Stop();
        SetExpanded(false);
        e.Handled = true;

        try
        {
            if (e.Data.GetDataPresent(System.Windows.DataFormats.FileDrop))
            {
                if (e.Data.GetData(System.Windows.DataFormats.FileDrop) is string[] files && files.Length > 0)
                {
                    var (ok, msg) = await _fileEngine.SendFilesToPhoneAsync(files);
                    if (!ok)
                        _toast("Send Failed", msg, true);
                }
            }
            else if (e.Data.GetDataPresent(System.Windows.DataFormats.UnicodeText))
            {
                string? text = e.Data.GetData(System.Windows.DataFormats.UnicodeText) as string;
                if (!string.IsNullOrWhiteSpace(text))
                {
                    bool ok = await _clipEngine.SendLocalTextAsync(text);
                    _toast(ok ? "Sent to Phone Clipboard" : "Send Failed",
                        ok ? "Link/text synced to your phone." : "Connect your phone first.", !ok);
                }
            }
        }
        catch (Exception ex)
        {
            _toast("Send Failed", ex.Message, true);
        }
    }
}
