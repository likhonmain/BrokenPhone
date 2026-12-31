using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using BrokenPhone.Core.Audio;
using BrokenPhone.Core.Config;
using BrokenPhone.Core.Protocol;

namespace BrokenPhone.Core.Transports;

/// <summary>
/// Central BrokenPhone PC engine:
/// - Coordinates UDP (LAN + Tailscale), TCP (USB ADB), Bluetooth RFCOMM, and BLE Proximity Beacon
/// - Monitors Windows capture sessions (WasapiMicMonitor) for On-Demand mic activation
/// - Arbitrates multiple phones cleanly (First-Connected Wins + Preferred Primary + 1-Click Switch)
/// - Seamlessly promotes/switches transports for the same phone (USB > LAN > Tailscale > BT)
/// - Runs 20 ms precision audio decode/DSP/render pump with stall detection and real RTT metrics
/// </summary>
public sealed class TransportOrchestrator : IDisposable
{
    private sealed class PeerRecord
    {
        public string DeviceId { get; init; } = "";
        public string DeviceName { get; set; } = "Android Phone";
        public string DeviceType { get; set; } = "PHONE"; // PHONE | TABLET | PC
        public TransportKind Transport { get; set; }
        public CodecKind Codec { get; set; } = CodecKind.Opus;
        public System.Net.IPEndPoint? UdpEndPoint { get; set; }
        public StreamPeerSession? StreamSession { get; set; }
        public StreamPeerSession? DataStreamSession { get; set; }
        public StreamPeerSession? FileStreamSession { get; set; }
        public PeerCapabilitiesPayload Capabilities { get; set; } = new();
        public bool SupportsV3Mesh { get; set; }
        public bool HotspotActive { get; set; }
        public string BtMac { get; set; } = "";
        public int MeshPort { get; set; } = ProtocolConstants.DefaultMeshTcpPort;
        public bool IsYielded { get; set; }
        public string YieldedBy { get; set; } = "";
        public bool IsPhoneMuted { get; set; }
        public int BatteryPct { get; set; } = -1;
        public long EncodeUs { get; set; }
        public double RttMs { get; set; }
        public DateTime LastSeenUtc { get; set; } = DateTime.UtcNow;
        public DateTime LastAudioPacketUtc { get; set; } = DateTime.MinValue;
        public bool LastSentCaptureState { get; set; }
        public string LastSentRole { get; set; } = "";
        public string ReportedState { get; set; } = "IDLE";
        public DateTime LastCaptureCmdSentUtc { get; set; } = DateTime.MinValue;
        public DateTime ConnectedUtc { get; init; } = DateTime.UtcNow;
    }

    private readonly object _stateLock = new();
    private readonly ConcurrentDictionary<string, PeerRecord> _peers = new();
    private readonly ConcurrentDictionary<string, System.Net.IPEndPoint> _lastKnownUdpEndpoints = new();
    private readonly UdpAudioServer _udp = new();
    private readonly TcpAudioServer _tcp = new();
    private readonly TcpAudioServer _fileTcp = new() { EnableAutoAdbReverse = false };
    private readonly BluetoothRfcommServer _bt = new();
    private readonly BleBeaconPublisher _ble = new();

    private CancellationTokenSource? _cts;
    private Task? _audioPumpTask;
    private Task? _maintenanceTask;
    private string? _activeDeviceId;
    private string? _manualActiveDeviceId;
    private bool _pcMicRequested;
    private string _activeWindowsApp = "";
    private bool _masterEnabled;
    private bool _pcMuted;
    private DateTime _captureRequestedSinceUtc = DateTime.MinValue;
    private DateTime _lastWakePokeUtc = DateTime.MinValue;
    private DateTime _lastIdleWakePokeUtc = DateTime.MinValue;
    private DateTime _lastNetworkRefreshUtc = DateTime.MinValue;
    private int _networkChangeNonce;
    private bool _networkEventsSubscribed;
    private bool _stallReported;
    private string _lastError = "";
    private int _txSeq;

    public AppConfig Config { get; }
    public AudioPipeline Pipeline { get; } = new();
    public WasapiAudioOutput AudioOutput { get; } = new();
    public WasapiMicMonitor MicMonitor { get; } = new();

    public string CurrentLanIp { get; private set; } = "";
    public string CurrentLanMac { get; private set; } = "";
    public string CurrentTailscaleIp { get; private set; } = "";
    public string CurrentBtMac { get; private set; } = "";

    public bool MasterEnabled => _masterEnabled;
    public bool PcMuted => _pcMuted;
    public bool BleAdvertising => _ble.IsAdvertising;
    public string BleStatus => _ble.StatusMessage;
    public bool BtServerRunning => _bt.IsRunning;
    public string BtStatus => _bt.StatusMessage;

    public event Action<LiveTelemetrySnapshot>? TelemetryUpdated;
    public event Action<string, string>? AlertRaised; // (title, message)
    public event Action<string, BmicPacket>? ClipboardPacketReceived; // (deviceId, packet)
    public event Action<string, BmicPacket>? FilePacketReceived; // (deviceId, packet)
    public event Action<FeatureSyncPayload>? FeatureStateChanged;
    public event Action<AppearanceSyncPayload>? AppearanceChanged;
    public event Action<SettingsSyncPayload>? SettingsSynced;
    public event Action<string, HotspotStatusPayload>? HotspotStatusReceived; // (deviceId, status)
    public event Action<PeerCapabilitiesPayload>? PeerCapabilitiesUpdated;

    public TransportOrchestrator(AppConfig config)
    {
        Config = config;
        _masterEnabled = config.MasterEnabled;
        ApplyDspConfig();

        _udp.PacketReceived += OnUdpPacket;
        _udp.BuildDiscoveryReply = BuildDiscoveryReply;
        _udp.BuildDiscoveryReplyForEndpoint = BuildDiscoveryReplyForEndpoint;
        _tcp.PacketReceived += OnStreamPacket;
        _tcp.PeerDisconnected += OnStreamDisconnected;
        _fileTcp.PacketReceived += OnStreamPacket;
        _fileTcp.PeerDisconnected += OnStreamDisconnected;
        _bt.PacketReceived += OnStreamPacket;
        _bt.PeerDisconnected += OnStreamDisconnected;
        MicMonitor.MicUsageChanged += OnWindowsMicUsageChanged;
    }

    public async Task StartAsync(bool headless = false)
    {
        Stop();
        RefreshNetworkInfo();
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;

        _tcp.EnableAutoAdbReverse = Config.EnableUsbAdbBridge;
        _tcp.ExtraAdbReversePorts = Config.FilePort > 0 ? new[] { Config.FilePort } : Array.Empty<int>();
        _udp.Start(Config.UdpPort, Config.EnableLanDiscovery ? ProtocolConstants.DefaultDiscoveryPort : 0);
        _tcp.Start(Config.TcpPort);
        if (Config.FilePort > 0)
        {
            try { _fileTcp.Start(Config.FilePort); } catch { }
        }

        if (Config.EnableBluetoothRfcomm)
            await _bt.StartAsync().ConfigureAwait(false);

        if (!headless)
        {
            // Always auto-resolve the virtual mic loopback pair so stale v1.0.x saved IDs
            // (e.g. CABLE In 16ch or AudioRelay Virtual Speakers) can never break input routing.
            AudioOutput.Start(null);
            MicMonitor.GracePeriodMs = Config.OnDemandGraceMs;
            MicMonitor.Start(null);
        }

        UpdateBleBeacon();
        SubscribeNetworkEvents();

        _audioPumpTask = Task.Run(() => AudioPumpLoop(ct), ct);
        _maintenanceTask = Task.Run(() => MaintenanceLoop(ct), ct);
        if (_masterEnabled && _peers.IsEmpty)
        {
            _lastIdleWakePokeUtc = DateTime.UtcNow;
            _ = WakeKnownPhonesAsync(ct);
        }
        EmitTelemetry();
    }

    public void Stop()
    {
        UnsubscribeNetworkEvents();
        BroadcastGoodbye("PC_SHUTDOWN");
        try { _cts?.Cancel(); } catch { }
        try { _audioPumpTask?.Wait(500); } catch { }
        try { _maintenanceTask?.Wait(500); } catch { }

        _ble.Stop();
        _bt.Stop();
        _fileTcp.Stop();
        _tcp.Stop();
        _udp.Stop();
        MicMonitor.Stop();
        AudioOutput.Stop();

        _peers.Clear();
        lock (_stateLock)
        {
            _activeDeviceId = null;
            _manualActiveDeviceId = null;
            _stallReported = false;
            _lastError = "";
        }
        _cts?.Dispose();
        _cts = null;
    }

    public void SetMasterEnabled(bool enabled)
    {
        lock (_stateLock)
        {
            if (_masterEnabled == enabled) return;
            _masterEnabled = enabled;
            Config.MasterEnabled = enabled;
            Config.Save();
        }

        if (!enabled)
        {
            BroadcastGoodbye("PC_MASTER_OFF");
            _ble.Stop();
            Pipeline.Reset();
            _peers.Clear();
            lock (_stateLock)
            {
                _activeDeviceId = null;
                _manualActiveDeviceId = null;
                _stallReported = false;
                _lastError = "";
            }
        }
        else
        {
            RefreshNetworkInfo();
            UpdateBleBeacon();
            if (_peers.IsEmpty)
            {
                _lastIdleWakePokeUtc = DateTime.UtcNow;
                _ = WakeKnownPhonesAsync(_cts?.Token ?? CancellationToken.None);
            }
        }
        EmitTelemetry();
    }

    public void SetPcMuted(bool muted)
    {
        _pcMuted = muted;
        Pipeline.Muted = muted;
        EmitTelemetry();
    }

    public FeatureSyncPayload GetCurrentFeatures() => new()
    {
        MicEnabled = Config.MicEnabled,
        ClipboardEnabled = Config.ClipboardEnabled,
        FilesEnabled = Config.FilesEnabled,
        Revision = Config.FeatureSyncRevision,
        Sender = "PC"
    };

    public PeerCapabilitiesPayload GetLocalCapabilities() => new()
    {
        DeviceId = Config.PcId,
        DeviceName = Environment.MachineName,
        DeviceType = "PC",
        SendMic = false,
        RecvMic = Config.RecvMic,
        SendClipboard = Config.SendClipboard,
        RecvClipboard = Config.RecvClipboard,
        SendFiles = Config.SendFiles,
        RecvFiles = Config.RecvFiles,
        ShareHotspot = false,
        RecvHotspot = Config.RecvHotspot,
        HotspotActive = false,
        BtMac = CurrentBtMac,
        MeshPort = Config.TcpPort,
        Revision = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
    };

    /// <summary>
    /// Updates THIS PC's directional Send / Receive permissions locally (never overwrites other devices' toggles)
    /// and advertises updated read-only capabilities to all connected mesh peers via PEER_CAPS.
    /// </summary>
    public void SetDirectionalPermissions(
        bool? sendClipboard = null,
        bool? recvClipboard = null,
        bool? sendFiles = null,
        bool? recvFiles = null,
        bool? recvMic = null,
        bool? recvHotspot = null)
    {
        PeerCapabilitiesPayload caps;
        bool micChanged;
        lock (_stateLock)
        {
            bool nextSendClip = sendClipboard ?? Config.SendClipboard;
            bool nextRecvClip = recvClipboard ?? Config.RecvClipboard;
            bool nextSendFiles = sendFiles ?? Config.SendFiles;
            bool nextRecvFiles = recvFiles ?? Config.RecvFiles;
            bool nextRecvMic = recvMic ?? Config.RecvMic;
            bool nextRecvHotspot = recvHotspot ?? Config.RecvHotspot;

            if (nextSendClip == Config.SendClipboard &&
                nextRecvClip == Config.RecvClipboard &&
                nextSendFiles == Config.SendFiles &&
                nextRecvFiles == Config.RecvFiles &&
                nextRecvMic == Config.RecvMic &&
                nextRecvHotspot == Config.RecvHotspot)
            {
                return;
            }

            micChanged = nextRecvMic != Config.RecvMic;
            Config.SendClipboard = nextSendClip;
            Config.RecvClipboard = nextRecvClip;
            Config.SendFiles = nextSendFiles;
            Config.RecvFiles = nextRecvFiles;
            Config.RecvMic = nextRecvMic;
            Config.RecvHotspot = nextRecvHotspot;
            Config.DirectionalCapsInitialized = true;

            // Keep legacy aggregate flags coherent
            Config.MicEnabled = nextRecvMic;
            Config.ClipboardEnabled = nextSendClip || nextRecvClip;
            Config.FilesEnabled = nextSendFiles || nextRecvFiles;
            Config.Save();
            caps = GetLocalCapabilities();
        }

        if (micChanged)
        {
            if (!Config.RecvMic) Pipeline.Reset();
            SyncCaptureCommandsToPeers(force: true);
            UpdateBleBeacon();
        }

        BroadcastControlPacket(BmicPacket.CreateJson(PacketType.PeerCaps, caps, NextSeq()));
        EmitTelemetry();
    }

