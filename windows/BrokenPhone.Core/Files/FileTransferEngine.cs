using System.Collections.Concurrent;
using System.Security.Cryptography;
using BrokenPhone.Core.Config;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;

namespace BrokenPhone.Core.Files;

public sealed class TransferProgressItem
{
    public string TransferId { get; init; } = "";
    public string BatchId { get; init; } = "";
    public string Direction { get; init; } = ""; // "PC → Phone" | "Phone → PC"
    public string FileName { get; init; } = "";
    public long TotalBytes { get; init; }
    public long TransferredBytes { get; set; }
    public string Status { get; set; } = "Transferring"; // Transferring | Delivered | Saved | Error
    public string Detail { get; set; } = "";
    public double ProgressPct => TotalBytes <= 0 ? 100.0 : Math.Clamp(TransferredBytes * 100.0 / TotalBytes, 0.0, 100.0);
}

public sealed class ReceivedFileItem
{
    public string TransferId { get; init; } = "";
    public string FileName { get; init; } = "";
    public string MimeType { get; init; } = "application/octet-stream";
    public long FileSize { get; init; }
    public string LocalPath { get; set; } = "";
    public bool IsSavedPermanently { get; set; }
    public DateTime ReceivedLocal { get; init; } = DateTime.Now;
}

public sealed class ReceivedFileBatch
{
    public string BatchId { get; init; } = "";
    public string Action { get; init; } = FileTransferActions.FloatingCard;
    public string Persistence { get; init; } = FilePersistenceModes.Temporary;
    public List<ReceivedFileItem> Files { get; init; } = new();
    public DateTime CompletedLocal { get; init; } = DateTime.Now;
    public long TotalBytes => Files.Sum(f => f.FileSize);
}

/// <summary>
/// Full bidirectional file transfer engine for Windows:
/// - Streams chunks over dedicated parallel TCP File lane (48823), falling back seamlessly to Data TCP / BT RFCOMM
/// - Stages Phone -> PC files invisibly in %LOCALAPPDATA%\BrokenPhone\Staging\ (zero Downloads clutter!)
/// - Groups multi-file batches cleanly so Floating Drop Cards stack multiple photos into 1 draggable card
/// - Executes requested mobile action (FLOATING_CARD | SAVE_DEFAULT | SAVE_AS | COPY_CLIPBOARD | OPEN_DIRECT)
/// - Periodically auto-cleans expired unpinned temporary staging files
/// </summary>
public sealed class FileTransferEngine : IDisposable
{
    private sealed class IncomingFileSession
    {
        public FileOfferPayload Offer { get; init; } = new();
        public string StagedPath { get; init; } = "";
        public FileStream Stream { get; init; } = null!;
        public long BytesWritten;
        public DateTime LastActivityUtc { get; set; } = DateTime.UtcNow;
    }

    private sealed class PendingBatchCollector
    {
        public string BatchId { get; init; } = "";
        public string Action { get; init; } = FileTransferActions.FloatingCard;
        public string Persistence { get; init; } = FilePersistenceModes.Temporary;
        public int ExpectedTotal { get; init; } = 1;
        public List<ReceivedFileItem> CompletedFiles { get; } = new();
    }

    private readonly TransportOrchestrator _orchestrator;
    private readonly ConcurrentDictionary<string, IncomingFileSession> _incoming = new();
    private readonly ConcurrentDictionary<string, PendingBatchCollector> _batches = new();
    private readonly ConcurrentDictionary<string, TransferProgressItem> _activeTransfers = new();
    private readonly object _recentLock = new();
    private readonly LinkedList<ReceivedFileBatch> _recentBatches = new();
    private readonly Timer _cleanupTimer;
    private int _seq;

    public string StagingRoot { get; }
    public List<string> LastPhoneDropPaths { get; private set; } = new();

    public event Action<TransferProgressItem>? TransferProgressUpdated;
    public event Action<ReceivedFileBatch>? BatchReceivedFromPhone;
    public event Action<string, string>? StatusToast; // (title, message)

