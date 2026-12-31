using System.Collections.Concurrent;
using System.Security.Cryptography;
using System.Text;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;

namespace BrokenPhone.Core.Clipboard;

public enum ClipItemKind
{
    Text = 0,
    Link = 1,
    Image = 2
}

public sealed class SyncedClipEntry
{
    public string ClipId { get; init; } = "";
    public ClipItemKind Kind { get; init; }
    public string Direction { get; init; } = ""; // e.g. "PC → Mesh", "OnePlus 15 → PC"
    public string Preview { get; init; } = "";
    public string? FullText { get; init; }
    public byte[]? ImageBytes { get; init; }
    public string MimeType { get; init; } = "text/plain";
    public int ByteSize { get; init; }
    public DateTime TimestampLocal { get; init; } = DateTime.Now;
}

/// <summary>
/// Loop-proof multi-device clipboard sync engine (PC Hub + Mesh Relay):
/// 5-layer anti-loop guarantee:
/// 1) Immutable causal envelope (clipId, originDeviceId, hopCount <= MaxRelayHops, seenBy[])
/// 2) Origin reflection kill (originDeviceId == self -> immediate drop)
/// 3) Cycle kill (self in seenBy[] -> immediate drop)
/// 4) 10-minute / 512-entry seen clipId LRU ledger (immune to high-latency BT/Tailscale loops)
/// 5) Canonical SHA-256 content ledger (CRLF-normalized text & image hash, 15s remote / 2s local debounce)
/// Plus strict directional permissions: SendClipboard gates outbound, RecvClipboard gates local apply!
/// </summary>
public sealed class ClipboardSyncEngine
{
    private sealed class IncomingImageAssembly
    {
        public string SenderDeviceId { get; init; } = "";
        public ClipImageMetaPayload Meta { get; init; } = new();
        public byte[]?[] Chunks { get; init; } = Array.Empty<byte[]?>();
        public int ReceivedCount;
        public DateTime CreatedUtc { get; init; } = DateTime.UtcNow;
    }

    private readonly TransportOrchestrator _orchestrator;
    private readonly ConcurrentDictionary<string, IncomingImageAssembly> _inFlightImages = new();
    private readonly object _guardLock = new();
    private readonly LinkedList<SyncedClipEntry> _history = new();
    private readonly Queue<string> _seenClipIdOrder = new();
    private readonly Dictionary<string, DateTime> _seenClipIds = new(StringComparer.Ordinal);
    private readonly Dictionary<string, DateTime> _recentRemoteHashes = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, DateTime> _recentSentHashes = new(StringComparer.OrdinalIgnoreCase);

    private const int MaxDedupClipIds = 512;
    private static readonly TimeSpan ClipIdTtl = TimeSpan.FromMinutes(10);
    private static readonly TimeSpan RemoteHashSuppressWindow = TimeSpan.FromSeconds(15);
    private static readonly TimeSpan LocalHashSuppressWindow = TimeSpan.FromSeconds(2.0);
    private int _seq;

    public event Action<string>? RemoteTextReceived;
    public event Action<byte[], string>? RemoteImageReceived; // (bytes, mimeType)
    public event Action<SyncedClipEntry>? HistoryUpdated;

    public ClipboardSyncEngine(TransportOrchestrator orchestrator)
    {
        _orchestrator = orchestrator;
        _orchestrator.ClipboardPacketReceived += OnClipboardPacket;
    }

    public List<SyncedClipEntry> GetHistorySnapshot()
    {
        lock (_guardLock)
        {
            return _history.ToList();
        }
    }

    public void ClearHistory()
    {
        lock (_guardLock)
        {
            _history.Clear();
        }
        HistoryUpdated?.Invoke(new SyncedClipEntry { ClipId = "CLEARED" });
    }

    public bool IsSuppressedEcho(string sha256)
    {
        if (string.IsNullOrWhiteSpace(sha256)) return false;
        DateTime now = DateTime.UtcNow;
        lock (_guardLock)
        {
            PruneHashCachesLocked(now);
            if (_recentRemoteHashes.TryGetValue(sha256, out var remoteTs) && (now - remoteTs) < RemoteHashSuppressWindow)
                return true;
            if (_recentSentHashes.TryGetValue(sha256, out var sentTs) && (now - sentTs) < LocalHashSuppressWindow)
                return true;
            return false;
        }
    }

