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
    public string Direction { get; init; } = ""; // "PC → Phone" | "Phone → PC"
    public string Preview { get; init; } = "";
    public string? FullText { get; init; }
    public byte[]? ImageBytes { get; init; }
    public string MimeType { get; init; } = "text/plain";
    public int ByteSize { get; init; }
    public DateTime TimestampLocal { get; init; } = DateTime.Now;
}

/// <summary>
/// Platform-agnostic two-way clipboard sync engine:
/// - SHA-256 loop/echo suppression (prevents ping-pong loops)
/// - Chunked binary transfer for clipboard images (48 KB over TCP, 16 KB over BT RFCOMM)
/// - Rolling recent clipboard history (last 20 items) for the Clipboard tab UI
/// </summary>
public sealed class ClipboardSyncEngine
{
    private sealed class IncomingImageAssembly
    {
        public ClipImageMetaPayload Meta { get; init; } = new();
        public byte[]?[] Chunks { get; init; } = Array.Empty<byte[]?>();
        public int ReceivedCount;
        public DateTime CreatedUtc { get; init; } = DateTime.UtcNow;
    }

    private readonly TransportOrchestrator _orchestrator;
    private readonly ConcurrentDictionary<string, IncomingImageAssembly> _inFlightImages = new();
    private readonly object _guardLock = new();
    private readonly LinkedList<SyncedClipEntry> _history = new();
    private readonly Queue<string> _recentIncomingClipIds = new();
    private readonly HashSet<string> _recentIncomingClipIdSet = new(StringComparer.Ordinal);
    private const int MaxDedupClipIds = 64;

