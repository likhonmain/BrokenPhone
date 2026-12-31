using System.Buffers.Binary;
using System.Text;
using System.Text.Json.Serialization;

namespace BrokenPhone.Core.Protocol;

public enum PacketType : byte
{
    Hello = 1,
    HelloAck = 2,
    AudioOpus = 3,
    AudioPcm = 4,
    CmdCapture = 5,
    Status = 6,
    Ping = 7,
    Pong = 8,
    Goodbye = 9,

    // BrokenPhone Ecosystem Extensions (v1)
    FeatureSync = 10,
    AppearanceSync = 11,
    ClipText = 12,
    ClipImageMeta = 13,
    ClipImageChunk = 14,
    FileOffer = 15,
    FileChunk = 16,
    FileComplete = 17,
    FileAck = 18,
    SettingsSync = 19,

    // BrokenPhone v3.0 Multi-Device Mesh, Directional Caps & Instant Hotspot
    PeerCaps = 20,
    HotspotStatus = 21,
    HotspotCmd = 22,
    MeshDirectory = 23
}

[Flags]
public enum PacketFlags : ushort
{
    None = 0,
    Fec = 0x0001,
    Muted = 0x0002,
    Yielded = 0x0004,
    Remote = 0x0008,
    PcWantCapture = 0x0010,
    RoleActive = 0x0020,
    HasDataLane = 0x0040,
    HasFileLane = 0x0080,
    LanesReported = 0x0100
}

public enum TransportKind
{
    None = 0,
    Usb = 1,
    Lan = 2,
    Tailscale = 3,
    Bluetooth = 4
}

public enum CodecKind
{
    Opus = 0,
    Pcm16 = 1
}

public enum CaptureMode
{
    AutoOnDemand = 0,
    AlwaysActive = 1
}

public enum MicIndicatorState
{
    MasterOff = 0,
    Disconnected = 1,
    Standby = 2,
    Live = 3,
    PausedYielded = 4,
    Muted = 5,
    Error = 6
}

public static class FileTransferActions
{
    public const string FloatingCard = "FLOATING_CARD";
    public const string SaveDefault = "SAVE_DEFAULT";
    public const string SaveAs = "SAVE_AS";
    public const string CopyClipboard = "COPY_CLIPBOARD";
    public const string OpenDirect = "OPEN_DIRECT";
    public const string PhoneAsk = "PHONE_ASK";
}

public static class FilePersistenceModes
{
    public const string Temporary = "TEMP";
    public const string Permanent = "PERMANENT";
}

public sealed class FeatureSyncPayload
{
    [JsonPropertyName("micEnabled")] public bool MicEnabled { get; set; } = true;
    [JsonPropertyName("clipboardEnabled")] public bool ClipboardEnabled { get; set; } = true;
    [JsonPropertyName("filesEnabled")] public bool FilesEnabled { get; set; } = true;
    [JsonPropertyName("revision")] public long Revision { get; set; }
    [JsonPropertyName("sender")] public string Sender { get; set; } = "PC";
}

public sealed class AppearanceSyncPayload
{
    [JsonPropertyName("themeId")] public string ThemeId { get; set; } = "obsidian_lime";
    [JsonPropertyName("fontId")] public string FontId { get; set; } = "jakarta";
    [JsonPropertyName("accentHex")] public string AccentHex { get; set; } = "";
    [JsonPropertyName("revision")] public long Revision { get; set; }
    [JsonPropertyName("sender")] public string Sender { get; set; } = "PC";
}