    public AppearanceSyncPayload GetCurrentAppearance() => new()
    {
        ThemeId = Config.ThemeId,
        FontId = Config.FontId,
        AccentHex = Config.AccentHex,
        Revision = Config.AppearanceRevision,
        Sender = "PC"
    };

    public SettingsSyncPayload GetCurrentSettings() => new()
    {
        TailscaleEnabled = Config.TailscaleEnabled,
        ClipSyncImages = Config.ClipSyncImages,
        ClipIgnoreSensitive = Config.ClipIgnoreSensitive,
        ClipCompressOnBluetooth = Config.ClipCompressOnBluetooth,
        ClipMaxImageMb = Config.ClipMaxImageMb,
        MicCaptureMode = Config.CaptureMode == CaptureMode.AlwaysActive ? "ALWAYS" : "AUTO",
        MicCodec = string.IsNullOrWhiteSpace(Config.MicCodec) ? "OPUS" : Config.MicCodec,
        MicInputGain = Config.InputGain,
        MicHighPass = Config.EnableHighPassFilter,
        MicNoiseGate = Config.EnableNoiseGate,
        MicNoiseSuppression = Config.EnableNoiseSuppression,
        DefaultPhoneToPcMode = string.IsNullOrWhiteSpace(Config.DefaultPhoneToPcMode) ? "ASK" : Config.DefaultPhoneToPcMode,
        StagingAutoCleanHours = Config.StagingAutoCleanHours,
        AutoCopyTempDropsToClipboard = Config.AutoCopyTempDropsToClipboard,
        Revision = Config.SettingsSyncRevision,
        Sender = "PC"
    };

    public void UpdateSyncedSettings(
        bool? tailscaleEnabled = null,
        bool? clipSyncImages = null,
        bool? clipIgnoreSensitive = null,
        bool? clipCompressOnBluetooth = null,
        int? clipMaxImageMb = null,
        CaptureMode? micCaptureMode = null,
        string? micCodec = null,
        float? micInputGain = null,
        bool? micHighPass = null,
        bool? micNoiseGate = null,
        bool? micNoiseSuppression = null,
        string? defaultPhoneToPcMode = null,
        int? stagingAutoCleanHours = null,
        bool? autoCopyTempDropsToClipboard = null)
    {
        SettingsSyncPayload payload;
        bool captureModeChanged = false;
        bool dspChanged = false;
        bool tailscaleTurnedOff = false;
        bool tailscaleChanged = false;

        lock (_stateLock)
        {
            bool changed = false;
            if (tailscaleEnabled.HasValue && Config.TailscaleEnabled != tailscaleEnabled.Value)
            {
                tailscaleTurnedOff = Config.TailscaleEnabled && !tailscaleEnabled.Value;
                Config.TailscaleEnabled = tailscaleEnabled.Value;
                tailscaleChanged = true;
                changed = true;
            }
            if (clipSyncImages.HasValue && Config.ClipSyncImages != clipSyncImages.Value)
            {
                Config.ClipSyncImages = clipSyncImages.Value;
                changed = true;
            }
            if (clipIgnoreSensitive.HasValue && Config.ClipIgnoreSensitive != clipIgnoreSensitive.Value)
            {
                Config.ClipIgnoreSensitive = clipIgnoreSensitive.Value;
                changed = true;
            }
            if (clipCompressOnBluetooth.HasValue && Config.ClipCompressOnBluetooth != clipCompressOnBluetooth.Value)
            {
                Config.ClipCompressOnBluetooth = clipCompressOnBluetooth.Value;
                changed = true;
            }
            if (clipMaxImageMb.HasValue)
            {
                int clamped = Math.Clamp(clipMaxImageMb.Value, 1, 50);
                if (Config.ClipMaxImageMb != clamped)
                {
                    Config.ClipMaxImageMb = clamped;
                    changed = true;
                }
            }
            if (micCaptureMode.HasValue && Config.CaptureMode != micCaptureMode.Value)
            {
                Config.CaptureMode = micCaptureMode.Value;
                captureModeChanged = true;
                changed = true;
            }
            if (!string.IsNullOrWhiteSpace(micCodec))
            {
                string cleanCodec = micCodec.Trim().Equals("PCM16", StringComparison.OrdinalIgnoreCase) ? "PCM16" : "OPUS";
                if (!string.Equals(Config.MicCodec, cleanCodec, StringComparison.Ordinal))
                {
                    Config.MicCodec = cleanCodec;
                    changed = true;
                }
            }
            if (micInputGain.HasValue && !float.IsNaN(micInputGain.Value) && !float.IsInfinity(micInputGain.Value))
            {
                float clamped = Math.Clamp(micInputGain.Value, 0.2f, 4.0f);
                if (Math.Abs(Config.InputGain - clamped) > 0.005f)
                {
                    Config.InputGain = clamped;
                    dspChanged = true;
                    changed = true;
                }
            }
            if (micHighPass.HasValue && Config.EnableHighPassFilter != micHighPass.Value)
            {
                Config.EnableHighPassFilter = micHighPass.Value;
                dspChanged = true;
                changed = true;
            }
            if (micNoiseGate.HasValue && Config.EnableNoiseGate != micNoiseGate.Value)
            {
                Config.EnableNoiseGate = micNoiseGate.Value;
                dspChanged = true;
                changed = true;
            }
            if (micNoiseSuppression.HasValue && Config.EnableNoiseSuppression != micNoiseSuppression.Value)
            {
                Config.EnableNoiseSuppression = micNoiseSuppression.Value;
                dspChanged = true;
                changed = true;
            }
            if (!string.IsNullOrWhiteSpace(defaultPhoneToPcMode))
            {
                string cleanMode = defaultPhoneToPcMode.Trim().ToUpperInvariant();
                if (!string.Equals(Config.DefaultPhoneToPcMode, cleanMode, StringComparison.Ordinal))
                {
                    Config.DefaultPhoneToPcMode = cleanMode;
                    changed = true;
                }
            }
            if (stagingAutoCleanHours.HasValue)
            {
                int clamped = Math.Clamp(stagingAutoCleanHours.Value, 1, 720);
                if (Config.StagingAutoCleanHours != clamped)
                {
                    Config.StagingAutoCleanHours = clamped;
                    changed = true;
                }
            }
            if (autoCopyTempDropsToClipboard.HasValue && Config.AutoCopyTempDropsToClipboard != autoCopyTempDropsToClipboard.Value)
            {
                Config.AutoCopyTempDropsToClipboard = autoCopyTempDropsToClipboard.Value;
                changed = true;
            }

            if (!changed) return;

            long nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            Config.SettingsSyncRevision = Math.Max(nowMs, Config.SettingsSyncRevision + 1);
            Config.Save();
            payload = GetCurrentSettings();
        }

        if (dspChanged) ApplyDspConfig();
        if (captureModeChanged) SyncCaptureCommandsToPeers(force: true);
        if (tailscaleChanged || captureModeChanged) UpdateBleBeacon();

        BroadcastControlPacket(BmicPacket.CreateJson(PacketType.SettingsSync, payload, NextSeq()));
        if (tailscaleTurnedOff)
        {
            foreach (var peer in _peers.Values.Where(p => p.Transport == TransportKind.Tailscale).ToList())
            {
                _ = SendToPeerAsync(peer, BmicPacket.CreateJson(PacketType.Goodbye, new GoodbyePayload { Reason = "TAILSCALE_DISABLED" }, NextSeq()));
                RemovePeer(peer.DeviceId);
            }
        }
        SettingsSynced?.Invoke(payload);
        EmitTelemetry();
    }

    public void SetFeatureToggles(bool? mic = null, bool? clipboard = null, bool? files = null)
    {
        FeatureSyncPayload payload;
        bool micChanged;
        lock (_stateLock)
        {
            bool nextMic = mic ?? Config.MicEnabled;
            bool nextClip = clipboard ?? Config.ClipboardEnabled;
            bool nextFiles = files ?? Config.FilesEnabled;
            if (nextMic == Config.MicEnabled && nextClip == Config.ClipboardEnabled && nextFiles == Config.FilesEnabled)
                return;

            micChanged = nextMic != Config.MicEnabled;
            Config.MicEnabled = nextMic;
            Config.ClipboardEnabled = nextClip;
            Config.FilesEnabled = nextFiles;
            if (mic.HasValue) Config.RecvMic = mic.Value;
            if (clipboard.HasValue)
            {
                Config.SendClipboard = clipboard.Value;
                Config.RecvClipboard = clipboard.Value;
            }
            if (files.HasValue)
            {
                Config.SendFiles = files.Value;
                Config.RecvFiles = files.Value;
            }
            Config.DirectionalCapsInitialized = true;
            long nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            Config.FeatureSyncRevision = Math.Max(nowMs, Config.FeatureSyncRevision + 1);
            Config.Save();
            payload = GetCurrentFeatures();
        }

        if (micChanged)
        {
            if (!Config.MicEnabled) Pipeline.Reset();
            SyncCaptureCommandsToPeers(force: true);
            UpdateBleBeacon();
        }

        BroadcastControlPacket(BmicPacket.CreateJson(PacketType.FeatureSync, payload, NextSeq()));
        BroadcastV3ControlPacket(BmicPacket.CreateJson(PacketType.PeerCaps, GetLocalCapabilities(), NextSeq()));
        FeatureStateChanged?.Invoke(payload);
        EmitTelemetry();
    }

    public void SetAppearance(string themeId, string fontId, string accentHex)
    {
        AppearanceSyncPayload payload;
        lock (_stateLock)
        {
            string cleanTheme = string.IsNullOrWhiteSpace(themeId) ? "obsidian_lime" : themeId.Trim();
            string cleanFont = string.IsNullOrWhiteSpace(fontId) ? "jakarta" : fontId.Trim();
            string cleanAccent = (accentHex ?? "").Trim();
            if (string.Equals(Config.ThemeId, cleanTheme, StringComparison.Ordinal) &&
                string.Equals(Config.FontId, cleanFont, StringComparison.Ordinal) &&
                string.Equals(Config.AccentHex, cleanAccent, StringComparison.OrdinalIgnoreCase))
            {
                return;
            }

            Config.ThemeId = cleanTheme;
            Config.FontId = cleanFont;
            Config.AccentHex = cleanAccent;
            long nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            Config.AppearanceRevision = Math.Max(nowMs, Config.AppearanceRevision + 1);
            Config.Save();
            payload = GetCurrentAppearance();
        }

        BroadcastControlPacket(BmicPacket.CreateJson(PacketType.AppearanceSync, payload, NextSeq()));
        AppearanceChanged?.Invoke(payload);
    }

    public string GetPeerName(string? deviceId)
    {
        if (!string.IsNullOrWhiteSpace(deviceId) && _peers.TryGetValue(deviceId, out var p))
            return string.IsNullOrWhiteSpace(p.DeviceName) ? deviceId : p.DeviceName;
        return "Device";
    }

    public List<string> GetFileTargetDeviceIds(string? preferredDeviceId = null)
    {
        string target = string.IsNullOrWhiteSpace(preferredDeviceId)
            ? (Config.SelectedFileTargetDeviceId ?? "")
            : preferredDeviceId.Trim();

        if (string.Equals(target, "ALL", StringComparison.OrdinalIgnoreCase))
        {
            return _peers.Values
                .Where(p => p.Capabilities?.RecvFiles ?? true)
                .OrderBy(p => p.ConnectedUtc)
                .Select(p => p.DeviceId)
                .ToList();
        }

        if (!string.IsNullOrWhiteSpace(target) && _peers.TryGetValue(target, out var exact) && (exact.Capabilities?.RecvFiles ?? true))
            return new List<string> { exact.DeviceId };

        string? fallback = GetTargetDeviceId(null);
        if (fallback != null && _peers.TryGetValue(fallback, out var fp) && (fp.Capabilities?.RecvFiles ?? true))
            return new List<string> { fp.DeviceId };

        var any = _peers.Values.FirstOrDefault(p => p.Capabilities?.RecvFiles ?? true);
        return any != null ? new List<string> { any.DeviceId } : new List<string>();
    }

    public async Task<bool> BroadcastClipboardTextAsync(
        BmicPacket packet,
        string? excludeDeviceId = null,
        IReadOnlySet<string>? seenBy = null,
        string? originDeviceId = null,
        CancellationToken ct = default)
    {
        var targets = _peers.Values.Where(p =>
            (p.Capabilities?.RecvClipboard ?? true) &&
            !string.Equals(p.DeviceId, excludeDeviceId, StringComparison.Ordinal) &&
            !string.Equals(p.DeviceId, originDeviceId, StringComparison.Ordinal) &&
            (seenBy == null || !seenBy.Contains(p.DeviceId))
        ).ToList();

        if (targets.Count == 0) return false;
        var tasks = targets.Select(t => SendClipboardTextToPeerAsync(t.DeviceId, packet, ct)).ToArray();
        bool[] results = await Task.WhenAll(tasks).ConfigureAwait(false);
        return results.Any(r => r);
    }