    public async Task<bool> SendLocalTextAsync(string text, bool isSensitive = false)
    {
        if (!_orchestrator.MasterEnabled || !_orchestrator.Config.SendClipboard) return false;
        if (string.IsNullOrEmpty(text)) return false;
        if (isSensitive && _orchestrator.Config.ClipIgnoreSensitive) return false;

        if (text.Length > 512 * 1024)
            text = text[..(512 * 1024)];

        string rawHash = ComputeSha256(Encoding.UTF8.GetBytes(text));
        string canonicalHash = ComputeCanonicalTextSha256(text);
        if (IsSuppressedEcho(rawHash) || IsSuppressedEcho(canonicalHash)) return false;

        string selfId = _orchestrator.Config.PcId;
        string clipId = $"{selfId[..Math.Min(6, selfId.Length)]}_{Guid.NewGuid():N}"[..16];
        DateTime now = DateTime.UtcNow;

        lock (_guardLock)
        {
            RecordClipIdLocked(clipId, now);
            _recentSentHashes[rawHash] = now;
            _recentSentHashes[canonicalHash] = now;
        }

        var payload = new ClipTextPayload
        {
            ClipId = clipId,
            Sha256 = rawHash,
            CanonicalSha256 = canonicalHash,
            OriginDeviceId = selfId,
            OriginDeviceName = Environment.MachineName,
            Text = text,
            IsSensitive = isSensitive,
            TimestampUtcMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
            HopCount = 0,
            SeenBy = new List<string> { selfId }
        };

        var pkt = BmicPacket.CreateJson(PacketType.ClipText, payload, NextSeq());
        bool sent = await _orchestrator.BroadcastClipboardTextAsync(pkt, excludeDeviceId: null, seenBy: null, originDeviceId: selfId).ConfigureAwait(false);
        if (sent)
        {
            var entry = new SyncedClipEntry
            {
                ClipId = clipId,
                Kind = LooksLikeUrl(text) ? ClipItemKind.Link : ClipItemKind.Text,
                Direction = "PC → Devices",
                Preview = MakeTextPreview(text),
                FullText = text,
                MimeType = "text/plain",
                ByteSize = Encoding.UTF8.GetByteCount(text),
                TimestampLocal = DateTime.Now
            };
            PushHistory(entry);
        }
        return sent;
    }

    public async Task<bool> SendLocalImageAsync(byte[] imageBytes, string mimeType = "image/png", bool isSensitive = false)
    {
        if (!_orchestrator.MasterEnabled || !_orchestrator.Config.SendClipboard || !_orchestrator.Config.ClipSyncImages)
            return false;
        if (imageBytes == null || imageBytes.Length == 0) return false;
        if (isSensitive && _orchestrator.Config.ClipIgnoreSensitive) return false;

        int maxBytes = Math.Clamp(_orchestrator.Config.ClipMaxImageMb, 1, 50) * 1024 * 1024;
        if (imageBytes.Length > maxBytes) return false;

        string hash = ComputeSha256(imageBytes);
        if (IsSuppressedEcho(hash)) return false;

        string selfId = _orchestrator.Config.PcId;
        string clipId = $"{selfId[..Math.Min(6, selfId.Length)]}_{Guid.NewGuid():N}"[..16];
        DateTime now = DateTime.UtcNow;

        lock (_guardLock)
        {
            RecordClipIdLocked(clipId, now);
            _recentSentHashes[hash] = now;
        }

        string safeMime = string.IsNullOrWhiteSpace(mimeType) ? "image/png" : mimeType;
        bool sent = await BroadcastImageBytesAsync(
            clipId, hash, selfId, Environment.MachineName, imageBytes, safeMime, isSensitive,
            hopCount: 0, seenBy: new List<string> { selfId }, excludeDeviceId: null).ConfigureAwait(false);

        if (sent)
        {
            PushHistory(new SyncedClipEntry
            {
                ClipId = clipId,
                Kind = ClipItemKind.Image,
                Direction = "PC → Devices",
                Preview = $"Image ({FormatBytes(imageBytes.Length)})",
                ImageBytes = imageBytes,
                MimeType = safeMime,
                ByteSize = imageBytes.Length,
                TimestampLocal = DateTime.Now
            });
        }
        return sent;
    }

