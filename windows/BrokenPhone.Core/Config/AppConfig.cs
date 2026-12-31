using System.Text.Json;
using System.Text.Json.Serialization;
using BrokenPhone.Core.Protocol;

namespace BrokenPhone.Core.Config;

public sealed class AppConfig
{
    private static readonly object SaveLock = new();
    private static readonly JsonSerializerOptions SerializerOptions = new()
    {
        WriteIndented = true,
        NumberHandling = JsonNumberHandling.AllowNamedFloatingPointLiterals
    };

    // Core identity & master switch
    public string PcId { get; set; } = Guid.NewGuid().ToString("N")[..12];
    public bool MasterEnabled { get; set; } = true;

    // Two-way synced legacy feature toggles (kept synced for backward compatibility)
    public bool MicEnabled { get; set; } = true;
    public bool ClipboardEnabled { get; set; } = true;
    public bool FilesEnabled { get; set; } = true;
    public long FeatureSyncRevision { get; set; } = 0;

    // Per-Device Directional Send / Receive permissions (LOCAL to this PC — never clobbered by other devices!)
    public bool DirectionalCapsInitialized { get; set; } = false;
    public bool SendClipboard { get; set; } = true;
    public bool RecvClipboard { get; set; } = true;
    public bool SendFiles { get; set; } = true;
    public bool RecvFiles { get; set; } = true;
    public bool RecvMic { get; set; } = true;
    public bool RecvHotspot { get; set; } = true;
    public string PreferredHotspotHostId { get; set; } = "";
    public string PreferredHotspotHostName { get; set; } = "";
    public string PreferredHotspotBtMac { get; set; } = "";
    public string SelectedFileTargetDeviceId { get; set; } = ""; // "" = Auto/Active | "ALL" | specific deviceId

    // Two-way synced Appearance settings (PC <-> Phone + Windows OS Light/Dark sync)
    public string ThemeId { get; set; } = "system";        // system | daylight_paper | obsidian_lime | nordic_slate | graphite_mono
    public string FontId { get; set; } = "clean_sans";     // clean_sans | system | jakarta | mono
    public string AccentHex { get; set; } = "";            // optional custom hex override, e.g. "#22A847"
    public long AppearanceRevision { get; set; } = 0;

    // Two-way synced Module Sub-Settings revision (Clipboard, Mic DSP/Mode/Codec, Tailscale, Shared File defaults)
    public long SettingsSyncRevision { get; set; } = 0;
    public bool TailscaleEnabled { get; set; } = true;
    public string MicCodec { get; set; } = "OPUS";         // OPUS | PCM16
    public string DefaultPhoneToPcMode { get; set; } = "ASK"; // ASK | FLOATING_CARD | SAVE_DEFAULT | SAVE_AS | COPY_CLIPBOARD | OPEN_DIRECT

    // Section 1: Mic Settings (100% BrokenMic parity)
    public CaptureMode CaptureMode { get; set; } = CaptureMode.AutoOnDemand;
    public string PreferredRenderDeviceId { get; set; } = "";
    public string PreferredCaptureDeviceId { get; set; } = "";
    public string PrimaryPhoneDeviceId { get; set; } = "";
    public string PrimaryPhoneName { get; set; } = "";
    public float InputGain { get; set; } = 1.0f;
    public bool EnableNoiseSuppression { get; set; } = false;
    public bool EnableHighPassFilter { get; set; } = false;
    public bool EnableNoiseGate { get; set; } = false;
    public float NoiseGateThresholdDb { get; set; } = -48f;
    public int OnDemandGraceMs { get; set; } = 1500;
    public bool EnableFloatingHud { get; set; } = true;
    public double? HudLeft { get; set; } = null;
    public double? HudTop { get; set; } = null;
    public double? DropDockTop { get; set; } = null;

    // Section 2: Clipboard Settings
    public bool ClipSyncImages { get; set; } = true;
    public bool ClipIgnoreSensitive { get; set; } = true;
    public int ClipMaxImageMb { get; set; } = 15;
    public bool ClipCompressOnBluetooth { get; set; } = true;
    public bool ClipShowSyncBanner { get; set; } = false;

    // Section 3: File Transfer Settings
    public string DefaultPcSaveFolder { get; set; } = "";
    public bool EnableFloatingDropCard { get; set; } = true;
    public int StagingAutoCleanHours { get; set; } = 24;
    public bool EnableEdgeDropPortal { get; set; } = true;
    public bool EdgePortalRightSide { get; set; } = true;
    public bool EnableContextMenuIntegration { get; set; } = true;
    public bool AutoCopyTempDropsToClipboard { get; set; } = false;

