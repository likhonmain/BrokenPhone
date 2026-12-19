using System.Windows;
using System.Windows.Media;
using BrokenPhone.Core.Config;
using Microsoft.Win32;
using WpfColor = System.Windows.Media.Color;
using WpfColorConverter = System.Windows.Media.ColorConverter;
using WpfFontFamily = System.Windows.Media.FontFamily;

namespace BrokenPhone.App.Services;

public sealed record ThemePreset(
    string Id,
    string Name,
    string Subtitle,
    bool IsLight,
    string BgHex,
    string SurfaceHex,
    string SurfaceRaisedHex,
    string WellHex,
    string BorderHex,
    string TextPrimaryHex,
    string TextSecondaryHex,
    string TextMutedHex,
    string DefaultAccentHex,
    string AccentFgHex,
    string SecondaryAccentHex);

public sealed record FontPreset(string Id, string Name, string Description);

/// <summary>
/// Minimalist live Appearance Manager:
/// - 5 curated, high-craft themes (including System Adaptive synced to Windows Light/Dark mode)
/// - 3 curated font presets (Plus Jakarta Sans, Native Windows System UI, JetBrains Mono)
/// - Optional custom accent color override
/// - Live updates Application.Current.Resources so ALL windows repaint immediately with zero restart!
/// </summary>
public sealed class ThemeManager : IDisposable
{
    public static readonly IReadOnlyList<ThemePreset> Presets = new[]
    {
        new ThemePreset(
            Id: "obsidian_lime",
            Name: "Obsidian Lime",
            Subtitle: "Liquid glass obsidian with crisp bio-lime accent",
            IsLight: false,
            BgHex: "#05090C",
            SurfaceHex: "#0E1820",
            SurfaceRaisedHex: "#15242E",
            WellHex: "#081015",
            BorderHex: "#20343C",
            TextPrimaryHex: "#F2FBF7",
            TextSecondaryHex: "#94B4AC",
            TextMutedHex: "#5E7C75",
            DefaultAccentHex: "#A3FF3C",
            AccentFgHex: "#071306",
            SecondaryAccentHex: "#2DD4BF"),

        new ThemePreset(
            Id: "system",
            Name: "System Adaptive",
            Subtitle: "Follows Windows Light & Dark mode automatically",
            IsLight: false, // Resolved dynamically at apply time!
            BgHex: "#0E1116",
            SurfaceHex: "#151A22",
            SurfaceRaisedHex: "#1C232D",
            WellHex: "#0A0D12",
            BorderHex: "#262F3C",
            TextPrimaryHex: "#F2F4F8",
            TextSecondaryHex: "#96A1B0",
            TextMutedHex: "#626E7E",
            DefaultAccentHex: "#3B82F6",
            AccentFgHex: "#FFFFFF",
            SecondaryAccentHex: "#14B8A6"),

        new ThemePreset(
            Id: "graphite_mono",
            Name: "Graphite Mono",
            Subtitle: "Ultra-minimalist monochrome, zero distraction",
            IsLight: false,
            BgHex: "#0A0A0B",
            SurfaceHex: "#121214",
            SurfaceRaisedHex: "#1A1A1E",
            WellHex: "#0D0D0F",
            BorderHex: "#26262B",
            TextPrimaryHex: "#F4F4F5",
            TextSecondaryHex: "#A1A1AA",
            TextMutedHex: "#63636B",
            DefaultAccentHex: "#F4F4F5",
            AccentFgHex: "#0A0A0B",
            SecondaryAccentHex: "#A1A1AA"),

        new ThemePreset(
            Id: "daylight_paper",
            Name: "Daylight Paper",
            Subtitle: "Warm porcelain light mode with crisp ink contrast",
            IsLight: true,
            BgHex: "#F7F7F5",
            SurfaceHex: "#FFFFFF",
            SurfaceRaisedHex: "#F0F1EE",
            WellHex: "#ECEEEB",
            BorderHex: "#DCDFD9",
            TextPrimaryHex: "#14171A",
            TextSecondaryHex: "#555F69",
            TextMutedHex: "#87929C",
            DefaultAccentHex: "#16A34A",
            AccentFgHex: "#FFFFFF",
            SecondaryAccentHex: "#0D9488"),

        new ThemePreset(
            Id: "nordic_slate",
            Name: "Nordic Slate",
            Subtitle: "Calm low-glare slate with muted steel-blue accent",
            IsLight: false,
            BgHex: "#0F141B",
            SurfaceHex: "#151C25",
            SurfaceRaisedHex: "#1C2632",
            WellHex: "#0C1016",
            BorderHex: "#273342",
            TextPrimaryHex: "#EDF2F7",
            TextSecondaryHex: "#90A4B8",
            TextMutedHex: "#5D7287",
            DefaultAccentHex: "#60A5FA",
            AccentFgHex: "#071324",
            SecondaryAccentHex: "#38BDF8")
    };

    public static readonly IReadOnlyList<FontPreset> Fonts = new[]
    {
        new FontPreset("jakarta", "Plus Jakarta Sans", "Clean geometric studio sans"),
        new FontPreset("system", "Windows System UI", "Native Segoe UI Variable"),
        new FontPreset("mono", "JetBrains Mono", "Crisp technical monospace")
    };