    private async Task<bool> BroadcastImageBytesAsync(
        string clipId,
        string hash,
        string originDeviceId,
        string originDeviceName,
        byte[] imageBytes,
        string mimeType,
        bool isSensitive,
        int hopCount,
        List<string> seenBy,
        string? excludeDeviceId)
    {
        bool isBt = _orchestrator.GetPeerTransport() == TransportKind.Bluetooth;
        int chunkSize = isBt ? 16 * 1024 : 48 * 1024;
        int totalChunks = Math.Max(1, (imageBytes.Length + chunkSize - 1) / chunkSize);

        var meta = new ClipImageMetaPayload
        {
            ClipId = clipId,
            Sha256 = hash,
            OriginDeviceId = originDeviceId,
            OriginDeviceName = originDeviceName,
            MimeType = mimeType,
            ByteLength = imageBytes.Length,
            TotalChunks = totalChunks,
            IsSensitive = isSensitive,
            TimestampUtcMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
            HopCount = hopCount,
            SeenBy = seenBy
        };

        var seenSet = new HashSet<string>(seenBy, StringComparer.Ordinal);
        if (!await _orchestrator.BroadcastClipboardReliableAsync(
                BmicPacket.CreateJson(PacketType.ClipImageMeta, meta, NextSeq()),
                excludeDeviceId, seenSet, originDeviceId).ConfigureAwait(false))
        {
            return false;
        }

        for (int i = 0; i < totalChunks; i++)
        {
            int offset = i * chunkSize;
            int len = Math.Min(chunkSize, imageBytes.Length - offset);
            byte[] encoded = BinaryChunkCodec.EncodeClipImageChunk(clipId, i, imageBytes.AsSpan(offset, len));
            var chunkPkt = new BmicPacket
            {
                Type = PacketType.ClipImageChunk,
                Seq = NextSeq(),
                TimestampMs = (uint)(Environment.TickCount64 & 0xFFFFFFFF),
                Payload = encoded
            };
            if (!await _orchestrator.BroadcastClipboardReliableAsync(chunkPkt, excludeDeviceId, seenSet, originDeviceId).ConfigureAwait(false))
                return false;
        }
        return true;
    }

