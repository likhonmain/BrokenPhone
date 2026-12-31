using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Xml.Linq;
using BrokenPhone.Core.Clipboard;
using BrokenPhone.Core.Config;
using BrokenPhone.Core.Files;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;
using Xunit;

namespace BrokenPhone.Tests;

[Collection("LiveHardware")]
public class MeshAndHotspotTests
{
    private static async Task<(TcpClient client, NetworkStream stream)> ConnectPeerAsync(
        int port,
        string deviceId,
        string deviceName,
        string deviceType,
        string channel,
        PeerCapabilitiesPayload caps)
    {
        var tcp = new TcpClient();
        await tcp.ConnectAsync(IPAddress.Loopback, port);
        var stream = tcp.GetStream();
        await stream.WriteAsync(BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = deviceId,
            DeviceName = deviceName,
            DeviceType = deviceType,
            Transport = "USB",
            Channel = channel,
            Capabilities = caps
        }, seq: 1).Serialize());
        await stream.FlushAsync();

        // Drain initial HelloAck (and optional MeshDirectory)
        var ack = await ReadUntilTypeAsync(stream, PacketType.HelloAck, TimeSpan.FromSeconds(3));
        Assert.NotNull(ack);
        return (tcp, stream);
    }

    private static async Task<BmicPacket?> ReadUntilTypeAsync(NetworkStream stream, PacketType wanted, TimeSpan timeout)
    {
        using var cts = new CancellationTokenSource(timeout);
        try
        {
            while (!cts.IsCancellationRequested)
            {
                var pkt = await BmicPacket.ReadFromStreamAsync(stream, cts.Token);
                if (pkt == null) return null;
                if (pkt.Type == wanted) return pkt;
            }
        }
        catch (OperationCanceledException) { }
        return null;
    }

    [Fact]
    public async Task MultiDeviceMesh_TriangleClipboardRelay_Is100PercentLoopProofUnderLatency()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            DirectionalCapsInitialized = true,
            SendClipboard = true,
            RecvClipboard = true,
            UdpPort = 49310,
            TcpPort = 49311,
            FilePort = 49313,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        var clipEngine = new ClipboardSyncEngine(orch);
        await orch.StartAsync(headless: true);

        var tabCaps = new PeerCapabilitiesPayload { DeviceId = "tab-s9", DeviceName = "Galaxy Tab S9", DeviceType = "TABLET", SendMic = false, SendClipboard = true, RecvClipboard = true };
        var opCaps = new PeerCapabilitiesPayload { DeviceId = "oneplus-15", DeviceName = "OnePlus 15", DeviceType = "PHONE", SendMic = true, SendClipboard = true, RecvClipboard = true };

        var (tabTcp, tabStream) = await ConnectPeerAsync(cfg.TcpPort, "tab-s9", "Galaxy Tab S9", "TABLET", "PRIMARY", tabCaps);
        var (opTcp, opStream) = await ConnectPeerAsync(cfg.TcpPort, "oneplus-15", "OnePlus 15", "PHONE", "PRIMARY", opCaps);
        using var _t = tabTcp;
        using var _o = opTcp;

        int pcRecvCount = 0;
        var pcGotClip = new TaskCompletionSource<string>();
        clipEngine.RemoteTextReceived += txt =>
        {
            Interlocked.Increment(ref pcRecvCount);
            pcGotClip.TrySetResult(txt);
        };

        // 1) Tab copies text -> PC receives ONCE AND relays to OnePlus 15 ONCE (with HopCount=1, SeenBy contains tab-s9 & PcId)
        string text = "Physics equation:\nE = mc^2";
        string sha = ClipboardSyncEngine.ComputeSha256(Encoding.UTF8.GetBytes(text));
        string canonical = ClipboardSyncEngine.ComputeCanonicalTextSha256(text);
        var tabClip = new ClipTextPayload
        {
            ClipId = "tab_loop_test_01",
            Sha256 = sha,
            CanonicalSha256 = canonical,
            OriginDeviceId = "tab-s9",
            OriginDeviceName = "Galaxy Tab S9",
            Text = text,
            HopCount = 0,
            SeenBy = new List<string> { "tab-s9" },
            TimestampUtcMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        };
        await tabStream.WriteAsync(BmicPacket.CreateJson(PacketType.ClipText, tabClip, seq: 2).Serialize());
        await tabStream.FlushAsync();

        string appliedOnPc = await pcGotClip.Task.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.Equal(text, appliedOnPc);

        var relayedToOnePlus = await ReadUntilTypeAsync(opStream, PacketType.ClipText, TimeSpan.FromSeconds(3));
        Assert.NotNull(relayedToOnePlus);
        var relayPayload = relayedToOnePlus!.DeserializeJson<ClipTextPayload>();
        Assert.NotNull(relayPayload);
        Assert.Equal("tab_loop_test_01", relayPayload!.ClipId);
        Assert.Equal("tab-s9", relayPayload.OriginDeviceId);
        Assert.Equal(1, relayPayload.HopCount);
        Assert.Contains("tab-s9", relayPayload.SeenBy);
        Assert.Contains(cfg.PcId, relayPayload.SeenBy);

        // 2) Simulate delayed triangle bounce-back from OnePlus -> PC (both same clipId AND CRLF-mutated echo)
        await opStream.WriteAsync(BmicPacket.CreateJson(PacketType.ClipText, relayPayload, seq: 3).Serialize());
        var originReflected = new ClipTextPayload
        {
            ClipId = "reflected_from_pc_99",
            Sha256 = sha,
            CanonicalSha256 = canonical,
            OriginDeviceId = cfg.PcId, // origin == self MUST be killed immediately!
            Text = "Physics equation:\r\nE = mc^2",
            HopCount = 1,
            SeenBy = new List<string> { "oneplus-15" }
        };
        await opStream.WriteAsync(BmicPacket.CreateJson(PacketType.ClipText, originReflected, seq: 4).Serialize());
        await opStream.FlushAsync();

        // Wait and prove ZERO duplicate local applies and ZERO loop packets bounced back to Tab!
        var bouncedToTab = await ReadUntilTypeAsync(tabStream, PacketType.ClipText, TimeSpan.FromMilliseconds(350));
        Assert.Null(bouncedToTab);
        Assert.Equal(1, pcRecvCount);

        // Canonical CRLF echo guard must suppress PC re-sending the exact text with Windows \r\n endings!
        Assert.False(await clipEngine.SendLocalTextAsync("Physics equation:\r\nE = mc^2"));
    }

    [Fact]
    public async Task DirectionalPermissions_SendAndRecvEnforcedIndependently_NeverClobbersPeers()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            DirectionalCapsInitialized = true,
            SendClipboard = true,
            RecvClipboard = false, // PC refuses incoming clipboard mutations!
            UdpPort = 49320,
            TcpPort = 49321,
            FilePort = 49323,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        var clipEngine = new ClipboardSyncEngine(orch);
        await orch.StartAsync(headless: true);

        var opCaps = new PeerCapabilitiesPayload { DeviceId = "op-dir", DeviceName = "OnePlus 15", RecvClipboard = true };
        var tabCaps = new PeerCapabilitiesPayload { DeviceId = "tab-dir", DeviceName = "Galaxy Tab S9", RecvClipboard = false }; // Tab turned OFF Receive Clipboard!

        var (opTcp, opStream) = await ConnectPeerAsync(cfg.TcpPort, "op-dir", "OnePlus 15", "PHONE", "PRIMARY", opCaps);
        var (tabTcp, tabStream) = await ConnectPeerAsync(cfg.TcpPort, "tab-dir", "Galaxy Tab S9", "TABLET", "PRIMARY", tabCaps);
        using var _o = opTcp;
        using var _t = tabTcp;

        int pcLocalApplied = 0;
        clipEngine.RemoteTextReceived += _ => Interlocked.Increment(ref pcLocalApplied);

        // OnePlus sends text -> PC has RecvClipboard=false so PC does NOT apply locally!
        await opStream.WriteAsync(BmicPacket.CreateJson(PacketType.ClipText, new ClipTextPayload
        {
            ClipId = "dir_in_01",
            OriginDeviceId = "op-dir",
            Text = "Should not touch PC clipboard"
        }, seq: 2).Serialize());
        await opStream.FlushAsync();
        await Task.Delay(200);
        Assert.Equal(0, pcLocalApplied);

        // PC sends text -> reaches OnePlus (recvClipboard=true), skips Tab (recvClipboard=false)!
        Assert.True(await clipEngine.SendLocalTextAsync("From PC to OnePlus only"));
        var opGot = await ReadUntilTypeAsync(opStream, PacketType.ClipText, TimeSpan.FromSeconds(2));
        Assert.NotNull(opGot);
        Assert.Equal("From PC to OnePlus only", opGot!.DeserializeJson<ClipTextPayload>()!.Text);

        var tabGot = await ReadUntilTypeAsync(tabStream, PacketType.ClipText, TimeSpan.FromMilliseconds(300));
        Assert.Null(tabGot);

        // Turn PC SendClipboard=false -> PC outbound must block!
        orch.SetDirectionalPermissions(sendClipboard: false, recvClipboard: true);
        Assert.False(await clipEngine.SendLocalTextAsync("Blocked when SendClipboard is OFF"));
    }

    [Fact]
    public async Task CapabilityAwareMicArbitration_SkipsTabletWithSendMicFalse_AndFailsOverCleanly()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            DirectionalCapsInitialized = true,
            RecvMic = true,
            MicEnabled = true,
            CaptureMode = CaptureMode.AlwaysActive,
            UdpPort = 49330,
            TcpPort = 49331,
            FilePort = 49333,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: true);

        // 1) Tablet connects FIRST with SendMic = false -> PC MUST NOT request mic capture from Tablet!
        var tabCaps = new PeerCapabilitiesPayload { DeviceId = "tab-nomic", DeviceName = "Galaxy Tab S9", DeviceType = "TABLET", SendMic = false };
        var (tabTcp, tabStream) = await ConnectPeerAsync(cfg.TcpPort, "tab-nomic", "Galaxy Tab S9", "TABLET", "PRIMARY", tabCaps);
        using var _t = tabTcp;

        // 2) OnePlus connects with SendMic = true -> PC immediately picks OnePlus as ACTIVE mic peer!
        var opCaps = new PeerCapabilitiesPayload { DeviceId = "op-mic", DeviceName = "OnePlus 15", DeviceType = "PHONE", SendMic = true };
        var (opTcp, opStream) = await ConnectPeerAsync(cfg.TcpPort, "op-mic", "OnePlus 15", "PHONE", "PRIMARY", opCaps);
        using var _o = opTcp;

        var snap = orch.GetSnapshot();
        Assert.Equal("op-mic", snap.ActivePhoneId);

        // 3) OnePlus disables SendMic live via PEER_CAPS -> PC immediately tells OnePlus to STOP capturing!
        opCaps.SendMic = false;
        await opStream.WriteAsync(BmicPacket.CreateJson(PacketType.PeerCaps, opCaps, seq: 3).Serialize());
        await opStream.FlushAsync();

        var stopCmd = await ReadUntilTypeAsync(opStream, PacketType.CmdCapture, TimeSpan.FromSeconds(2));
        Assert.NotNull(stopCmd);
        Assert.False(stopCmd!.DeserializeJson<CmdCapturePayload>()!.Capture);
    }

    [Fact]
    public async Task MultiTargetFileTransfer_AllDevicesAndRecvFilesEnforcement()
    {
        string tempRoot = Path.Combine(Path.GetTempPath(), $"bp_mesh_files_{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempRoot);
        string srcFile = Path.Combine(tempRoot, "notes.txt");
        await File.WriteAllTextAsync(srcFile, "Multi-device mesh file payload!");

        try
        {
            var cfg = new AppConfig
            {
                DisablePersistence = true,
                MasterEnabled = true,
                DirectionalCapsInitialized = true,
                SendFiles = true,
                RecvFiles = false, // PC blocks incoming files
                UdpPort = 49340,
                TcpPort = 49341,
                FilePort = 49343,
                EnableBleBeacon = false,
                EnableBluetoothRfcomm = false,
                EnableUsbAdbBridge = false,
                EnableLanDiscovery = false
            };

            using var orch = new TransportOrchestrator(cfg);
            using var fileEngine = new FileTransferEngine(orch, Path.Combine(tempRoot, "Staging"));
            await orch.StartAsync(headless: true);

            var opCaps = new PeerCapabilitiesPayload { DeviceId = "op-f", DeviceName = "OnePlus 15", RecvFiles = true };
            var tabCaps = new PeerCapabilitiesPayload { DeviceId = "tab-f", DeviceName = "Galaxy Tab S9", RecvFiles = true };
            var blockedCaps = new PeerCapabilitiesPayload { DeviceId = "old-phone", DeviceName = "Spare Phone", RecvFiles = false };

            var (opTcp, opStream) = await ConnectPeerAsync(cfg.FilePort, "op-f", "OnePlus 15", "PHONE", "FILE", opCaps);
            var (tabTcp, tabStream) = await ConnectPeerAsync(cfg.FilePort, "tab-f", "Galaxy Tab S9", "TABLET", "FILE", tabCaps);
            var (blkTcp, blkStream) = await ConnectPeerAsync(cfg.FilePort, "old-phone", "Spare Phone", "PHONE", "FILE", blockedCaps);
            using var _1 = opTcp;
            using var _2 = tabTcp;
            using var _3 = blkTcp;

            // Send to ALL -> OnePlus and Tab receive, Spare Phone (recvFiles=false) receives NOTHING!
            var sendTask = fileEngine.SendFilesToPhoneAsync(new[] { srcFile }, targetDeviceId: "ALL");
            var opOffer = await ReadUntilTypeAsync(opStream, PacketType.FileOffer, TimeSpan.FromSeconds(3));
            var tabOffer = await ReadUntilTypeAsync(tabStream, PacketType.FileOffer, TimeSpan.FromSeconds(3));
            Assert.NotNull(opOffer);
            Assert.NotNull(tabOffer);

            var (ok, _) = await sendTask.WaitAsync(TimeSpan.FromSeconds(4));
            Assert.True(ok);

            var blkOffer = await ReadUntilTypeAsync(blkStream, PacketType.FileOffer, TimeSpan.FromMilliseconds(250));
            Assert.Null(blkOffer);

            // Incoming FileOffer when PC RecvFiles == false -> must reject with FileAck(CANCELLED)!
            await opStream.WriteAsync(BmicPacket.CreateJson(PacketType.FileOffer, new FileOfferPayload
            {
                TransferId = "blocked-tx-1",
                FileName = "rejected.pdf",
                FileSize = 100
            }, seq: 5).Serialize());
            await opStream.FlushAsync();

            var ack = await ReadUntilTypeAsync(opStream, PacketType.FileAck, TimeSpan.FromSeconds(2));
            Assert.NotNull(ack);
            Assert.Equal("CANCELLED", ack!.DeserializeJson<FileAckPayload>()!.Status);
        }
        finally
        {
            try { Directory.Delete(tempRoot, recursive: true); } catch { }
        }
    }

    [Fact]
    public async Task InstantHotspot_CommandStatusRoundTrip_AndWlanProfileXmlEscaping()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            DirectionalCapsInitialized = true,
            RecvHotspot = true,
            UdpPort = 49350,
            TcpPort = 49351,
            FilePort = 49353,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: true);

        var opCaps = new PeerCapabilitiesPayload
        {
            DeviceId = "oneplus-hs",
            DeviceName = "OnePlus 15",
            DeviceType = "PHONE",
            ShareHotspot = true,
            BtMac = "AA:BB:CC:DD:EE:FF"
        };
        var (opTcp, opStream) = await ConnectPeerAsync(cfg.TcpPort, "oneplus-hs", "OnePlus 15", "PHONE", "PRIMARY", opCaps);
        using var _o = opTcp;

        var statusTcs = new TaskCompletionSource<HotspotStatusPayload>();
        orch.HotspotStatusReceived += (_, st) => statusTcs.TrySetResult(st);

        Assert.True(await orch.SendHotspotCommandAsync("oneplus-hs", "START", autoOffMinutes: 15));
        var cmdPkt = await ReadUntilTypeAsync(opStream, PacketType.HotspotCmd, TimeSpan.FromSeconds(2));
        Assert.NotNull(cmdPkt);
        Assert.Equal("START", cmdPkt!.DeserializeJson<HotspotCmdPayload>()!.Action);

        await opStream.WriteAsync(BmicPacket.CreateJson(PacketType.HotspotStatus, new HotspotStatusPayload
        {
            Ok = true,
            Active = true,
            Ssid = "OnePlus 15 & Study",
            Passphrase = "Pass<123>&!",
            Security = "WPA3",
            Band = "5GHz",
            BatteryPct = 86,
            NetworkType = "5G",
            HostDeviceId = "oneplus-hs",
            HostDeviceName = "OnePlus 15"
        }, seq: 3).Serialize());
        await opStream.FlushAsync();

        var st = await statusTcs.Task.WaitAsync(TimeSpan.FromSeconds(2));
        Assert.True(st.Active);
        Assert.Equal("OnePlus 15 & Study", st.Ssid);
        Assert.Equal("oneplus-hs", cfg.PreferredHotspotHostId);
        Assert.Equal("AA:BB:CC:DD:EE:FF", cfg.PreferredHotspotBtMac);

        // Verify Windows WLAN Profile XML is well-formed and properly escapes XML special characters
        string xml = WindowsHotspotClient.BuildWlanProfileXml(st.Ssid, st.Passphrase, st.Security);
        var doc = XDocument.Parse(xml);
        Assert.NotNull(doc.Root);
        Assert.Contains("WPA3SAE", xml);
        Assert.Contains("OnePlus 15 &amp; Study", xml);
        Assert.Contains("Pass&lt;123&gt;&amp;!", xml);
    }

    [Fact]
    public void CanonicalTextHash_NormalizesCrlfAndLfIdentically()
    {
        string win = "Hello\r\nBrokenPhone\r\nMesh";
        string android = "Hello\nBrokenPhone\nMesh";
        Assert.Equal(
            ClipboardSyncEngine.ComputeCanonicalTextSha256(win),
            ClipboardSyncEngine.ComputeCanonicalTextSha256(android));
    }
}
