using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using BrokenPhone.Core.Clipboard;
using BrokenPhone.Core.Config;
using BrokenPhone.Core.Files;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;
using Xunit;

namespace BrokenPhone.Tests;

[Collection("LiveHardware")]
public class EcosystemTests
{
    [Fact]
    public void BinaryChunkCodec_ClipAndFileChunks_RoundTripAndRejectMalformed()
    {
        byte[] sample = Encoding.UTF8.GetBytes("BrokenPhone payload verification bytes 0123456789!");

        byte[] clipEncoded = BinaryChunkCodec.EncodeClipImageChunk("clip-abc123", 7, sample);
        Assert.True(BinaryChunkCodec.TryDecodeClipImageChunk(clipEncoded, out var clipId, out var chunkIdx, out var clipData));
        Assert.Equal("clip-abc123", clipId);
        Assert.Equal(7, chunkIdx);
        Assert.Equal(sample, clipData);
        Assert.False(BinaryChunkCodec.TryDecodeClipImageChunk(new byte[4], out _, out _, out _));

        byte[] fileEncoded = BinaryChunkCodec.EncodeFileChunk("tx-999", 1048576L, sample);
        Assert.True(BinaryChunkCodec.TryDecodeFileChunk(fileEncoded, out var txId, out var offset, out var fileData));
        Assert.Equal("tx-999", txId);
        Assert.Equal(1048576L, offset);
        Assert.Equal(sample, fileData.ToArray());
        Assert.False(BinaryChunkCodec.TryDecodeFileChunk(new byte[6], out _, out _, out _));
    }