    // Connectivity & System Settings
    public int UdpPort { get; set; } = ProtocolConstants.DefaultUdpPort;
    public int TcpPort { get; set; } = ProtocolConstants.DefaultTcpPort;
    public int WakePort { get; set; } = ProtocolConstants.DefaultWakePort;
    public int FilePort { get; set; } = ProtocolConstants.DefaultFilePort;
    public List<string> LastKnownPhoneIps { get; set; } = new();
    public bool EnableBleBeacon { get; set; } = true;
    public bool EnableBluetoothRfcomm { get; set; } = true;
    public bool EnableUsbAdbBridge { get; set; } = true;
    public bool EnableLanDiscovery { get; set; } = true;
    public bool DockNearTray { get; set; } = false;
    public bool CloseToTray { get; set; } = true;
    public double? WindowLeft { get; set; } = null;
    public double? WindowTop { get; set; } = null;
    public double? WindowWidth { get; set; } = null;
    public double? WindowHeight { get; set; } = null;
    public bool WindowMaximized { get; set; } = false;
    public bool StartWithWindows { get; set; } = true;
    public bool AutoStartInitialized { get; set; } = false;
    public bool StartMenuShortcutInitialized { get; set; } = false;
    public bool StartMinimizedToTray { get; set; } = false;

    [System.Text.Json.Serialization.JsonIgnore]
    public bool DisablePersistence { get; set; } = false;

    /// <summary>
    /// True when running from the self-contained Portable archive (marker file <c>portable.mode</c> next to the executable).
    /// Portable mode stores settings/staging locally in <c>./Data</c> and avoids automatic Registry/Start Menu modifications.
    /// </summary>
    public static bool IsPortableMode =>
        File.Exists(Path.Combine(AppContext.BaseDirectory, "portable.mode"));