public sealed class SettingsSyncPayload
{
    [JsonPropertyName("tailscaleEnabled")] public bool TailscaleEnabled { get; set; } = true;
    [JsonPropertyName("clipSyncImages")] public bool ClipSyncImages { get; set; } = true;
    [JsonPropertyName("clipIgnoreSensitive")] public bool ClipIgnoreSensitive { get; set; } = true;
    [JsonPropertyName("clipCompressOnBluetooth")] public bool ClipCompressOnBluetooth { get; set; } = true;
    [JsonPropertyName("clipMaxImageMb")] public int ClipMaxImageMb { get; set; } = 15;
    [JsonPropertyName("micCaptureMode")] public string MicCaptureMode { get; set; } = "AUTO"; // AUTO | ALWAYS
    [JsonPropertyName("micCodec")] public string MicCodec { get; set; } = "OPUS";            // OPUS | PCM16
    [JsonPropertyName("micInputGain")] public float MicInputGain { get; set; } = 1.0f;
    [JsonPropertyName("micHighPass")] public bool MicHighPass { get; set; } = false;
    [JsonPropertyName("micNoiseGate")] public bool MicNoiseGate { get; set; } = false;
    [JsonPropertyName("micNoiseSuppression")] public bool MicNoiseSuppression { get; set; } = false;
    [JsonPropertyName("defaultPhoneToPcMode")] public string DefaultPhoneToPcMode { get; set; } = "ASK";
    [JsonPropertyName("stagingAutoCleanHours")] public int StagingAutoCleanHours { get; set; } = 24;
    [JsonPropertyName("autoCopyTempDropsToClipboard")] public bool AutoCopyTempDropsToClipboard { get; set; } = false;
    [JsonPropertyName("revision")] public long Revision { get; set; }
    [JsonPropertyName("sender")] public string Sender { get; set; } = "PC";
}

public sealed class PeerCapabilitiesPayload
{
    [JsonPropertyName("deviceId")] public string DeviceId { get; set; } = "";
    [JsonPropertyName("deviceName")] public string DeviceName { get; set; } = "";
    [JsonPropertyName("deviceType")] public string DeviceType { get; set; } = "PHONE"; // PHONE | TABLET | PC
    [JsonPropertyName("sendMic")] public bool SendMic { get; set; } = true;
    [JsonPropertyName("recvMic")] public bool RecvMic { get; set; } = false;
    [JsonPropertyName("sendClipboard")] public bool SendClipboard { get; set; } = true;
    [JsonPropertyName("recvClipboard")] public bool RecvClipboard { get; set; } = true;
    [JsonPropertyName("sendFiles")] public bool SendFiles { get; set; } = true;
    [JsonPropertyName("recvFiles")] public bool RecvFiles { get; set; } = true;
    [JsonPropertyName("shareHotspot")] public bool ShareHotspot { get; set; } = false;
    [JsonPropertyName("recvHotspot")] public bool RecvHotspot { get; set; } = false;
    [JsonPropertyName("hotspotActive")] public bool HotspotActive { get; set; } = false;
    [JsonPropertyName("btMac")] public string BtMac { get; set; } = "";
    [JsonPropertyName("meshPort")] public int MeshPort { get; set; } = ProtocolConstants.DefaultMeshTcpPort;
    [JsonPropertyName("revision")] public long Revision { get; set; }
}

public sealed class HotspotCmdPayload
{
    [JsonPropertyName("action")] public string Action { get; set; } = "STATUS"; // STATUS | START | STOP
    [JsonPropertyName("requesterDeviceId")] public string RequesterDeviceId { get; set; } = "";
    [JsonPropertyName("requesterName")] public string RequesterName { get; set; } = "";
    [JsonPropertyName("autoOffMinutes")] public int AutoOffMinutes { get; set; } = 0;
}

public sealed class HotspotStatusPayload
{
    [JsonPropertyName("ok")] public bool Ok { get; set; }
    [JsonPropertyName("active")] public bool Active { get; set; }
    [JsonPropertyName("ssid")] public string Ssid { get; set; } = "";
    [JsonPropertyName("passphrase")] public string Passphrase { get; set; } = "";
    [JsonPropertyName("security")] public string Security { get; set; } = "WPA2"; // WPA2 | WPA3 | OPEN
    [JsonPropertyName("band")] public string Band { get; set; } = "5GHz";
    [JsonPropertyName("batteryPct")] public int BatteryPct { get; set; } = -1;
    [JsonPropertyName("networkType")] public string NetworkType { get; set; } = "";
    [JsonPropertyName("hostDeviceId")] public string HostDeviceId { get; set; } = "";
    [JsonPropertyName("hostDeviceName")] public string HostDeviceName { get; set; } = "";
    [JsonPropertyName("detail")] public string Detail { get; set; } = "";
}