    public FileTransferEngine(TransportOrchestrator orchestrator, string? customStagingRoot = null)
    {
        _orchestrator = orchestrator;
        StagingRoot = string.IsNullOrWhiteSpace(customStagingRoot)
            ? AppConfig.StagingRootPath
            : customStagingRoot;
        Directory.CreateDirectory(StagingRoot);

        _orchestrator.FilePacketReceived += OnFilePacket;
        _cleanupTimer = new Timer(_ => CleanupExpiredStaging(), null, TimeSpan.FromMinutes(2), TimeSpan.FromMinutes(30));
    }

    public List<ReceivedFileBatch> GetRecentBatchesSnapshot()
    {
        lock (_recentLock)
        {
            return _recentBatches.ToList();
        }
    }

    public List<TransferProgressItem> GetActiveTransfersSnapshot()
        => _activeTransfers.Values.ToList();

    /// <summary>Sends 1 or more local PC files (or folders expanded to files) to one or all connected devices.</summary>
    public async Task<(bool Ok, string Message)> SendFilesToPhoneAsync(
        IEnumerable<string> paths,
        string? targetDeviceId = null,
        CancellationToken ct = default)
    {
        if (!_orchestrator.MasterEnabled || !_orchestrator.Config.SendFiles)
            return (false, "Send Files is currently turned off on this PC.");

        var resolvedFiles = ExpandPathsToFiles(paths);
        if (resolvedFiles.Count == 0)
            return (false, "No valid files selected to send.");

        var targetIds = _orchestrator.GetFileTargetDeviceIds(targetDeviceId);
        if (targetIds.Count == 0)
            return (false, "No connected device accepting files. Check Receive Files on target device.");

        int succeededDevices = 0;
        string lastMsg = "";
        foreach (string peerId in targetIds)
        {
            var res = await SendFilesToSinglePeerAsync(resolvedFiles, peerId, ct).ConfigureAwait(false);
            if (res.Ok) succeededDevices++;
            lastMsg = res.Message;
        }

        if (targetIds.Count == 1)
            return (succeededDevices > 0, lastMsg);

        string multiMsg = succeededDevices > 0
            ? $"Sent {resolvedFiles.Count} file(s) to {succeededDevices}/{targetIds.Count} devices"
            : lastMsg;
        if (succeededDevices > 0)
            StatusToast?.Invoke("Delivered to Devices", multiMsg);
        return (succeededDevices > 0, multiMsg);
    }

