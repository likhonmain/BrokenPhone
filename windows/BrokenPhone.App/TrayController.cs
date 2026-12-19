using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;

namespace BrokenPhone.App;

public sealed class TrayController : IDisposable
{
    private readonly TransportOrchestrator _orchestrator;
    private readonly Action _toggleDashboard;
    private readonly Action _showDashboard;
    private readonly Action _sendFilesAction;
    private readonly Action _smartPasteAction;
    private readonly Action _toggleDropDockAction;
    private readonly Action _exitApp;
    private readonly NotifyIcon _notifyIcon;
    private readonly ToolStripMenuItem _masterItem;
    private readonly ToolStripMenuItem _micToggleItem;
    private readonly ToolStripMenuItem _clipToggleItem;
    private readonly ToolStripMenuItem _filesToggleItem;
    private readonly ToolStripMenuItem _dropDockItem;
    private readonly ToolStripMenuItem _muteItem;
    private readonly ToolStripMenuItem _autoModeItem;
    private readonly ToolStripMenuItem _alwaysModeItem;
    private readonly Dictionary<MicIndicatorState, Icon> _iconCache = new();
    private MicIndicatorState _lastState = (MicIndicatorState)(-1);
    private DateTime _lastToastUtc = DateTime.MinValue;

    public TrayController(
        TransportOrchestrator orchestrator,
        Action toggleDashboard,
        Action showDashboard,
        Action sendFilesAction,
        Action smartPasteAction,
        Action toggleDropDockAction,
        Action exitApp)
    {
        _orchestrator = orchestrator;
        _toggleDashboard = toggleDashboard;
        _showDashboard = showDashboard;
        _sendFilesAction = sendFilesAction;
        _smartPasteAction = smartPasteAction;
        _toggleDropDockAction = toggleDropDockAction;
        _exitApp = exitApp;

        var menu = new ContextMenuStrip
        {
            Renderer = new ObsidianDarkMenuRenderer(),
            ShowImageMargin = true,
            BackColor = Color.FromArgb(17, 22, 28),
            ForeColor = Color.FromArgb(241, 245, 248),
            Font = new Font("Segoe UI", 9.5f, FontStyle.Regular)
        };

        _masterItem = new ToolStripMenuItem("Power: ON  (Ctrl+Alt+P)", null, (_, _) =>
            _orchestrator.SetMasterEnabled(!_orchestrator.MasterEnabled));
        _micToggleItem = new ToolStripMenuItem("Wireless Mic", null, (_, _) =>
            _orchestrator.SetFeatureToggles(mic: !_orchestrator.Config.MicEnabled));
        _clipToggleItem = new ToolStripMenuItem("Clipboard Sync", null, (_, _) =>
            _orchestrator.SetFeatureToggles(clipboard: !_orchestrator.Config.ClipboardEnabled));
        _filesToggleItem = new ToolStripMenuItem("File Transfer", null, (_, _) =>
            _orchestrator.SetFeatureToggles(files: !_orchestrator.Config.FilesEnabled));
        _dropDockItem = new ToolStripMenuItem("Show Quick-Drop Edge Dock", null, (_, _) =>
            _toggleDropDockAction());
        _muteItem = new ToolStripMenuItem("Mute Mic  (Ctrl+Alt+M)", null, (_, _) =>
            _orchestrator.SetPcMuted(!_orchestrator.PcMuted));
        _autoModeItem = new ToolStripMenuItem("Mic: Auto On-Demand", null, (_, _) =>
            _orchestrator.SetCaptureMode(CaptureMode.AutoOnDemand));
        _alwaysModeItem = new ToolStripMenuItem("Mic: Always On", null, (_, _) =>
            _orchestrator.SetCaptureMode(CaptureMode.AlwaysActive));

        menu.Items.Add(_masterItem);
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add(_micToggleItem);
        menu.Items.Add(_clipToggleItem);
        menu.Items.Add(_filesToggleItem);
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("Send Files to Phone...", null, (_, _) => _sendFilesAction());
        menu.Items.Add("Smart Paste Last Drop  (Ctrl+Alt+V)", null, (_, _) => _smartPasteAction());
        menu.Items.Add(_dropDockItem);
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add(_muteItem);
        menu.Items.Add(_autoModeItem);
        menu.Items.Add(_alwaysModeItem);
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("Open BrokenPhone  (Ctrl+Alt+B)", null, (_, _) => _showDashboard());
        menu.Items.Add("Exit BrokenPhone", null, (_, _) => _exitApp());

        _notifyIcon = new NotifyIcon
        {
            Text = "BrokenPhone — Starting...",
            Icon = GetOrCreateIcon(MicIndicatorState.Disconnected),
            ContextMenuStrip = menu,
            Visible = true
        };

        // Single left-click toggles the glass tray popover smoothly!
        _notifyIcon.MouseUp += (_, e) =>
        {
            if (e.Button == MouseButtons.Left)
                _toggleDashboard();
        };
    }