public sealed class MeshDirectoryEntry
{
    [JsonPropertyName("deviceId")] public string DeviceId { get; set; } = "";
    [JsonPropertyName("deviceName")] public string DeviceName { get; set; } = "";
    [JsonPropertyName("deviceType")] public string DeviceType { get; set; } = "PHONE";
    [JsonPropertyName("transport")] public string Transport { get; set; } = "";
    [JsonPropertyName("sendMic")] public bool SendMic { get; set; } = true;
    [JsonPropertyName("recvClipboard")] public bool RecvClipboard { get; set; } = true;
    [JsonPropertyName("recvFiles")] public bool RecvFiles { get; set; } = true;
    [JsonPropertyName("shareHotspot")] public bool ShareHotspot { get; set; } = false;
    [JsonPropertyName("hotspotActive")] public bool HotspotActive { get; set; } = false;
    [JsonPropertyName("batteryPct")] public int BatteryPct { get; set; } = -1;
}

public sealed class MeshDirectoryPayload
{
    [JsonPropertyName("hubDeviceId")] public string HubDeviceId { get; set; } = "";
    [JsonPropertyName("hubDeviceName")] public string HubDeviceName { get; set; } = "";
    [JsonPropertyName("peers")] public List<MeshDirectoryEntry> Peers { get; set; } = new();
}

public sealed class HelloPayload
{
    [JsonPropertyName("deviceId")] public string DeviceId { get; set; } = "";
    [JsonPropertyName("deviceName")] public string DeviceName { get; set; } = "Android Phone";
    [JsonPropertyName("deviceType")] public string DeviceType { get; set; } = "PHONE"; // PHONE | TABLET | PC
    [JsonPropertyName("transport")] public string Transport { get; set; } = "LAN";
    [JsonPropertyName("channel")] public string Channel { get; set; } = "PRIMARY"; // PRIMARY | DATA | FILE | MESH
    [JsonPropertyName("codec")] public string Codec { get; set; } = "OPUS";
    [JsonPropertyName("sampleRate")] public int SampleRate { get; set; } = 48000;
    [JsonPropertyName("channels")] public int Channels { get; set; } = 1;
    [JsonPropertyName("frameMs")] public int FrameMs { get; set; } = 20;
    [JsonPropertyName("appVersion")] public string AppVersion { get; set; } = "3.0.0";
    [JsonPropertyName("remoteMode")] public bool RemoteMode { get; set; }
    [JsonPropertyName("features")] public FeatureSyncPayload? Features { get; set; }
    [JsonPropertyName("appearance")] public AppearanceSyncPayload? Appearance { get; set; }
    [JsonPropertyName("settings")] public SettingsSyncPayload? Settings { get; set; }
    [JsonPropertyName("capabilities")] public PeerCapabilitiesPayload? Capabilities { get; set; }
}

