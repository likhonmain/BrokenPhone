using System.Windows;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Threading;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;
using WpfBrush = System.Windows.Media.Brush;
using WpfColor = System.Windows.Media.Color;
using WpfRect = System.Windows.Shapes.Rectangle;

namespace BrokenPhone.App;

public partial class LiveHudWindow : Window
{
    private readonly TransportOrchestrator _orchestrator;
    private readonly WpfRect[] _bars = new WpfRect[12];
    private readonly double[] _barDisplay = new double[12];
    private readonly double[] _barTarget = new double[12];
    private readonly DispatcherTimer _animTimer;

    private DateTime _quickBannerUntilUtc = DateTime.MinValue;
    private MicIndicatorState _lastState = MicIndicatorState.Standby;

    // Apple Studio Semantic Colors (Zero Neon-Lime!)
    private static readonly WpfBrush LiveRedBrush = Freeze(new SolidColorBrush(WpfColor.FromRgb(255, 69, 58)));   // #FF453A Signal Red
    private static readonly WpfBrush CoralBrush = Freeze(new SolidColorBrush(WpfColor.FromRgb(255, 107, 66)));    // #FF6B42 Studio Coral
    private static readonly WpfBrush TealBrush = Freeze(new SolidColorBrush(WpfColor.FromRgb(50, 173, 230)));     // #32ADE6 Calm Teal
    private static readonly WpfBrush AmberBrush = Freeze(new SolidColorBrush(WpfColor.FromRgb(255, 159, 10)));    // #FF9F0A Muted Amber
    private static readonly WpfBrush MutedBrush = Freeze(new SolidColorBrush(WpfColor.FromRgb(142, 142, 147)));   // #8E8E93 Neutral
    private static readonly WpfBrush DimBarBrush = Freeze(new SolidColorBrush(WpfColor.FromArgb(60, 142, 142, 147)));

    private static WpfBrush Freeze(SolidColorBrush b) { b.Freeze(); return b; }

    public LiveHudWindow(TransportOrchestrator orchestrator)
    {
        InitializeComponent();
        _orchestrator = orchestrator;

        for (int i = 0; i < _bars.Length; i++)
        {
            var r = new WpfRect
            {
                Width = 3,
                Height = 4,
                RadiusX = 1.5,
                RadiusY = 1.5,
                Fill = DimBarBrush,
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(1.2, 0, 1.2, 0)
            };
            _bars[i] = r;
            _barDisplay[i] = 0.12;
            _barTarget[i] = 0.12;
            BarsPanel.Children.Add(r);
        }

        _animTimer = new DispatcherTimer(DispatcherPriority.Render)
        {
            Interval = TimeSpan.FromMilliseconds(16)
        };
        _animTimer.Tick += (_, _) => StepBars();

        IsVisibleChanged += (_, _) =>
        {
            if (IsVisible)
            {
                _animTimer.Start();
                AnimateReveal();
            }
            else
            {
                _animTimer.Stop();
            }
        };

        SourceInitialized += (_, _) =>
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            NativeMethods.DetachOwnerAndEnforceTopmost(hwnd);
        };

        Loaded += (_, _) =>
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            NativeMethods.DetachOwnerAndEnforceTopmost(hwnd);