    public async Task<bool> BroadcastClipboardReliableAsync(
        BmicPacket packet,
        string? excludeDeviceId = null,
        IReadOnlySet<string>? seenBy = null,
        string? originDeviceId = null,
        CancellationToken ct = default)
    {
        var targets = _peers.Values.Where(p =>
            (p.Capabilities?.RecvClipboard ?? true) &&
            !string.Equals(p.DeviceId, excludeDeviceId, StringComparison.Ordinal) &&
            !string.Equals(p.DeviceId, originDeviceId, StringComparison.Ordinal) &&
            (seenBy == null || !seenBy.Contains(p.DeviceId))
        ).ToList();

        if (targets.Count == 0) return false;
        var tasks = targets.Select(t => SendReliableToPeerAsync(t.DeviceId, packet, ct)).ToArray();
        bool[] results = await Task.WhenAll(tasks).ConfigureAwait(false);
        return results.Any(r => r);
    }

    public async Task<bool> SendHotspotCommandAsync(string? hostDeviceId, string action, int autoOffMinutes = 0, CancellationToken ct = default)
    {
        PeerRecord? host = null;
        if (!string.IsNullOrWhiteSpace(hostDeviceId) && _peers.TryGetValue(hostDeviceId, out var explicitPeer))
            host = explicitPeer;
        host ??= !string.IsNullOrWhiteSpace(Config.PreferredHotspotHostId) && _peers.TryGetValue(Config.PreferredHotspotHostId, out var prefPeer)
            ? prefPeer
            : null;
        host ??= _peers.Values.FirstOrDefault(p => p.Capabilities?.ShareHotspot == true);
        host ??= _peers.Values.FirstOrDefault();
        if (host == null) return false;

        var cmd = new HotspotCmdPayload
        {
            Action = string.IsNullOrWhiteSpace(action) ? "STATUS" : action.Trim().ToUpperInvariant(),
            RequesterDeviceId = Config.PcId,
            RequesterName = Environment.MachineName,
            AutoOffMinutes = autoOffMinutes
        };
        var pkt = BmicPacket.CreateJson(PacketType.HotspotCmd, cmd, NextSeq());
        if (await SendReliableToPeerAsync(host.DeviceId, pkt, ct).ConfigureAwait(false))
            return true;
        if (host.UdpEndPoint != null)
        {
            try
            {
                await _udp.SendAsync(pkt, host.UdpEndPoint).ConfigureAwait(false);
                return true;
            }
            catch { }
        }
        return false;
    }

    public string? GetPreferredHotspotBtMac(string? hostDeviceId = null)
    {
        if (!string.IsNullOrWhiteSpace(hostDeviceId) && _peers.TryGetValue(hostDeviceId, out var p) && !string.IsNullOrWhiteSpace(p.BtMac))
            return p.BtMac;
        var host = _peers.Values.FirstOrDefault(x => x.Capabilities?.ShareHotspot == true && !string.IsNullOrWhiteSpace(x.BtMac));
        if (host != null) return host.BtMac;
        return string.IsNullOrWhiteSpace(Config.PreferredHotspotBtMac) ? null : Config.PreferredHotspotBtMac;
    }

    public string? GetTargetDeviceId(string? preferredDeviceId = null)
    {
        if (!string.IsNullOrWhiteSpace(preferredDeviceId) && _peers.ContainsKey(preferredDeviceId))
            return preferredDeviceId;
        lock (_stateLock)
        {
            if (_activeDeviceId != null && _peers.ContainsKey(_activeDeviceId))
                return _activeDeviceId;
        }
        if (!string.IsNullOrWhiteSpace(Config.PrimaryPhoneDeviceId) && _peers.ContainsKey(Config.PrimaryPhoneDeviceId))
            return Config.PrimaryPhoneDeviceId;
        return _peers.Keys.FirstOrDefault();
    }

    public TransportKind GetPeerTransport(string? deviceId = null)
    {
        string? id = GetTargetDeviceId(deviceId);
        if (id != null && _peers.TryGetValue(id, out var p))
            return p.Transport;
        return TransportKind.None;
    }

    public async Task<bool> SendReliableToPeerAsync(string? deviceId, BmicPacket packet, CancellationToken ct = default)
    {
        string? id = GetTargetDeviceId(deviceId);
        if (id == null || !_peers.TryGetValue(id, out var peer))
            return false;

        StreamPeerSession? dataSession;
        StreamPeerSession? primarySession;
        lock (_stateLock)
        {
            dataSession = peer.DataStreamSession;
            primarySession = peer.StreamSession;
        }

        if (dataSession != null && !dataSession.IsBroken)
        {
            if (await dataSession.SendAsync(packet, ct).ConfigureAwait(false))
                return true;
            ClearBrokenCompanionSession(peer, dataSession, isFileLane: false);
        }

        if (primarySession != null && !ReferenceEquals(primarySession, dataSession) && !primarySession.IsBroken)
        {
            if (await primarySession.SendAsync(packet, ct).ConfigureAwait(false))
                return true;
        }
        return false;
    }

    /// <summary>
    /// Dual-lane instant delivery for clipboard text:
    /// - Sends on the reliable TCP/BT Data lane when available AND simultaneously sends a single-datagram
    ///   fast copy over the warm UDP primary link when payload &lt;= 1150 bytes (deduplicated by clipId/SHA-256).
    /// - If TCP Data lane is momentarily rebuilding for a large clip (&gt;1150 bytes), pings the phone to
    ///   re-establish DATA lane and waits briefly instead of dropping the clip.
    /// </summary>
    public async Task<bool> SendClipboardTextToPeerAsync(string? deviceId, BmicPacket packet, CancellationToken ct = default)
    {
        string? id = GetTargetDeviceId(deviceId);
        if (id == null || !_peers.TryGetValue(id, out var peer))
            return false;

        bool sentUdp = false;
        var udpEp = peer.UdpEndPoint;
        if (udpEp != null && packet.Payload.Length <= 1150)
        {
            try
            {
                await _udp.SendAsync(packet, udpEp).ConfigureAwait(false);
                sentUdp = true;
            }
            catch { }
        }

        bool sentReliable = await SendReliableToPeerAsync(id, packet, ct).ConfigureAwait(false);
        if (sentReliable || sentUdp)
        {
            if (!sentReliable && udpEp != null)
                SendLaneStatusPing(peer);
            return true;
        }

        // Large text clip (>1150B) while DATA lane is momentarily absent: nudge phone to reconnect DATA lane
        if (udpEp != null && await EnsureFileOrDataLaneInternalAsync(peer, requireFileLane: false, TimeSpan.FromSeconds(2.5), ct).ConfigureAwait(false))
        {
            return await SendReliableToPeerAsync(id, packet, ct).ConfigureAwait(false);
        }
        return false;
    }

    /// <summary>
    /// Ensures a TCP FILE or DATA lane (or USB/BT stream) is attached before starting a file transfer.
    /// Returns immediately when ready; if UDP is live but TCP lanes dropped during a Wi-Fi nap, sends an
    /// urgent PING carrying HasDataLane/HasFileLane=0 so Android dials TCP immediately within ~100-400ms.
    /// </summary>
    public async Task<bool> EnsureFileLaneReadyAsync(string? deviceId, TimeSpan timeout, CancellationToken ct = default)
    {
        string? id = GetTargetDeviceId(deviceId);
        if (id == null || !_peers.TryGetValue(id, out var peer))
            return false;

        return await EnsureFileOrDataLaneInternalAsync(peer, requireFileLane: true, timeout, ct).ConfigureAwait(false);
    }

    private async Task<bool> EnsureFileOrDataLaneInternalAsync(PeerRecord peer, bool requireFileLane, TimeSpan timeout, CancellationToken ct)
    {
        bool HasUsableLane()
        {
            lock (_stateLock)
            {
                if (requireFileLane && peer.FileStreamSession != null && !peer.FileStreamSession.IsBroken) return true;
                if (peer.DataStreamSession != null && !peer.DataStreamSession.IsBroken) return true;
                if (peer.StreamSession != null && !peer.StreamSession.IsBroken) return true;
                return false;
            }
        }

        if (HasUsableLane()) return true;
        if (peer.UdpEndPoint == null) return false;

        SendLaneStatusPing(peer);
        var deadline = DateTime.UtcNow + timeout;
        int polls = 0;
        while (DateTime.UtcNow < deadline && !ct.IsCancellationRequested)
        {
            if (!_peers.ContainsKey(peer.DeviceId)) return false;
            if (HasUsableLane()) return true;
            polls++;
            if (polls == 12) // ~600ms retry poke
                SendLaneStatusPing(peer);
            try { await Task.Delay(50, ct).ConfigureAwait(false); }
            catch (OperationCanceledException) { return false; }
        }
        return HasUsableLane();
    }

    private static bool CanPeerProvideMic(PeerRecord peer) => peer.Capabilities?.SendMic ?? true;

    private void SendLaneStatusPing(PeerRecord peer)
    {
        long nowUs = Stopwatch.GetTimestamp() * 1_000_000L / Stopwatch.Frequency;
        bool wantCap = ShouldCaptureBeActive();
        bool isActive;
        bool hasData;
        bool hasFile;
        lock (_stateLock)
        {
            isActive = peer.DeviceId == _activeDeviceId;
            hasData = (peer.DataStreamSession != null && !peer.DataStreamSession.IsBroken)
                   || (peer.StreamSession != null && !peer.StreamSession.IsBroken);
            hasFile = (peer.FileStreamSession != null && !peer.FileStreamSession.IsBroken)
                   || (peer.StreamSession != null && !peer.StreamSession.IsBroken);
        }
        var flags = PacketFlags.LanesReported;
        if (isActive && CanPeerProvideMic(peer)) flags |= PacketFlags.RoleActive;
        if (isActive && wantCap && CanPeerProvideMic(peer)) flags |= PacketFlags.PcWantCapture;
        if (hasData) flags |= PacketFlags.HasDataLane;
        if (hasFile) flags |= PacketFlags.HasFileLane;
        var ping = BmicPacket.CreatePing(nowUs, NextSeq(), flags);
        _ = SendToPeerAsync(peer, ping);
    }

    private void ClearBrokenCompanionSession(PeerRecord peer, StreamPeerSession broken, bool isFileLane)
    {
        bool cleared = false;
        lock (_stateLock)
        {
            if (isFileLane && ReferenceEquals(peer.FileStreamSession, broken))
            {
                peer.FileStreamSession = null;
                cleared = true;
            }
            else if (!isFileLane && ReferenceEquals(peer.DataStreamSession, broken))
            {
                peer.DataStreamSession = null;
                cleared = true;
            }
        }
        if (cleared)
        {
            try { broken.Dispose(); } catch { }
            if (peer.UdpEndPoint != null) SendLaneStatusPing(peer);
            EmitTelemetry();
        }
    }

    public async Task<bool> SendFilePacketAsync(string? deviceId, BmicPacket packet, CancellationToken ct = default)
    {
        string? id = GetTargetDeviceId(deviceId);
        if (id == null || !_peers.TryGetValue(id, out var peer))
            return false;

        StreamPeerSession? fileSession;
        lock (_stateLock)
        {
            fileSession = peer.FileStreamSession;
        }

        if (fileSession != null && !fileSession.IsBroken)
        {
            if (await fileSession.SendAsync(packet, ct).ConfigureAwait(false))
                return true;
            ClearBrokenCompanionSession(peer, fileSession, isFileLane: true);
        }

        return await SendReliableToPeerAsync(id, packet, ct).ConfigureAwait(false);
    }

    private void BroadcastV3ControlPacket(BmicPacket pkt)
    {
        foreach (var peer in _peers.Values)
        {
            if (!peer.SupportsV3Mesh) continue;
            if (peer.DataStreamSession != null)
                _ = peer.DataStreamSession.SendAsync(pkt);
            else
                _ = SendToPeerAsync(peer, pkt);
        }
    }

    private void BroadcastControlPacket(BmicPacket pkt)
    {
        foreach (var peer in _peers.Values)
        {
            if (peer.DataStreamSession != null)
                _ = peer.DataStreamSession.SendAsync(pkt);
            else
                _ = SendToPeerAsync(peer, pkt);
        }
    }