public sealed class HelloAckPayload
{
    [JsonPropertyName("accepted")] public bool Accepted { get; set; } = true;
    [JsonPropertyName("role")] public string Role { get; set; } = "ACTIVE";
    [JsonPropertyName("captureActive")] public bool CaptureActive { get; set; }
    [JsonPropertyName("pcName")] public string PcName { get; set; } = Environment.MachineName;
    [JsonPropertyName("pcId")] public string PcId { get; set; } = "";
    [JsonPropertyName("lanIp")] public string LanIp { get; set; } = "";
    [JsonPropertyName("lanMac")] public string LanMac { get; set; } = "";
    [JsonPropertyName("tailscaleIp")] public string TailscaleIp { get; set; } = "";
    [JsonPropertyName("udpPort")] public int UdpPort { get; set; } = ProtocolConstants.DefaultUdpPort;
    [JsonPropertyName("tcpPort")] public int TcpPort { get; set; } = ProtocolConstants.DefaultTcpPort;
    [JsonPropertyName("filePort")] public int FilePort { get; set; } = ProtocolConstants.DefaultFilePort;
    [JsonPropertyName("btMac")] public string BtMac { get; set; } = "";
    [JsonPropertyName("features")] public FeatureSyncPayload? Features { get; set; }
    [JsonPropertyName("appearance")] public AppearanceSyncPayload? Appearance { get; set; }
    [JsonPropertyName("settings")] public SettingsSyncPayload? Settings { get; set; }
    [JsonPropertyName("capabilities")] public PeerCapabilitiesPayload? Capabilities { get; set; }
}

public sealed class CmdCapturePayload
{
    [JsonPropertyName("capture")] public bool Capture { get; set; }
    [JsonPropertyName("role")] public string Role { get; set; } = "ACTIVE";
    [JsonPropertyName("reason")] public string Reason { get; set; } = "";
}

public sealed class PhoneStatusPayload
{
    [JsonPropertyName("state")] public string State { get; set; } = "IDLE";
    [JsonPropertyName("yieldedBy")] public string YieldedBy { get; set; } = "";
    [JsonPropertyName("batteryPct")] public int BatteryPct { get; set; } = -1;
    [JsonPropertyName("encodeUs")] public long EncodeUs { get; set; }
    [JsonPropertyName("detail")] public string Detail { get; set; } = "";
}

public sealed class DiscoveryReplyPayload
{
    [JsonPropertyName("pcId")] public string PcId { get; set; } = "";
    [JsonPropertyName("pcName")] public string PcName { get; set; } = Environment.MachineName;
    [JsonPropertyName("lanIp")] public string LanIp { get; set; } = "";
    [JsonPropertyName("lanMac")] public string LanMac { get; set; } = "";
    [JsonPropertyName("tailscaleIp")] public string TailscaleIp { get; set; } = "";
    [JsonPropertyName("udpPort")] public int UdpPort { get; set; } = ProtocolConstants.DefaultUdpPort;
    [JsonPropertyName("tcpPort")] public int TcpPort { get; set; } = ProtocolConstants.DefaultTcpPort;
    [JsonPropertyName("filePort")] public int FilePort { get; set; } = ProtocolConstants.DefaultFilePort;
    [JsonPropertyName("btMac")] public string BtMac { get; set; } = "";
    [JsonPropertyName("micNeeded")] public bool MicNeeded { get; set; }
    [JsonPropertyName("masterEnabled")] public bool MasterEnabled { get; set; }
}

public sealed class GoodbyePayload
{
    [JsonPropertyName("reason")] public string Reason { get; set; } = "";
}

public sealed class ClipTextPayload
{
    [JsonPropertyName("clipId")] public string ClipId { get; set; } = "";
    [JsonPropertyName("sha256")] public string Sha256 { get; set; } = "";
    [JsonPropertyName("canonicalSha256")] public string CanonicalSha256 { get; set; } = "";
    [JsonPropertyName("originDeviceId")] public string OriginDeviceId { get; set; } = "";
    [JsonPropertyName("originDeviceName")] public string OriginDeviceName { get; set; } = "";
    [JsonPropertyName("text")] public string Text { get; set; } = "";
    [JsonPropertyName("isSensitive")] public bool IsSensitive { get; set; }
    [JsonPropertyName("timestampUtcMs")] public long TimestampUtcMs { get; set; }
    [JsonPropertyName("hopCount")] public int HopCount { get; set; }
    [JsonPropertyName("seenBy")] public List<string> SeenBy { get; set; } = new();
}

