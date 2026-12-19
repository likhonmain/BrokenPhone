using System.Windows;
using System.Windows.Media;
using BrokenPhone.Core.Config;
using Microsoft.Win32;
using WpfBrush = System.Windows.Media.Brush;
using WpfColor = System.Windows.Media.Color;
using WpfColorConverter = System.Windows.Media.ColorConverter;
using WpfFontFamily = System.Windows.Media.FontFamily;
using WpfPoint = System.Windows.Point;

namespace BrokenPhone.App.Services;

public sealed record ThemePreset(
    string Id,
    string Name,
    string ShortName,
    string Subtitle,
    bool IsLight,
    bool IsAdaptiveSplit,
    string BgHex,
    string SidebarHex,
    string SurfaceHex,
    string SurfaceRaisedHex,
    string WellHex,
    string BorderHex,
    string TextPrimaryHex,
    string TextSecondaryHex,
    string TextMutedHex,
    string DefaultAccentHex,
    string AccentFillHex,
    string AccentLinkHex,
    string SecondaryAccentHex);

public sealed record FontPreset(string Id, string Name, string Description);

/// <summary>
/// Apple macOS-HIG + OnePlus Studio Appearance Manager:
/// - 5 curated themes synced live with Android (Adaptive default, Porcelain Light, OLED Dark, Nordic, Studio Mono)
/// - 4 typography presets (Clean Sans [bundled Inter] default, Windows System UI, Plus Jakarta Sans, JetBrains Mono)
/// - 7 accessible accent color swatches with automatic WCAG foreground/link derivation
/// - Two-layer material brushes: calm solid Content Layer + translucent frosted Liquid Glass Functional Layer
/// </summary>
public sealed class ThemeManager : IDisposable
{
    public static readonly IReadOnlyList<ThemePreset> Presets = new[]
    {
        new ThemePreset(
            Id: "system",
            Name: "Adaptive",
            ShortName: "Adaptive",
            Subtitle: "Follows Windows Light & Dark mode",
            IsLight: false, // Resolved dynamically at Apply time
            IsAdaptiveSplit: true,
            BgHex: "#0D0D10",
            SidebarHex: "#151519",
            SurfaceHex: "#1C1C20",
            SurfaceRaisedHex: "#26262C",
            WellHex: "#131317",
            BorderHex: "#28282F",
            TextPrimaryHex: "#FFFFFF",
            TextSecondaryHex: "#A8A8B3",
            TextMutedHex: "#7E7E8A",
            DefaultAccentHex: "#0A84FF",
            AccentFillHex: "#0974DF",
            AccentLinkHex: "#59ACFF",
            SecondaryAccentHex: "#32ADE6"),

        new ThemePreset(
            Id: "daylight_paper",
            Name: "Porcelain Light",
            ShortName: "Porcelain",
            Subtitle: "Crisp daylight studio porcelain",
            IsLight: true,
            IsAdaptiveSplit: false,
            BgHex: "#F2F2F7",
            SidebarHex: "#E9ECF2",
            SurfaceHex: "#FFFFFF",
            SurfaceRaisedHex: "#F4F5F8",
            WellHex: "#F0F1F5",
            BorderHex: "#DCDFE6",
            TextPrimaryHex: "#0A0F1A",
            TextSecondaryHex: "#4E5563",
            TextMutedHex: "#717785",
            DefaultAccentHex: "#007AFF",
            AccentFillHex: "#006EE6",
            AccentLinkHex: "#005EC4",
            SecondaryAccentHex: "#008E9B"),

        new ThemePreset(
            Id: "obsidian_lime",
            Name: "OLED Dark",
            ShortName: "OLED",
            Subtitle: "True dark studio surface with Cobalt clarity",
            IsLight: false,
            IsAdaptiveSplit: false,
            BgHex: "#0D0D10",
            SidebarHex: "#151519",
            SurfaceHex: "#1C1C20",
            SurfaceRaisedHex: "#26262C",
            WellHex: "#131317",
            BorderHex: "#28282F",
            TextPrimaryHex: "#FFFFFF",
            TextSecondaryHex: "#A8A8B3",
            TextMutedHex: "#7E7E8A",
            DefaultAccentHex: "#0A84FF",
            AccentFillHex: "#0974DF",
            AccentLinkHex: "#59ACFF",
            SecondaryAccentHex: "#32ADE6"),

        new ThemePreset(
            Id: "nordic_slate",
            Name: "Nordic Slate",
            ShortName: "Nordic",
            Subtitle: "Calm low-glare arctic slate",
            IsLight: false,
            IsAdaptiveSplit: false,
            BgHex: "#0B121B",
            SidebarHex: "#101A26",
            SurfaceHex: "#152130",
            SurfaceRaisedHex: "#1E2E42",
            WellHex: "#0E1723",
            BorderHex: "#24364B",
            TextPrimaryHex: "#F0F5FA",
            TextSecondaryHex: "#9AB0C7",
            TextMutedHex: "#6D849C",
            DefaultAccentHex: "#4DA3FF",
            AccentFillHex: "#267FE0",
            AccentLinkHex: "#70B5FF",
            SecondaryAccentHex: "#38BDF8"),

        new ThemePreset(
            Id: "graphite_mono",
            Name: "Studio Mono",
            ShortName: "Mono",
            Subtitle: "Minimal neutral charcoal",
            IsLight: false,
            IsAdaptiveSplit: false,
            BgHex: "#09090B",
            SidebarHex: "#111114",
            SurfaceHex: "#17171B",
            SurfaceRaisedHex: "#232329",
            WellHex: "#101013",
            BorderHex: "#27272E",
            TextPrimaryHex: "#FAFAFB",
            TextSecondaryHex: "#A1A1AA",
            TextMutedHex: "#71717A",
            DefaultAccentHex: "#E4E4E7",
            AccentFillHex: "#3F3F46",
            AccentLinkHex: "#E4E4E7",
            SecondaryAccentHex: "#A1A1AA")
    };