    private void OnClipboardPacket(string deviceId, BmicPacket pkt)
    {
        if (!_orchestrator.MasterEnabled) return;
        // If PC has completely disabled clipboard in both directions, ignore.
        if (!_orchestrator.Config.RecvClipboard && !_orchestrator.Config.SendClipboard) return;

        string selfId = _orchestrator.Config.PcId;

        switch (pkt.Type)
        {
            case PacketType.ClipText:
            {
                var p = pkt.DeserializeJson<ClipTextPayload>();
                if (p == null || string.IsNullOrEmpty(p.Text)) return;
                if (p.IsSensitive && _orchestrator.Config.ClipIgnoreSensitive) return;

                // Layer 1 & 2: Origin Reflection & Cycle Kill
                if (!string.IsNullOrWhiteSpace(p.OriginDeviceId) &&
                    string.Equals(p.OriginDeviceId, selfId, StringComparison.Ordinal))
                    return;
                if (p.SeenBy != null && p.SeenBy.Contains(selfId, StringComparer.Ordinal))
                    return;

                string rawHash = string.IsNullOrWhiteSpace(p.Sha256)
                    ? ComputeSha256(Encoding.UTF8.GetBytes(p.Text))
                    : p.Sha256;
                string canonicalHash = string.IsNullOrWhiteSpace(p.CanonicalSha256)
                    ? ComputeCanonicalTextSha256(p.Text)
                    : p.CanonicalSha256;
                string clipId = string.IsNullOrWhiteSpace(p.ClipId) ? Guid.NewGuid().ToString("N")[..12] : p.ClipId;

                DateTime now = DateTime.UtcNow;
                lock (_guardLock)
                {
                    PruneExpiredClipIdsLocked(now);
                    PruneHashCachesLocked(now);

                    // Layer 4: 10-minute seen clipId ledger (absorbs UDP+TCP dual-lane & triangle mesh duplicates!)
                    if (!string.IsNullOrWhiteSpace(p.ClipId) && _seenClipIds.ContainsKey(p.ClipId))
                        return;

                    // Layer 5: Canonical content dedup for rapid duplicate packets without clipId
                    if (string.IsNullOrWhiteSpace(p.ClipId) &&
                        _recentRemoteHashes.TryGetValue(canonicalHash, out var prevTs) &&
                        (now - prevTs).TotalSeconds < 2.5)
                    {
                        return;
                    }

                    RecordClipIdLocked(clipId, now);
                    _recentRemoteHashes[rawHash] = now;
                    _recentRemoteHashes[canonicalHash] = now;
                }

                string originName = !string.IsNullOrWhiteSpace(p.OriginDeviceName)
                    ? p.OriginDeviceName
                    : _orchestrator.GetPeerName(string.IsNullOrWhiteSpace(p.OriginDeviceId) ? deviceId : p.OriginDeviceId);

                // Local Apply ONLY when PC's Receive Clipboard toggle is ON
                if (_orchestrator.Config.RecvClipboard)
                {
                    PushHistory(new SyncedClipEntry
                    {
                        ClipId = clipId,
                        Kind = LooksLikeUrl(p.Text) ? ClipItemKind.Link : ClipItemKind.Text,
                        Direction = $"{originName} → PC",
                        Preview = MakeTextPreview(p.Text),
                        FullText = p.Text,
                        MimeType = "text/plain",
                        ByteSize = Encoding.UTF8.GetByteCount(p.Text),
                        TimestampLocal = DateTime.Now
                    });
                    RemoteTextReceived?.Invoke(p.Text);
                }

                // Bounded Hub Relay (hopCount < MaxRelayHops) to all other eligible connected devices!
                if (p.HopCount < ProtocolConstants.MaxRelayHops)
                {
                    var nextSeen = new List<string>(p.SeenBy ?? new List<string>());
                    if (!string.IsNullOrWhiteSpace(p.OriginDeviceId) && !nextSeen.Contains(p.OriginDeviceId, StringComparer.Ordinal))
                        nextSeen.Add(p.OriginDeviceId);
                    if (!string.IsNullOrWhiteSpace(deviceId) && !nextSeen.Contains(deviceId, StringComparer.Ordinal))
                        nextSeen.Add(deviceId);
                    if (!nextSeen.Contains(selfId, StringComparer.Ordinal))
                        nextSeen.Add(selfId);

                    var relayPayload = new ClipTextPayload
                    {
                        ClipId = clipId,
                        Sha256 = rawHash,
                        CanonicalSha256 = canonicalHash,
                        OriginDeviceId = string.IsNullOrWhiteSpace(p.OriginDeviceId) ? deviceId : p.OriginDeviceId,
                        OriginDeviceName = originName,
                        Text = p.Text,
                        IsSensitive = p.IsSensitive,
                        TimestampUtcMs = p.TimestampUtcMs,
                        HopCount = p.HopCount + 1,
                        SeenBy = nextSeen
                    };
                    var seenSet = new HashSet<string>(nextSeen, StringComparer.Ordinal);
                    var relayPkt = BmicPacket.CreateJson(PacketType.ClipText, relayPayload, NextSeq());
                    _ = _orchestrator.BroadcastClipboardTextAsync(relayPkt, excludeDeviceId: deviceId, seenBy: seenSet, originDeviceId: relayPayload.OriginDeviceId);
                }
                break;
            }

            case PacketType.ClipImageMeta:
            {
                if (!_orchestrator.Config.ClipSyncImages) return;
                var meta = pkt.DeserializeJson<ClipImageMetaPayload>();
                if (meta == null || string.IsNullOrWhiteSpace(meta.ClipId) || meta.TotalChunks <= 0 || meta.TotalChunks > 4096)
                    return;
                if (meta.IsSensitive && _orchestrator.Config.ClipIgnoreSensitive) return;

                if (!string.IsNullOrWhiteSpace(meta.OriginDeviceId) &&
                    string.Equals(meta.OriginDeviceId, selfId, StringComparison.Ordinal))
                    return;
                if (meta.SeenBy != null && meta.SeenBy.Contains(selfId, StringComparer.Ordinal))
                    return;

                lock (_guardLock)
                {
                    PruneExpiredClipIdsLocked(DateTime.UtcNow);
                    if (_seenClipIds.ContainsKey(meta.ClipId)) return;
                }

                int maxBytes = Math.Clamp(_orchestrator.Config.ClipMaxImageMb, 1, 50) * 1024 * 1024;
                if (meta.ByteLength <= 0 || meta.ByteLength > maxBytes) return;

                PruneStaleImageAssemblies();
                _inFlightImages[meta.ClipId] = new IncomingImageAssembly
                {
                    SenderDeviceId = deviceId,
                    Meta = meta,
                    Chunks = new byte[]?[meta.TotalChunks]
                };
                break;
            }

            case PacketType.ClipImageChunk:
            {
                if (!_orchestrator.Config.ClipSyncImages) return;
                if (!BinaryChunkCodec.TryDecodeClipImageChunk(pkt.Payload, out string clipId, out int idx, out byte[] data))
                    return;
                if (!_inFlightImages.TryGetValue(clipId, out var asm)) return;
                if (idx < 0 || idx >= asm.Chunks.Length) return;

                bool completed = false;
                lock (asm)
                {
                    if (asm.Chunks[idx] == null)
                    {
                        asm.Chunks[idx] = data;
                        asm.ReceivedCount++;
                    }
                    completed = asm.ReceivedCount >= asm.Chunks.Length;
                }

                if (completed && _inFlightImages.TryRemove(clipId, out var done))
                {
                    using var ms = new MemoryStream(done.Meta.ByteLength);
                    foreach (var c in done.Chunks)
                    {
                        if (c != null) ms.Write(c, 0, c.Length);
                    }
                    byte[] fullBytes = ms.ToArray();
                    string actualHash = ComputeSha256(fullBytes);
                    if (!string.IsNullOrWhiteSpace(done.Meta.Sha256) &&
                        !string.Equals(actualHash, done.Meta.Sha256, StringComparison.OrdinalIgnoreCase))
                    {
                        return;
                    }

                    DateTime now = DateTime.UtcNow;
                    lock (_guardLock)
                    {
                        PruneExpiredClipIdsLocked(now);
                        if (_seenClipIds.ContainsKey(done.Meta.ClipId)) return;
                        RecordClipIdLocked(done.Meta.ClipId, now);
                        _recentRemoteHashes[actualHash] = now;
                    }

                    string originId = string.IsNullOrWhiteSpace(done.Meta.OriginDeviceId) ? done.SenderDeviceId : done.Meta.OriginDeviceId;
                    string originName = !string.IsNullOrWhiteSpace(done.Meta.OriginDeviceName)
                        ? done.Meta.OriginDeviceName
                        : _orchestrator.GetPeerName(originId);

                    if (_orchestrator.Config.RecvClipboard)
                    {
                        PushHistory(new SyncedClipEntry
                        {
                            ClipId = done.Meta.ClipId,
                            Kind = ClipItemKind.Image,
                            Direction = $"{originName} → PC",
                            Preview = $"Image ({FormatBytes(fullBytes.Length)})",
                            ImageBytes = fullBytes,
                            MimeType = done.Meta.MimeType,
                            ByteSize = fullBytes.Length,
                            TimestampLocal = DateTime.Now
                        });
                        RemoteImageReceived?.Invoke(fullBytes, done.Meta.MimeType);
                    }

                    if (done.Meta.HopCount < ProtocolConstants.MaxRelayHops)
                    {
                        var nextSeen = new List<string>(done.Meta.SeenBy ?? new List<string>());
                        if (!string.IsNullOrWhiteSpace(originId) && !nextSeen.Contains(originId, StringComparer.Ordinal))
                            nextSeen.Add(originId);
                        if (!string.IsNullOrWhiteSpace(done.SenderDeviceId) && !nextSeen.Contains(done.SenderDeviceId, StringComparer.Ordinal))
                            nextSeen.Add(done.SenderDeviceId);
                        if (!nextSeen.Contains(selfId, StringComparer.Ordinal))
                            nextSeen.Add(selfId);

                        _ = BroadcastImageBytesAsync(
                            done.Meta.ClipId,
                            actualHash,
                            originId,
                            originName,
                            fullBytes,
                            done.Meta.MimeType,
                            done.Meta.IsSensitive,
                            done.Meta.HopCount + 1,
                            nextSeen,
                            done.SenderDeviceId);
                    }
                }
                break;
            }
        }
    }