public sealed class ClipImageMetaPayload
{
    [JsonPropertyName("clipId")] public string ClipId { get; set; } = "";
    [JsonPropertyName("sha256")] public string Sha256 { get; set; } = "";
    [JsonPropertyName("originDeviceId")] public string OriginDeviceId { get; set; } = "";
    [JsonPropertyName("originDeviceName")] public string OriginDeviceName { get; set; } = "";
    [JsonPropertyName("mimeType")] public string MimeType { get; set; } = "image/png";
    [JsonPropertyName("byteLength")] public int ByteLength { get; set; }
    [JsonPropertyName("totalChunks")] public int TotalChunks { get; set; }
    [JsonPropertyName("isSensitive")] public bool IsSensitive { get; set; }
    [JsonPropertyName("timestampUtcMs")] public long TimestampUtcMs { get; set; }
    [JsonPropertyName("hopCount")] public int HopCount { get; set; }
    [JsonPropertyName("seenBy")] public List<string> SeenBy { get; set; } = new();
}

public sealed class FileOfferPayload
{
    [JsonPropertyName("transferId")] public string TransferId { get; set; } = "";
    [JsonPropertyName("batchId")] public string BatchId { get; set; } = "";
    [JsonPropertyName("batchIndex")] public int BatchIndex { get; set; }
    [JsonPropertyName("batchTotal")] public int BatchTotal { get; set; } = 1;
    [JsonPropertyName("fileName")] public string FileName { get; set; } = "";
    [JsonPropertyName("mimeType")] public string MimeType { get; set; } = "application/octet-stream";
    [JsonPropertyName("fileSize")] public long FileSize { get; set; }
    [JsonPropertyName("sha256")] public string Sha256 { get; set; } = "";
    [JsonPropertyName("action")] public string Action { get; set; } = FileTransferActions.FloatingCard;
    [JsonPropertyName("persistence")] public string Persistence { get; set; } = FilePersistenceModes.Temporary;
    [JsonPropertyName("originDeviceId")] public string OriginDeviceId { get; set; } = "";
    [JsonPropertyName("originDeviceName")] public string OriginDeviceName { get; set; } = "";
    [JsonPropertyName("targetDeviceId")] public string TargetDeviceId { get; set; } = "";
}

public sealed class FileCompletePayload
{
    [JsonPropertyName("transferId")] public string TransferId { get; set; } = "";
    [JsonPropertyName("batchId")] public string BatchId { get; set; } = "";
    [JsonPropertyName("sha256")] public string Sha256 { get; set; } = "";
    [JsonPropertyName("ok")] public bool Ok { get; set; } = true;
    [JsonPropertyName("error")] public string Error { get; set; } = "";
}

public sealed class FileAckPayload
{
    [JsonPropertyName("transferId")] public string TransferId { get; set; } = "";
    [JsonPropertyName("status")] public string Status { get; set; } = "DELIVERED"; // ACCEPTED|DELIVERED|SAVED|CANCELLED|ERROR
    [JsonPropertyName("detail")] public string Detail { get; set; } = "";
}

public static class BinaryChunkCodec
{
    public static byte[] EncodeClipImageChunk(string clipId, int chunkIndex, ReadOnlySpan<byte> chunkBytes)
    {
        byte[] idBytes = Encoding.UTF8.GetBytes(clipId);
        var buf = new byte[4 + idBytes.Length + 4 + chunkBytes.Length];
        BinaryPrimitives.WriteInt32LittleEndian(buf.AsSpan(0, 4), idBytes.Length);
        Buffer.BlockCopy(idBytes, 0, buf, 4, idBytes.Length);
        BinaryPrimitives.WriteInt32LittleEndian(buf.AsSpan(4 + idBytes.Length, 4), chunkIndex);
        chunkBytes.CopyTo(buf.AsSpan(8 + idBytes.Length));
        return buf;
    }