    public static string ConfigPath => IsPortableMode
        ? Path.Combine(AppContext.BaseDirectory, "Data", "config.json")
        : Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
            "BrokenPhone",
            "config.json");

    public static string StagingRootPath => IsPortableMode
        ? Path.Combine(AppContext.BaseDirectory, "Data", "Staging")
        : Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "BrokenPhone",
            "Staging");

    public string GetEffectiveDefaultPcSaveFolder()
    {
        if (!string.IsNullOrWhiteSpace(DefaultPcSaveFolder))
            return DefaultPcSaveFolder;
        return Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments),
            "BrokenPhone");
    }

    public static AppConfig Load()
    {
        try
        {
            if (File.Exists(ConfigPath))
            {
                var json = File.ReadAllText(ConfigPath);
                var cfg = JsonSerializer.Deserialize<AppConfig>(json, SerializerOptions);
                if (cfg != null)
                {
                    bool changed = false;
                    if (cfg.HudLeft.HasValue && (double.IsNaN(cfg.HudLeft.Value) || double.IsInfinity(cfg.HudLeft.Value)))
                    {
                        cfg.HudLeft = null;
                        changed = true;
                    }
                    if (cfg.HudTop.HasValue && (double.IsNaN(cfg.HudTop.Value) || double.IsInfinity(cfg.HudTop.Value)))
                    {
                        cfg.HudTop = null;
                        changed = true;
                    }
                    if (cfg.DropDockTop.HasValue && (double.IsNaN(cfg.DropDockTop.Value) || double.IsInfinity(cfg.DropDockTop.Value)))
                    {
                        cfg.DropDockTop = null;
                        changed = true;
                    }
                    if (cfg.WindowLeft.HasValue && (double.IsNaN(cfg.WindowLeft.Value) || double.IsInfinity(cfg.WindowLeft.Value)))
                    {
                        cfg.WindowLeft = null;
                        changed = true;
                    }
                    if (cfg.WindowTop.HasValue && (double.IsNaN(cfg.WindowTop.Value) || double.IsInfinity(cfg.WindowTop.Value)))
                    {
                        cfg.WindowTop = null;
                        changed = true;
                    }
                    if (cfg.WindowWidth.HasValue && (double.IsNaN(cfg.WindowWidth.Value) || double.IsInfinity(cfg.WindowWidth.Value) || cfg.WindowWidth.Value < 400))
                    {
                        cfg.WindowWidth = null;
                        changed = true;
                    }
                    if (cfg.WindowHeight.HasValue && (double.IsNaN(cfg.WindowHeight.Value) || double.IsInfinity(cfg.WindowHeight.Value) || cfg.WindowHeight.Value < 360))
                    {
                        cfg.WindowHeight = null;
                        changed = true;
                    }
                    if (string.IsNullOrWhiteSpace(cfg.MicCodec))
                    {
                        cfg.MicCodec = "OPUS";
                        changed = true;
                    }
                    if (string.IsNullOrWhiteSpace(cfg.DefaultPhoneToPcMode))
                    {
                        cfg.DefaultPhoneToPcMode = "ASK";
                        changed = true;
                    }
                    if (string.IsNullOrWhiteSpace(cfg.PcId))
                    {
                        cfg.PcId = Guid.NewGuid().ToString("N")[..12];
                        changed = true;
                    }
                    if (float.IsNaN(cfg.InputGain) || float.IsInfinity(cfg.InputGain) || cfg.InputGain < 0.2f || cfg.InputGain > 4.0f)
                    {
                        cfg.InputGain = float.IsNaN(cfg.InputGain) || float.IsInfinity(cfg.InputGain)
                            ? 1.0f
                            : Math.Clamp(cfg.InputGain, 0.2f, 4.0f);
                        changed = true;
                    }
                    if (cfg.ClipMaxImageMb < 1 || cfg.ClipMaxImageMb > 50)
                    {
                        cfg.ClipMaxImageMb = Math.Clamp(cfg.ClipMaxImageMb, 1, 50);
                        changed = true;
                    }
                    if (cfg.StagingAutoCleanHours < 1 || cfg.StagingAutoCleanHours > 720)
                    {
                        cfg.StagingAutoCleanHours = Math.Clamp(cfg.StagingAutoCleanHours, 1, 720);
                        changed = true;
                    }
                    if (string.IsNullOrWhiteSpace(cfg.DefaultPcSaveFolder))
                    {
                        cfg.DefaultPcSaveFolder = Path.Combine(
                            Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments),
                            "BrokenPhone");
                        changed = true;
                    }
                    if (string.IsNullOrWhiteSpace(cfg.ThemeId))
                    {
                        cfg.ThemeId = "system";
                        changed = true;
                    }
                    if (string.IsNullOrWhiteSpace(cfg.FontId))
                    {
                        cfg.FontId = "clean_sans";
                        changed = true;
                    }
                    if (cfg.FilePort <= 0)
                    {
                        cfg.FilePort = ProtocolConstants.DefaultFilePort;
                        changed = true;
                    }
                    if (!cfg.AutoStartInitialized)
                    {
                        cfg.StartWithWindows = !IsPortableMode;
                        cfg.AutoStartInitialized = true;
                        changed = true;
                    }
                    if (!cfg.DirectionalCapsInitialized)
                    {
                        cfg.RecvMic = cfg.MicEnabled;
                        cfg.SendClipboard = cfg.ClipboardEnabled;
                        cfg.RecvClipboard = cfg.ClipboardEnabled;
                        cfg.SendFiles = cfg.FilesEnabled;
                        cfg.RecvFiles = cfg.FilesEnabled;
                        cfg.RecvHotspot = true;
                        cfg.DirectionalCapsInitialized = true;
                        changed = true;
                    }
                    if (changed) cfg.Save();
                    return cfg;
                }
            }
        }
        catch { }

        var fresh = new AppConfig
        {
            DefaultPcSaveFolder = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments),
                "BrokenPhone"),
            StartWithWindows = !IsPortableMode,
            AutoStartInitialized = true,
            DirectionalCapsInitialized = true,
            EnableContextMenuIntegration = !IsPortableMode
        };
        fresh.Save();
        return fresh;
    }

    public void Save()
    {
        if (DisablePersistence) return;
        lock (SaveLock)
        {
            try
            {
                // Sanitize any accidental NaN/Infinity before serialization
                if (HudLeft.HasValue && (double.IsNaN(HudLeft.Value) || double.IsInfinity(HudLeft.Value))) HudLeft = null;
                if (HudTop.HasValue && (double.IsNaN(HudTop.Value) || double.IsInfinity(HudTop.Value))) HudTop = null;
                if (DropDockTop.HasValue && (double.IsNaN(DropDockTop.Value) || double.IsInfinity(DropDockTop.Value))) DropDockTop = null;
                if (WindowLeft.HasValue && (double.IsNaN(WindowLeft.Value) || double.IsInfinity(WindowLeft.Value))) WindowLeft = null;
                if (WindowTop.HasValue && (double.IsNaN(WindowTop.Value) || double.IsInfinity(WindowTop.Value))) WindowTop = null;
                if (WindowWidth.HasValue && (double.IsNaN(WindowWidth.Value) || double.IsInfinity(WindowWidth.Value))) WindowWidth = null;
                if (WindowHeight.HasValue && (double.IsNaN(WindowHeight.Value) || double.IsInfinity(WindowHeight.Value))) WindowHeight = null;
                if (float.IsNaN(InputGain) || float.IsInfinity(InputGain)) InputGain = 1.0f;
                if (float.IsNaN(NoiseGateThresholdDb) || float.IsInfinity(NoiseGateThresholdDb)) NoiseGateThresholdDb = -48f;

                var dir = Path.GetDirectoryName(ConfigPath);
                if (!string.IsNullOrEmpty(dir))
                    Directory.CreateDirectory(dir);
                var json = JsonSerializer.Serialize(this, SerializerOptions);
                var tmpPath = ConfigPath + ".tmp";
                File.WriteAllText(tmpPath, json);
                File.Move(tmpPath, ConfigPath, overwrite: true);
            }
            catch (Exception ex)
            {
                try
                {
                    File.AppendAllText(
                        Path.Combine(Path.GetTempPath(), "brokenphone_config_err.txt"),
                        $"[{DateTime.Now:O}] AppConfig.Save failed: {ex}\n");
                }
                catch { }
            }
        }
    }
}