    private async Task<(bool Ok, string Message)> SendFilesToSinglePeerAsync(
        List<string> resolvedFiles,
        string peerId,
        CancellationToken ct)
    {
        string peerName = _orchestrator.GetPeerName(peerId);
        bool laneReady = await _orchestrator.EnsureFileLaneReadyAsync(peerId, TimeSpan.FromSeconds(3), ct).ConfigureAwait(false);
        if (!laneReady)
            return (false, $"{peerName} file channel unavailable. Keep BrokenPhone connected and try again.");

        bool isBt = _orchestrator.GetPeerTransport(peerId) == TransportKind.Bluetooth;
        int chunkSize = isBt ? 16 * 1024 : 64 * 1024;
        string batchId = Guid.NewGuid().ToString("N")[..12];
        int sentCount = 0;

        for (int i = 0; i < resolvedFiles.Count; i++)
        {
            string filePath = resolvedFiles[i];
            var fi = new FileInfo(filePath);
            if (!fi.Exists) continue;

            string transferId = Guid.NewGuid().ToString("N")[..12];
            var progress = new TransferProgressItem
            {
                TransferId = transferId,
                BatchId = batchId,
                Direction = $"PC → {peerName}",
                FileName = fi.Name,
                TotalBytes = fi.Length,
                Status = "Transferring"
            };
            _activeTransfers[transferId] = progress;
            TransferProgressUpdated?.Invoke(progress);

            try
            {
                string sha = await ComputeFileSha256Async(filePath, ct).ConfigureAwait(false);
                var offer = new FileOfferPayload
                {
                    TransferId = transferId,
                    BatchId = batchId,
                    BatchIndex = i,
                    BatchTotal = resolvedFiles.Count,
                    FileName = fi.Name,
                    MimeType = GuessMimeType(fi.Extension),
                    FileSize = fi.Length,
                    Sha256 = sha,
                    Action = FileTransferActions.PhoneAsk,
                    Persistence = FilePersistenceModes.Temporary,
                    OriginDeviceId = _orchestrator.Config.PcId,
                    OriginDeviceName = Environment.MachineName,
                    TargetDeviceId = peerId
                };

                if (!await _orchestrator.SendFilePacketAsync(peerId, BmicPacket.CreateJson(PacketType.FileOffer, offer, NextSeq()), ct).ConfigureAwait(false))
                {
                    progress.Status = "Error";
                    progress.Detail = "Connection lost";
                    TransferProgressUpdated?.Invoke(progress);
                    return (false, $"Failed to send {fi.Name} (connection unavailable).");
                }

                byte[] buffer = new byte[chunkSize];
                long offset = 0;
                using (var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, chunkSize, useAsync: true))
                {
                    int read;
                    while ((read = await fs.ReadAsync(buffer.AsMemory(0, buffer.Length), ct).ConfigureAwait(false)) > 0)
                    {
                        byte[] encoded = BinaryChunkCodec.EncodeFileChunk(transferId, offset, buffer.AsSpan(0, read));
                        var chunkPkt = new BmicPacket
                        {
                            Type = PacketType.FileChunk,
                            Seq = NextSeq(),
                            TimestampMs = (uint)(Environment.TickCount64 & 0xFFFFFFFF),
                            Payload = encoded
                        };
                        if (!await _orchestrator.SendFilePacketAsync(peerId, chunkPkt, ct).ConfigureAwait(false))
                        {
                            _ = _orchestrator.SendFilePacketAsync(peerId, BmicPacket.CreateJson(PacketType.FileComplete, new FileCompletePayload
                            {
                                TransferId = transferId,
                                BatchId = batchId,
                                Ok = false,
                                Error = "Transfer interrupted"
                            }, NextSeq()), CancellationToken.None);
                            progress.Status = "Error";
                            progress.Detail = "Transfer interrupted";
                            TransferProgressUpdated?.Invoke(progress);
                            return (false, $"Interrupted while sending {fi.Name}.");
                        }

                        offset += read;
                        progress.TransferredBytes = offset;
                        TransferProgressUpdated?.Invoke(progress);
                    }
                }

                var done = new FileCompletePayload
                {
                    TransferId = transferId,
                    BatchId = batchId,
                    Sha256 = sha,
                    Ok = true
                };
                if (!await _orchestrator.SendFilePacketAsync(peerId, BmicPacket.CreateJson(PacketType.FileComplete, done, NextSeq()), ct).ConfigureAwait(false))
                {
                    progress.Status = "Error";
                    progress.Detail = "Finalization failed";
                    TransferProgressUpdated?.Invoke(progress);
                    return (false, $"Connection dropped while finalizing {fi.Name}.");
                }

                progress.TransferredBytes = fi.Length;
                progress.Status = "Delivered";
                progress.Detail = "Waiting in phone staging";
                TransferProgressUpdated?.Invoke(progress);
                sentCount++;
            }
            catch (Exception ex)
            {
                _ = _orchestrator.SendFilePacketAsync(peerId, BmicPacket.CreateJson(PacketType.FileComplete, new FileCompletePayload
                {
                    TransferId = transferId,
                    BatchId = batchId,
                    Ok = false,
                    Error = ex.Message
                }, NextSeq()), CancellationToken.None);
                progress.Status = "Error";
                progress.Detail = ex.Message;
                TransferProgressUpdated?.Invoke(progress);
                return (false, $"Error sending {fi.Name}: {ex.Message}");
            }
            finally
            {
                _ = Task.Run(async () =>
                {
                    await Task.Delay(5000);
                    _activeTransfers.TryRemove(transferId, out _);
                });
            }
        }