    private void RecordClipIdLocked(string clipId, DateTime now)
    {
        if (string.IsNullOrWhiteSpace(clipId)) return;
        if (!_seenClipIds.ContainsKey(clipId))
            _seenClipIdOrder.Enqueue(clipId);
        _seenClipIds[clipId] = now;
        while (_seenClipIdOrder.Count > MaxDedupClipIds)
        {
            string oldest = _seenClipIdOrder.Dequeue();
            _seenClipIds.Remove(oldest);
        }
    }

    private void PruneExpiredClipIdsLocked(DateTime now)
    {
        while (_seenClipIdOrder.Count > 0)
        {
            string head = _seenClipIdOrder.Peek();
            if (_seenClipIds.TryGetValue(head, out var ts) && (now - ts) <= ClipIdTtl)
                break;
            _seenClipIdOrder.Dequeue();
            _seenClipIds.Remove(head);
        }
    }

    private void PruneHashCachesLocked(DateTime now)
    {
        if (_recentRemoteHashes.Count > 32)
        {
            foreach (var k in _recentRemoteHashes.Where(kv => (now - kv.Value) > RemoteHashSuppressWindow).Select(kv => kv.Key).ToList())
                _recentRemoteHashes.Remove(k);
        }
        if (_recentSentHashes.Count > 32)
        {
            foreach (var k in _recentSentHashes.Where(kv => (now - kv.Value) > LocalHashSuppressWindow).Select(kv => kv.Key).ToList())
                _recentSentHashes.Remove(k);
        }
    }