    public static readonly IReadOnlyList<(string Name, string Hex)> AccentSwatches = new[]
    {
        ("Theme Default", ""),
        ("Bio Lime", "#A3FF3C"),
        ("Emerald", "#10B981"),
        ("Sky Blue", "#38BDF8"),
        ("Cobalt", "#3B82F6"),
        ("Amber", "#F59E0B"),
        ("Coral", "#FB7185"),
        ("Monochrome", "#E4E4E7")
    };

    private string _currentThemeId = "obsidian_lime";
    private string _currentFontId = "jakarta";
    private string _currentAccentHex = "";

    public bool IsCurrentlyLight { get; private set; }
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
        _currentThemeId = string.IsNullOrWhiteSpace(themeId) ? "obsidian_lime" : themeId.Trim();
        _currentFontId = string.IsNullOrWhiteSpace(fontId) ? "jakarta" : fontId.Trim();
        _currentAccentHex = (accentHex ?? "").Trim();

        ThemePreset preset;
        if (_currentThemeId == "system")
        {
            bool winLight = NativeMethods.IsWindowsUsingLightTheme();
            preset = winLight
                ? Presets.First(p => p.Id == "daylight_paper")
                : Presets.First(p => p.Id == "system");
        }
        else
        {
            preset = Presets.FirstOrDefault(p => p.Id == _currentThemeId) ?? Presets[0];
        }

        IsCurrentlyLight = preset.IsLight;

        var res = System.Windows.Application.Current?.Resources;
        if (res == null) return;

        WpfColor bg = ParseColor(preset.BgHex);
        WpfColor surface = ParseColor(preset.SurfaceHex);
        WpfColor raised = ParseColor(preset.SurfaceRaisedHex);
        WpfColor well = ParseColor(preset.WellHex);
        WpfColor border = ParseColor(preset.BorderHex);
        WpfColor textPrimary = ParseColor(preset.TextPrimaryHex);
        WpfColor textSecondary = ParseColor(preset.TextSecondaryHex);
        WpfColor textMuted = ParseColor(preset.TextMutedHex);

        WpfColor accent = TryParseColor(_currentAccentHex, out var customAccent)
            ? customAccent
            : ParseColor(preset.DefaultAccentHex);

        // Compute readable foreground contrast on top of accent button fill (WCAG relative luminance)
        double lum = (0.299 * accent.R + 0.587 * accent.G + 0.114 * accent.B) / 255.0;
        WpfColor accentFg = lum > 0.58
            ? WpfColor.FromRgb(10, 14, 16)
            : WpfColor.FromRgb(255, 255, 255);

        WpfColor accentSoft = WpfColor.FromArgb(preset.IsLight ? (byte)28 : (byte)32, accent.R, accent.G, accent.B);
        WpfColor accentBorder = WpfColor.FromArgb(preset.IsLight ? (byte)110 : (byte)95, accent.R, accent.G, accent.B);
        WpfColor secondary = ParseColor(preset.SecondaryAccentHex);

        res["BrushWindowBg"] = MakeBrush(WpfColor.FromArgb(248, bg.R, bg.G, bg.B));
        res["BrushSurface"] = MakeBrush(WpfColor.FromArgb(preset.IsLight ? (byte)240 : (byte)222, surface.R, surface.G, surface.B));
        res["BrushSurfaceSoft"] = MakeBrush(WpfColor.FromArgb(preset.IsLight ? (byte)220 : (byte)185, raised.R, raised.G, raised.B));
        res["BrushSurfaceRaised"] = MakeBrush(raised);
        res["BrushWellRecessed"] = MakeBrush(well);
        res["BrushHairline"] = MakeBrush(border);
        res["BrushSpecularBorder"] = MakeBrush(WpfColor.FromArgb(preset.IsLight ? (byte)190 : (byte)145, border.R, border.G, border.B));
        res["BrushAuroraTop"] = MakeBrush(WpfColor.FromArgb(preset.IsLight ? (byte)26 : (byte)42, accent.R, accent.G, accent.B));
        res["BrushAuroraBottom"] = MakeBrush(WpfColor.FromArgb(preset.IsLight ? (byte)22 : (byte)36, secondary.R, secondary.G, secondary.B));
        res["BrushTextPrimary"] = MakeBrush(textPrimary);
        res["BrushTextSecondary"] = MakeBrush(textSecondary);
        res["BrushTextMuted"] = MakeBrush(textMuted);
        res["BrushBrand"] = MakeBrush(accent);
        res["BrushBrandText"] = MakeBrush(accentFg);
        res["BrushBrandSoft"] = MakeBrush(accentSoft);
        res["BrushBrandBorder"] = MakeBrush(accentBorder);
        res["BrushSecondaryAccent"] = MakeBrush(secondary);
        res["BrushSecondarySoft"] = MakeBrush(WpfColor.FromArgb(26, secondary.R, secondary.G, secondary.B));
        res["BrushCardHover"] = MakeBrush(WpfColor.FromArgb(preset.IsLight ? (byte)14 : (byte)18, textPrimary.R, textPrimary.G, textPrimary.B));

        // Update dynamic primary font family
        WpfFontFamily fontFamily = _currentFontId switch
        {
            "system" => new WpfFontFamily("Segoe UI Variable Text, Segoe UI"),
            "mono" => new WpfFontFamily(new Uri("pack://application:,,,/"), "./Assets/Fonts/#JetBrains Mono, Consolas"),
            _ => new WpfFontFamily(new Uri("pack://application:,,,/"), "./Assets/Fonts/#Plus Jakarta Sans, Segoe UI")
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