    private void ReconcileRemoteFeatures(FeatureSyncPayload? incoming)
    {
        if (incoming == null) return;
        FeatureSyncPayload? applied = null;
        lock (_stateLock)
        {
            if (incoming.Revision > Config.FeatureSyncRevision)
            {
                bool micChanged = Config.MicEnabled != incoming.MicEnabled;
                Config.MicEnabled = incoming.MicEnabled;
                Config.ClipboardEnabled = incoming.ClipboardEnabled;
                Config.FilesEnabled = incoming.FilesEnabled;
                Config.RecvMic = incoming.MicEnabled;
                Config.SendClipboard = incoming.ClipboardEnabled;
                Config.RecvClipboard = incoming.ClipboardEnabled;
                Config.SendFiles = incoming.FilesEnabled;
                Config.RecvFiles = incoming.FilesEnabled;
                Config.DirectionalCapsInitialized = true;
                Config.FeatureSyncRevision = incoming.Revision;
                Config.Save();
                applied = GetCurrentFeatures();
                if (micChanged && !Config.MicEnabled) Pipeline.Reset();
            }
        }
        if (applied != null)
        {
            SyncCaptureCommandsToPeers(force: true);
            UpdateBleBeacon();
            FeatureStateChanged?.Invoke(applied);
            EmitTelemetry();
        }
    }

    private void ReconcileRemoteAppearance(AppearanceSyncPayload? incoming)
    {
        if (incoming == null) return;
        AppearanceSyncPayload? applied = null;
        lock (_stateLock)
        {
            if (incoming.Revision > Config.AppearanceRevision && !string.IsNullOrWhiteSpace(incoming.ThemeId))
            {
                Config.ThemeId = incoming.ThemeId.Trim();
                Config.FontId = string.IsNullOrWhiteSpace(incoming.FontId) ? Config.FontId : incoming.FontId.Trim();
                Config.AccentHex = (incoming.AccentHex ?? "").Trim();
                Config.AppearanceRevision = incoming.Revision;
                Config.Save();
                applied = GetCurrentAppearance();
            }
        }
        if (applied != null)
        {
            AppearanceChanged?.Invoke(applied);
        }
    }

    private void ReconcileRemoteSettings(SettingsSyncPayload? incoming)
    {
        if (incoming == null) return;
        SettingsSyncPayload? applied = null;
        bool captureChanged = false;
        bool tailscaleTurnedOff = false;

        lock (_stateLock)
        {
            if (incoming.Revision > Config.SettingsSyncRevision)
            {
                tailscaleTurnedOff = Config.TailscaleEnabled && !incoming.TailscaleEnabled;
                Config.TailscaleEnabled = incoming.TailscaleEnabled;
                Config.ClipSyncImages = incoming.ClipSyncImages;
                Config.ClipIgnoreSensitive = incoming.ClipIgnoreSensitive;
                Config.ClipCompressOnBluetooth = incoming.ClipCompressOnBluetooth;
                Config.ClipMaxImageMb = Math.Clamp(incoming.ClipMaxImageMb, 1, 50);

                var nextMode = string.Equals(incoming.MicCaptureMode, "ALWAYS", StringComparison.OrdinalIgnoreCase)
                    ? CaptureMode.AlwaysActive
                    : CaptureMode.AutoOnDemand;
                captureChanged = Config.CaptureMode != nextMode;
                Config.CaptureMode = nextMode;

                Config.MicCodec = string.Equals(incoming.MicCodec, "PCM16", StringComparison.OrdinalIgnoreCase)
                    ? "PCM16"
                    : "OPUS";
                if (!float.IsNaN(incoming.MicInputGain) && !float.IsInfinity(incoming.MicInputGain))
                    Config.InputGain = Math.Clamp(incoming.MicInputGain, 0.2f, 4.0f);
                Config.EnableHighPassFilter = incoming.MicHighPass;
                Config.EnableNoiseGate = incoming.MicNoiseGate;
                Config.EnableNoiseSuppression = incoming.MicNoiseSuppression;
                if (!string.IsNullOrWhiteSpace(incoming.DefaultPhoneToPcMode))
                    Config.DefaultPhoneToPcMode = incoming.DefaultPhoneToPcMode.Trim().ToUpperInvariant();
                if (incoming.StagingAutoCleanHours >= 1)
                    Config.StagingAutoCleanHours = Math.Clamp(incoming.StagingAutoCleanHours, 1, 720);
                Config.AutoCopyTempDropsToClipboard = incoming.AutoCopyTempDropsToClipboard;

                Config.SettingsSyncRevision = incoming.Revision;
                Config.Save();
                applied = GetCurrentSettings();
            }
        }

        if (applied != null)
        {
            ApplyDspConfig();
            if (captureChanged) SyncCaptureCommandsToPeers(force: true);
            UpdateBleBeacon();
            if (tailscaleTurnedOff)
            {
                foreach (var peer in _peers.Values.Where(p => p.Transport == TransportKind.Tailscale).ToList())
                {
                    RemovePeer(peer.DeviceId);
                }
            }
            SettingsSynced?.Invoke(applied);
            EmitTelemetry();
        }
    }

    public void SetCaptureMode(CaptureMode mode)
    {
        UpdateSyncedSettings(micCaptureMode: mode);
    }

    public void ApplyDspConfig()
    {
        Pipeline.Dsp.EnableHighPass = Config.EnableHighPassFilter;
        Pipeline.Dsp.EnableNoiseSuppression = Config.EnableNoiseSuppression;
        Pipeline.Dsp.EnableNoiseGate = Config.EnableNoiseGate;
        Pipeline.Dsp.NoiseGateThresholdDb = Config.NoiseGateThresholdDb;
        Pipeline.Dsp.Gain = Config.InputGain;
    }

    public void SwitchAudioDevices(string renderId, string captureId)
    {
        Config.PreferredRenderDeviceId = renderId;
        Config.PreferredCaptureDeviceId = captureId;
        Config.Save();
        AudioOutput.Start(renderId);
        MicMonitor.Start(captureId);
        EmitTelemetry();
    }

    /// <summary>Re-binds internal VB-CABLE feeder and virtual mic monitor automatically (zero output UI).</summary>
    public void ReinitializeVirtualMic()
    {
        Config.PreferredRenderDeviceId = "";
        Config.PreferredCaptureDeviceId = "";
        Config.Save();
        AudioOutput.Start(null);
        MicMonitor.Start(null);
        EmitTelemetry();
    }

    /// <summary>1-Click switch to a specific connected phone (when multiple phones are online).</summary>
    public void SwitchActivePhone(string deviceId)
    {
        SwitchActivePhoneInternal(deviceId, markManualOverride: true);
    }

    private void SwitchActivePhoneInternal(string deviceId, bool markManualOverride)
    {
        if (!_peers.TryGetValue(deviceId, out var targetPeer)) return;

        bool changed;
        bool shouldWake = false;
        string? wakeIp = null;
        lock (_stateLock)
        {
            if (markManualOverride)
                _manualActiveDeviceId = deviceId;

            changed = !string.Equals(_activeDeviceId, deviceId, StringComparison.Ordinal);
            if (changed)
            {
                _activeDeviceId = deviceId;
                Pipeline.SetTransportHint(targetPeer.Transport);
                _captureRequestedSinceUtc = ShouldCaptureBeActive() ? DateTime.UtcNow : DateTime.MinValue;
                _stallReported = false;
                _lastError = "";
                targetPeer.LastAudioPacketUtc = DateTime.MinValue;

                if (ShouldCaptureBeActive() &&
                    targetPeer.UdpEndPoint != null &&
                    (DateTime.UtcNow - targetPeer.LastSeenUtc).TotalSeconds > 1.5)
                {
                    shouldWake = true;
                    wakeIp = targetPeer.UdpEndPoint.Address.ToString();
                }
            }
        }

        if (changed)
        {
            Pipeline.Reset();
            SyncCaptureCommandsToPeers(force: true);
            if (shouldWake && !string.IsNullOrWhiteSpace(wakeIp))
            {
                _ = SendWakePokeToIpAsync(wakeIp, _cts?.Token ?? CancellationToken.None);
            }

            if (ShouldCaptureBeActive() && targetPeer.StreamSession == null && targetPeer.UdpEndPoint != null)
            {
                var switchStamp = DateTime.UtcNow;
                var ct = _cts?.Token ?? CancellationToken.None;
                _ = Task.Run(async () =>
                {
                    try
                    {
                        await Task.Delay(120, ct).ConfigureAwait(false);
                        if (_masterEnabled && ShouldCaptureBeActive() &&
                            string.Equals(_activeDeviceId, deviceId, StringComparison.Ordinal) &&
                            _peers.TryGetValue(deviceId, out var p) &&
                            p.LastAudioPacketUtc < switchStamp)
                        {
                            SyncCaptureCommandsToPeers(force: true);
                        }
                    }
                    catch { }
                }, ct);
            }
        }

        EmitTelemetry();
    }

    public void SetPrimaryPhone(string deviceId)
    {
        if (!_peers.TryGetValue(deviceId, out var p)) return;

        lock (_stateLock)
        {
            Config.PrimaryPhoneDeviceId = p.DeviceId;
            Config.PrimaryPhoneName = p.DeviceName;
            _manualActiveDeviceId = null;
        }
        Config.Save();
        SwitchActivePhoneInternal(deviceId, markManualOverride: false);
    }

    public void HandlePcSuspend()
    {
        BroadcastGoodbye("PC_SLEEP");
        _ble.Stop();
        Pipeline.Reset();
    }

    public void HandlePcResume()
    {
        RefreshNetworkInfo();
        if (_masterEnabled)
        {
            UpdateBleBeacon();
            if (_peers.IsEmpty)
            {
                _lastIdleWakePokeUtc = DateTime.UtcNow;
                _ = WakeKnownPhonesAsync(_cts?.Token ?? CancellationToken.None);
            }
        }
    }

    public void RefreshNetworkInfo()
    {
        CurrentLanIp = NetworkInfoHelper.GetPrimaryLanIpv4();
        CurrentLanMac = NetworkInfoHelper.GetLocalMacForIp(CurrentLanIp);
        CurrentTailscaleIp = NetworkInfoHelper.GetTailscaleIpv4();
        CurrentBtMac = NetworkInfoHelper.GetLocalBluetoothMac();
        _lastNetworkRefreshUtc = DateTime.UtcNow;
    }

    private void SubscribeNetworkEvents()
    {
        if (_networkEventsSubscribed) return;
        try
        {
            NetworkChange.NetworkAddressChanged += OnSystemNetworkChanged;
            NetworkChange.NetworkAvailabilityChanged += OnSystemNetworkAvailabilityChanged;
            _networkEventsSubscribed = true;
        }
        catch { }
    }

    private void UnsubscribeNetworkEvents()
    {
        if (!_networkEventsSubscribed) return;
        _networkEventsSubscribed = false;
        try
        {
            NetworkChange.NetworkAddressChanged -= OnSystemNetworkChanged;
            NetworkChange.NetworkAvailabilityChanged -= OnSystemNetworkAvailabilityChanged;
        }
        catch { }
    }

    private void OnSystemNetworkChanged(object? sender, EventArgs e) => ScheduleNetworkRefresh();
    private void OnSystemNetworkAvailabilityChanged(object? sender, NetworkAvailabilityEventArgs e) => ScheduleNetworkRefresh();

    private void ScheduleNetworkRefresh()
    {
        int nonce = Interlocked.Increment(ref _networkChangeNonce);
        var ct = _cts?.Token ?? CancellationToken.None;
        _ = Task.Run(async () =>
        {
            try
            {
                await Task.Delay(350, ct).ConfigureAwait(false);
                if (ct.IsCancellationRequested || nonce != Volatile.Read(ref _networkChangeNonce))
                    return;

                string prevLan = CurrentLanIp;
                string prevTs = CurrentTailscaleIp;
                RefreshNetworkInfo();

                if (_masterEnabled)
                {
                    UpdateBleBeacon();

                    // Quickly prune LAN UDP peers whose old subnet no longer exists on this PC
                    // (e.g., laptop just switched from Phone Hotspot to Router Wi-Fi)
                    DateTime now = DateTime.UtcNow;
                    foreach (var peer in _peers.Values.ToList())
                    {
                        if (peer.Transport == TransportKind.Lan &&
                            peer.StreamSession == null &&
                            peer.UdpEndPoint != null &&
                            !NetworkInfoHelper.IsRemoteOnAnyActiveLocalSubnet(peer.UdpEndPoint.Address) &&
                            (now - peer.LastSeenUtc).TotalSeconds > 2.0)
                        {
                            RemovePeer(peer.DeviceId);
                        }
                    }

                    // If no peer is connected on LAN (or IP changed), immediately poke known phones on the new network
                    if (_peers.IsEmpty || !string.Equals(prevLan, CurrentLanIp, StringComparison.Ordinal) || !string.Equals(prevTs, CurrentTailscaleIp, StringComparison.Ordinal))
                    {
                        _lastIdleWakePokeUtc = DateTime.UtcNow;
                        _ = WakeKnownPhonesAsync(ct);
                    }
                }
                EmitTelemetry();
            }
            catch { }
        }, ct);
    }