    private void PushHistory(SyncedClipEntry entry)
    {
        lock (_guardLock)
        {
            _history.AddFirst(entry);
            while (_history.Count > 20)
                _history.RemoveLast();
        }
        HistoryUpdated?.Invoke(entry);
    }

    private void PruneStaleImageAssemblies()
    {
        var cutoff = DateTime.UtcNow.AddSeconds(-45);
        foreach (var kv in _inFlightImages)
        {
            if (kv.Value.CreatedUtc < cutoff)
                _inFlightImages.TryRemove(kv.Key, out _);
        }
    }

    public static string ComputeSha256(byte[] data)
        => Convert.ToHexString(SHA256.HashData(data)).ToLowerInvariant();

    public static string ComputeCanonicalTextSha256(string text)
    {
        string normalized = text.Replace("\r\n", "\n").Replace('\r', '\n');
        return ComputeSha256(Encoding.UTF8.GetBytes(normalized));
    }

    private static bool LooksLikeUrl(string s)
    {
        string t = s.Trim();
        return t.StartsWith("http://", StringComparison.OrdinalIgnoreCase)
            || t.StartsWith("https://", StringComparison.OrdinalIgnoreCase)
            || t.StartsWith("www.", StringComparison.OrdinalIgnoreCase);
    }

    private static string MakeTextPreview(string text)
    {
        string clean = text.Replace("\r", " ").Replace("\n", " ").Trim();
        return clean.Length <= 84 ? clean : clean[..81] + "...";
    }

    public static string FormatBytes(long bytes)
    {
        if (bytes < 1024) return $"{bytes} B";
        if (bytes < 1024 * 1024) return $"{bytes / 1024.0:F1} KB";
        return $"{bytes / (1024.0 * 1024.0):F2} MB";
    }

    private ushort NextSeq() => unchecked((ushort)Interlocked.Increment(ref _seq));
}