    public static readonly IReadOnlyList<FontPreset> Fonts = new[]
    {
        new FontPreset("clean_sans", "Clean Sans", "Refined modern neo-grotesque sans (Default)"),
        new FontPreset("system", "System", "Native Windows Segoe UI Variable"),
        new FontPreset("jakarta", "Jakarta", "Geometric studio sans"),
        new FontPreset("mono", "Mono", "Crisp technical monospace")
    };

    public static readonly IReadOnlyList<(string Name, string Hex)> AccentSwatches = new[]
    {
        ("Cobalt", ""),
        ("Emerald", "#22A847"),
        ("Indigo", "#5856D6"),
        ("Teal", "#008E9B"),
        ("Coral", "#F9572A"),
        ("Amber", "#D97706"),
        ("Graphite", "#636366")
    };

    private string _currentThemeId = "system";
    private string _currentFontId = "clean_sans";
    private string _currentAccentHex = "";

    public bool IsCurrentlyLight { get; private set; }
    public int CurrentBorderColorRef { get; private set; } = 0x002F2828;
    public event Action? ThemeApplied;

    public ThemeManager()
    {
        SystemEvents.UserPreferenceChanged += OnSystemPreferenceChanged;
    }

    private void OnSystemPreferenceChanged(object? sender, UserPreferenceChangedEventArgs e)
    {
        if (_currentThemeId == "system" &&
            (e.Category == UserPreferenceCategory.General || e.Category == UserPreferenceCategory.Color))
        {
            System.Windows.Application.Current?.Dispatcher.BeginInvoke(() =>
                Apply(_currentThemeId, _currentFontId, _currentAccentHex));
        }
    }

    public void ApplyFromConfig(AppConfig cfg)
        => Apply(cfg.ThemeId, cfg.FontId, cfg.AccentHex);