            if (_orchestrator.Config.HudLeft is double savedLeft && !double.IsNaN(savedLeft) &&
                _orchestrator.Config.HudTop is double savedTop && !double.IsNaN(savedTop))
            {
                double minX = SystemParameters.VirtualScreenLeft;
                double maxX = SystemParameters.VirtualScreenLeft + SystemParameters.VirtualScreenWidth - Width;
                double minY = SystemParameters.VirtualScreenTop;
                double maxY = SystemParameters.VirtualScreenTop + SystemParameters.VirtualScreenHeight - Height;
                Left = Math.Clamp(savedLeft, minX, Math.Max(minX, maxX));
                Top = Math.Clamp(savedTop, minY, Math.Max(minY, maxY));
            }
            else
            {
                var wa = SystemParameters.WorkArea;
                Left = wa.Right - Width - 18;
                Top = wa.Top + 16;
            }
        };
    }

    private void AnimateReveal()
    {
        try
        {
            var ease = new CubicEase { EasingMode = EasingMode.EaseOut };
            PillBorder.BeginAnimation(OpacityProperty, new DoubleAnimation(0.0, 1.0, TimeSpan.FromMilliseconds(200)) { EasingFunction = ease });
            HudSlide.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(-10.0, 0.0, TimeSpan.FromMilliseconds(240)) { EasingFunction = ease });
        }
        catch { }
    }

    public void ShowQuickBanner(string title, string subtitle, MicIndicatorState state, int durationMs = 1800)
    {
        _quickBannerUntilUtc = DateTime.UtcNow.AddMilliseconds(durationMs);
        _lastState = state;
        ApplyVisualTone(state);
        TitleText.Text = title;
        SubText.Text = subtitle;
        for (int i = 0; i < _barTarget.Length; i++)
            _barTarget[i] = state == MicIndicatorState.Live ? 0.35 + (i % 3) * 0.2 : 0.12;
        bool wasHidden = !IsVisible;
        if (wasHidden)
        {
            Show();
            var hwnd = new WindowInteropHelper(this).Handle;
            if (hwnd != IntPtr.Zero && !NativeMethods.IsForegroundExclusiveFullscreen(hwnd) && NativeMethods.IsBuriedBehindNormalWindow(hwnd))
                NativeMethods.ForceRefreshTopmostNoActivate(hwnd);
        }
    }

    public void Update(LiveTelemetrySnapshot snap)
    {
        bool inBanner = DateTime.UtcNow < _quickBannerUntilUtc;
        if (inBanner) return;

        bool shouldShow = _orchestrator.Config.EnableFloatingHud && snap.MasterEnabled &&
            (snap.IndicatorState == MicIndicatorState.Live
             || snap.IndicatorState == MicIndicatorState.Error
             || (snap.IndicatorState == MicIndicatorState.PausedYielded && snap.PcMicRequested)
             || (snap.IndicatorState == MicIndicatorState.Muted && snap.PcMicRequested));

        if (!shouldShow)
        {
            if (IsVisible) Hide();
            return;
        }

        bool wasHidden = !IsVisible;
        if (wasHidden)
        {
            Show();
            var hwnd = new WindowInteropHelper(this).Handle;
            if (hwnd != IntPtr.Zero && !NativeMethods.IsForegroundExclusiveFullscreen(hwnd) && NativeMethods.IsBuriedBehindNormalWindow(hwnd))
                NativeMethods.ForceRefreshTopmostNoActivate(hwnd);
        }
        _lastState = snap.IndicatorState;
        ApplyVisualTone(snap.IndicatorState);

        switch (snap.IndicatorState)
        {
            case MicIndicatorState.Live:
                TitleText.Text = string.IsNullOrWhiteSpace(snap.ActivePhoneName)
                    ? "BrokenPhone · Live"
                    : $"Live · {snap.ActivePhoneName}";
                string t = ProtocolConstants.TransportShortName(snap.ActiveTransport);
                string app = string.IsNullOrWhiteSpace(snap.ActiveWindowsApp) ? "Always On" : snap.ActiveWindowsApp;
                SubText.Text = $"{t} · {snap.RttMs:F0}ms · {app}";
                break;

            case MicIndicatorState.PausedYielded:
                TitleText.Text = "Paused · Phone Busy";
                SubText.Text = snap.StatusText;
                break;

            case MicIndicatorState.Muted:
                TitleText.Text = "Microphone Muted";
                SubText.Text = "Press Ctrl+Alt+M to unmute";
                break;

            case MicIndicatorState.Error:
                TitleText.Text = "BrokenPhone Alert";
                SubText.Text = string.IsNullOrWhiteSpace(snap.ErrorText) ? snap.StatusText : snap.ErrorText;
                break;
        }

        var src = snap.SpectrumBars;
        bool isLive = snap.IndicatorState == MicIndicatorState.Live;
        for (int i = 0; i < _barTarget.Length; i++)
        {
            if (!isLive || src.Length == 0)
            {
                _barTarget[i] = 0.12;
            }
            else
            {
                int idx = Math.Min(src.Length - 1, (int)((double)i / _barTarget.Length * src.Length));
                _barTarget[i] = Math.Clamp(0.14 + src[idx] * 0.95, 0.12, 1.0);
            }
        }
    }

    private void ApplyVisualTone(MicIndicatorState state)
    {
        WpfBrush dot = state switch
        {
            MicIndicatorState.Live => LiveRedBrush,
            MicIndicatorState.Standby => TealBrush,
            MicIndicatorState.PausedYielded or MicIndicatorState.Muted => AmberBrush,
            MicIndicatorState.Error => LiveRedBrush,
            _ => MutedBrush
        };
        StatusDot.Fill = dot;
        PulseRing.Fill = dot;
        PulseRing.Opacity = state == MicIndicatorState.Live ? 0.34 : 0.0;

        MuteBtn.SetResourceReference(System.Windows.Controls.Control.BackgroundProperty,
            state == MicIndicatorState.Muted ? "BrushAmberSoft" : "BrushGlassInnerTile");
        MuteBtn.SetResourceReference(System.Windows.Controls.Control.ForegroundProperty,
            state == MicIndicatorState.Muted ? "BrushAmberText" : "BrushTextPrimary");
    }

    private void StepBars()
    {
        bool isLive = _lastState == MicIndicatorState.Live;
        for (int i = 0; i < _bars.Length; i++)
        {
            double target = _barTarget[i];
            double cur = _barDisplay[i];
            cur += (target - cur) * (target > cur ? 0.35 : 0.16);
            _barDisplay[i] = cur;

            _bars[i].Height = Math.Max(3, cur * 20.0);
            _bars[i].Fill = !isLive ? DimBarBrush : (cur > 0.50 ? LiveRedBrush : CoralBrush);
        }
    }

    private void Root_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        if (e.OriginalSource is DependencyObject dep)
        {
            DependencyObject? cur = dep;
            while (cur != null)
            {
                if (cur is System.Windows.Controls.Button) return;
                cur = VisualTreeHelper.GetParent(cur);
            }
        }
        try
        {
            DragMove();
            _orchestrator.Config.HudLeft = Left;
            _orchestrator.Config.HudTop = Top;
            _orchestrator.Config.Save();
        }
        catch { }
    }

    private void MuteBtn_Click(object sender, RoutedEventArgs e)
    {
        _orchestrator.SetPcMuted(!_orchestrator.PcMuted);
    }
}