    public string BuildPairingPayloadJson()
    {
        RefreshNetworkInfo();
        var info = new DiscoveryReplyPayload
        {
            PcId = Config.PcId,
            PcName = Environment.MachineName,
            LanIp = CurrentLanIp,
            LanMac = CurrentLanMac,
            TailscaleIp = CurrentTailscaleIp,
            UdpPort = Config.UdpPort,
            TcpPort = Config.TcpPort,
            FilePort = Config.FilePort,
            BtMac = CurrentBtMac,
            MicNeeded = ShouldCaptureBeActive(),
            MasterEnabled = _masterEnabled
        };
        return System.Text.Json.JsonSerializer.Serialize(info);
    }

    private DiscoveryReplyPayload BuildDiscoveryReply() => BuildDiscoveryReplyForEndpoint(null);

    private DiscoveryReplyPayload BuildDiscoveryReplyForEndpoint(IPEndPoint? remoteEndPoint)
    {
        if (string.IsNullOrWhiteSpace(CurrentLanIp) || (DateTime.UtcNow - _lastNetworkRefreshUtc).TotalSeconds > 2.0)
            RefreshNetworkInfo();

        string bestLan = remoteEndPoint != null
            ? NetworkInfoHelper.GetBestLocalIpForRemote(remoteEndPoint.Address)
            : CurrentLanIp;
        if (string.IsNullOrWhiteSpace(bestLan))
            bestLan = CurrentLanIp;

        string bestLanMac = NetworkInfoHelper.GetLocalMacForIp(bestLan);
        if (string.IsNullOrWhiteSpace(bestLanMac))
            bestLanMac = CurrentLanMac;

        return new DiscoveryReplyPayload
        {
            PcId = Config.PcId,
            PcName = Environment.MachineName,
            LanIp = bestLan,
            LanMac = bestLanMac,
            TailscaleIp = CurrentTailscaleIp,
            UdpPort = Config.UdpPort,
            TcpPort = Config.TcpPort,
            FilePort = Config.FilePort,
            BtMac = CurrentBtMac,
            MicNeeded = ShouldCaptureBeActive(),
            MasterEnabled = _masterEnabled
        };
    }

    private bool ShouldCaptureBeActive()
    {
        if (!_masterEnabled || !Config.RecvMic || !Config.MicEnabled) return false;
        return Config.CaptureMode == CaptureMode.AlwaysActive || _pcMicRequested;
    }

    private void OnWindowsMicUsageChanged(bool active, string appName)
    {
        bool shouldPokeWake = false;
        lock (_stateLock)
        {
            _pcMicRequested = active;
            _activeWindowsApp = active ? appName : "";
            _captureRequestedSinceUtc = active ? DateTime.UtcNow : DateTime.MinValue;
            if (!active) _stallReported = false;
            if (active)
            {
                if (_peers.IsEmpty)
                {
                    shouldPokeWake = true;
                }
                else if (_activeDeviceId != null && _peers.TryGetValue(_activeDeviceId, out var ap) &&
                         (DateTime.UtcNow - ap.LastSeenUtc).TotalSeconds > 2.0)
                {
                    shouldPokeWake = true;
                }
            }
        }
        SyncCaptureCommandsToPeers(force: false);
        if (shouldPokeWake && _masterEnabled)
        {
            _lastWakePokeUtc = DateTime.UtcNow;
            _ = WakeKnownPhonesAsync(_cts?.Token ?? CancellationToken.None);
        }
        UpdateBleBeacon();
        EmitTelemetry();
    }

    private void OnUdpPacket(BmicPacket pkt, System.Net.IPEndPoint ep, TransportKind transport)
    {
        if (!_masterEnabled)
        {
            if (pkt.Type == PacketType.Hello)
                _ = SendRawAsync(BmicPacket.CreateJson(PacketType.Goodbye, new GoodbyePayload { Reason = "PC_MASTER_OFF" }, NextSeq()), ep, null);
            return;
        }
        HandleIncomingPacket(pkt, transport, ep, null);
    }

    private void OnStreamPacket(BmicPacket pkt, StreamPeerSession session)
    {
        if (!_masterEnabled)
        {
            if (pkt.Type == PacketType.Hello)
            {
                _ = Task.Run(async () =>
                {
                    try { await session.SendAsync(BmicPacket.CreateJson(PacketType.Goodbye, new GoodbyePayload { Reason = "PC_MASTER_OFF" }, NextSeq())).ConfigureAwait(false); } catch { }
                    try { session.Dispose(); } catch { }
                });
            }
            return;
        }
        HandleIncomingPacket(pkt, session.Transport, null, session);
    }

    private void OnStreamDisconnected(StreamPeerSession session)
    {
        string? removeDeviceId = null;
        bool telemetryDirty = false;
        PeerRecord? notifyPeer = null;

        lock (_stateLock)
        {
            foreach (var peer in _peers.Values)
            {
                if (peer.FileStreamSession?.SessionKey == session.SessionKey)
                {
                    peer.FileStreamSession = null;
                    if (peer.UdpEndPoint == null && peer.StreamSession == null && peer.DataStreamSession == null)
                        removeDeviceId = peer.DeviceId;
                    else
                    {
                        telemetryDirty = true;
                        notifyPeer = peer;
                    }
                    break;
                }
                if (peer.DataStreamSession?.SessionKey == session.SessionKey)
                {
                    peer.DataStreamSession = null;
                    if (peer.UdpEndPoint == null && peer.StreamSession == null && peer.FileStreamSession == null)
                        removeDeviceId = peer.DeviceId;
                    else
                    {
                        telemetryDirty = true;
                        notifyPeer = peer;
                    }
                    break;
                }
                if (peer.StreamSession?.SessionKey == session.SessionKey)
                {
                    removeDeviceId = peer.DeviceId;
                    break;
                }
            }
        }

        if (removeDeviceId != null)
        {
            RemovePeer(removeDeviceId);
            return;
        }
        if (notifyPeer?.UdpEndPoint != null)
        {
            // Immediately alert the phone over UDP that a companion TCP lane dropped so it reconnects in <200ms!
            SendLaneStatusPing(notifyPeer);
        }
        if (telemetryDirty)
            EmitTelemetry();
    }

    private void HandleIncomingPacket(BmicPacket pkt, TransportKind transport, System.Net.IPEndPoint? udpEp, StreamPeerSession? streamSession)
    {
        switch (pkt.Type)
        {
            case PacketType.Hello:
                HandleHello(pkt, transport, udpEp, streamSession);
                break;

            case PacketType.AudioOpus:
            case PacketType.AudioPcm:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                if (peer == null)
                {
                    SendRehelloRequired(udpEp, streamSession);
                    return;
                }
                peer.LastSeenUtc = DateTime.UtcNow;
                peer.LastAudioPacketUtc = DateTime.UtcNow;
                if (peer.DeviceId == _activeDeviceId)
                {
                    _stallReported = false;
                    _lastError = "";
                    Pipeline.EnqueueAudioPacket(pkt);
                }
                break;
            }

            case PacketType.Status:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                if (peer == null)
                {
                    SendRehelloRequired(udpEp, streamSession);
                    return;
                }
                var st = pkt.DeserializeJson<PhoneStatusPayload>();
                if (st == null) return;
                peer.LastSeenUtc = DateTime.UtcNow;
                peer.BatteryPct = st.BatteryPct;
                peer.EncodeUs = st.EncodeUs;
                peer.ReportedState = st.State.ToUpperInvariant();
                bool wasYielded = peer.IsYielded;
                peer.IsYielded = st.State.Equals("YIELDED", StringComparison.OrdinalIgnoreCase);
                peer.YieldedBy = peer.IsYielded ? st.YieldedBy : "";
                peer.IsPhoneMuted = st.State.Equals("MUTED", StringComparison.OrdinalIgnoreCase);
                if (peer.IsYielded && !wasYielded && peer.DeviceId == _activeDeviceId && ShouldCaptureBeActive())
                {
                    Pipeline.Meter.DecayToSilence();
                }
                if (st.State.Equals("ERROR", StringComparison.OrdinalIgnoreCase) && !string.IsNullOrWhiteSpace(st.Detail))
                {
                    _lastError = st.Detail;
                    AlertRaised?.Invoke("BrokenPhone Phone Error", st.Detail);
                }
                // Self-heal immediately if phone reports IDLE while PC actively wants audio
                if (peer.DeviceId == _activeDeviceId && ShouldCaptureBeActive() &&
                    !peer.IsYielded && !peer.IsPhoneMuted && peer.ReportedState == "IDLE")
                {
                    SyncCaptureCommandsToPeers(force: true);
                }
                EmitTelemetry();
                break;
            }