    public static bool TryDecodeClipImageChunk(byte[] payload, out string clipId, out int chunkIndex, out byte[] data)
    {
        clipId = "";
        chunkIndex = 0;
        data = Array.Empty<byte>();
        if (payload.Length < 8) return false;
        int idLen = BinaryPrimitives.ReadInt32LittleEndian(payload.AsSpan(0, 4));
        if (idLen <= 0 || idLen > 128 || payload.Length < 8 + idLen) return false;
        clipId = Encoding.UTF8.GetString(payload, 4, idLen);
        chunkIndex = BinaryPrimitives.ReadInt32LittleEndian(payload.AsSpan(4 + idLen, 4));
        int dataLen = payload.Length - (8 + idLen);
        data = dataLen == 0 ? Array.Empty<byte>() : payload.AsSpan(8 + idLen, dataLen).ToArray();
        return true;
    }

    public static byte[] EncodeFileChunk(string transferId, long offset, ReadOnlySpan<byte> chunkBytes)
    {
        byte[] idBytes = Encoding.UTF8.GetBytes(transferId);
        var buf = new byte[4 + idBytes.Length + 8 + chunkBytes.Length];
        BinaryPrimitives.WriteInt32LittleEndian(buf.AsSpan(0, 4), idBytes.Length);
        Buffer.BlockCopy(idBytes, 0, buf, 4, idBytes.Length);
        BinaryPrimitives.WriteInt64LittleEndian(buf.AsSpan(4 + idBytes.Length, 8), offset);
        chunkBytes.CopyTo(buf.AsSpan(12 + idBytes.Length));
        return buf;
    }

    public static bool TryDecodeFileChunk(byte[] payload, out string transferId, out long offset, out ReadOnlyMemory<byte> data)
    {
        transferId = "";
        offset = 0;
        data = ReadOnlyMemory<byte>.Empty;
        if (payload.Length < 12) return false;
        int idLen = BinaryPrimitives.ReadInt32LittleEndian(payload.AsSpan(0, 4));
        if (idLen <= 0 || idLen > 128 || payload.Length < 12 + idLen) return false;
        transferId = Encoding.UTF8.GetString(payload, 4, idLen);
        offset = BinaryPrimitives.ReadInt64LittleEndian(payload.AsSpan(4 + idLen, 8));
        int dataStart = 12 + idLen;
        data = payload.AsMemory(dataStart, payload.Length - dataStart);
        return true;
    }
}

public sealed class ConnectedPhoneInfo
{
    public string DeviceId { get; set; } = "";
    public string DeviceName { get; set; } = "";
    public string DeviceType { get; set; } = "PHONE";
    public TransportKind Transport { get; set; }
    public CodecKind Codec { get; set; }
    public bool IsActive { get; set; }
    public bool IsPrimary { get; set; }
    public bool IsYielded { get; set; }
    public string YieldedBy { get; set; } = "";
    public bool IsPhoneMuted { get; set; }
    public int BatteryPct { get; set; } = -1;
    public double RttMs { get; set; }
    public double JitterMs { get; set; }
    public double PacketLossPct { get; set; }
    public long EncodeUs { get; set; }
    public DateTime LastSeenUtc { get; set; } = DateTime.UtcNow;
    public string EndpointLabel { get; set; } = "";
    public bool HasReliableDataLane { get; set; }
    public bool HasBulkFileLane { get; set; }
    public bool SendMic { get; set; } = true;
    public bool SendClipboard { get; set; } = true;
    public bool RecvClipboard { get; set; } = true;
    public bool SendFiles { get; set; } = true;
    public bool RecvFiles { get; set; } = true;
    public bool ShareHotspot { get; set; } = false;
    public bool HotspotActive { get; set; } = false;
    public string BtMac { get; set; } = "";
}