    [Fact]
    public async Task DualPlane_FeatureAndAppearanceSync_WorksTwoWayAndDisablesMicCleanly()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            CaptureMode = CaptureMode.AlwaysActive,
            UdpPort = 49220,
            TcpPort = 49221,
            FilePort = 49223,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: true);

        // Phone connects primary UDP + companion TCP DATA lane
        using var udp = new UdpClient(0);
        var udpEp = new IPEndPoint(IPAddress.Loopback, cfg.UdpPort);
        var helloPrimary = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "oneplus-15",
            DeviceName = "OnePlus 15",
            Transport = "LAN",
            Channel = "PRIMARY"
        }, seq: 1).Serialize();
        await udp.SendAsync(helloPrimary, helloPrimary.Length, udpEp);
        _ = await udp.ReceiveAsync();

        using var dataTcp = new TcpClient();
        await dataTcp.ConnectAsync(IPAddress.Loopback, cfg.TcpPort);
        var dataStream = dataTcp.GetStream();
        var helloData = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "oneplus-15",
            DeviceName = "OnePlus 15",
            Transport = "LAN",
            Channel = "DATA"
        }, seq: 2).Serialize();
        await dataStream.WriteAsync(helloData);
        var dataAck = await BmicPacket.ReadFromStreamAsync(dataStream, CancellationToken.None);
        Assert.NotNull(dataAck);
        Assert.Equal(PacketType.HelloAck, dataAck!.Type);

        var snap = orch.GetSnapshot();
        Assert.True(snap.ActiveHasDataLane);
        Assert.True(snap.PcMicRequested);

        // 1) PC toggles Mic OFF -> phone receives FeatureSync on DATA lane & PC stops requesting mic!
        orch.SetFeatureToggles(mic: false);
        var fsFromPc = await BmicPacket.ReadFromStreamAsync(dataStream, CancellationToken.None);
        Assert.NotNull(fsFromPc);
        Assert.Equal(PacketType.FeatureSync, fsFromPc!.Type);
        var fsJson = fsFromPc.DeserializeJson<FeatureSyncPayload>();
        Assert.NotNull(fsJson);
        Assert.False(fsJson!.MicEnabled);
        Assert.False(orch.GetSnapshot().PcMicRequested);

        // 2) Phone changes Appearance to Daylight Paper + Mono font -> PC updates live!
        var appTcs = new TaskCompletionSource<AppearanceSyncPayload>();
        orch.AppearanceChanged += ap => appTcs.TrySetResult(ap);
        var phoneAppPkt = BmicPacket.CreateJson(PacketType.AppearanceSync, new AppearanceSyncPayload
        {
            ThemeId = "daylight_paper",
            FontId = "mono",
            AccentHex = "#10B981",
            Revision = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 5000,
            Sender = "PHONE"
        }, seq: 3).Serialize();
        await dataStream.WriteAsync(phoneAppPkt);

        var applied = await appTcs.Task.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.Equal("daylight_paper", applied.ThemeId);
        Assert.Equal("mono", applied.FontId);
        Assert.Equal("#10B981", applied.AccentHex);
        Assert.Equal("daylight_paper", cfg.ThemeId);
    }

    [Fact]
    public async Task ClipboardSyncEngine_TwoWayTextAndChunkedImage_RespectsEchoGuardAndSensitivity()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            UdpPort = 49230,
            TcpPort = 49231,
            FilePort = 49233,
            ClipIgnoreSensitive = true,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        var clipEngine = new ClipboardSyncEngine(orch);
        await orch.StartAsync(headless: true);

        using var dataTcp = new TcpClient();
        await dataTcp.ConnectAsync(IPAddress.Loopback, cfg.TcpPort);
        var stream = dataTcp.GetStream();
        await stream.WriteAsync(BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "oneplus-clip",
            DeviceName = "OnePlus 15",
            Transport = "USB",
            Channel = "PRIMARY"
        }, seq: 1).Serialize());
        _ = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);

        // 1) PC -> Phone text
        Assert.True(await clipEngine.SendLocalTextAsync("https://brokenphone.dev"));
        var rxPkt = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
        Assert.NotNull(rxPkt);
        Assert.Equal(PacketType.ClipText, rxPkt!.Type);
        Assert.Equal("https://brokenphone.dev", rxPkt.DeserializeJson<ClipTextPayload>()!.Text);

        // Sensitive clip should be blocked when ClipIgnoreSensitive == true
        Assert.False(await clipEngine.SendLocalTextAsync("super-secret-password", isSensitive: true));

        // 2) Phone -> PC chunked image (120 KB across 3 chunks)
        byte[] fakePng = new byte[120 * 1024];
        Random.Shared.NextBytes(fakePng);
        string sha = ClipboardSyncEngine.ComputeSha256(fakePng);

        var imgTcs = new TaskCompletionSource<(byte[] bytes, string mime)>();
        clipEngine.RemoteImageReceived += (b, m) => imgTcs.TrySetResult((b, m));

        int chunkSize = 48 * 1024;
        int totalChunks = (fakePng.Length + chunkSize - 1) / chunkSize;
        await stream.WriteAsync(BmicPacket.CreateJson(PacketType.ClipImageMeta, new ClipImageMetaPayload
        {
            ClipId = "img01",
            Sha256 = sha,
            OriginDeviceId = "oneplus-clip",
            MimeType = "image/png",
            ByteLength = fakePng.Length,
            TotalChunks = totalChunks
        }, seq: 2).Serialize());

        for (int i = 0; i < totalChunks; i++)
        {
            int off = i * chunkSize;
            int len = Math.Min(chunkSize, fakePng.Length - off);
            byte[] encoded = BinaryChunkCodec.EncodeClipImageChunk("img01", i, fakePng.AsSpan(off, len));
            await stream.WriteAsync(new BmicPacket { Type = PacketType.ClipImageChunk, Seq = (ushort)(3 + i), Payload = encoded }.Serialize());
        }

        var received = await imgTcs.Task.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.Equal("image/png", received.mime);
        Assert.Equal(fakePng, received.bytes);

        // Echo guard must suppress immediate re-broadcast of the exact image just received from phone!
        Assert.True(clipEngine.IsSuppressedEcho(sha));
        Assert.False(await clipEngine.SendLocalImageAsync(fakePng));
    }

    [Fact]
    public async Task FileTransferEngine_ParallelFileLane_PhoneToPcBatchAndPcToPhone()
    {
        string tempRoot = Path.Combine(Path.GetTempPath(), $"bp_test_{Guid.NewGuid():N}");
        string stagingDir = Path.Combine(tempRoot, "Staging");
        string defaultSaveDir = Path.Combine(tempRoot, "SavedDefault");
        Directory.CreateDirectory(tempRoot);

        try
        {
            var cfg = new AppConfig
            {
                DisablePersistence = true,
                MasterEnabled = true,
                DefaultPcSaveFolder = defaultSaveDir,
                UdpPort = 49240,
                TcpPort = 49241,
                FilePort = 49243,
                EnableBleBeacon = false,
                EnableBluetoothRfcomm = false,
                EnableUsbAdbBridge = false,
                EnableLanDiscovery = false
            };

            using var orch = new TransportOrchestrator(cfg);
            using var fileEngine = new FileTransferEngine(orch, stagingDir);
            await orch.StartAsync(headless: true);

            // Phone connects companion FILE lane on dedicated port 49243
            using var fileTcp = new TcpClient();
            await fileTcp.ConnectAsync(IPAddress.Loopback, cfg.FilePort);
            var stream = fileTcp.GetStream();
            await stream.WriteAsync(BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
            {
                DeviceId = "oneplus-files",
                DeviceName = "OnePlus 15",
                Transport = "LAN",
                Channel = "FILE"
            }, seq: 1).Serialize());
            var ack = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
            Assert.NotNull(ack);
            Assert.Equal(PacketType.HelloAck, ack!.Type);

            // 1) Phone -> PC permanent SAVE_DEFAULT transfer
            byte[] fileBytes = new byte[150 * 1024];
            Random.Shared.NextBytes(fileBytes);
            string sha = Convert.ToHexString(SHA256.HashData(fileBytes)).ToLowerInvariant();

            var batchTcs = new TaskCompletionSource<ReceivedFileBatch>();
            fileEngine.BatchReceivedFromPhone += b => batchTcs.TrySetResult(b);

            await stream.WriteAsync(BmicPacket.CreateJson(PacketType.FileOffer, new FileOfferPayload
            {
                TransferId = "tx-1",
                BatchId = "batch-1",
                BatchIndex = 0,
                BatchTotal = 1,
                FileName = "lecture_notes.pdf",
                MimeType = "application/pdf",
                FileSize = fileBytes.Length,
                Sha256 = sha,
                Action = FileTransferActions.SaveDefault,
                Persistence = FilePersistenceModes.Permanent
            }, seq: 2).Serialize());

            int chunk = 64 * 1024;
            for (int off = 0; off < fileBytes.Length; off += chunk)
            {
                int len = Math.Min(chunk, fileBytes.Length - off);
                byte[] enc = BinaryChunkCodec.EncodeFileChunk("tx-1", off, fileBytes.AsSpan(off, len));
                await stream.WriteAsync(new BmicPacket { Type = PacketType.FileChunk, Seq = 3, Payload = enc }.Serialize());
            }

            await stream.WriteAsync(BmicPacket.CreateJson(PacketType.FileComplete, new FileCompletePayload
            {
                TransferId = "tx-1",
                BatchId = "batch-1",
                Sha256 = sha,
                Ok = true
            }, seq: 4).Serialize());

            var batch = await batchTcs.Task.WaitAsync(TimeSpan.FromSeconds(4));
            Assert.Single(batch.Files);
            Assert.True(batch.Files[0].IsSavedPermanently);
            Assert.StartsWith(defaultSaveDir, batch.Files[0].LocalPath, StringComparison.OrdinalIgnoreCase);
            Assert.Equal(fileBytes, await File.ReadAllBytesAsync(batch.Files[0].LocalPath));

            // Consume FileAck sent by PC back to phone
            var fileAck = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
            Assert.NotNull(fileAck);
            Assert.Equal(PacketType.FileAck, fileAck!.Type);

            // 2) PC -> Phone file send
            string srcFile = Path.Combine(tempRoot, "from_laptop.txt");
            await File.WriteAllTextAsync(srcFile, "Hello OnePlus 15 from BrokenPhone!");
            var sendTask = fileEngine.SendFilesToPhoneAsync(new[] { srcFile });

            var offerPkt = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
            Assert.Equal(PacketType.FileOffer, offerPkt!.Type);
            var chunkPkt = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
            Assert.Equal(PacketType.FileChunk, chunkPkt!.Type);
            var compPkt = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
            Assert.Equal(PacketType.FileComplete, compPkt!.Type);

            var (ok, _) = await sendTask;
            Assert.True(ok);
        }
        finally
        {
            try { Directory.Delete(tempRoot, recursive: true); } catch { }
        }
    }

    [Fact]
    public void AppConfig_SerializeAndDeserialize_RoundTripsAllFieldsWithoutNaNCrash()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            HudLeft = null,
            HudTop = null,
            DropDockTop = 320.5,
            TailscaleEnabled = false,
            ClipSyncImages = false,
            ClipIgnoreSensitive = false,
            ClipCompressOnBluetooth = false,
            ClipMaxImageMb = 25,
            MicCodec = "PCM16",
            DefaultPhoneToPcMode = FileTransferActions.SaveDefault,
            ThemeId = "nordic_slate",
            FontId = "mono",
            AccentHex = "#38BDF8",
            SettingsSyncRevision = 123456789L
        };

        var opts = new JsonSerializerOptions
        {
            WriteIndented = true,
            NumberHandling = JsonNumberHandling.AllowNamedFloatingPointLiterals
        };

        string json = JsonSerializer.Serialize(cfg, opts);
        Assert.Contains("\"TailscaleEnabled\": false", json);
        Assert.Contains("\"ClipMaxImageMb\": 25", json);
        Assert.Contains("\"MicCodec\": \"PCM16\"", json);
        Assert.Contains("\"SettingsSyncRevision\": 123456789", json);

        var loaded = JsonSerializer.Deserialize<AppConfig>(json, opts);
        Assert.NotNull(loaded);
        Assert.Null(loaded!.HudLeft);
        Assert.Null(loaded.HudTop);
        Assert.Equal(320.5, loaded.DropDockTop);
        Assert.False(loaded.TailscaleEnabled);
        Assert.False(loaded.ClipSyncImages);
        Assert.False(loaded.ClipIgnoreSensitive);
        Assert.False(loaded.ClipCompressOnBluetooth);
        Assert.Equal(25, loaded.ClipMaxImageMb);
        Assert.Equal("PCM16", loaded.MicCodec);
        Assert.Equal(FileTransferActions.SaveDefault, loaded.DefaultPhoneToPcMode);
        Assert.Equal(123456789L, loaded.SettingsSyncRevision);
    }

    [Fact]
    public async Task SettingsSync_TwoWayClipboardMicAndTailscaleSettings_LatestRevisionWins()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            UdpPort = 49250,
            TcpPort = 49251,
            FilePort = 49253,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: true);

        using var tcp = new TcpClient();
        await tcp.ConnectAsync(IPAddress.Loopback, cfg.TcpPort);
        var stream = tcp.GetStream();

        await stream.WriteAsync(BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "oneplus-settings",
            DeviceName = "OnePlus 15",
            Transport = "USB",
            Channel = "PRIMARY"
        }, seq: 1).Serialize());
        var ack = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
        Assert.NotNull(ack);
        var ackJson = ack!.DeserializeJson<HelloAckPayload>();
        Assert.NotNull(ackJson?.Settings);
        Assert.True(ackJson!.Settings!.TailscaleEnabled);

        // 1) Phone toggles Clipboard & Mic & Tailscale settings -> PC reconciles immediately
        var syncedTcs = new TaskCompletionSource<SettingsSyncPayload>();
        orch.SettingsSynced += s => syncedTcs.TrySetResult(s);

        long phoneRev = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 5000;
        await stream.WriteAsync(BmicPacket.CreateJson(PacketType.SettingsSync, new SettingsSyncPayload
        {
            TailscaleEnabled = false,
            ClipSyncImages = false,
            ClipIgnoreSensitive = false,
            ClipCompressOnBluetooth = false,
            ClipMaxImageMb = 25,
            MicCaptureMode = "ALWAYS",
            MicCodec = "PCM16",
            MicInputGain = 1.75f,
            MicHighPass = true,
            MicNoiseGate = true,
            MicNoiseSuppression = true,
            DefaultPhoneToPcMode = FileTransferActions.SaveDefault,
            StagingAutoCleanHours = 48,
            AutoCopyTempDropsToClipboard = true,
            Revision = phoneRev,
            Sender = "PHONE"
        }, seq: 2).Serialize());

        var applied = await syncedTcs.Task.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.False(applied.TailscaleEnabled);
        Assert.False(cfg.ClipSyncImages);
        Assert.False(cfg.ClipIgnoreSensitive);
        Assert.False(cfg.ClipCompressOnBluetooth);
        Assert.Equal(25, cfg.ClipMaxImageMb);
        Assert.Equal(CaptureMode.AlwaysActive, cfg.CaptureMode);
        Assert.Equal("PCM16", cfg.MicCodec);
        Assert.Equal(1.75f, cfg.InputGain, 2);
        Assert.True(cfg.EnableHighPassFilter);
        Assert.True(cfg.EnableNoiseGate);
        Assert.True(cfg.EnableNoiseSuppression);
        Assert.Equal(48, cfg.StagingAutoCleanHours);
        Assert.True(cfg.AutoCopyTempDropsToClipboard);

        // Consume CaptureMode CmdCapture pushed by AlwaysActive transition, then verify PC -> Phone SettingsSync
        orch.UpdateSyncedSettings(clipSyncImages: true, tailscaleEnabled: true);
        BmicPacket? fromPc = null;
        for (int i = 0; i < 4; i++)
        {
            var pkt = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
            if (pkt?.Type == PacketType.SettingsSync)
            {
                fromPc = pkt;
                break;
            }
        }
        Assert.NotNull(fromPc);
        var pcPayload = fromPc!.DeserializeJson<SettingsSyncPayload>();
        Assert.NotNull(pcPayload);
        Assert.True(pcPayload!.ClipSyncImages);
        Assert.True(pcPayload.TailscaleEnabled);
        Assert.True(pcPayload.Revision > phoneRev);
    }

    [Fact]
    public void StagingFile_ReadAllBytesForThumbnail_DoesNotLockFileOnDisk()
    {
        string tempFile = Path.Combine(Path.GetTempPath(), $"bp_thumb_{Guid.NewGuid():N}.bin");
        File.WriteAllBytes(tempFile, new byte[] { 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A });
        try
        {
            byte[] mem = File.ReadAllBytes(tempFile);
            using var ms = new MemoryStream(mem);
            Assert.Equal(8, ms.Length);
            // File must be deletable immediately while MemoryStream is still open!
            File.Delete(tempFile);
            Assert.False(File.Exists(tempFile));
        }
        finally
        {
            if (File.Exists(tempFile)) File.Delete(tempFile);
        }
    }

    [Fact]
    public async Task ClipboardDualLane_UdpFastPathAndDedup_DeliversOnceWithoutDelay()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            UdpPort = 49260,
            TcpPort = 49261,
            FilePort = 49263,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        var clipEngine = new ClipboardSyncEngine(orch);
        await orch.StartAsync(headless: true);

        // Connect primary UDP ONLY (simulate TCP DATA lane momentarily down / reconnecting)
        using var udp = new UdpClient(0);
        var serverEp = new IPEndPoint(IPAddress.Loopback, cfg.UdpPort);
        await udp.SendAsync(BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "oneplus-dual",
            DeviceName = "OnePlus 15",
            Transport = "LAN",
            Channel = "PRIMARY"
        }, seq: 1).Serialize(), serverEp);
        _ = await udp.ReceiveAsync();

        // 1) PC -> Phone small text must deliver immediately over warm UDP even while TCP DATA lane is absent!
        Assert.True(await clipEngine.SendLocalTextAsync("instant-over-udp-123"));
        BmicPacket? gotClip = null;
        var deadline = DateTime.UtcNow.AddSeconds(2);
        while (DateTime.UtcNow < deadline && gotClip == null)
        {
            using var cts = new CancellationTokenSource(1000);
            var rx = await udp.ReceiveAsync(cts.Token);
            if (BmicPacket.TryParse(rx.Buffer, out var p) && p?.Type == PacketType.ClipText)
                gotClip = p;
        }
        Assert.NotNull(gotClip);
        Assert.Equal("instant-over-udp-123", gotClip!.DeserializeJson<ClipTextPayload>()!.Text);

        // 2) Connect TCP DATA lane, then send exact same ClipText over BOTH UDP and TCP:
        //    RemoteTextReceived and History must fire ONCE (zero duplicates!).
        using var dataTcp = new TcpClient();
        await dataTcp.ConnectAsync(IPAddress.Loopback, cfg.TcpPort);
        var dataStream = dataTcp.GetStream();
        await dataStream.WriteAsync(BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "oneplus-dual",
            DeviceName = "OnePlus 15",
            Transport = "LAN",
            Channel = "DATA"
        }, seq: 2).Serialize());
        _ = await BmicPacket.ReadFromStreamAsync(dataStream, CancellationToken.None);

        int receivedCount = 0;
        var firstReceived = new TaskCompletionSource<string>();
        clipEngine.RemoteTextReceived += txt =>
        {
            Interlocked.Increment(ref receivedCount);
            firstReceived.TrySetResult(txt);
        };

        var dualPayload = new ClipTextPayload
        {
            ClipId = "dedup-clip-01",
            Sha256 = ClipboardSyncEngine.ComputeSha256(Encoding.UTF8.GetBytes("hello from phone dual lane")),
            OriginDeviceId = "oneplus-dual",
            Text = "hello from phone dual lane",
            TimestampUtcMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        };
        byte[] pktBytes = BmicPacket.CreateJson(PacketType.ClipText, dualPayload, seq: 3).Serialize();

        await udp.SendAsync(pktBytes, pktBytes.Length, serverEp);
        await dataStream.WriteAsync(pktBytes);
        await dataStream.FlushAsync();

        string text = await firstReceived.Task.WaitAsync(TimeSpan.FromSeconds(2));
        Assert.Equal("hello from phone dual lane", text);
        await Task.Delay(150);
        Assert.Equal(1, receivedCount);
        Assert.Single(clipEngine.GetHistorySnapshot().Where(h => h.ClipId == "dedup-clip-01"));
    }

    [Fact]
    public async Task FileTransfer_SelfHealsMissingFileLane_ViaUrgentPingFlags()
    {
        string tempRoot = Path.Combine(Path.GetTempPath(), $"bp_heal_{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempRoot);
        string srcFile = Path.Combine(tempRoot, "quick_drop.txt");
        await File.WriteAllTextAsync(srcFile, "Self-healed file drop payload!");

        try
        {
            var cfg = new AppConfig
            {
                DisablePersistence = true,
                MasterEnabled = true,
                UdpPort = 49270,
                TcpPort = 49271,
                FilePort = 49273,
                EnableBleBeacon = false,
                EnableBluetoothRfcomm = false,
                EnableUsbAdbBridge = false,
                EnableLanDiscovery = false
            };

            using var orch = new TransportOrchestrator(cfg);
            using var fileEngine = new FileTransferEngine(orch, Path.Combine(tempRoot, "Staging"));
            await orch.StartAsync(headless: true);

            // Connect primary UDP ONLY (no FILE/DATA TCP lane attached yet)
            using var udp = new UdpClient(0);
            var serverEp = new IPEndPoint(IPAddress.Loopback, cfg.UdpPort);
            await udp.SendAsync(BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
            {
                DeviceId = "oneplus-heal",
                DeviceName = "OnePlus 15",
                Transport = "LAN",
                Channel = "PRIMARY"
            }, seq: 1).Serialize(), serverEp);
            _ = await udp.ReceiveAsync();

            // Start PC -> Phone send while FILE lane is missing
            var sendTask = fileEngine.SendFilesToPhoneAsync(new[] { srcFile });

            // Phone should immediately receive an urgent UDP PING with LanesReported and HasFileLane == 0!
            BmicPacket? urgentPing = null;
            var pingDeadline = DateTime.UtcNow.AddSeconds(2);
            while (DateTime.UtcNow < pingDeadline && urgentPing == null)
            {
                using var cts = new CancellationTokenSource(1000);
                var rx = await udp.ReceiveAsync(cts.Token);
                if (BmicPacket.TryParse(rx.Buffer, out var p) &&
                    p?.Type == PacketType.Ping &&
                    (p.Flags & PacketFlags.LanesReported) != 0 &&
                    (p.Flags & PacketFlags.HasFileLane) == 0)
                {
                    urgentPing = p;
                }
            }
            Assert.NotNull(urgentPing);

            // Phone reacts by dialing TCP FILE lane -> pending SendFilesToPhoneAsync completes cleanly!
            using var fileTcp = new TcpClient();
            await fileTcp.ConnectAsync(IPAddress.Loopback, cfg.FilePort);
            var stream = fileTcp.GetStream();
            await stream.WriteAsync(BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
            {
                DeviceId = "oneplus-heal",
                DeviceName = "OnePlus 15",
                Transport = "LAN",
                Channel = "FILE"
            }, seq: 2).Serialize());
            var ack = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
            Assert.Equal(PacketType.HelloAck, ack!.Type);

            var offer = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
            var chunk = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
            var complete = await BmicPacket.ReadFromStreamAsync(stream, CancellationToken.None);
            Assert.Equal(PacketType.FileOffer, offer!.Type);
            Assert.Equal(PacketType.FileChunk, chunk!.Type);
            Assert.Equal(PacketType.FileComplete, complete!.Type);

            var (ok, msg) = await sendTask.WaitAsync(TimeSpan.FromSeconds(4));
            Assert.True(ok, msg);
        }
        finally
        {
            try { Directory.Delete(tempRoot, recursive: true); } catch { }
        }
    }
}