            case PacketType.Ping:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                if (peer == null)
                {
                    // CRITICAL: Never send PONG to an unregistered/expired phone!
                    // Replying PONG traps the phone in a zombie Standby state where the phone thinks
                    // it's connected while Windows has dropped it from _peers.
                    SendRehelloRequired(udpEp, streamSession);
                    break;
                }
                peer.LastSeenUtc = DateTime.UtcNow;
                var pong = BmicPacket.CreatePong(pkt.Payload, NextSeq());
                _ = SendRawAsync(pong, udpEp, streamSession);
                break;
            }

            case PacketType.Pong:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                if (peer != null && pkt.Payload.Length >= 8)
                {
                    long sentUs = BinaryPrimitives.ReadInt64LittleEndian(pkt.Payload);
                    long nowUs = Stopwatch.GetTimestamp() * 1_000_000L / Stopwatch.Frequency;
                    double rttMs = (nowUs - sentUs) / 1000.0;
                    if (rttMs >= 0 && rttMs < 5000)
                    {
                        peer.RttMs = peer.RttMs == 0 ? rttMs : peer.RttMs * 0.7 + rttMs * 0.3;
                    }
                    peer.LastSeenUtc = DateTime.UtcNow;
                }
                break;
            }

            case PacketType.Goodbye:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                if (peer != null) RemovePeer(peer.DeviceId);
                break;
            }

            case PacketType.FeatureSync:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                if (peer != null) peer.LastSeenUtc = DateTime.UtcNow;
                var fs = pkt.DeserializeJson<FeatureSyncPayload>();
                if (fs != null)
                {
                    ReconcileRemoteFeatures(fs);
                    // If our revision was newer, push authoritative state back immediately
                    if (Config.FeatureSyncRevision > fs.Revision && peer != null)
                    {
                        _ = SendToPeerReliableOrPrimary(peer, BmicPacket.CreateJson(PacketType.FeatureSync, GetCurrentFeatures(), NextSeq()));
                    }
                }
                break;
            }

            case PacketType.AppearanceSync:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                if (peer != null) peer.LastSeenUtc = DateTime.UtcNow;
                var ap = pkt.DeserializeJson<AppearanceSyncPayload>();
                if (ap != null)
                {
                    ReconcileRemoteAppearance(ap);
                    if (Config.AppearanceRevision > ap.Revision && peer != null)
                    {
                        _ = SendToPeerReliableOrPrimary(peer, BmicPacket.CreateJson(PacketType.AppearanceSync, GetCurrentAppearance(), NextSeq()));
                    }
                }
                break;
            }

            case PacketType.SettingsSync:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                if (peer != null) peer.LastSeenUtc = DateTime.UtcNow;
                var sp = pkt.DeserializeJson<SettingsSyncPayload>();
                if (sp != null)
                {
                    ReconcileRemoteSettings(sp);
                    if (Config.SettingsSyncRevision > sp.Revision && peer != null)
                    {
                        _ = SendToPeerReliableOrPrimary(peer, BmicPacket.CreateJson(PacketType.SettingsSync, GetCurrentSettings(), NextSeq()));
                    }
                }
                break;
            }

            case PacketType.ClipText:
            case PacketType.ClipImageMeta:
            case PacketType.ClipImageChunk:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                if (peer != null) peer.LastSeenUtc = DateTime.UtcNow;
                // Always forward to ClipboardSyncEngine when MasterEnabled so loop-proof hub relay
                // works across multi-device meshes while ClipboardSyncEngine strictly enforces Config.RecvClipboard!
                if (_masterEnabled)
                {
                    ClipboardPacketReceived?.Invoke(peer?.DeviceId ?? "", pkt);
                }
                break;
            }

            case PacketType.FileOffer:
            case PacketType.FileChunk:
            case PacketType.FileComplete:
            case PacketType.FileAck:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                if (peer != null) peer.LastSeenUtc = DateTime.UtcNow;
                if (_masterEnabled && (Config.RecvFiles || Config.SendFiles || Config.FilesEnabled))
                {
                    FilePacketReceived?.Invoke(peer?.DeviceId ?? "", pkt);
                }
                break;
            }

            case PacketType.PeerCaps:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                var caps = pkt.DeserializeJson<PeerCapabilitiesPayload>();
                if (caps != null)
                {
                    if (peer == null && !string.IsNullOrWhiteSpace(caps.DeviceId))
                        _peers.TryGetValue(caps.DeviceId, out peer);
                    if (peer != null)
                    {
                        ApplyPeerCapabilities(peer, caps);
                        BroadcastMeshDirectory();
                        EmitTelemetry();
                    }
                    PeerCapabilitiesUpdated?.Invoke(caps);
                }
                break;
            }

            case PacketType.HotspotStatus:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                var hs = pkt.DeserializeJson<HotspotStatusPayload>();
                if (hs != null)
                {
                    if (peer == null && !string.IsNullOrWhiteSpace(hs.HostDeviceId))
                        _peers.TryGetValue(hs.HostDeviceId, out peer);
                    if (peer != null)
                    {
                        peer.LastSeenUtc = DateTime.UtcNow;
                        peer.HotspotActive = hs.Active;
                        if (hs.BatteryPct >= 0) peer.BatteryPct = hs.BatteryPct;
                        RememberHotspotHostIfEligible(peer);
                    }
                    HotspotStatusReceived?.Invoke(peer?.DeviceId ?? hs.HostDeviceId, hs);
                    BroadcastMeshDirectory();
                    EmitTelemetry();
                }
                break;
            }

            case PacketType.HotspotCmd:
            {
                var peer = FindPeerByEndpoint(udpEp, streamSession);
                if (peer != null)
                {
                    var reply = new HotspotStatusPayload
                    {
                        Ok = false,
                        Active = false,
                        HostDeviceId = Config.PcId,
                        HostDeviceName = Environment.MachineName,
                        Detail = "PC acts as a hotspot client, not a cellular hotspot host."
                    };
                    _ = SendToPeerReliableOrPrimary(peer, BmicPacket.CreateJson(PacketType.HotspotStatus, reply, NextSeq()));
                }
                break;
            }
        }
    }

    private void ApplyPeerCapabilities(PeerRecord peer, PeerCapabilitiesPayload? caps)
    {
        if (caps == null) return;
        bool activeLostMic = false;
        lock (_stateLock)
        {
            peer.LastSeenUtc = DateTime.UtcNow;
            peer.Capabilities = caps;
            peer.SupportsV3Mesh = true;
            peer.HotspotActive = caps.HotspotActive;
            if (!string.IsNullOrWhiteSpace(caps.DeviceName))
                peer.DeviceName = caps.DeviceName.Trim();
            if (!string.IsNullOrWhiteSpace(caps.DeviceType))
                peer.DeviceType = caps.DeviceType.Trim().ToUpperInvariant();
            if (!string.IsNullOrWhiteSpace(caps.BtMac))
                peer.BtMac = caps.BtMac.Trim().ToUpperInvariant();
            if (caps.MeshPort > 0)
                peer.MeshPort = caps.MeshPort;

            RememberHotspotHostIfEligible(peer);

            if (peer.DeviceId == _activeDeviceId && !CanPeerProvideMic(peer))
            {
                activeLostMic = true;
                var replacement = _peers.Values
                    .Where(p => p.DeviceId != peer.DeviceId && CanPeerProvideMic(p))
                    .OrderByDescending(p => p.DeviceId == Config.PrimaryPhoneDeviceId)
                    .ThenBy(p => p.ConnectedUtc)
                    .FirstOrDefault();
                if (replacement != null)
                {
                    _activeDeviceId = replacement.DeviceId;
                    Pipeline.SetTransportHint(replacement.Transport);
                    replacement.LastAudioPacketUtc = DateTime.MinValue;
                }
            }
            else if ((_activeDeviceId == null || (_peers.TryGetValue(_activeDeviceId, out var cur) && !CanPeerProvideMic(cur))) &&
                     CanPeerProvideMic(peer))
            {
                _activeDeviceId = peer.DeviceId;
                Pipeline.SetTransportHint(peer.Transport);
                activeLostMic = true;
            }
        }
        if (activeLostMic)
        {
            Pipeline.Reset();
            SyncCaptureCommandsToPeers(force: true);
        }
    }

    private void RememberHotspotHostIfEligible(PeerRecord peer)
    {
        if (peer.Capabilities?.ShareHotspot != true) return;
        bool changed = false;
        if (string.IsNullOrWhiteSpace(Config.PreferredHotspotHostId))
        {
            Config.PreferredHotspotHostId = peer.DeviceId;
            Config.PreferredHotspotHostName = peer.DeviceName;
            changed = true;
        }
        if (string.Equals(Config.PreferredHotspotHostId, peer.DeviceId, StringComparison.Ordinal))
        {
            if (!string.Equals(Config.PreferredHotspotHostName, peer.DeviceName, StringComparison.Ordinal))
            {
                Config.PreferredHotspotHostName = peer.DeviceName;
                changed = true;
            }
            if (!string.IsNullOrWhiteSpace(peer.BtMac) &&
                !string.Equals(Config.PreferredHotspotBtMac, peer.BtMac, StringComparison.OrdinalIgnoreCase))
            {
                Config.PreferredHotspotBtMac = peer.BtMac;
                changed = true;
            }
        }
        if (changed) Config.Save();
    }

    private void BroadcastMeshDirectory()
    {
        if (_peers.Count < 2) return;
        var dir = new MeshDirectoryPayload
        {
            HubDeviceId = Config.PcId,
            HubDeviceName = Environment.MachineName,
            Peers = _peers.Values.Select(p => new MeshDirectoryEntry
            {
                DeviceId = p.DeviceId,
                DeviceName = p.DeviceName,
                DeviceType = p.DeviceType,
                Transport = ProtocolConstants.TransportShortName(p.Transport),
                SendMic = p.Capabilities?.SendMic ?? true,
                RecvClipboard = p.Capabilities?.RecvClipboard ?? true,
                RecvFiles = p.Capabilities?.RecvFiles ?? true,
                ShareHotspot = p.Capabilities?.ShareHotspot ?? false,
                HotspotActive = p.HotspotActive,
                BatteryPct = p.BatteryPct
            }).ToList()
        };
        var pkt = BmicPacket.CreateJson(PacketType.MeshDirectory, dir, NextSeq());
        BroadcastV3ControlPacket(pkt);
    }

    private Task SendToPeerReliableOrPrimary(PeerRecord peer, BmicPacket pkt)
    {
        if (peer.DataStreamSession != null) return peer.DataStreamSession.SendAsync(pkt);
        return SendToPeerAsync(peer, pkt);
    }

    private void HandleHello(BmicPacket pkt, TransportKind actualTransport, System.Net.IPEndPoint? udpEp, StreamPeerSession? streamSession)
    {
        var hello = pkt.DeserializeJson<HelloPayload>();
        if (hello == null || string.IsNullOrWhiteSpace(hello.DeviceId)) return;

        // Reconcile appearance and module settings (latest revision wins!).
        // Only apply legacy FeatureSync when peer did NOT send v3 per-device directional Capabilities.
        if (hello.Capabilities == null)
            ReconcileRemoteFeatures(hello.Features);
        ReconcileRemoteAppearance(hello.Appearance);
        ReconcileRemoteSettings(hello.Settings);

        string channel = (hello.Channel ?? "PRIMARY").Trim().ToUpperInvariant();
        if (streamSession != null && (channel == "DATA" || channel == "FILE"))
        {
            var peerComp = _peers.GetOrAdd(hello.DeviceId, id => new PeerRecord
            {
                DeviceId = id,
                DeviceName = string.IsNullOrWhiteSpace(hello.DeviceName) ? "Android Phone" : hello.DeviceName,
                DeviceType = string.IsNullOrWhiteSpace(hello.DeviceType) ? "PHONE" : hello.DeviceType.Trim().ToUpperInvariant(),
                Transport = actualTransport
            });
            StreamPeerSession? replacedSession = null;
            lock (_stateLock)
            {
                peerComp.LastSeenUtc = DateTime.UtcNow;
                if (!string.IsNullOrWhiteSpace(hello.DeviceName))
                    peerComp.DeviceName = hello.DeviceName;
                if (!string.IsNullOrWhiteSpace(hello.DeviceType))
                    peerComp.DeviceType = hello.DeviceType.Trim().ToUpperInvariant();
                if (hello.Capabilities != null)
                {
                    peerComp.Capabilities = hello.Capabilities;
                    peerComp.SupportsV3Mesh = true;
                    peerComp.HotspotActive = hello.Capabilities.HotspotActive;
                    if (!string.IsNullOrWhiteSpace(hello.Capabilities.BtMac))
                        peerComp.BtMac = hello.Capabilities.BtMac.Trim().ToUpperInvariant();
                    RememberHotspotHostIfEligible(peerComp);
                }
                if (channel == "DATA")
                {
                    if (peerComp.DataStreamSession != null && peerComp.DataStreamSession != streamSession)
                        replacedSession = peerComp.DataStreamSession;
                    peerComp.DataStreamSession = streamSession;
                }
                else
                {
                    if (peerComp.FileStreamSession != null && peerComp.FileStreamSession != streamSession)
                        replacedSession = peerComp.FileStreamSession;
                    peerComp.FileStreamSession = streamSession;
                }
                if (_activeDeviceId == null || !_peers.ContainsKey(_activeDeviceId))
                {
                    _activeDeviceId = peerComp.DeviceId;
                }
            }
            if (replacedSession != null)
            {
                try { replacedSession.Dispose(); } catch { }
            }

            var compAck = BmicPacket.CreateJson(PacketType.HelloAck, new HelloAckPayload
            {
                Accepted = true,
                Role = (peerComp.DeviceId == _activeDeviceId && CanPeerProvideMic(peerComp)) ? "ACTIVE" : "STANDBY",
                CaptureActive = peerComp.DeviceId == _activeDeviceId && CanPeerProvideMic(peerComp) && ShouldCaptureBeActive(),
                PcName = Environment.MachineName,
                PcId = Config.PcId,
                LanIp = CurrentLanIp,
                LanMac = CurrentLanMac,
                TailscaleIp = CurrentTailscaleIp,
                UdpPort = Config.UdpPort,
                TcpPort = Config.TcpPort,
                FilePort = Config.FilePort,
                BtMac = CurrentBtMac,
                Features = GetCurrentFeatures(),
                Appearance = GetCurrentAppearance(),
                Settings = GetCurrentSettings(),
                Capabilities = GetLocalCapabilities()
            }, NextSeq());
            _ = streamSession.SendAsync(compAck);
            BroadcastMeshDirectory();
            EmitTelemetry();
            return;
        }

        var reported = ProtocolConstants.ParseTransport(hello.Transport);
        var effectiveTransport = actualTransport == TransportKind.Usb ? TransportKind.Usb
            : actualTransport == TransportKind.Bluetooth ? TransportKind.Bluetooth
            : actualTransport == TransportKind.Tailscale ? TransportKind.Tailscale
            : reported;

        if (effectiveTransport == TransportKind.Tailscale && !Config.TailscaleEnabled)
        {
            _ = SendRawAsync(
                BmicPacket.CreateJson(PacketType.Goodbye, new GoodbyePayload { Reason = "TAILSCALE_DISABLED" }, NextSeq()),
                udpEp,
                streamSession);
            return;
        }

        var peer = _peers.GetOrAdd(hello.DeviceId, id => new PeerRecord { DeviceId = id });
        bool upgraded = false;

        lock (_stateLock)
        {
            // Check staleness BEFORE updating LastSeenUtc!
            bool wasStale = (DateTime.UtcNow - peer.LastSeenUtc).TotalSeconds > 2.5;
            bool endpointChanged = (udpEp != null && !udpEp.Equals(peer.UdpEndPoint))
                                || (streamSession != null && streamSession != peer.StreamSession);

            peer.DeviceName = string.IsNullOrWhiteSpace(hello.DeviceName) ? "Android Phone" : hello.DeviceName;
            peer.DeviceType = string.IsNullOrWhiteSpace(hello.DeviceType) ? "PHONE" : hello.DeviceType.Trim().ToUpperInvariant();
            peer.Codec = hello.Codec.Equals("PCM16", StringComparison.OrdinalIgnoreCase) ? CodecKind.Pcm16 : CodecKind.Opus;
            peer.LastSeenUtc = DateTime.UtcNow;
            if (hello.Capabilities != null)
            {
                peer.Capabilities = hello.Capabilities;
                peer.SupportsV3Mesh = true;
                peer.HotspotActive = hello.Capabilities.HotspotActive;
                if (!string.IsNullOrWhiteSpace(hello.Capabilities.BtMac))
                    peer.BtMac = hello.Capabilities.BtMac.Trim().ToUpperInvariant();
                if (hello.Capabilities.MeshPort > 0)
                    peer.MeshPort = hello.Capabilities.MeshPort;
                RememberHotspotHostIfEligible(peer);
            }

            // Accept higher/equal priority transport, stale transport replacement, OR explicit client transport switch
            // (e.g. phone switched from Wi-Fi LAN -> Mobile Data Tailscale or Bluetooth RFCOMM).
            int oldPrio = ProtocolConstants.TransportPriority(peer.Transport);
            int newPrio = ProtocolConstants.TransportPriority(effectiveTransport);
            if (peer.Transport == TransportKind.None || newPrio >= oldPrio || wasStale || endpointChanged)
            {
                if (peer.StreamSession != null && peer.StreamSession != streamSession)
                {
                    try { peer.StreamSession.Dispose(); } catch { }
                }
                peer.Transport = effectiveTransport;
                peer.UdpEndPoint = udpEp;
                peer.StreamSession = streamSession;
                peer.RttMs = 0; // reset RTT for the newly selected transport
                upgraded = true;
            }
            if (udpEp != null)
            {
                _lastKnownUdpEndpoints[peer.DeviceId] = udpEp;
                RememberPhoneIp(udpEp.Address);
            }

            // Multi-Phone Arbitration: First-Connected Wins + Preferred Primary Phone
            // Respect explicit manual selection so a background HELLO from the saved primary
            // phone never steals active status away from a LIVE phone the user intentionally picked.
            // However, if the current active peer is companion-only (no primary audio link) or has gone
            // silent/stale (>8s without packets), immediately promote this live connecting phone so a
            // dead/sleeping device can never falsely trigger "Another phone is active"!
            PeerRecord? currentActivePeer = null;
            bool currentActiveStaleOrGhost = false;
            if (_activeDeviceId != null && _peers.TryGetValue(_activeDeviceId, out currentActivePeer))
            {
                bool activeHasPrimary = currentActivePeer.UdpEndPoint != null || currentActivePeer.StreamSession != null;
                double activeSilentSec = (DateTime.UtcNow - currentActivePeer.LastSeenUtc).TotalSeconds;
                currentActiveStaleOrGhost = !activeHasPrimary || activeSilentSec > 8.0;
            }

            if (_activeDeviceId == null || currentActivePeer == null || currentActiveStaleOrGhost ||
                (!CanPeerProvideMic(currentActivePeer) && CanPeerProvideMic(peer)))
            {
                if (CanPeerProvideMic(peer) || _activeDeviceId == null || currentActivePeer == null || currentActiveStaleOrGhost)
                {
                    _activeDeviceId = peer.DeviceId;
                    _manualActiveDeviceId = null;
                    Pipeline.SetTransportHint(peer.Transport);
                }
            }
            else if (_activeDeviceId != peer.DeviceId &&
                     _manualActiveDeviceId == null &&
                     CanPeerProvideMic(peer) &&
                     !string.IsNullOrWhiteSpace(Config.PrimaryPhoneDeviceId) &&
                     peer.DeviceId == Config.PrimaryPhoneDeviceId &&
                     !ShouldCaptureBeActive())
            {
                // Silently promote preferred primary phone while idle
                _activeDeviceId = peer.DeviceId;
                Pipeline.SetTransportHint(peer.Transport);
            }
            else if (_activeDeviceId == peer.DeviceId && upgraded)
            {
                Pipeline.SetTransportHint(peer.Transport);
            }
        }

        bool isActive = peer.DeviceId == _activeDeviceId && CanPeerProvideMic(peer);
        bool wantCapture = isActive && ShouldCaptureBeActive();
        peer.LastSentRole = isActive ? "ACTIVE" : "STANDBY";
        peer.LastSentCaptureState = wantCapture;

        string ackLanIp = (udpEp != null && !NetworkInfoHelper.IsTailscaleIp(udpEp.Address) && !IPAddress.IsLoopback(udpEp.Address))
            ? NetworkInfoHelper.GetBestLocalIpForRemote(udpEp.Address)
            : CurrentLanIp;
        if (string.IsNullOrWhiteSpace(ackLanIp)) ackLanIp = CurrentLanIp;
        string ackLanMac = NetworkInfoHelper.GetLocalMacForIp(ackLanIp);
        if (string.IsNullOrWhiteSpace(ackLanMac)) ackLanMac = CurrentLanMac;

        var ack = BmicPacket.CreateJson(PacketType.HelloAck, new HelloAckPayload
        {
            Accepted = true,
            Role = peer.LastSentRole,
            CaptureActive = wantCapture,
            PcName = Environment.MachineName,
            PcId = Config.PcId,
            LanIp = ackLanIp,
            LanMac = ackLanMac,
            TailscaleIp = CurrentTailscaleIp,
            UdpPort = Config.UdpPort,
            TcpPort = Config.TcpPort,
            FilePort = Config.FilePort,
            BtMac = CurrentBtMac,
            Features = GetCurrentFeatures(),
            Appearance = GetCurrentAppearance(),
            Settings = GetCurrentSettings(),
            Capabilities = GetLocalCapabilities()
        }, NextSeq());

        _ = SendToPeerAsync(peer, ack);
        SyncCaptureCommandsToPeers(force: false);
        BroadcastMeshDirectory();
        EmitTelemetry();
    }

    private PeerRecord? FindPeerByEndpoint(System.Net.IPEndPoint? udpEp, StreamPeerSession? streamSession)
    {
        if (streamSession != null)
            return _peers.Values.FirstOrDefault(p =>
                p.StreamSession?.SessionKey == streamSession.SessionKey ||
                p.DataStreamSession?.SessionKey == streamSession.SessionKey ||
                p.FileStreamSession?.SessionKey == streamSession.SessionKey);
        if (udpEp != null)
            return _peers.Values.FirstOrDefault(p => p.UdpEndPoint != null && p.UdpEndPoint.Equals(udpEp));
        return null;
    }

    private void RemovePeer(string deviceId)
    {
        if (!_peers.TryRemove(deviceId, out var removed)) return;
        try { removed.DataStreamSession?.Dispose(); } catch { }
        try { removed.FileStreamSession?.Dispose(); } catch { }
        bool wasActive = false;
        lock (_stateLock)
        {
            if (string.Equals(_manualActiveDeviceId, deviceId, StringComparison.Ordinal))
                _manualActiveDeviceId = null;

            if (_activeDeviceId == deviceId)
            {
                wasActive = true;
                // Promote preferred primary if connected & mic-capable, otherwise earliest mic-capable remaining peer
                var next = _peers.Values.FirstOrDefault(p => p.DeviceId == Config.PrimaryPhoneDeviceId && CanPeerProvideMic(p))
                        ?? _peers.Values.Where(CanPeerProvideMic).OrderBy(p => p.ConnectedUtc).ThenBy(p => p.DeviceId, StringComparer.Ordinal).FirstOrDefault()
                        ?? _peers.Values.OrderBy(p => p.ConnectedUtc).ThenBy(p => p.DeviceId, StringComparer.Ordinal).FirstOrDefault();
                _activeDeviceId = next?.DeviceId;
                if (next != null)
                {
                    Pipeline.SetTransportHint(next.Transport);
                    next.LastAudioPacketUtc = DateTime.MinValue;
                }
                _captureRequestedSinceUtc = ShouldCaptureBeActive() ? DateTime.UtcNow : DateTime.MinValue;
                _stallReported = false;
                _lastError = "";
            }
        }

        if (wasActive)
        {
            Pipeline.Reset();
            SyncCaptureCommandsToPeers(force: true);
        }
        BroadcastMeshDirectory();
        EmitTelemetry();
    }

    private void SyncCaptureCommandsToPeers(bool force)
    {
        bool captureWanted = ShouldCaptureBeActive();
        string reason = Config.CaptureMode == CaptureMode.AlwaysActive
            ? "Always Active"
            : _activeWindowsApp;

        string? activeId;
        lock (_stateLock) { activeId = _activeDeviceId; }

        // Notify newly demoted STANDBY peers first, then ACTIVE peer so switching is crisp & conflict-free
        var ordered = _peers.Values
            .OrderBy(p => string.Equals(p.DeviceId, activeId, StringComparison.Ordinal) ? 1 : 0)
            .ToList();

        DateTime now = DateTime.UtcNow;
        foreach (var peer in ordered)
        {
            bool isActive = string.Equals(peer.DeviceId, activeId, StringComparison.Ordinal) && CanPeerProvideMic(peer);
            bool shouldStream = isActive && captureWanted;
            string role = isActive ? "ACTIVE" : "STANDBY";

            if (force || peer.LastSentCaptureState != shouldStream || peer.LastSentRole != role)
            {
                peer.LastSentCaptureState = shouldStream;
                peer.LastSentRole = role;
                peer.LastCaptureCmdSentUtc = now;
                var cmd = BmicPacket.CreateJson(PacketType.CmdCapture, new CmdCapturePayload
                {
                    Capture = shouldStream,
                    Role = role,
                    Reason = reason
                }, NextSeq());
                _ = SendToPeerAsync(peer, cmd);
            }
        }
    }

    private void BroadcastGoodbye(string reason)
    {
        var pkt = BmicPacket.CreateJson(PacketType.Goodbye, new GoodbyePayload { Reason = reason }, NextSeq());
        foreach (var peer in _peers.Values)
            _ = SendToPeerAsync(peer, pkt);
    }

    private void SendRehelloRequired(System.Net.IPEndPoint? udpEp, StreamPeerSession? streamSession)
    {
        var pkt = BmicPacket.CreateJson(PacketType.Goodbye, new GoodbyePayload { Reason = "REHELLO_REQUIRED" }, NextSeq());
        _ = SendRawAsync(pkt, udpEp, streamSession);
    }

    private void RememberPhoneIp(IPAddress addr)
    {
        if (addr.AddressFamily != AddressFamily.InterNetwork || IPAddress.IsLoopback(addr)) return;
        string ipStr = addr.ToString();
        if (string.IsNullOrWhiteSpace(ipStr)) return;
        var list = Config.LastKnownPhoneIps ??= new List<string>();
        if (list.Count > 0 && list[0].Equals(ipStr, StringComparison.Ordinal)) return;
        list.RemoveAll(x => string.Equals(x, ipStr, StringComparison.Ordinal));
        list.Insert(0, ipStr);
        while (list.Count > 4) list.RemoveAt(list.Count - 1);
        Config.Save();
    }

    private static bool IsTailscaleIpv4(IPAddress addr)
    {
        if (addr.AddressFamily != AddressFamily.InterNetwork) return false;
        var b = addr.GetAddressBytes();
        return b.Length == 4 && b[0] == 100 && b[1] >= 64 && b[1] <= 127;
    }

    private async Task WakeKnownPhonesAsync(CancellationToken ct)
    {
        var targets = new HashSet<string>(StringComparer.Ordinal);
        foreach (var ep in _lastKnownUdpEndpoints.Values)
        {
            if (ep.Address.AddressFamily == AddressFamily.InterNetwork)
                targets.Add(ep.Address.ToString());
        }
        lock (_stateLock)
        {
            if (Config.LastKnownPhoneIps != null)
            {
                foreach (var ip in Config.LastKnownPhoneIps)
                {
                    if (!string.IsNullOrWhiteSpace(ip))
                        targets.Add(ip.Trim());
                }
            }
        }
        if (targets.Count == 0) return;

        var tasks = targets.Select(ip => SendWakePokeToIpAsync(ip, ct)).ToArray();
        try { await Task.WhenAll(tasks).ConfigureAwait(false); } catch { }
    }

    private async Task SendWakePokeToIpAsync(string ipStr, CancellationToken ct)
    {
        if (Config.WakePort <= 0 || !IPAddress.TryParse(ipStr, out var addr)) return;
        string advertisePcIp = IPAddress.IsLoopback(addr)
            ? "127.0.0.1"
            : (IsTailscaleIpv4(addr) && !string.IsNullOrWhiteSpace(CurrentTailscaleIp)
                ? CurrentTailscaleIp
                : NetworkInfoHelper.GetBestLocalIpForRemote(addr));
        if (string.IsNullOrWhiteSpace(advertisePcIp)) advertisePcIp = CurrentLanIp;
        string advertiseLanMac = (!IPAddress.IsLoopback(addr) && !IsTailscaleIpv4(addr))
            ? NetworkInfoHelper.GetLocalMacForIp(advertisePcIp)
            : "";
        string msg = string.IsNullOrWhiteSpace(advertiseLanMac)
            ? $"{ProtocolConstants.WakeMagic}:{advertisePcIp}:{Config.UdpPort}\n"
            : $"{ProtocolConstants.WakeMagic}:{advertisePcIp}:{Config.UdpPort}:{advertiseLanMac.Replace(':', '-')}\n";
        byte[] payload = Encoding.UTF8.GetBytes(msg);

        // 1. Unicast UDP wake datagram to fixed phone wake port (48822)
        try
        {
            using var udp = new UdpClient(AddressFamily.InterNetwork);
            await udp.SendAsync(payload, payload.Length, new IPEndPoint(addr, Config.WakePort)).ConfigureAwait(false);
        }
        catch { }

        // 2. TCP hardware WoWLAN wake packet (IPV4_TCP_Packet wakes Android Wi-Fi firmware out of Deep Suspend!)
        try
        {
            using var tcp = new TcpClient(AddressFamily.InterNetwork);
            tcp.NoDelay = true;
            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeoutCts.CancelAfter(650);
            await tcp.ConnectAsync(addr, Config.WakePort, timeoutCts.Token).ConfigureAwait(false);
            var stream = tcp.GetStream();
            await stream.WriteAsync(payload, timeoutCts.Token).ConfigureAwait(false);
            await stream.FlushAsync(timeoutCts.Token).ConfigureAwait(false);
        }
        catch { }
    }

    private Task SendToPeerAsync(PeerRecord peer, BmicPacket pkt)
        => SendRawAsync(pkt, peer.UdpEndPoint, peer.StreamSession);

    private Task SendRawAsync(BmicPacket pkt, System.Net.IPEndPoint? udpEp, StreamPeerSession? streamSession)
    {
        if (streamSession != null) return streamSession.SendAsync(pkt);
        if (udpEp != null) return _udp.SendAsync(pkt, udpEp);
        return Task.CompletedTask;
    }

    private void UpdateBleBeacon()
    {
        if (!Config.EnableBleBeacon || !_masterEnabled)
        {
            _ble.Stop();
            return;
        }
        _ble.StartOrUpdate(
            Config.PcId,
            CurrentLanIp,
            (ushort)Config.UdpPort,
            pcEnabled: _masterEnabled,
            micNeeded: ShouldCaptureBeActive(),
            hasTailscale: Config.TailscaleEnabled && !string.IsNullOrWhiteSpace(CurrentTailscaleIp));
    }

    private async Task AudioPumpLoop(CancellationToken ct)
    {
        using var timer = new PeriodicTimer(TimeSpan.FromMilliseconds(ProtocolConstants.FrameMs));
        while (!ct.IsCancellationRequested)
        {
            try
            {
                if (!await timer.WaitForNextTickAsync(ct).ConfigureAwait(false)) break;

                if (_masterEnabled && ShouldCaptureBeActive() && _activeDeviceId != null)
                {
                    var frame = Pipeline.PullNextFrame();
                    if (frame != null)
                    {
                        AudioOutput.WriteMono48kFrame(frame);
                    }
                    else
                    {
                        Pipeline.Meter.DecayToSilence();
                        AudioOutput.WriteSilenceFrame();
                    }
                }
                else
                {
                    Pipeline.Meter.DecayToSilence();
                }
            }
            catch (OperationCanceledException) { break; }
            catch { }
        }
    }

    private async Task MaintenanceLoop(CancellationToken ct)
    {
        int tick = 0;
        while (!ct.IsCancellationRequested)
        {
            try
            {
                await Task.Delay(150, ct).ConfigureAwait(false);
                tick++;

                DateTime now = DateTime.UtcNow;

                // Every ~1s: ping all connected peers (embedding desired capture/role + companion lane health flags!)
                // 22s peer expiry absorbs Android screen-off Wi-Fi DTIM naps while evicting dead peers promptly.
                if (tick % 7 == 0)
                {
                    foreach (var peer in _peers.Values.ToList())
                    {
                        if ((now - peer.LastSeenUtc).TotalSeconds > 22.0)
                        {
                            RemovePeer(peer.DeviceId);
                        }
                        else
                        {
                            SendLaneStatusPing(peer);
                        }
                    }
                }

                // Every ~15s: refresh LAN/Tailscale IP and update BLE beacon if IP changed
                if (tick % 100 == 0)
                {
                    RefreshNetworkInfo();
                    if (_masterEnabled) UpdateBleBeacon();
                }

                // Continuous self-healing retry & sleeping-phone hardware Wake-on-Packet:
                if (_masterEnabled && ShouldCaptureBeActive())
                {
                    if (_peers.IsEmpty && (now - _lastWakePokeUtc).TotalSeconds > 2.0)
                    {
                        _lastWakePokeUtc = now;
                        foreach (var ep in _lastKnownUdpEndpoints.Values)
                            SendRehelloRequired(ep, null);
                        _ = WakeKnownPhonesAsync(ct);
                    }

                    if (_activeDeviceId != null && _peers.TryGetValue(_activeDeviceId, out var activePeer))
                    {
                        bool expectingAudio = !activePeer.IsYielded && !activePeer.IsPhoneMuted && !_pcMuted;
                        double sinceReq = _captureRequestedSinceUtc == DateTime.MinValue ? 999 : (now - _captureRequestedSinceUtc).TotalSeconds;
                        double sinceAudio = activePeer.LastAudioPacketUtc == DateTime.MinValue
                            ? sinceReq
                            : (now - activePeer.LastAudioPacketUtc).TotalSeconds;
                        double sinceLastCmd = (now - activePeer.LastCaptureCmdSentUtc).TotalSeconds;

                        if (expectingAudio && sinceAudio > 1.0 && sinceLastCmd > 1.2)
                        {
                            activePeer.LastCaptureCmdSentUtc = now;
                            SyncCaptureCommandsToPeers(force: true);
                            if (activePeer.UdpEndPoint != null)
                            {
                                _ = SendWakePokeToIpAsync(activePeer.UdpEndPoint.Address.ToString(), ct);
                            }
                        }

                        if (expectingAudio && sinceReq > 2.5 && sinceAudio > 2.5 && !_stallReported)
                        {
                            _stallReported = true;
                            _lastError = $"No audio arriving from {activePeer.DeviceName} — retrying...";
                            AlertRaised?.Invoke("BrokenPhone Audio Stalled", _lastError);
                        }
                    }
                }
                else if (_masterEnabled && _peers.IsEmpty && (now - _lastIdleWakePokeUtc).TotalSeconds > 6.0)
                {
                    _lastIdleWakePokeUtc = now;
                    _ = WakeKnownPhonesAsync(ct);
                }

                EmitTelemetry();
            }
            catch (OperationCanceledException) { break; }
            catch { }
        }
    }

    public LiveTelemetrySnapshot GetSnapshot()
    {
        PeerRecord? activePeer = null;
        string? activeId;
        bool micReq;
        string winApp;

        lock (_stateLock)
        {
            activeId = _activeDeviceId;
            micReq = _pcMicRequested;
            winApp = _activeWindowsApp;
        }

        if (activeId != null) _peers.TryGetValue(activeId, out activePeer);

        var (rms, peak, dbFs, bars, lastAudioUtc) = Pipeline.Meter.Snapshot();
        var (jitterMs, decodeMs, lossPct, rxCount, lostCount, bufDepth) = Pipeline.GetStats();
        bool wantCapture = ShouldCaptureBeActive();
        bool audioFresh = (DateTime.UtcNow - lastAudioUtc).TotalMilliseconds < 1500;
        bool stalled = wantCapture && activePeer != null && !activePeer.IsYielded && !activePeer.IsPhoneMuted && !_pcMuted && _stallReported;

        MicIndicatorState state;
        string statusText;
        string errorText = "";

        if (!_masterEnabled)
        {
            state = MicIndicatorState.MasterOff;
            statusText = "BrokenPhone OFF";
        }
        else if (activePeer == null)
        {
            if (micReq)
            {
                state = MicIndicatorState.Error;
                statusText = $"No phone connected ({winApp} wants mic)";
                errorText = "No phone microphone connected!";
            }
            else
            {
                state = MicIndicatorState.Disconnected;
                statusText = "Waiting for phone...";
            }
        }
        else if (_pcMuted || activePeer.IsPhoneMuted)
        {
            state = MicIndicatorState.Muted;
            statusText = _pcMuted ? "Muted on PC" : $"Muted on {activePeer.DeviceName}";
        }
        else if (activePeer.IsYielded)
        {
            state = MicIndicatorState.PausedYielded;
            string by = string.IsNullOrWhiteSpace(activePeer.YieldedBy) ? "Phone app" : activePeer.YieldedBy;
            statusText = $"Paused — {by} using phone mic";
        }
        else if (stalled)
        {
            state = MicIndicatorState.Error;
            statusText = $"Audio stalled from {activePeer.DeviceName}";
            errorText = _lastError;
        }
        else if (!Config.MicEnabled)
        {
            state = MicIndicatorState.Standby;
            string tName = ProtocolConstants.TransportShortName(activePeer.Transport);
            statusText = $"Connected • {activePeer.DeviceName} ({tName}) — Mic disabled";
        }
        else if (wantCapture)
        {
            state = MicIndicatorState.Live;
            string tName = ProtocolConstants.TransportShortName(activePeer.Transport);
            string target = string.IsNullOrWhiteSpace(winApp) ? "Always Active" : winApp;
            statusText = audioFresh
                ? $"LIVE • {activePeer.DeviceName} ({tName} • {activePeer.RttMs:F0}ms) → {target}"
                : $"Starting mic on {activePeer.DeviceName}...";
        }
        else
        {
            state = MicIndicatorState.Standby;
            string tName = ProtocolConstants.TransportShortName(activePeer.Transport);
            statusText = $"Standby • {activePeer.DeviceName} ({tName}) — Phone mic free";
        }

        var phoneList = _peers.Values
            .OrderBy(p => p.ConnectedUtc)
            .ThenBy(p => p.DeviceId, StringComparer.Ordinal)
            .Select(p => new ConnectedPhoneInfo
        {
            DeviceId = p.DeviceId,
            DeviceName = p.DeviceName,
            DeviceType = p.DeviceType,
            Transport = p.Transport,
            Codec = p.Codec,
            IsActive = p.DeviceId == activeId,
            IsPrimary = p.DeviceId == Config.PrimaryPhoneDeviceId,
            IsYielded = p.IsYielded,
            YieldedBy = p.YieldedBy,
            IsPhoneMuted = p.IsPhoneMuted,
            BatteryPct = p.BatteryPct,
            RttMs = p.RttMs,
            JitterMs = p.DeviceId == activeId ? jitterMs : 0,
            PacketLossPct = p.DeviceId == activeId ? lossPct : 0,
            EncodeUs = p.EncodeUs,
            LastSeenUtc = p.LastSeenUtc,
            EndpointLabel = p.StreamSession?.EndpointLabel ?? p.UdpEndPoint?.ToString() ?? "",
            HasReliableDataLane = p.DataStreamSession != null || p.StreamSession != null,
            HasBulkFileLane = p.FileStreamSession != null || p.DataStreamSession != null || p.StreamSession != null,
            SendMic = p.Capabilities?.SendMic ?? true,
            SendClipboard = p.Capabilities?.SendClipboard ?? true,
            RecvClipboard = p.Capabilities?.RecvClipboard ?? true,
            SendFiles = p.Capabilities?.SendFiles ?? true,
            RecvFiles = p.Capabilities?.RecvFiles ?? true,
            ShareHotspot = p.Capabilities?.ShareHotspot ?? false,
            HotspotActive = p.HotspotActive,
            BtMac = p.BtMac
        }).ToList();

        return new LiveTelemetrySnapshot
        {
            IndicatorState = state,
            MasterEnabled = _masterEnabled,
            MicEnabled = Config.MicEnabled,
            ClipboardEnabled = Config.ClipboardEnabled,
            FilesEnabled = Config.FilesEnabled,
            SendClipboard = Config.SendClipboard,
            RecvClipboard = Config.RecvClipboard,
            SendFiles = Config.SendFiles,
            RecvFiles = Config.RecvFiles,
            RecvMic = Config.RecvMic,
            RecvHotspot = Config.RecvHotspot,
            TailscaleEnabled = Config.TailscaleEnabled,
            PcMuted = _pcMuted,
            PcMicRequested = wantCapture,
            ActiveWindowsApp = winApp,
            ActivePhoneName = activePeer?.DeviceName ?? "",
            ActivePhoneId = activePeer?.DeviceId ?? "",
            ActiveTransport = activePeer?.Transport ?? TransportKind.None,
            ActiveCodec = activePeer?.Codec ?? CodecKind.Opus,
            ActiveHasDataLane = activePeer != null && (activePeer.DataStreamSession != null || activePeer.StreamSession != null),
            ActiveHasFileLane = activePeer != null && (activePeer.FileStreamSession != null || activePeer.DataStreamSession != null || activePeer.StreamSession != null),
            RttMs = activePeer?.RttMs ?? 0,
            JitterMs = jitterMs,
            PacketLossPct = lossPct,
            DecodeMs = decodeMs,
            PhoneEncodeUs = activePeer?.EncodeUs ?? 0,
            RmsLevel = rms,
            PeakLevel = peak,
            DbFs = dbFs,
            SpectrumBars = bars,
            StatusText = statusText,
            ErrorText = errorText,
            AudioStalled = stalled,
            BleAdvertising = _ble.IsAdvertising,
            BtServerRunning = _bt.IsRunning,
            JitterBufferDepthFrames = bufDepth,
            PacketsReceived = rxCount,
            PacketsLost = lostCount,
            ConnectedPhones = phoneList
        };
    }

    private void EmitTelemetry() => TelemetryUpdated?.Invoke(GetSnapshot());
    private ushort NextSeq() => unchecked((ushort)Interlocked.Increment(ref _txSeq));

    public void Dispose()
    {
        Stop();
        Pipeline.Dispose();
        AudioOutput.Dispose();
        MicMonitor.Dispose();
        _ble.Dispose();
        _bt.Dispose();
        _fileTcp.Dispose();
        _tcp.Dispose();
        _udp.Dispose();
    }
}