public sealed class LiveTelemetrySnapshot
{
    public MicIndicatorState IndicatorState { get; init; }
    public bool MasterEnabled { get; init; }
    public bool MicEnabled { get; init; }
    public bool ClipboardEnabled { get; init; }
    public bool FilesEnabled { get; init; }
    public bool SendClipboard { get; init; }
    public bool RecvClipboard { get; init; }
    public bool SendFiles { get; init; }
    public bool RecvFiles { get; init; }
    public bool RecvMic { get; init; }
    public bool RecvHotspot { get; init; }
    public bool TailscaleEnabled { get; init; }
    public bool PcMuted { get; init; }
    public bool PcMicRequested { get; init; }
    public string ActiveWindowsApp { get; init; } = "";
    public string ActivePhoneName { get; init; } = "";
    public string ActivePhoneId { get; init; } = "";
    public TransportKind ActiveTransport { get; init; }
    public CodecKind ActiveCodec { get; init; }
    public bool ActiveHasDataLane { get; init; }
    public bool ActiveHasFileLane { get; init; }
    public double RttMs { get; init; }
    public double JitterMs { get; init; }
    public double PacketLossPct { get; init; }
    public double DecodeMs { get; init; }
    public long PhoneEncodeUs { get; init; }
    public float RmsLevel { get; init; }
    public float PeakLevel { get; init; }
    public float DbFs { get; init; }
    public float[] SpectrumBars { get; init; } = new float[12];
    public string StatusText { get; init; } = "";
    public string ErrorText { get; init; } = "";
    public bool AudioStalled { get; init; }
    public bool BleAdvertising { get; init; }
    public bool BtServerRunning { get; init; }
    public int JitterBufferDepthFrames { get; init; }
    public long PacketsReceived { get; init; }
    public long PacketsLost { get; init; }
    public List<ConnectedPhoneInfo> ConnectedPhones { get; init; } = new();
}

public static class ProtocolConstants
{
    public const byte Magic0 = 0x42; // 'B'
    public const byte Magic1 = 0x50; // 'P'
    public const byte Version = 1;
    public const int HeaderSize = 16;
    public const int MaxPayloadSize = 4 * 1024 * 1024; // 4 MB frame limit for TCP reliable streams
    public const int DefaultDiscoveryPort = 48819;
    public const int DefaultUdpPort = 48820;
    public const int DefaultTcpPort = 48821;
    public const int DefaultWakePort = 48822;
    public const int DefaultFilePort = 48823;
    public const int DefaultMeshTcpPort = 48824;
    public const int DefaultMeshDiscoveryPort = 48825;
    public const int MaxRelayHops = 2;
    public const int SampleRate = 48000;
    public const int Channels = 1;
    public const int FrameMs = 20;
    public const int FrameSamples = SampleRate * FrameMs / 1000; // 960
    public const ushort BleCompanyId = 0xFFFF;
    public const string DiscoveryMagic = "BPHN_DISCOVER_V1";
    public const string MeshDiscoveryMagic = "BPHN_MESH_V1";
    public const string WakeMagic = "BPHN_WAKE";
    public static readonly Guid RfcommServiceUuid = new("7b425048-4e00-4e45-5400-42524f4b454e");
    public static readonly Guid MeshRfcommServiceUuid = new("7b425048-4e00-4d45-5348-42524f4b454e");

    public static TransportKind ParseTransport(string? s) => (s ?? "").ToUpperInvariant() switch
    {
        "USB" => TransportKind.Usb,
        "LAN" or "WIFI" => TransportKind.Lan,
        "TAILSCALE" or "TS" => TransportKind.Tailscale,
        "BT" or "BLUETOOTH" => TransportKind.Bluetooth,
        _ => TransportKind.Lan
    };

    public static string TransportShortName(TransportKind k) => k switch
    {
        TransportKind.Usb => "USB",
        TransportKind.Lan => "Wi-Fi",
        TransportKind.Tailscale => "Tailscale",
        TransportKind.Bluetooth => "BT",
        _ => "—"
    };

    public static int TransportPriority(TransportKind k) => k switch
    {
        TransportKind.Usb => 4,
        TransportKind.Lan => 3,
        TransportKind.Tailscale => 2,
        TransportKind.Bluetooth => 1,
        _ => 0
    };
}