    public void Apply(string themeId, string fontId, string accentHex)
    {
        _currentThemeId = string.IsNullOrWhiteSpace(themeId) ? "system" : themeId.Trim();
        _currentFontId = string.IsNullOrWhiteSpace(fontId) ? "clean_sans" : fontId.Trim();
        _currentAccentHex = (accentHex ?? "").Trim();

        ThemePreset preset;
        if (_currentThemeId == "system")
        {
            bool winLight = NativeMethods.IsWindowsUsingLightTheme();
            preset = winLight
                ? Presets.First(p => p.Id == "daylight_paper")
                : Presets.First(p => p.Id == "obsidian_lime");
        }
        else
        {
            preset = Presets.FirstOrDefault(p => p.Id == _currentThemeId)
                  ?? Presets.First(p => p.Id == "obsidian_lime");
        }

        IsCurrentlyLight = preset.IsLight;

        var res = System.Windows.Application.Current?.Resources;
        if (res == null) return;

        WpfColor bg = ParseColor(preset.BgHex);
        WpfColor sidebar = ParseColor(preset.SidebarHex);
        WpfColor surface = ParseColor(preset.SurfaceHex);
        WpfColor raised = ParseColor(preset.SurfaceRaisedHex);
        WpfColor well = ParseColor(preset.WellHex);
        WpfColor border = ParseColor(preset.BorderHex);
        WpfColor textPrimary = ParseColor(preset.TextPrimaryHex);
        WpfColor textSecondary = ParseColor(preset.TextSecondaryHex);
        WpfColor textMuted = ParseColor(preset.TextMutedHex);

        WpfColor accent;
        WpfColor accentFill;
        WpfColor accentLink;
        WpfColor accentFg;

        if (TryParseColor(_currentAccentHex, out var customAccent))
        {
            accent = customAccent;
            accentFill = Darken(customAccent, preset.IsLight ? 0.14 : 0.08);
            double fillLum = (0.2126 * accentFill.R + 0.7152 * accentFill.G + 0.0722 * accentFill.B) / 255.0;
            accentFg = fillLum > 0.56 ? WpfColor.FromRgb(10, 15, 26) : WpfColor.FromRgb(255, 255, 255);
            double lum = (0.2126 * customAccent.R + 0.7152 * customAccent.G + 0.0722 * customAccent.B) / 255.0;
            accentLink = preset.IsLight
                ? (lum > 0.34 ? Darken(customAccent, 0.28) : customAccent)
                : (lum < 0.36 ? Lighten(customAccent, 0.34) : customAccent);
        }
        else
        {
            accent = ParseColor(preset.DefaultAccentHex);
            accentFill = ParseColor(preset.AccentFillHex);
            accentLink = ParseColor(preset.AccentLinkHex);
            double fillLum = (0.2126 * accentFill.R + 0.7152 * accentFill.G + 0.0722 * accentFill.B) / 255.0;
            accentFg = fillLum > 0.56 ? WpfColor.FromRgb(10, 15, 26) : WpfColor.FromRgb(255, 255, 255);
        }

        WpfColor accentSoft = WpfColor.FromArgb(preset.IsLight ? (byte)28 : (byte)42, accent.R, accent.G, accent.B);
        WpfColor accentBorder = WpfColor.FromArgb(preset.IsLight ? (byte)76 : (byte)96, accent.R, accent.G, accent.B);
        WpfColor secondary = ParseColor(preset.SecondaryAccentHex);

        // Content Layer Surfaces
        res["BrushWindowBg"] = MakeBrush(bg);
        res["BrushSidebarBg"] = MakeBrush(sidebar);
        res["BrushToolbarBg"] = MakeBrush(bg);
        CurrentBorderColorRef = (border.B << 16) | (border.G << 8) | border.R;
        res["BrushSurface"] = MakeBrush(surface);
        res["BrushSurfaceSoft"] = MakeBrush(raised);
        res["BrushSurfaceRaised"] = MakeBrush(raised);
        res["BrushWellRecessed"] = MakeBrush(well);
        res["BrushHairline"] = MakeBrush(border);
        res["BrushSpecularBorder"] = MakeBrush(preset.IsLight
            ? WpfColor.FromArgb(200, 200, 206, 216)
            : WpfColor.FromArgb(52, 255, 255, 255));
        res["BrushCardHover"] = MakeBrush(preset.IsLight
            ? WpfColor.FromArgb(14, 10, 15, 26)
            : WpfColor.FromArgb(18, 255, 255, 255));
        res["BrushSidebarHover"] = MakeBrush(preset.IsLight
            ? WpfColor.FromArgb(16, 10, 15, 26)
            : WpfColor.FromArgb(18, 255, 255, 255));
        res["BrushSidebarSelected"] = MakeBrush(preset.IsLight
            ? WpfColor.FromRgb(255, 255, 255)
            : WpfColor.FromRgb(38, 38, 45));

        // Typography
        res["BrushTextPrimary"] = MakeBrush(textPrimary);
        res["BrushTextSecondary"] = MakeBrush(textSecondary);
        res["BrushTextMuted"] = MakeBrush(textMuted);

        // Primary Brand & Accent
        res["BrushBrand"] = MakeBrush(accent);
        res["BrushBrandFill"] = MakeBrush(accentFill);
        res["BrushBrandText"] = MakeBrush(accentFg);
        res["BrushBrandLink"] = MakeBrush(accentLink);
        res["BrushBrandSoft"] = MakeBrush(accentSoft);
        res["BrushBrandBorder"] = MakeBrush(accentBorder);
        res["BrushSecondaryAccent"] = MakeBrush(secondary);
        res["BrushSecondarySoft"] = MakeBrush(WpfColor.FromArgb(preset.IsLight ? (byte)28 : (byte)42, secondary.R, secondary.G, secondary.B));

        // Semantic Status & Feature Colors (WCAG >= 4.5:1)
        res["BrushGreen"] = MakeBrush(ParseColor(preset.IsLight ? "#22A847" : "#30D158"));
        res["BrushGreenText"] = MakeBrush(ParseColor(preset.IsLight ? "#1A7431" : "#34D369"));
        res["BrushGreenSoft"] = MakeBrush(preset.IsLight ? WpfColor.FromArgb(34, 52, 199, 89) : WpfColor.FromArgb(44, 48, 209, 88));

        res["BrushAmber"] = MakeBrush(ParseColor(preset.IsLight ? "#D97706" : "#FF9F0A"));
        res["BrushAmberText"] = MakeBrush(ParseColor(preset.IsLight ? "#9E5200" : "#FFB340"));
        res["BrushAmberSoft"] = MakeBrush(preset.IsLight ? WpfColor.FromArgb(34, 255, 149, 0) : WpfColor.FromArgb(44, 255, 159, 10));
        res["BrushAmberBorder"] = MakeBrush(preset.IsLight ? WpfColor.FromArgb(88, 217, 119, 6) : WpfColor.FromArgb(100, 255, 159, 10));

        res["BrushCrimson"] = MakeBrush(ParseColor(preset.IsLight ? "#E53935" : "#FF453A"));
        res["BrushCrimsonText"] = MakeBrush(ParseColor(preset.IsLight ? "#C91D15" : "#FF6961"));
        res["BrushCrimsonSoft"] = MakeBrush(preset.IsLight ? WpfColor.FromArgb(30, 255, 59, 48) : WpfColor.FromArgb(44, 255, 69, 58));
        res["BrushCrimsonBorder"] = MakeBrush(preset.IsLight ? WpfColor.FromArgb(80, 229, 57, 53) : WpfColor.FromArgb(100, 255, 69, 58));

        res["BrushTeal"] = MakeBrush(ParseColor(preset.IsLight ? "#008E9B" : "#32ADE6"));
        res["BrushTealText"] = MakeBrush(ParseColor(preset.IsLight ? "#006A75" : "#4DD0E1"));
        res["BrushTealSoft"] = MakeBrush(preset.IsLight ? WpfColor.FromArgb(30, 0, 142, 155) : WpfColor.FromArgb(44, 50, 173, 230));

        res["BrushIndigo"] = MakeBrush(ParseColor(preset.IsLight ? "#5856D6" : "#5E5CE6"));
        res["BrushCoral"] = MakeBrush(ParseColor(preset.IsLight ? "#F9572A" : "#FF6B42"));
        res["BrushCoralSoft"] = MakeBrush(preset.IsLight ? WpfColor.FromArgb(30, 249, 87, 42) : WpfColor.FromArgb(44, 255, 107, 66));

        // Controls (Animated Switches & Sliding Segmented Controls)
        res["BrushSwitchOff"] = MakeBrush(ParseColor(preset.IsLight ? "#D8D8DF" : "#3A3A40"));
        res["BrushSwitchOn"] = MakeBrush(ParseColor(preset.IsLight ? "#34C759" : "#30D158"));
        res["BrushSegTrack"] = MakeBrush(preset.IsLight
            ? WpfColor.FromArgb(26, 118, 118, 128)
            : WpfColor.FromArgb(62, 118, 118, 128));
        res["BrushSegThumb"] = MakeBrush(ParseColor(preset.IsLight ? "#FFFFFF" : "#3A3A44"));
        res["BrushSegThumbBorder"] = MakeBrush(preset.IsLight
            ? WpfColor.FromArgb(22, 0, 0, 0)
            : WpfColor.FromArgb(34, 255, 255, 255));

        // =========================================================================
        //  FUNCTIONAL LAYER: TRANSLUCENT FROSTED LIQUID GLASS (Floating Overlays!)
        // =========================================================================
        res["BrushGlassFloatBg"] = MakeGradientBrush(
            preset.IsLight
                ? new[] { (ParseColor("#E0F8FBFF"), 0.0), (ParseColor("#CCEAF2FC"), 0.52), (ParseColor("#DCF4F8FE"), 1.0) }
                : new[] { (ParseColor("#D8262933"), 0.0), (ParseColor("#C6171922"), 0.52), (ParseColor("#D81C1E28"), 1.0) },
            new WpfPoint(0, 0), new WpfPoint(1, 1));

        res["BrushGlassFloatRim"] = MakeGradientBrush(
            preset.IsLight
                ? new[] { (ParseColor("#EBFFFFFF"), 0.0), (ParseColor("#68B4C6DC"), 1.0) }
                : new[] { (ParseColor("#4EFFFFFF"), 0.0), (ParseColor("#1AFFFFFF"), 1.0) },
            new WpfPoint(0, 0), new WpfPoint(0, 1));

        res["BrushGlassInnerTile"] = MakeBrush(ParseColor(preset.IsLight ? "#B8FFFFFF" : "#822A2D38"));
        res["BrushGlassInnerRim"] = MakeBrush(ParseColor(preset.IsLight ? "#E2FFFFFF" : "#30FFFFFF"));

        res["BrushGlassPastelBlueBg"] = MakeGradientBrush(
            preset.IsLight
                ? new[] { (ParseColor("#C4E6F2FF"), 0.0), (ParseColor("#DDE0EEFF"), 1.0) }
                : new[] { (ParseColor("#C415283E"), 0.0), (ParseColor("#DC122236"), 1.0) },
            new WpfPoint(0, 0), new WpfPoint(0, 1));
        res["BrushGlassPastelBlueRim"] = MakeBrush(ParseColor(preset.IsLight ? "#48007AFF" : "#560A84FF"));

        // Typography update (Clean Sans = Bundled Inter by default!)
        WpfFontFamily fontFamily = _currentFontId switch
        {
            "system" => new WpfFontFamily("Segoe UI Variable Text, Segoe UI"),
            "jakarta" => new WpfFontFamily(new Uri("pack://application:,,,/"), "./Assets/Fonts/#Plus Jakarta Sans, Segoe UI"),
            "mono" => new WpfFontFamily(new Uri("pack://application:,,,/"), "./Assets/Fonts/#JetBrains Mono, Consolas"),
            _ => new WpfFontFamily(new Uri("pack://application:,,,/"), "./Assets/Fonts/#Inter, Segoe UI Variable Text, Segoe UI")
        };
        res["FontSans"] = fontFamily;
        res["FontDisplay"] = fontFamily;

        ThemeApplied?.Invoke();
    }

