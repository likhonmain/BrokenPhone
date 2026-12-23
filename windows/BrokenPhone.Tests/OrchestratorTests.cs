using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using BrokenPhone.Core.Audio;
using BrokenPhone.Core.Config;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;
using NAudio.CoreAudioApi;
using NAudio.Wave;
using Xunit;
using Xunit.Abstractions;

namespace BrokenPhone.Tests;

[Collection("LiveHardware")]
public class OrchestratorTests
{
    private readonly ITestOutputHelper _out;
    public OrchestratorTests(ITestOutputHelper output) => _out = output;

    [Fact]
    public async Task MultiPhoneArbitration_FirstWins_OneClickSwitch_AndMasterOff()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            CaptureMode = CaptureMode.AlwaysActive,
            UdpPort = 49120,
            TcpPort = 49121,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: true);

        using var phoneA = new UdpClient(0);
        using var phoneB = new UdpClient(0);
        var serverEp = new IPEndPoint(IPAddress.Loopback, cfg.UdpPort);

        // Phone A connects first -> should become ACTIVE
        var helloA = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "phone-a",
            DeviceName = "OnePlus 15",
            Transport = "LAN",
            Codec = "PCM16"
        }, seq: 1).Serialize();
        await phoneA.SendAsync(helloA, helloA.Length, serverEp);
        var ackARaw = await ReceiveWithTimeoutAsync(phoneA, 2000);
        Assert.True(BmicPacket.TryParse(ackARaw, out var ackA));
        var ackAJson = ackA!.DeserializeJson<HelloAckPayload>();
        Assert.NotNull(ackAJson);
        Assert.Equal("ACTIVE", ackAJson!.Role);
        Assert.True(ackAJson.CaptureActive);

        // Phone B connects second -> should park in STANDBY (First-Connected Wins!)
        var helloB = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "phone-b",
            DeviceName = "POCO X3 Pro",
            Transport = "LAN",
            Codec = "PCM16"
        }, seq: 1).Serialize();
        await phoneB.SendAsync(helloB, helloB.Length, serverEp);
        var ackBRaw = await ReceiveWithTimeoutAsync(phoneB, 2000);
        Assert.True(BmicPacket.TryParse(ackBRaw, out var ackB));
        var ackBJson = ackB!.DeserializeJson<HelloAckPayload>();
        Assert.NotNull(ackBJson);
        Assert.Equal("STANDBY", ackBJson!.Role);
        Assert.False(ackBJson.CaptureActive);

        // 1-Click switch to Phone B on PC -> Phone A receives capture=false, Phone B receives capture=true
        orch.SwitchActivePhone("phone-b");
        var snapSwitched = orch.GetSnapshot();
        Assert.Equal("phone-b", snapSwitched.ActivePhoneId);
        Assert.Equal(2, snapSwitched.ConnectedPhones.Count);

        // Seamless transport promotion: Phone B upgrades from LAN UDP to USB TCP
        using var usbTcp = new TcpClient();
        await usbTcp.ConnectAsync(IPAddress.Loopback, cfg.TcpPort);
        var usbStream = usbTcp.GetStream();
        var helloBUsb = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "phone-b",
            DeviceName = "POCO X3 Pro",
            Transport = "USB",
            Codec = "OPUS"
        }, seq: 2).Serialize();
        await usbStream.WriteAsync(helloBUsb);
        await usbStream.FlushAsync();

        var usbAck = await BmicPacket.ReadFromStreamAsync(usbStream, CancellationToken.None);
        Assert.NotNull(usbAck);
        Assert.Equal(PacketType.HelloAck, usbAck!.Type);
        await Task.Delay(50);

        var snapUpgraded = orch.GetSnapshot();
        Assert.Equal("phone-b", snapUpgraded.ActivePhoneId);
        Assert.Equal(TransportKind.Usb, snapUpgraded.ActiveTransport);

        // Real Ping/Pong RTT measurement over loopback
        long t0Us = Stopwatch.GetTimestamp() * 1_000_000L / Stopwatch.Frequency;
        await usbStream.WriteAsync(BmicPacket.CreatePing(t0Us, 3).Serialize());
        var pong = await BmicPacket.ReadFromStreamAsync(usbStream, CancellationToken.None);
        Assert.NotNull(pong);
        Assert.Equal(PacketType.Pong, pong!.Type);
        double measuredRttMs = ((Stopwatch.GetTimestamp() * 1_000_000L / Stopwatch.Frequency) - t0Us) / 1000.0;
        _out.WriteLine($"Measured loopback TCP RTT: {measuredRttMs:F3} ms");
        Assert.True(measuredRttMs < 50.0);

        // 1-Click Master OFF -> drops peers and transitions cleanly to MasterOff
        orch.SetMasterEnabled(false);
        var snapOff = orch.GetSnapshot();
        Assert.Equal(MicIndicatorState.MasterOff, snapOff.IndicatorState);
        Assert.Empty(snapOff.ConnectedPhones);
    }

    [Fact]
    public async Task WasapiMicMonitor_DetectsRealWindowsCaptureSessionOnDemand()
    {
        var captures = VirtualCableHelper.ListEndpoints(DataFlow.Capture);
        if (captures.Count == 0)
        {
            _out.WriteLine("Skipping WASAPI capture session test: no active Windows capture endpoint.");
            return;
        }

        var target = captures[0];
        using var monitor = new WasapiMicMonitor
        {
            GracePeriodMs = 250,
            IncludeSelfProcessForTesting = true
        };

        var activeTcs = new TaskCompletionSource<(bool active, string app, double detectMs)>();
        var inactiveTcs = new TaskCompletionSource<bool>();
        long startTick = 0;

        monitor.MicUsageChanged += (active, app) =>
        {
            if (active && !activeTcs.Task.IsCompleted)
            {
                double ms = startTick > 0 ? (Stopwatch.GetTimestamp() - startTick) * 1000.0 / Stopwatch.Frequency : 0;
                activeTcs.TrySetResult((true, app, ms));
            }
            else if (!active && activeTcs.Task.IsCompleted)
            {
                inactiveTcs.TrySetResult(true);
            }
        };

        monitor.Start(target.Id);
        await Task.Delay(250);

        using var en = new MMDeviceEnumerator();
        using var capDev = en.GetDevice(target.Id);
        using var cap = new WasapiCapture(capDev);
        startTick = Stopwatch.GetTimestamp();
        cap.StartRecording();

        var detected = await activeTcs.Task.WaitAsync(TimeSpan.FromSeconds(3));
        _out.WriteLine($"Real WASAPI On-Demand detected '{detected.app}' on '{target.FriendlyName}' in {detected.detectMs:F1} ms");
        Assert.True(detected.active);
        Assert.False(string.IsNullOrWhiteSpace(detected.app));

        cap.StopRecording();
        bool returnedIdle = await inactiveTcs.Task.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.True(returnedIdle);
    }

    [Fact]
    public async Task SelfHealingHeartbeat_AndLanToTailscaleSwitch_WorkReliably()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            CaptureMode = CaptureMode.AlwaysActive,
            UdpPort = 49130,
            TcpPort = 49131,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: true);
        var serverEp = new IPEndPoint(IPAddress.Loopback, cfg.UdpPort);

        // 1) Phone connects initially via LAN
        using var lanSock = new UdpClient(0);
        var helloLan = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "phone-switch",
            DeviceName = "OnePlus 15",
            Transport = "LAN",
            Codec = "OPUS"
        }, seq: 1).Serialize();
        await lanSock.SendAsync(helloLan, helloLan.Length, serverEp);
        var ack1Raw = await ReceiveWithTimeoutAsync(lanSock, 2000);
        Assert.True(BmicPacket.TryParse(ack1Raw, out var ack1) && ack1!.Type == PacketType.HelloAck);
        Assert.Equal(TransportKind.Lan, orch.GetSnapshot().ActiveTransport);

        // 2) Immediately switch same phone to Tailscale on a brand-new UDP socket (downgrade priority LAN -> TAILSCALE!)
        using var tsSock = new UdpClient(0);
        var helloTs = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "phone-switch",
            DeviceName = "OnePlus 15",
            Transport = "TAILSCALE",
            Codec = "OPUS",
            RemoteMode = true
        }, seq: 2).Serialize();
        await tsSock.SendAsync(helloTs, helloTs.Length, serverEp);
        var ack2Raw = await ReceiveWithTimeoutAsync(tsSock, 2000);
        Assert.True(BmicPacket.TryParse(ack2Raw, out var ack2) && ack2!.Type == PacketType.HelloAck);
        Assert.Equal(TransportKind.Tailscale, orch.GetSnapshot().ActiveTransport);

        // 3) Simulate phone stuck in IDLE/Standby: verify PC self-heals by sending PING with RoleActive+PcWantCapture
        //    AND re-sending CMD_CAPTURE(true) automatically on the new Tailscale socket!
        var idleStatus = BmicPacket.CreateJson(PacketType.Status, new PhoneStatusPayload
        {
            State = "IDLE",
            BatteryPct = 85
        }, seq: 3).Serialize();
        await tsSock.SendAsync(idleStatus, idleStatus.Length, serverEp);

        bool sawSelfHealCmd = false;
        bool sawHeartbeatFlags = false;
        var deadline = DateTime.UtcNow.AddSeconds(3);
        while (DateTime.UtcNow < deadline && (!sawSelfHealCmd || !sawHeartbeatFlags))
        {
            try
            {
                var raw = await ReceiveWithTimeoutAsync(tsSock, 1500);
                if (!BmicPacket.TryParse(raw, out var pkt) || pkt == null) continue;
                if (pkt.Type == PacketType.CmdCapture)
                {
                    var cmd = pkt.DeserializeJson<CmdCapturePayload>();
                    if (cmd?.Capture == true && cmd.Role == "ACTIVE") sawSelfHealCmd = true;
                }
                else if (pkt.Type == PacketType.Ping)
                {
                    if ((pkt.Flags & (PacketFlags.RoleActive | PacketFlags.PcWantCapture)) ==
                        (PacketFlags.RoleActive | PacketFlags.PcWantCapture))
                    {
                        sawHeartbeatFlags = true;
                    }
                }
            }
            catch (OperationCanceledException) { break; }
        }

        _out.WriteLine($"Self-healing verified: sawSelfHealCmd={sawSelfHealCmd}, sawHeartbeatFlags={sawHeartbeatFlags}, transport={orch.GetSnapshot().ActiveTransport}");
        Assert.True(sawSelfHealCmd, "PC did not immediately resend CMD_CAPTURE(true) when phone reported IDLE!");
        Assert.True(sawHeartbeatFlags, "PC 1s PING heartbeat did not carry RoleActive | PcWantCapture flags!");
    }

    [Fact]
    public async Task ExpiredPeerPing_TriggersRehelloInsteadOfZombiePong()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            CaptureMode = CaptureMode.AlwaysActive,
            UdpPort = 49140,
            TcpPort = 49141,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: true);
        var serverEp = new IPEndPoint(IPAddress.Loopback, cfg.UdpPort);

        // Simulate a phone waking from screen-off sleep whose session expired on PC (not in _peers)
        using var phoneSock = new UdpClient(0);
        var ping = BmicPacket.CreatePing(123456L, seq: 1).Serialize();
        await phoneSock.SendAsync(ping, ping.Length, serverEp);

        var replyRaw = await ReceiveWithTimeoutAsync(phoneSock, 2000);
        Assert.True(BmicPacket.TryParse(replyRaw, out var reply) && reply != null);
        // MUST NOT be Pong (which would keep phone trapped in zombie Standby forever!)
        Assert.Equal(PacketType.Goodbye, reply!.Type);
        var gb = reply.DeserializeJson<GoodbyePayload>();
        Assert.NotNull(gb);
        Assert.Equal("REHELLO_REQUIRED", gb!.Reason);

        // Once phone immediately re-handshakes with HELLO, PC accepts and activates capture!
        var hello = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "phone-rehello",
            DeviceName = "OnePlus 15",
            Transport = "LAN",
            Codec = "OPUS"
        }, seq: 2).Serialize();
        await phoneSock.SendAsync(hello, hello.Length, serverEp);

        var ackRaw = await ReceiveWithTimeoutAsync(phoneSock, 2000);
        Assert.True(BmicPacket.TryParse(ackRaw, out var ack) && ack != null);
        Assert.Equal(PacketType.HelloAck, ack!.Type);
        var ackJson = ack.DeserializeJson<HelloAckPayload>();
        Assert.NotNull(ackJson);
        Assert.Equal("ACTIVE", ackJson!.Role);
        Assert.True(ackJson.CaptureActive);
        _out.WriteLine("Zombie PING/PONG deadlock eliminated: unregistered PING received REHELLO_REQUIRED and recovered immediately!");
    }

    [Fact]
    public async Task HardwareWakePoke_SendsTcpWakePacketToKnownSleepingPhone()
    {
        using var phoneWakeListener = new TcpListener(IPAddress.Loopback, 0);
        phoneWakeListener.Start();
        int wakePort = ((IPEndPoint)phoneWakeListener.LocalEndpoint).Port;

        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            CaptureMode = CaptureMode.AlwaysActive,
            UdpPort = 49150,
            TcpPort = 49151,
            WakePort = wakePort,
            LastKnownPhoneIps = new List<string> { "127.0.0.1" },
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: true);

        using var acceptCts = new CancellationTokenSource(3000);
        using var accepted = await phoneWakeListener.AcceptTcpClientAsync(acceptCts.Token);
        using var reader = new StreamReader(accepted.GetStream());
        string? line = await reader.ReadLineAsync(acceptCts.Token);

        Assert.NotNull(line);
        Assert.StartsWith($"{ProtocolConstants.WakeMagic}:127.0.0.1:{cfg.UdpPort}", line);
        _out.WriteLine($"TCP hardware wake packet verified: '{line}'");
    }

    [Fact]
    public void AppConfig_DefaultsStartWithWindowsEnabled()
    {
        var cfg = new AppConfig();
        Assert.True(cfg.StartWithWindows);
    }

    [Fact]
    public async Task ManualPhoneSwitch_IsNotHijackedByPrimaryHello_AndPrimarySwitchUpdatesDeterministically()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            CaptureMode = CaptureMode.AutoOnDemand,
            PrimaryPhoneDeviceId = "phone-primary",
            PrimaryPhoneName = "OnePlus 15",
            UdpPort = 49160,
            TcpPort = 49161,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: true);
        var serverEp = new IPEndPoint(IPAddress.Loopback, cfg.UdpPort);

        using var phoneA = new UdpClient(0);
        using var phoneB = new UdpClient(0);

        // Phone A (Primary) connects first
        var helloA = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "phone-primary",
            DeviceName = "OnePlus 15",
            Transport = "LAN",
            Codec = "OPUS"
        }, seq: 1).Serialize();
        await phoneA.SendAsync(helloA, helloA.Length, serverEp);
        _ = await ReceiveWithTimeoutAsync(phoneA, 2000);

        await Task.Delay(25);

        // Phone B connects second
        var helloB = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "phone-secondary",
            DeviceName = "Pixel 9",
            Transport = "LAN",
            Codec = "OPUS"
        }, seq: 1).Serialize();
        await phoneB.SendAsync(helloB, helloB.Length, serverEp);
        _ = await ReceiveWithTimeoutAsync(phoneB, 2000);

        // User manually clicks "Use Now" on Phone B while in Standby
        orch.SwitchActivePhone("phone-secondary");
        Assert.Equal("phone-secondary", orch.GetSnapshot().ActivePhoneId);

        // Phone A (saved primary) sends a background HELLO reconnect while idle:
        // MUST NOT hijack active status back from Phone B!
        await phoneA.SendAsync(helloA, helloA.Length, serverEp);
        var ackAReconnectRaw = await ReceiveWithTimeoutAsync(phoneA, 2000);
        Assert.True(BmicPacket.TryParse(ackAReconnectRaw, out var ackAReconnect));
        var ackAJson = ackAReconnect!.DeserializeJson<HelloAckPayload>();
        Assert.NotNull(ackAJson);
        Assert.Equal("STANDBY", ackAJson!.Role);
        Assert.Equal("phone-secondary", orch.GetSnapshot().ActivePhoneId);

        // Promoting Phone B to Primary keeps it active and updates primary flag cleanly
        orch.SetPrimaryPhone("phone-secondary");
        var snapBPrimary = orch.GetSnapshot();
        Assert.Equal("phone-secondary", snapBPrimary.ActivePhoneId);
        Assert.Equal("phone-secondary", cfg.PrimaryPhoneDeviceId);
        Assert.Equal(2, snapBPrimary.ConnectedPhones.Count);
        Assert.Equal("phone-primary", snapBPrimary.ConnectedPhones[0].DeviceId);
        Assert.Equal("phone-secondary", snapBPrimary.ConnectedPhones[1].DeviceId);
        Assert.False(snapBPrimary.ConnectedPhones[0].IsPrimary);
        Assert.True(snapBPrimary.ConnectedPhones[1].IsPrimary);

        // Setting Phone A back as Primary switches active cleanly
        orch.SetPrimaryPhone("phone-primary");
        var snapAPrimary = orch.GetSnapshot();
        Assert.Equal("phone-primary", snapAPrimary.ActivePhoneId);
        Assert.True(snapAPrimary.ConnectedPhones[0].IsPrimary);
        Assert.True(snapAPrimary.ConnectedPhones[0].IsActive);
        Assert.False(snapAPrimary.ConnectedPhones[1].IsActive);
    }

    [Fact]
    public async Task MasterOff_RepliesGoodbyeToTcpAndUdpHello_InsteadOfHangingClient()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = false,
            UdpPort = 49170,
            TcpPort = 49171,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: true);

        // 1) UDP HELLO when PC Master is OFF must promptly receive GOODBYE(PC_MASTER_OFF)
        using var udp = new UdpClient(0);
        var hello = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "phone-master-off",
            DeviceName = "OnePlus 15",
            Transport = "LAN"
        }, seq: 1).Serialize();
        await udp.SendAsync(hello, hello.Length, new IPEndPoint(IPAddress.Loopback, cfg.UdpPort));
        var udpReplyRaw = await ReceiveWithTimeoutAsync(udp, 2000);
        Assert.True(BmicPacket.TryParse(udpReplyRaw, out var udpReply) && udpReply != null);
        Assert.Equal(PacketType.Goodbye, udpReply!.Type);
        Assert.Equal("PC_MASTER_OFF", udpReply.DeserializeJson<GoodbyePayload>()?.Reason);

        // 2) TCP HELLO when PC Master is OFF must also receive GOODBYE(PC_MASTER_OFF) without hanging!
        using var tcp = new TcpClient();
        await tcp.ConnectAsync(IPAddress.Loopback, cfg.TcpPort);
        var stream = tcp.GetStream();
        await stream.WriteAsync(hello);
        await stream.FlushAsync();

        using var readCts = new CancellationTokenSource(2000);
        var tcpReply = await BmicPacket.ReadFromStreamAsync(stream, readCts.Token);
        Assert.NotNull(tcpReply);
        Assert.Equal(PacketType.Goodbye, tcpReply!.Type);
        Assert.Equal("PC_MASTER_OFF", tcpReply.DeserializeJson<GoodbyePayload>()?.Reason);
    }

    [Fact]
    public async Task CompanionOnlyGhostPeer_DoesNotStealActiveRole_AndCleansUpOnDisconnect()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            UdpPort = 49180,
            TcpPort = 49181,
            FilePort = 49183,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: true);

        // 1) Device A opens ONLY a companion DATA socket (no primary audio link)
        var dataTcp = new TcpClient();
        await dataTcp.ConnectAsync(IPAddress.Loopback, cfg.TcpPort);
        var dataStream = dataTcp.GetStream();
        await dataStream.WriteAsync(BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "ghost-tablet",
            DeviceName = "Tab S9",
            Transport = "LAN",
            Channel = "DATA"
        }, seq: 1).Serialize());
        _ = await BmicPacket.ReadFromStreamAsync(dataStream, CancellationToken.None);

        // 2) Live Phone B connects PRIMARY UDP -> MUST become ACTIVE (not falsely relegated to STANDBY!)
        using var phoneB = new UdpClient(0);
        var helloB = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
        {
            DeviceId = "live-phone",
            DeviceName = "OnePlus 15",
            Transport = "LAN",
            Channel = "PRIMARY"
        }, seq: 1).Serialize();
        await phoneB.SendAsync(helloB, helloB.Length, new IPEndPoint(IPAddress.Loopback, cfg.UdpPort));
        var ackRaw = await ReceiveWithTimeoutAsync(phoneB, 2000);
        Assert.True(BmicPacket.TryParse(ackRaw, out var ack) && ack != null);
        var ackJson = ack!.DeserializeJson<HelloAckPayload>();
        Assert.NotNull(ackJson);
        Assert.Equal("ACTIVE", ackJson!.Role);
        Assert.Equal("live-phone", orch.GetSnapshot().ActivePhoneId);

        // 3) Disconnecting the companion-only ghost tablet removes it from ConnectedPhones cleanly
        dataTcp.Dispose();
        for (int i = 0; i < 20; i++)
        {
            if (orch.GetSnapshot().ConnectedPhones.All(p => p.DeviceId != "ghost-tablet")) break;
            await Task.Delay(50);
        }
        Assert.DoesNotContain(orch.GetSnapshot().ConnectedPhones, p => p.DeviceId == "ghost-tablet");
    }

    [Fact]
    public void NetworkInfoHelper_ResolvesLoopbackAndExcludesVirtualFromPrimary()
    {
        Assert.Equal("127.0.0.1", NetworkInfoHelper.GetBestLocalIpForRemote(IPAddress.Loopback));
        Assert.True(NetworkInfoHelper.IsRemoteOnAnyActiveLocalSubnet(IPAddress.Loopback));
        string primary = NetworkInfoHelper.GetPrimaryLanIpv4();
        // On a host with real Wi-Fi/Ethernet, primary LAN IP should not be Tailscale CGNAT or APIPA
        if (!string.IsNullOrEmpty(primary))
        {
            Assert.True(IPAddress.TryParse(primary, out var ip));
            Assert.False(NetworkInfoHelper.IsTailscaleIp(ip!));
            Assert.False(primary.StartsWith("169.254.", StringComparison.Ordinal));

            string mac = NetworkInfoHelper.GetLocalMacForIp(primary);
            Assert.Matches("^[0-9A-F]{2}(:[0-9A-F]{2}){5}$", mac);
        }
        Assert.Equal("", NetworkInfoHelper.GetLocalMacForIp("127.0.0.1"));
        Assert.Equal("", NetworkInfoHelper.GetLocalMacForIp("100.64.0.42"));
        Assert.Equal("", NetworkInfoHelper.GetLocalMacForIp("not-an-ip"));
    }

    [Fact]
    public void PairingPayload_IncludesLanMac_WhenPrimaryLanAvailable()
    {
        var cfg = new AppConfig
        {
            DisablePersistence = true,
            MasterEnabled = true,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false
        };
        using var orch = new TransportOrchestrator(cfg);
        string json = orch.BuildPairingPayloadJson();
        var payload = JsonSerializer.Deserialize<DiscoveryReplyPayload>(json);
        Assert.NotNull(payload);
        if (!string.IsNullOrWhiteSpace(payload!.LanIp))
        {
            Assert.Matches("^[0-9A-F]{2}(:[0-9A-F]{2}){5}$", payload.LanMac);
        }
    }

    private static async Task<byte[]> ReceiveWithTimeoutAsync(UdpClient udp, int timeoutMs)
    {
        using var cts = new CancellationTokenSource(timeoutMs);
        var res = await udp.ReceiveAsync(cts.Token);
        return res.Buffer;
    }
}