        string msg = sentCount == 1
            ? $"Sent {Path.GetFileName(resolvedFiles[0])} to {peerName}"
            : $"Sent {sentCount} files to {peerName}";
        StatusToast?.Invoke($"Delivered to {peerName}", msg);
        return (sentCount > 0, msg);
    }

    /// <summary>Permanently saves a staged batch (or single file) into the target folder with collision-safe naming.</summary>
    public List<string> SaveFilesToFolder(IEnumerable<ReceivedFileItem> items, string destinationFolder)
    {
        Directory.CreateDirectory(destinationFolder);
        var itemList = items.ToList();
        var savedPaths = new List<string>();
        foreach (var item in itemList)
        {
            if (string.IsNullOrWhiteSpace(item.LocalPath) || !File.Exists(item.LocalPath))
                continue;

            string safeName = SanitizeFileName(item.FileName);
            string destPath = GetUniqueFilePath(destinationFolder, safeName);
            File.Copy(item.LocalPath, destPath, overwrite: false);
            item.LocalPath = destPath;
            item.IsSavedPermanently = true;
            savedPaths.Add(destPath);
        }
        if (savedPaths.Count > 0)
            LastPhoneDropPaths = savedPaths;
        return savedPaths;
    }

    public string? SaveSingleFileToExactPath(ReceivedFileItem item, string exactDestinationPath)
    {
        if (string.IsNullOrWhiteSpace(item.LocalPath) || !File.Exists(item.LocalPath))
            return null;
        string? dir = Path.GetDirectoryName(exactDestinationPath);
        if (!string.IsNullOrWhiteSpace(dir))
            Directory.CreateDirectory(dir);
        File.Copy(item.LocalPath, exactDestinationPath, overwrite: true);
        item.LocalPath = exactDestinationPath;
        item.IsSavedPermanently = true;
        LastPhoneDropPaths = new List<string> { exactDestinationPath };
        return exactDestinationPath;
    }

    public int ClearAllStagingFiles()
    {
        int removed = 0;
        try
        {
            if (!Directory.Exists(StagingRoot)) return 0;
            foreach (var dir in Directory.GetDirectories(StagingRoot))
            {
                try
                {
                    Directory.Delete(dir, recursive: true);
                    removed++;
                }
                catch { }
            }
        }
        catch { }

        lock (_recentLock)
        {
            _recentBatches.Clear();
        }
        LastPhoneDropPaths = new List<string>();
        return removed;
    }

    public int CleanupExpiredStaging()
    {
        PruneStaleIncomingSessions();
        int cleaned = 0;
        try
        {
            if (!Directory.Exists(StagingRoot)) return 0;
            int hours = Math.Clamp(_orchestrator.Config.StagingAutoCleanHours, 1, 720);
            DateTime cutoff = DateTime.UtcNow.AddHours(-hours);

            foreach (var dir in Directory.GetDirectories(StagingRoot))
            {
                try
                {
                    var di = new DirectoryInfo(dir);
                    if (di.LastWriteTimeUtc < cutoff)
                    {
                        di.Delete(recursive: true);
                        cleaned++;
                    }
                }
                catch { }
            }
        }
        catch { }
        return cleaned;
    }

    private void PruneStaleIncomingSessions()
    {
        DateTime cutoff = DateTime.UtcNow.AddMinutes(-5);
        foreach (var kv in _incoming.ToArray())
        {
            if (kv.Value.LastActivityUtc < cutoff && _incoming.TryRemove(kv.Key, out var stale))
            {
                try
                {
                    lock (stale) { stale.Stream.Dispose(); }
                }
                catch { }
                TryDeleteQuiet(stale.StagedPath);
                _activeTransfers.TryRemove(kv.Key, out _);
            }
        }
    }

    private void OnFilePacket(string deviceId, BmicPacket pkt)
    {
        if (!_orchestrator.MasterEnabled) return;

        switch (pkt.Type)
        {
            case PacketType.FileOffer:
            {
                var offer = pkt.DeserializeJson<FileOfferPayload>();
                if (offer == null || string.IsNullOrWhiteSpace(offer.TransferId) || string.IsNullOrWhiteSpace(offer.FileName))
                    return;

                if (!_orchestrator.Config.RecvFiles)
                {
                    SendAck(deviceId, offer.TransferId, "CANCELLED", "Receive Files is turned off on this PC.");
                    return;
                }

                string senderLabel = !string.IsNullOrWhiteSpace(offer.OriginDeviceName)
                    ? offer.OriginDeviceName
                    : _orchestrator.GetPeerName(deviceId);

                try
                {
                    string batchId = string.IsNullOrWhiteSpace(offer.BatchId) ? offer.TransferId : offer.BatchId;
                    string batchDir = Path.Combine(StagingRoot, SanitizeFileName(batchId));
                    Directory.CreateDirectory(batchDir);

                    string safeName = SanitizeFileName(offer.FileName);
                    string stagedPath = GetUniqueFilePath(batchDir, safeName);
                    var fs = new FileStream(stagedPath, FileMode.Create, FileAccess.Write, FileShare.Read, 64 * 1024);

                    var sess = new IncomingFileSession
                    {
                        Offer = offer,
                        StagedPath = stagedPath,
                        Stream = fs
                    };
                    _incoming[offer.TransferId] = sess;

                    _batches.GetOrAdd(batchId, id => new PendingBatchCollector
                    {
                        BatchId = id,
                        Action = string.IsNullOrWhiteSpace(offer.Action) ? FileTransferActions.FloatingCard : offer.Action,
                        Persistence = string.IsNullOrWhiteSpace(offer.Persistence) ? FilePersistenceModes.Temporary : offer.Persistence,
                        ExpectedTotal = Math.Max(1, offer.BatchTotal)
                    });

                    var prog = new TransferProgressItem
                    {
                        TransferId = offer.TransferId,
                        BatchId = batchId,
                        Direction = $"{senderLabel} → PC",
                        FileName = safeName,
                        TotalBytes = offer.FileSize,
                        Status = "Receiving"
                    };
                    _activeTransfers[offer.TransferId] = prog;
                    TransferProgressUpdated?.Invoke(prog);
                }
                catch (Exception ex)
                {
                    SendAck(deviceId, offer.TransferId, "ERROR", ex.Message);
                }
                break;
            }

            case PacketType.FileChunk:
            {
                if (!BinaryChunkCodec.TryDecodeFileChunk(pkt.Payload, out string transferId, out long offset, out var data))
                    return;
                if (!_incoming.TryGetValue(transferId, out var sess)) return;

                try
                {
                    lock (sess)
                    {
                        if (sess.Stream.Position != offset)
                            sess.Stream.Seek(offset, SeekOrigin.Begin);
                        sess.Stream.Write(data.Span);
                        sess.BytesWritten += data.Length;
                        sess.LastActivityUtc = DateTime.UtcNow;
                    }
                    if (_activeTransfers.TryGetValue(transferId, out var prog))
                    {
                        prog.TransferredBytes = sess.BytesWritten;
                        TransferProgressUpdated?.Invoke(prog);
                    }
                }
                catch (Exception ex)
                {
                    SendAck(deviceId, transferId, "ERROR", ex.Message);
                }
                break;
            }

            case PacketType.FileComplete:
            {
                var comp = pkt.DeserializeJson<FileCompletePayload>();
                if (comp == null || string.IsNullOrWhiteSpace(comp.TransferId)) return;
                if (!_incoming.TryRemove(comp.TransferId, out var sess)) return;

                string batchId = string.IsNullOrWhiteSpace(sess.Offer.BatchId) ? sess.Offer.TransferId : sess.Offer.BatchId;
                try
                {
                    lock (sess)
                    {
                        sess.Stream.Flush();
                        sess.Stream.Dispose();
                    }

                    if (!comp.Ok)
                    {
                        TryDeleteQuiet(sess.StagedPath);
                        SendAck(deviceId, comp.TransferId, "CANCELLED", comp.Error);
                        return;
                    }

                    string expectedSha = !string.IsNullOrWhiteSpace(comp.Sha256) ? comp.Sha256 : sess.Offer.Sha256;
                    if (!string.IsNullOrWhiteSpace(expectedSha))
                    {
                        string actualSha = ComputeFileSha256Sync(sess.StagedPath);
                        if (!string.Equals(actualSha, expectedSha, StringComparison.OrdinalIgnoreCase))
                        {
                            TryDeleteQuiet(sess.StagedPath);
                            SendAck(deviceId, comp.TransferId, "ERROR", "Checksum mismatch");
                            return;
                        }
                    }

                    var item = new ReceivedFileItem
                    {
                        TransferId = sess.Offer.TransferId,
                        FileName = SanitizeFileName(sess.Offer.FileName),
                        MimeType = sess.Offer.MimeType,
                        FileSize = new FileInfo(sess.StagedPath).Length,
                        LocalPath = sess.StagedPath,
                        IsSavedPermanently = false,
                        ReceivedLocal = DateTime.Now
                    };

                    if (_activeTransfers.TryGetValue(comp.TransferId, out var prog))
                    {
                        prog.TransferredBytes = item.FileSize;
                        prog.Status = "Delivered";
                        TransferProgressUpdated?.Invoke(prog);
                        _ = Task.Run(async () =>
                        {
                            await Task.Delay(4000);
                            _activeTransfers.TryRemove(comp.TransferId, out _);
                        });
                    }

                    SendAck(deviceId, comp.TransferId, "DELIVERED", "Received on PC");

                    if (_batches.TryGetValue(batchId, out var collector))
                    {
                        ReceivedFileBatch? readyBatch = null;
                        lock (collector)
                        {
                            collector.CompletedFiles.Add(item);
                            if (collector.CompletedFiles.Count >= collector.ExpectedTotal)
                            {
                                readyBatch = new ReceivedFileBatch
                                {
                                    BatchId = collector.BatchId,
                                    Action = collector.Action,
                                    Persistence = collector.Persistence,
                                    Files = collector.CompletedFiles.ToList(),
                                    CompletedLocal = DateTime.Now
                                };
                            }
                        }

                        if (readyBatch != null)
                        {
                            _batches.TryRemove(batchId, out _);
                            FinalizeReceivedBatch(readyBatch);
                        }
                    }
                    else
                    {
                        var singleBatch = new ReceivedFileBatch
                        {
                            BatchId = batchId,
                            Action = sess.Offer.Action,
                            Persistence = sess.Offer.Persistence,
                            Files = new List<ReceivedFileItem> { item },
                            CompletedLocal = DateTime.Now
                        };
                        FinalizeReceivedBatch(singleBatch);
                    }
                }
                catch (Exception ex)
                {
                    try { sess.Stream.Dispose(); } catch { }
                    SendAck(deviceId, comp.TransferId, "ERROR", ex.Message);
                }
                break;
            }

            case PacketType.FileAck:
            {
                var ack = pkt.DeserializeJson<FileAckPayload>();
                if (ack != null && _activeTransfers.TryGetValue(ack.TransferId, out var prog))
                {
                    prog.Status = ack.Status;
                    prog.Detail = ack.Detail;
                    TransferProgressUpdated?.Invoke(prog);
                }
                break;
            }
        }
    }

    private void FinalizeReceivedBatch(ReceivedFileBatch batch)
    {
        // If phone explicitly requested SAVE_DEFAULT (Permanent), move into PC Default Save Folder immediately!
        if (string.Equals(batch.Action, FileTransferActions.SaveDefault, StringComparison.OrdinalIgnoreCase))
        {
            try
            {
                string defaultDir = _orchestrator.Config.GetEffectiveDefaultPcSaveFolder();
                SaveFilesToFolder(batch.Files, defaultDir);
            }
            catch { }
        }

        LastPhoneDropPaths = batch.Files
            .Select(f => f.LocalPath)
            .Where(p => !string.IsNullOrWhiteSpace(p) && File.Exists(p))
            .ToList();

        lock (_recentLock)
        {
            _recentBatches.AddFirst(batch);
            while (_recentBatches.Count > 25)
                _recentBatches.RemoveLast();
        }

        BatchReceivedFromPhone?.Invoke(batch);
    }

    private void SendAck(string deviceId, string transferId, string status, string detail)
    {
        var ack = new FileAckPayload { TransferId = transferId, Status = status, Detail = detail };
        _ = _orchestrator.SendFilePacketAsync(deviceId, BmicPacket.CreateJson(PacketType.FileAck, ack, NextSeq()));
    }

    public static List<string> ExpandPathsToFiles(IEnumerable<string> paths)
    {
        var result = new List<string>();
        foreach (var raw in paths)
        {
            if (string.IsNullOrWhiteSpace(raw)) continue;
            string p = raw.Trim().Trim('"');
            if (File.Exists(p))
            {
                result.Add(p);
            }
            else if (Directory.Exists(p))
            {
                try
                {
                    foreach (var f in Directory.EnumerateFiles(p, "*", SearchOption.AllDirectories))
                        result.Add(f);
                }
                catch { }
            }
        }
        return result.Distinct(StringComparer.OrdinalIgnoreCase).ToList();
    }

    public static string SanitizeFileName(string name)
    {
        string baseName = Path.GetFileName(name ?? "file");
        if (string.IsNullOrWhiteSpace(baseName)) baseName = "file";
        foreach (char c in Path.GetInvalidFileNameChars())
            baseName = baseName.Replace(c, '_');
        return baseName.Trim();
    }

    public static string GetUniqueFilePath(string folder, string fileName)
    {
        string candidate = Path.Combine(folder, fileName);
        if (!File.Exists(candidate)) return candidate;
        string stem = Path.GetFileNameWithoutExtension(fileName);
        string ext = Path.GetExtension(fileName);
        for (int i = 1; i < 10000; i++)
        {
            candidate = Path.Combine(folder, $"{stem} ({i}){ext}");
            if (!File.Exists(candidate)) return candidate;
        }
        return Path.Combine(folder, $"{stem}_{Guid.NewGuid():N}{ext}");
    }

    private static async Task<string> ComputeFileSha256Async(string path, CancellationToken ct)
    {
        using var sha = SHA256.Create();
        using var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, 64 * 1024, useAsync: true);
        byte[] hash = await sha.ComputeHashAsync(fs, ct).ConfigureAwait(false);
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    private static string ComputeFileSha256Sync(string path)
    {
        using var sha = SHA256.Create();
        using var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, 64 * 1024);
        return Convert.ToHexString(sha.ComputeHash(fs)).ToLowerInvariant();
    }

    public static string GuessMimeType(string ext) => (ext ?? "").ToLowerInvariant() switch
    {
        ".jpg" or ".jpeg" => "image/jpeg",
        ".png" => "image/png",
        ".webp" => "image/webp",
        ".gif" => "image/gif",
        ".mp4" => "video/mp4",
        ".mkv" => "video/x-matroska",
        ".mp3" => "audio/mpeg",
        ".wav" => "audio/wav",
        ".pdf" => "application/pdf",
        ".apk" => "application/vnd.android.package-archive",
        ".zip" => "application/zip",
        ".txt" or ".md" => "text/plain",
        ".doc" or ".docx" => "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        _ => "application/octet-stream"
    };

    private static void TryDeleteQuiet(string path)
    {
        try { if (File.Exists(path)) File.Delete(path); } catch { }
    }

    private ushort NextSeq() => unchecked((ushort)Interlocked.Increment(ref _seq));

    public void Dispose()
    {
        _orchestrator.FilePacketReceived -= OnFilePacket;
        _cleanupTimer.Dispose();
        foreach (var sess in _incoming.Values)
        {
            try { sess.Stream.Dispose(); } catch { }
        }
        _incoming.Clear();
    }
}