    private static SolidColorBrush MakeBrush(WpfColor c)
    {
        var b = new SolidColorBrush(c);
        b.Freeze();
        return b;
    }

    private static WpfBrush MakeGradientBrush((WpfColor color, double offset)[] stops, WpfPoint start, WpfPoint end)
    {
        var gsc = new GradientStopCollection();
        foreach (var (c, o) in stops) gsc.Add(new GradientStop(c, o));
        var b = new LinearGradientBrush(gsc, start, end);
        b.Freeze();
        return b;
    }

    private static WpfColor Darken(WpfColor c, double amount) => WpfColor.FromRgb(
        (byte)Math.Clamp(c.R * (1.0 - amount), 0, 255),
        (byte)Math.Clamp(c.G * (1.0 - amount), 0, 255),
        (byte)Math.Clamp(c.B * (1.0 - amount), 0, 255));

    private static WpfColor Lighten(WpfColor c, double amount) => WpfColor.FromRgb(
        (byte)Math.Clamp(c.R + (255 - c.R) * amount, 0, 255),
        (byte)Math.Clamp(c.G + (255 - c.G) * amount, 0, 255),
        (byte)Math.Clamp(c.B + (255 - c.B) * amount, 0, 255));

    private static WpfColor ParseColor(string hex)
        => (WpfColor)WpfColorConverter.ConvertFromString(hex);

    private static bool TryParseColor(string? hex, out WpfColor color)
    {
        color = Colors.Transparent;
        if (string.IsNullOrWhiteSpace(hex)) return false;
        try
        {
            string norm = hex.StartsWith('#') ? hex : "#" + hex;
            if (norm.Length != 7 && norm.Length != 9) return false;
            color = (WpfColor)WpfColorConverter.ConvertFromString(norm);
            return true;
        }
        catch { return false; }
    }

    public void Dispose()
    {
        SystemEvents.UserPreferenceChanged -= OnSystemPreferenceChanged;
    }
}
