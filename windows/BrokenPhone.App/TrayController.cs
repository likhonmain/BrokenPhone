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
    private readonly Action _instantHotspotAction;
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
    private string _lastTooltipText = "";
    private DateTime _lastInfoToastUtc = DateTime.MinValue;
    private DateTime _lastErrorToastUtc = DateTime.MinValue;

    public TrayController(
        TransportOrchestrator orchestrator,
        Action toggleDashboard,
        Action showDashboard,
        Action sendFilesAction,
        Action smartPasteAction,
        Action toggleDropDockAction,
        Action instantHotspotAction,
        Action exitApp)
    {
        _orchestrator = orchestrator;
        _toggleDashboard = toggleDashboard;
        _showDashboard = showDashboard;
        _sendFilesAction = sendFilesAction;
        _smartPasteAction = smartPasteAction;
        _toggleDropDockAction = toggleDropDockAction;
        _instantHotspotAction = instantHotspotAction;
        _exitApp = exitApp;

        var menu = new ContextMenuStrip
        {
            Renderer = new StudioDarkMenuRenderer(),
            ShowImageMargin = true,
            BackColor = Color.FromArgb(28, 28, 32),
            ForeColor = Color.FromArgb(245, 245, 247),
            Font = new Font("Segoe UI Variable Text", 9.5f, FontStyle.Regular)
        };

        _masterItem = new ToolStripMenuItem("Power: ON  (Ctrl+Alt+P)", null, (_, _) =>
            _orchestrator.SetMasterEnabled(!_orchestrator.MasterEnabled));
        _micToggleItem = new ToolStripMenuItem("Receive Mic (This PC)", null, (_, _) =>
            _orchestrator.SetDirectionalPermissions(recvMic: !_orchestrator.Config.RecvMic));
        _clipToggleItem = new ToolStripMenuItem("Clipboard Sync (This PC)", null, (_, _) =>
        {
            bool next = !(_orchestrator.Config.SendClipboard || _orchestrator.Config.RecvClipboard);
            _orchestrator.SetDirectionalPermissions(sendClipboard: next, recvClipboard: next);
        });
        _filesToggleItem = new ToolStripMenuItem("File Transfer (This PC)", null, (_, _) =>
        {
            bool next = !(_orchestrator.Config.SendFiles || _orchestrator.Config.RecvFiles);
            _orchestrator.SetDirectionalPermissions(sendFiles: next, recvFiles: next);
        });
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
        menu.Items.Add("Instant Hotspot (Toggle Phone)", null, (_, _) => _instantHotspotAction());
        menu.Items.Add("Send Files to Device...", null, (_, _) => _sendFilesAction());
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
        if (!string.Equals(_lastTooltipText, tip, StringComparison.Ordinal))
        {
            _lastTooltipText = tip;
            _notifyIcon.Text = tip;
        }

        string masterText = snap.MasterEnabled ? "Power: ON  (Ctrl+Alt+P)" : "Power: OFF  (Ctrl+Alt+P)";
        if (_masterItem.Text != masterText) _masterItem.Text = masterText;
        if (_masterItem.Checked != snap.MasterEnabled) _masterItem.Checked = snap.MasterEnabled;
        if (_micToggleItem.Checked != snap.MicEnabled) _micToggleItem.Checked = snap.MicEnabled;
        if (_clipToggleItem.Checked != snap.ClipboardEnabled) _clipToggleItem.Checked = snap.ClipboardEnabled;
        if (_filesToggleItem.Checked != snap.FilesEnabled) _filesToggleItem.Checked = snap.FilesEnabled;
        bool dockOn = _orchestrator.Config.EnableEdgeDropPortal;
        if (_dropDockItem.Checked != dockOn) _dropDockItem.Checked = dockOn;
        if (_muteItem.Checked != snap.PcMuted) _muteItem.Checked = snap.PcMuted;
        bool autoMode = _orchestrator.Config.CaptureMode == CaptureMode.AutoOnDemand;
        if (_autoModeItem.Checked != autoMode) _autoModeItem.Checked = autoMode;
        if (_alwaysModeItem.Checked != !autoMode) _alwaysModeItem.Checked = !autoMode;
    }

    public void ShowAlertToast(string title, string message, bool isError = true)
    {
        DateTime now = DateTime.UtcNow;
        if (isError)
        {
            if ((now - _lastErrorToastUtc).TotalSeconds < 2.0) return;
            _lastErrorToastUtc = now;
        }
        else
        {
            if ((now - _lastInfoToastUtc).TotalSeconds < 1.5) return;
            _lastInfoToastUtc = now;
        }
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

    /// <summary>
    /// Renders the Continuity Glass Apple-HIG squircle icon at crisp 32x32 with a clear
    /// state-coded inner badge (Steady Green when live, Coral default/standby, Amber muted,
    /// Signal Red error, Cool Slate when off/disconnected).
    /// </summary>
    private Icon GetOrCreateIcon(MicIndicatorState state)
    {
        if (_iconCache.TryGetValue(state, out var cached)) return cached;

        bool isDisconnected = state is MicIndicatorState.Disconnected or MicIndicatorState.MasterOff;
        Color bgTop = isDisconnected ? Color.FromArgb(72, 74, 82) : Color.FromArgb(53, 164, 255);
        Color bgBot = isDisconnected ? Color.FromArgb(42, 44, 50) : Color.FromArgb(0, 68, 184);

        Color badgeColor = state switch
        {
            MicIndicatorState.Live => Color.FromArgb(48, 209, 88),          // Steady Apple Green (#30D158)
            MicIndicatorState.Standby => Color.FromArgb(249, 87, 42),       // Continuity Coral (#F9572A)
            MicIndicatorState.PausedYielded => Color.FromArgb(255, 159, 10),// Amber (#FF9F0A)
            MicIndicatorState.Muted => Color.FromArgb(255, 159, 10),        // Amber (#FF9F0A)
            MicIndicatorState.Error => Color.FromArgb(255, 69, 58),         // Signal Red (#FF453A)
            _ => Color.FromArgb(142, 142, 147)                              // Neutral Slate
        };

        using var bmp = new Bitmap(32, 32);
        using (var g = Graphics.FromImage(bmp))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;
            g.Clear(Color.Transparent);

            // Apple Squircle Background
            using (var path = CreateRoundedRect(1f, 1f, 30f, 30f, 8.5f))
            using (var bgBrush = new LinearGradientBrush(new RectangleF(1, 1, 30, 30), bgTop, bgBot, 55f))
            {
                g.FillPath(bgBrush, path);
                using var rimPen = new Pen(Color.FromArgb(95, 255, 255, 255), 0.9f);
                g.DrawPath(rimPen, path);
            }

            // Back Layer: Crisp Porcelain Desktop Display
            using (var pcPath = CreateRoundedRect(10.5f, 6.2f, 15.2f, 11.4f, 2.8f))
            using (var pcBrush = new SolidBrush(Color.FromArgb(244, 248, 255)))
            {
                g.FillPath(pcBrush, pcPath);
            }
            using (var standPen = new Pen(Color.FromArgb(230, 255, 255, 255), 1.6f) { StartCap = LineCap.Round, EndCap = LineCap.Round })
            {
                g.DrawLine(standPen, 18.6f, 19.6f, 23.0f, 19.6f);
            }

            // Front Layer: Translucent Frosted Smartphone
            using (var phPath = CreateRoundedRect(6.2f, 10.6f, 10.8f, 15.2f, 3.0f))
            using (var phBrush = new SolidBrush(Color.FromArgb(204, 240, 248, 255)))
            using (var phRim = new Pen(Color.FromArgb(240, 255, 255, 255), 1.0f))
            {
                g.FillPath(phBrush, phPath);
                g.DrawPath(phRim, phPath);
            }

            // Centered State-Coded Wave Badge inside Phone
            using (var bPath = CreateRoundedRect(8.4f, 15.0f, 6.4f, 6.4f, 2.0f))
            using (var bBrush = new SolidBrush(badgeColor))
            {
                g.FillPath(bBrush, bPath);
            }
            using (var barPen = new Pen(Color.White, 1.15f) { StartCap = LineCap.Round, EndCap = LineCap.Round })
            {
                g.DrawLine(barPen, 10.1f, 17.5f, 10.1f, 18.9f);
                g.DrawLine(barPen, 11.6f, 16.5f, 11.6f, 19.9f);
                g.DrawLine(barPen, 13.1f, 17.5f, 13.1f, 18.9f);
            }
        }

        IntPtr hIcon = bmp.GetHicon();
        var icon = (Icon)Icon.FromHandle(hIcon).Clone();
        NativeMethods.DestroyIcon(hIcon);
        _iconCache[state] = icon;
        return icon;
    }

    private static GraphicsPath CreateRoundedRect(float x, float y, float w, float h, float r)
    {
        float d = r * 2f;
        var path = new GraphicsPath();
        path.AddArc(x, y, d, d, 180, 90);
        path.AddArc(x + w - d, y, d, d, 270, 90);
        path.AddArc(x + w - d, y + h - d, d, d, 0, 90);
        path.AddArc(x, y + h - d, d, d, 90, 90);
        path.CloseFigure();
        return path;
    }

    public void Dispose()
    {
        _notifyIcon.Visible = false;
        _notifyIcon.Dispose();
        foreach (var ic in _iconCache.Values) ic.Dispose();
        _iconCache.Clear();
    }

    /// <summary>Clean Apple Dark Studio renderer for the System Tray context menu.</summary>
    private sealed class StudioDarkMenuRenderer : ToolStripProfessionalRenderer
    {
        public StudioDarkMenuRenderer() : base(new StudioDarkColorTable()) { }

        protected override void OnRenderItemText(ToolStripItemTextRenderEventArgs e)
        {
            e.TextColor = Color.FromArgb(245, 245, 247);
            base.OnRenderItemText(e);
        }

        protected override void OnRenderSeparator(ToolStripSeparatorRenderEventArgs e)
        {
            int y = e.Item.Height / 2;
            using var pen = new Pen(Color.FromArgb(46, 255, 255, 255));
            e.Graphics.DrawLine(pen, 10, y, e.Item.Width - 10, y);
        }

        protected override void OnRenderItemCheck(ToolStripItemImageRenderEventArgs e)
        {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            var r = new Rectangle(e.ImageRectangle.X + 4, e.ImageRectangle.Y + 4, 8, 8);
            using var b = new SolidBrush(Color.FromArgb(10, 132, 255));
            e.Graphics.FillEllipse(b, r);
        }
    }

    private sealed class StudioDarkColorTable : ProfessionalColorTable
    {
        private static readonly Color Bg = Color.FromArgb(28, 28, 32);
        private static readonly Color Hover = Color.FromArgb(44, 44, 52);
        private static readonly Color Border = Color.FromArgb(56, 56, 64);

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