    public void Update(LiveTelemetrySnapshot snap)
    {
        if (snap.IndicatorState != _lastState)
        {
            _lastState = snap.IndicatorState;
            _notifyIcon.Icon = GetOrCreateIcon(snap.IndicatorState);
        }

        string tip = $"BrokenPhone · {snap.StatusText}";
        if (tip.Length > 63) tip = tip[..60] + "...";
        _notifyIcon.Text = tip;

        _masterItem.Text = snap.MasterEnabled ? "Power: ON  (Ctrl+Alt+P)" : "Power: OFF  (Ctrl+Alt+P)";
        _masterItem.Checked = snap.MasterEnabled;
        _micToggleItem.Checked = snap.MicEnabled;
        _clipToggleItem.Checked = snap.ClipboardEnabled;
        _filesToggleItem.Checked = snap.FilesEnabled;
        _dropDockItem.Checked = _orchestrator.Config.EnableEdgeDropPortal;
        _muteItem.Checked = snap.PcMuted;
        _autoModeItem.Checked = _orchestrator.Config.CaptureMode == CaptureMode.AutoOnDemand;
        _alwaysModeItem.Checked = _orchestrator.Config.CaptureMode == CaptureMode.AlwaysActive;
    }

    public void ShowAlertToast(string title, string message, bool isError = true)
    {
        if ((DateTime.UtcNow - _lastToastUtc).TotalSeconds < 4) return;
        _lastToastUtc = DateTime.UtcNow;
        try
        {
            _notifyIcon.ShowBalloonTip(
                3200,
                title,
                message,
                isError ? ToolTipIcon.Warning : ToolTipIcon.Info);
        }
        catch { }
    }