    private string _lastRemoteHash = "";
    private DateTime _lastRemoteHashUtc = DateTime.MinValue;
    private string _lastSentHash = "";
    private DateTime _lastSentHashUtc = DateTime.MinValue;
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
        lock (_guardLock)
        {
            if (string.Equals(_lastRemoteHash, sha256, StringComparison.OrdinalIgnoreCase) &&
                (DateTime.UtcNow - _lastRemoteHashUtc).TotalSeconds < 3.0)
            {
                return true;
            }
            if (string.Equals(_lastSentHash, sha256, StringComparison.OrdinalIgnoreCase) &&
                (DateTime.UtcNow - _lastSentHashUtc).TotalSeconds < 1.2)
            {
                return true;
            }
            return false;
        }
    }

    public async Task<bool> SendLocalTextAsync(string text, bool isSensitive = false)
    {
        if (!_orchestrator.MasterEnabled || !_orchestrator.Config.ClipboardEnabled) return false;
        if (string.IsNullOrEmpty(text)) return false;
        if (isSensitive && _orchestrator.Config.ClipIgnoreSensitive) return false;

        // Guard against absurd multi-megabyte pasted text blobs
        if (text.Length > 512 * 1024)
            text = text[..(512 * 1024)];

        string hash = ComputeSha256(Encoding.UTF8.GetBytes(text));
        if (IsSuppressedEcho(hash)) return false;

        lock (_guardLock)
        {
            _lastSentHash = hash;
            _lastSentHashUtc = DateTime.UtcNow;
        }

        string clipId = Guid.NewGuid().ToString("N")[..12];
        var payload = new ClipTextPayload
        {
            ClipId = clipId,
            Sha256 = hash,
            OriginDeviceId = _orchestrator.Config.PcId,
            Text = text,
            IsSensitive = isSensitive,
            TimestampUtcMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        };

        var pkt = BmicPacket.CreateJson(PacketType.ClipText, payload, NextSeq());
        bool sent = await _orchestrator.SendClipboardTextToPeerAsync(null, pkt).ConfigureAwait(false);
        if (sent)
        {
            var entry = new SyncedClipEntry
            {
                ClipId = clipId,
                Kind = LooksLikeUrl(text) ? ClipItemKind.Link : ClipItemKind.Text,
                Direction = "PC → Phone",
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
        if (!_orchestrator.MasterEnabled || !_orchestrator.Config.ClipboardEnabled || !_orchestrator.Config.ClipSyncImages)
            return false;
        if (imageBytes == null || imageBytes.Length == 0) return false;
        if (isSensitive && _orchestrator.Config.ClipIgnoreSensitive) return false;

        int maxBytes = Math.Clamp(_orchestrator.Config.ClipMaxImageMb, 1, 50) * 1024 * 1024;
        if (imageBytes.Length > maxBytes) return false;

        string hash = ComputeSha256(imageBytes);
        if (IsSuppressedEcho(hash)) return false;

        lock (_guardLock)
        {
            _lastSentHash = hash;
            _lastSentHashUtc = DateTime.UtcNow;
        }

        bool isBt = _orchestrator.GetPeerTransport() == TransportKind.Bluetooth;
        int chunkSize = isBt ? 16 * 1024 : 48 * 1024;
        int totalChunks = Math.Max(1, (imageBytes.Length + chunkSize - 1) / chunkSize);
        string clipId = Guid.NewGuid().ToString("N")[..12];

        var meta = new ClipImageMetaPayload
        {
            ClipId = clipId,
            Sha256 = hash,
            OriginDeviceId = _orchestrator.Config.PcId,
            MimeType = string.IsNullOrWhiteSpace(mimeType) ? "image/png" : mimeType,
            ByteLength = imageBytes.Length,
            TotalChunks = totalChunks,
            IsSensitive = isSensitive,
            TimestampUtcMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        };

        if (!await _orchestrator.SendReliableToPeerAsync(null, BmicPacket.CreateJson(PacketType.ClipImageMeta, meta, NextSeq())).ConfigureAwait(false))
            return false;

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
            if (!await _orchestrator.SendReliableToPeerAsync(null, chunkPkt).ConfigureAwait(false))
                return false;
        }

        PushHistory(new SyncedClipEntry
        {
            ClipId = clipId,
            Kind = ClipItemKind.Image,
            Direction = "PC → Phone",
            Preview = $"Image ({FormatBytes(imageBytes.Length)})",
            ImageBytes = imageBytes,
            MimeType = meta.MimeType,
            ByteSize = imageBytes.Length,
            TimestampLocal = DateTime.Now
        });
        return true;
    }

    private void OnClipboardPacket(string deviceId, BmicPacket pkt)
    {
        if (!_orchestrator.MasterEnabled || !_orchestrator.Config.ClipboardEnabled) return;

        switch (pkt.Type)
        {
            case PacketType.ClipText:
            {
                var p = pkt.DeserializeJson<ClipTextPayload>();
                if (p == null || string.IsNullOrEmpty(p.Text)) return;
                if (p.IsSensitive && _orchestrator.Config.ClipIgnoreSensitive) return;

                string hash = string.IsNullOrWhiteSpace(p.Sha256)
                    ? ComputeSha256(Encoding.UTF8.GetBytes(p.Text))
                    : p.Sha256;
                string clipId = string.IsNullOrWhiteSpace(p.ClipId) ? Guid.NewGuid().ToString("N")[..12] : p.ClipId;

                lock (_guardLock)
                {
                    // Idempotent dedup for dual-lane (UDP fast-path + TCP reliable) delivery:
                    // ignore second copy of the same clipId or identical content arriving within 2.5s.
                    if (!string.IsNullOrWhiteSpace(p.ClipId) && _recentIncomingClipIdSet.Contains(p.ClipId))
                        return;
                    if (string.Equals(_lastRemoteHash, hash, StringComparison.OrdinalIgnoreCase) &&
                        (DateTime.UtcNow - _lastRemoteHashUtc).TotalSeconds < 2.5)
                    {
                        if (!string.IsNullOrWhiteSpace(p.ClipId))
                            RememberIncomingClipIdLocked(p.ClipId);
                        return;
                    }

                    if (!string.IsNullOrWhiteSpace(p.ClipId))
                        RememberIncomingClipIdLocked(p.ClipId);
                    _lastRemoteHash = hash;
                    _lastRemoteHashUtc = DateTime.UtcNow;
                }

                PushHistory(new SyncedClipEntry
                {
                    ClipId = clipId,
                    Kind = LooksLikeUrl(p.Text) ? ClipItemKind.Link : ClipItemKind.Text,
                    Direction = "Phone → PC",
                    Preview = MakeTextPreview(p.Text),
                    FullText = p.Text,
                    MimeType = "text/plain",
                    ByteSize = Encoding.UTF8.GetByteCount(p.Text),
                    TimestampLocal = DateTime.Now
                });
                RemoteTextReceived?.Invoke(p.Text);
                break;
            }

            case PacketType.ClipImageMeta:
            {
                if (!_orchestrator.Config.ClipSyncImages) return;
                var meta = pkt.DeserializeJson<ClipImageMetaPayload>();
                if (meta == null || string.IsNullOrWhiteSpace(meta.ClipId) || meta.TotalChunks <= 0 || meta.TotalChunks > 4096)
                    return;
                if (meta.IsSensitive && _orchestrator.Config.ClipIgnoreSensitive) return;

                int maxBytes = Math.Clamp(_orchestrator.Config.ClipMaxImageMb, 1, 50) * 1024 * 1024;
                if (meta.ByteLength <= 0 || meta.ByteLength > maxBytes) return;

                PruneStaleImageAssemblies();
                _inFlightImages[meta.ClipId] = new IncomingImageAssembly
                {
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

                    lock (_guardLock)
                    {
                        _lastRemoteHash = actualHash;
                        _lastRemoteHashUtc = DateTime.UtcNow;
                    }

                    PushHistory(new SyncedClipEntry
                    {
                        ClipId = done.Meta.ClipId,
                        Kind = ClipItemKind.Image,
                        Direction = "Phone → PC",
                        Preview = $"Image ({FormatBytes(fullBytes.Length)})",
                        ImageBytes = fullBytes,
                        MimeType = done.Meta.MimeType,
                        ByteSize = fullBytes.Length,
                        TimestampLocal = DateTime.Now
                    });
                    RemoteImageReceived?.Invoke(fullBytes, done.Meta.MimeType);
                }
                break;
            }
        }
    }

    private void RememberIncomingClipIdLocked(string clipId)
    {
        if (_recentIncomingClipIdSet.Add(clipId))
        {
            _recentIncomingClipIds.Enqueue(clipId);
            while (_recentIncomingClipIds.Count > MaxDedupClipIds)
            {
                var oldest = _recentIncomingClipIds.Dequeue();
                _recentIncomingClipIdSet.Remove(oldest);
            }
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