    private Icon GetOrCreateIcon(MicIndicatorState state)
    {
        if (_iconCache.TryGetValue(state, out var cached)) return cached;

        Color accent = state switch
        {
            MicIndicatorState.Live => Color.FromArgb(163, 255, 60),         // Neon Bio-Lime (#A3FF3C)
            MicIndicatorState.Standby => Color.FromArgb(45, 212, 191),      // Bio-Teal (#2DD4BF)
            MicIndicatorState.PausedYielded => Color.FromArgb(245, 158, 11),// Amber
            MicIndicatorState.Muted => Color.FromArgb(245, 158, 11),        // Amber
            MicIndicatorState.Error => Color.FromArgb(239, 68, 68),         // Crimson
            _ => Color.FromArgb(106, 132, 127)                              // Cool Slate
        };

        using var bmp = new Bitmap(32, 32);
        using (var g = Graphics.FromImage(bmp))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;
            g.Clear(Color.Transparent);

            using var bgBrush = new SolidBrush(Color.FromArgb(6, 12, 16));
            g.FillEllipse(bgBrush, 1, 1, 30, 30);

            using var ringPen = new Pen(accent, 2.4f);
            g.DrawEllipse(ringPen, 2.5f, 2.5f, 27, 27);

            // Upper-right PC display outline (Bio-Teal or muted state color)
            var pcColor = state == MicIndicatorState.Disconnected
                ? Color.FromArgb(148, 163, 184)
                : Color.FromArgb(45, 212, 191);
            using var pcPen = new Pen(pcColor, 1.9f) { LineJoin = LineJoin.Round };
            g.DrawRectangle(pcPen, 13.5f, 8.5f, 11.5f, 8.5f);
            using var standPen = new Pen(pcColor, 1.8f) { StartCap = LineCap.Round, EndCap = LineCap.Round };
            g.DrawLine(standPen, 17.5f, 19.5f, 22.5f, 19.5f);

            // Lower-left smartphone cutout + accent glowing frame
            using var cutout = new SolidBrush(Color.FromArgb(6, 12, 16));
            g.FillRectangle(cutout, 7.5f, 11.5f, 9.5f, 12.5f);
            using var phonePen = new Pen(accent, 2.0f) { LineJoin = LineJoin.Round };
            g.DrawRectangle(phonePen, 7.5f, 11.5f, 9.5f, 12.5f);

            // Sync bridge pulse dot inside phone screen
            using var dotBrush = new SolidBrush(accent);
            g.FillEllipse(dotBrush, 10.6f, 16.0f, 3.2f, 3.2f);
        }

        IntPtr hIcon = bmp.GetHicon();
        var icon = (Icon)Icon.FromHandle(hIcon).Clone();
        NativeMethods.DestroyIcon(hIcon);
        _iconCache[state] = icon;
        return icon;
    }

    public void Dispose()
    {
        _notifyIcon.Visible = false;
        _notifyIcon.Dispose();
        foreach (var ic in _iconCache.Values) ic.Dispose();
        _iconCache.Clear();
    }

    /// <summary>Warm Obsidian Dark Theme Renderer for the System Tray right-click menu.</summary>
    private sealed class ObsidianDarkMenuRenderer : ToolStripProfessionalRenderer
    {
        public ObsidianDarkMenuRenderer() : base(new ObsidianColorTable()) { }

        protected override void OnRenderItemText(ToolStripItemTextRenderEventArgs e)
        {
            e.TextColor = Color.FromArgb(242, 251, 247);
            base.OnRenderItemText(e);
        }

        protected override void OnRenderSeparator(ToolStripSeparatorRenderEventArgs e)
        {
            int y = e.Item.Height / 2;
            using var pen = new Pen(Color.FromArgb(40, 232, 255, 246));
            e.Graphics.DrawLine(pen, 8, y, e.Item.Width - 8, y);
        }

        protected override void OnRenderItemCheck(ToolStripItemImageRenderEventArgs e)
        {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            var r = new Rectangle(e.ImageRectangle.X + 4, e.ImageRectangle.Y + 4, 8, 8);
            using var b = new SolidBrush(Color.FromArgb(163, 255, 60));
            e.Graphics.FillEllipse(b, r);
        }
    }

    private sealed class ObsidianColorTable : ProfessionalColorTable
    {
        private static readonly Color Bg = Color.FromArgb(13, 22, 28);
        private static readonly Color Hover = Color.FromArgb(23, 39, 48);
        private static readonly Color Border = Color.FromArgb(42, 68, 62);

        public override Color ToolStripDropDownBackground => Bg;
        public override Color ImageMarginGradientBegin => Bg;
        public override Color ImageMarginGradientMiddle => Bg;
        public override Color ImageMarginGradientEnd => Bg;
        public override Color MenuBorder => Border;
        public override Color MenuItemBorder => Color.Transparent;
        public override Color MenuItemSelected => Hover;
        public override Color MenuItemSelectedGradientBegin => Hover;
        public override Color MenuItemSelectedGradientEnd => Hover;
        public override Color MenuStripGradientBegin => Bg;
        public override Color MenuStripGradientEnd => Bg;
    }
}
