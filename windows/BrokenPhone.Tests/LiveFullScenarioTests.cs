using System.Diagnostics;
using BrokenPhone.Core.Audio;
using BrokenPhone.Core.Config;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;
using NAudio.CoreAudioApi;
using NAudio.Wave;
using Xunit;
using Xunit.Abstractions;

namespace BrokenPhone.Tests;

/// <summary>
/// Full hardware-in-the-loop scenario verification against the live OnePlus 15 over Wi-Fi + ADB.
/// Guarded by BROKENMIC_LIVE_SCENARIOS=1.
/// </summary>
[Collection("LiveHardware")]
public class LiveFullScenarioTests
{
    private readonly ITestOutputHelper _out;
    public LiveFullScenarioTests(ITestOutputHelper output) => _out = output;

    [Fact]
    public async Task FullLiveLifecycle_ZeroTouchDiscovery_OnDemandTrigger_PreEmptiveYield_AndUsbUpgrade()
    {
        if (Environment.GetEnvironmentVariable("BROKENMIC_LIVE_SCENARIOS") != "1")
        {
            _out.WriteLine("Skipped (set BROKENMIC_LIVE_SCENARIOS=1 to run full live device scenarios).");
            return;
        }

        string adbTarget = Environment.GetEnvironmentVariable("BROKENMIC_ADB_TARGET") ?? "";
        Assert.False(string.IsNullOrWhiteSpace(adbTarget), "Set BROKENMIC_ADB_TARGET (e.g. 192.168.x.x:5555 or USB serial) to run live scenarios.");
        var captures = VirtualCableHelper.ListEndpoints(DataFlow.Capture);
        Assert.NotEmpty(captures);

        var cfg = new AppConfig
        {
            MasterEnabled = true,
            CaptureMode = CaptureMode.AutoOnDemand,
            OnDemandGraceMs = 400,
            UdpPort = ProtocolConstants.DefaultUdpPort,
            TcpPort = ProtocolConstants.DefaultTcpPort,
            EnableBleBeacon = true,
            EnableBluetoothRfcomm = true,
            EnableUsbAdbBridge = false,
            EnableNoiseSuppression = false,
            EnableHighPassFilter = false,
            EnableNoiseGate = false
        };

        using var orch = new TransportOrchestrator(cfg);
        orch.MicMonitor.IncludeSelfProcessForTesting = true;
        await orch.StartAsync(headless: false);
        _out.WriteLine($"[STEP 1] PC AutoOnDemand Server UP on LAN={orch.CurrentLanIp}:{cfg.UdpPort}");

        // Clear saved pc_lan_ip on the phone and start BrokenPhoneService cleanly for true cold Zero-Touch discovery
        RunAdbSu(adbTarget, "am startservice -a com.likhon.brokenphone.STOP_MASTER -n com.likhon.brokenphone/.service.BrokenPhoneService");
        await Task.Delay(300);
        WritePhonePrefs(adbTarget, masterEnabled: true, remoteTs: true, pcLanIp: "", pcTsIp: orch.CurrentTailscaleIp);
        await Task.Delay(250);
        RunAdbSu(adbTarget, "am start-foreground-service -a com.likhon.brokenphone.START_MASTER -n com.likhon.brokenphone/.service.BrokenPhoneService");

        // 1. Wait for ZERO-TOUCH auto-discovery (prefs had NO pc_lan_ip!)
        var discSw = Stopwatch.StartNew();
        LiveTelemetrySnapshot snap = orch.GetSnapshot();
        while (discSw.Elapsed.TotalSeconds < 12 && string.IsNullOrWhiteSpace(snap.ActivePhoneName))
        {
            await Task.Delay(200);
            snap = orch.GetSnapshot();
        }
        Assert.False(string.IsNullOrWhiteSpace(snap.ActivePhoneName), "Zero-touch LAN auto-discovery failed!");
        _out.WriteLine($"[PASS 1] Zero-Touch LAN Discovery connected '{snap.ActivePhoneName}' via {snap.ActiveTransport} in {discSw.Elapsed.TotalMilliseconds:F0} ms");

        // 2. Verify STANDBY invariant: phone mic is CLOSED while no Windows app is recording!
        await Task.Delay(1200);
        snap = orch.GetSnapshot();
        Assert.Equal(MicIndicatorState.Standby, snap.IndicatorState);
        Assert.Equal(0, snap.PacketsReceived);
        _out.WriteLine($"[PASS 2] Standby verified: state={snap.IndicatorState}, packetsReceived={snap.PacketsReceived} (phone mic completely OFF)");

        // 3. Open REAL Windows capture session -> verify WASAPI On-Demand wakes OnePlus 15 mic and audio arrives!
        using var en = new MMDeviceEnumerator();
        using var capDev = VirtualCableHelper.FindBestCaptureDevice(en) ?? en.GetDevice(captures[0].Id);
        using var winCap = new WasapiCapture(capDev);

        var wakeSw = Stopwatch.StartNew();
        winCap.StartRecording();

        while (wakeSw.Elapsed.TotalSeconds < 6)
        {
            await Task.Delay(40);
            snap = orch.GetSnapshot();
            if (snap.PacketsReceived >= 1) break;
        }
        double wakeToFirstPacketMs = wakeSw.Elapsed.TotalMilliseconds;
        Assert.True(snap.PacketsReceived >= 1, "Phone did not start streaming after Windows app opened mic!");
        _out.WriteLine($"[PASS 3] On-Demand Trigger -> First live Opus frame arrived in {wakeToFirstPacketMs:F1} ms (active Windows app='{snap.ActiveWindowsApp}')");

        // Let it stream for 3 seconds to gather live metrics
        await Task.Delay(3000);
        snap = orch.GetSnapshot();
        long rxBeforeYield = snap.PacketsReceived;
        Assert.Equal(MicIndicatorState.Live, snap.IndicatorState);
        Assert.True(rxBeforeYield >= 80, $"Expected >=80 frames during 3s live capture, got {rxBeforeYield}");
        _out.WriteLine($"[LIVE LAN METRICS] RTT={snap.RttMs:F2}ms, Jitter={snap.JitterMs:F2}ms, PhoneEnc={snap.PhoneEncodeUs / 1000.0:F2}ms, PcDec={snap.DecodeMs:F2}ms, rx={snap.PacketsReceived}, lost={snap.PacketsLost}");

        // 4. Test Pre-Emptive Yield IPC (exact same protocol BrokenPhoneHook sends from system_server to 127.0.0.1:48899!)
        var yieldSw = Stopwatch.StartNew();
        string yieldAck = RunAdbSu(adbTarget, "python3 -c '' 2>/dev/null || (exec 3<>/dev/tcp/127.0.0.1/48899 2>/dev/null && printf 'YIELD:com.facebook.orca\\n' >&3 && read -t 1 line <&3 && echo $line) || toybox nc 127.0.0.1 48899 <<< 'YIELD:com.facebook.orca'");
        // Wait for PC to receive STATUS(YIELDED)
        while (yieldSw.Elapsed.TotalSeconds < 4)
        {
            await Task.Delay(50);
            snap = orch.GetSnapshot();
            if (snap.IndicatorState == MicIndicatorState.PausedYielded) break;
        }
        double yieldPropagateMs = yieldSw.Elapsed.TotalMilliseconds;
        _out.WriteLine($"[YIELD IPC] ack='{yieldAck.Trim()}', pcState={snap.IndicatorState}, status='{snap.StatusText}', elapsed={yieldPropagateMs:F1}ms");
        Assert.Equal(MicIndicatorState.PausedYielded, snap.IndicatorState);

        // Verify audio actually stopped arriving during yield
        long rxAtYield = orch.GetSnapshot().PacketsReceived;
        await Task.Delay(800);
        long rxDuringYield = orch.GetSnapshot().PacketsReceived;
        Assert.True(rxDuringYield - rxAtYield <= 3, $"Phone kept streaming during yield! delta={rxDuringYield - rxAtYield}");
        _out.WriteLine($"[PASS 4] Pre-Emptive Yield verified: PC paused cleanly ('{snap.StatusText}'), frames during yield delta={rxDuringYield - rxAtYield}");

        // 5. Send RESUME -> verify phone automatically resumes streaming to Windows!
        var resumeSw = Stopwatch.StartNew();
        RunAdbSu(adbTarget, "toybox nc 127.0.0.1 48899 <<< 'RESUME:com.facebook.orca'");
        while (resumeSw.Elapsed.TotalSeconds < 5)
        {
            await Task.Delay(80);
            snap = orch.GetSnapshot();
            if (snap.IndicatorState == MicIndicatorState.Live && snap.PacketsReceived > rxDuringYield + 10) break;
        }
        Assert.Equal(MicIndicatorState.Live, snap.IndicatorState);
        Assert.True(snap.PacketsReceived > rxDuringYield + 10, "Phone did not auto-resume after RESUME!");
        _out.WriteLine($"[PASS 5] Auto-Resume after competing app finished: resumed in {resumeSw.Elapsed.TotalMilliseconds:F0} ms (rx={snap.PacketsReceived})");

        // 6. Close Windows capture session -> verify On-Demand returns phone cleanly to STANDBY!
        winCap.StopRecording();
        var stopSw = Stopwatch.StartNew();
        while (stopSw.Elapsed.TotalSeconds < 5)
        {
            await Task.Delay(80);
            snap = orch.GetSnapshot();
            if (snap.IndicatorState == MicIndicatorState.Standby) break;
        }
        Assert.Equal(MicIndicatorState.Standby, snap.IndicatorState);
        long rxAfterStop = snap.PacketsReceived;
        await Task.Delay(800);
        Assert.True(orch.GetSnapshot().PacketsReceived - rxAfterStop <= 2, "Phone kept streaming after Windows stopped capturing!");
        _out.WriteLine($"[PASS 6] On-Demand Stop verified: returned to Standby in {stopSw.Elapsed.TotalMilliseconds:F0} ms, phone mic closed!");

        // 7. Live Seamless Transport Promotion (LAN -> USB TCP via adb reverse!)
        try
        {
            RunAdb($"-s {adbTarget} reverse tcp:{cfg.TcpPort} tcp:{cfg.TcpPort}");
            var promoSw = Stopwatch.StartNew();
            while (promoSw.Elapsed.TotalSeconds < 12)
            {
                await Task.Delay(200);
                snap = orch.GetSnapshot();
                if (snap.ActiveTransport == TransportKind.Usb) break;
            }
            Assert.Equal(TransportKind.Usb, snap.ActiveTransport);
            await Task.Delay(1500); // let Ping/Pong settle on USB TCP
            snap = orch.GetSnapshot();
            _out.WriteLine($"[PASS 7] Seamless Live Promotion LAN -> USB TCP in {promoSw.Elapsed.TotalMilliseconds:F0} ms! Measured ADB-TCP RTT={snap.RttMs:F2} ms");
        }
        finally
        {
            // Always clean up adb reverse so Wi-Fi/Tailscale stay default
            RunAdb($"-s {adbTarget} reverse --remove tcp:{cfg.TcpPort}");
        }
    }

    [Fact]
    public async Task LiveTailscale_StreamsRealOpusAudioOverTailscaleMesh()
    {
        if (Environment.GetEnvironmentVariable("BROKENMIC_LIVE_SCENARIOS") != "1")
        {
            _out.WriteLine("Skipped (set BROKENMIC_LIVE_SCENARIOS=1 to run live Tailscale scenario).");
            return;
        }

        string adbTarget = Environment.GetEnvironmentVariable("BROKENMIC_ADB_TARGET") ?? "";
        Assert.False(string.IsNullOrWhiteSpace(adbTarget), "Set BROKENMIC_ADB_TARGET to run live Tailscale test.");

        string pcTsIp = NetworkInfoHelper.GetTailscaleIpv4();
        string pcLanIp = NetworkInfoHelper.GetPrimaryLanIpv4();
        if (string.IsNullOrWhiteSpace(pcTsIp))
        {
            _out.WriteLine("Skipping live Tailscale test: Tailscale IPv4 not active on PC.");
            return;
        }

        // Disable LAN discovery on this orchestrator + point phone's saved LAN IP to TEST-NET-2 (unreachable)
        // so the real Android TransportManager must fall back to Tailscale UDP (100.x -> 100.x), exactly like mobile data!
        var cfg = new AppConfig
        {
            MasterEnabled = true,
            CaptureMode = CaptureMode.AlwaysActive,
            UdpPort = ProtocolConstants.DefaultUdpPort,
            TcpPort = ProtocolConstants.DefaultTcpPort,
            EnableBleBeacon = false,
            EnableBluetoothRfcomm = false,
            EnableUsbAdbBridge = false,
            EnableLanDiscovery = false,
            EnableNoiseSuppression = false,
            EnableHighPassFilter = false,
            EnableNoiseGate = false
        };

        try
        {
            RunAdbSu(adbTarget, "am startservice -a com.likhon.brokenphone.STOP_MASTER -n com.likhon.brokenphone/.service.BrokenPhoneService");
            await Task.Delay(400);
            WritePhonePrefs(adbTarget, masterEnabled: true, remoteTs: true, pcLanIp: "198.51.100.1", pcTsIp: pcTsIp);

            using var orch = new TransportOrchestrator(cfg);
            await orch.StartAsync(headless: true);
            _out.WriteLine($"[TAILSCALE] PC listening on Tailscale IP={pcTsIp}:{cfg.UdpPort} (LAN discovery OFF)");

            await Task.Delay(300);
            RunAdbSu(adbTarget, "am start-foreground-service -a com.likhon.brokenphone.START_MASTER -n com.likhon.brokenphone/.service.BrokenPhoneService");

            var sw = Stopwatch.StartNew();
            LiveTelemetrySnapshot snap = orch.GetSnapshot();
            while (sw.Elapsed.TotalSeconds < 15)
            {
                await Task.Delay(150);
                snap = orch.GetSnapshot();
                if (snap.ActiveTransport == TransportKind.Tailscale && snap.PacketsReceived >= 1) break;
            }
            double connectToFirstAudioMs = sw.Elapsed.TotalMilliseconds;

            Assert.Equal(TransportKind.Tailscale, snap.ActiveTransport);
            Assert.True(snap.PacketsReceived >= 1, $"No Tailscale Opus audio received! State={snap.IndicatorState}, Transport={snap.ActiveTransport}");

            // Stream for 4 seconds over real Tailscale WireGuard tunnel
            await Task.Delay(4000);
            snap = orch.GetSnapshot();
            _out.WriteLine($"[PASS TAILSCALE] Connected & streaming via Tailscale ({pcTsIp}) in {connectToFirstAudioMs:F0} ms!");
            _out.WriteLine($"[LIVE TAILSCALE METRICS] Phone='{snap.ActivePhoneName}', RTT={snap.RttMs:F2} ms, Jitter={snap.JitterMs:F2} ms, PhoneEnc={snap.PhoneEncodeUs / 1000.0:F2} ms, PcDec={snap.DecodeMs:F2} ms, rx={snap.PacketsReceived}, lost={snap.PacketsLost} ({snap.PacketLossPct:F2}%)");

            Assert.Equal(MicIndicatorState.Live, snap.IndicatorState);
            Assert.True(snap.PacketsReceived >= 120, $"Expected >=120 Opus frames over 4s Tailscale stream, got {snap.PacketsReceived}");
            Assert.True(snap.PacketLossPct < 5.0, $"Tailscale packet loss too high: {snap.PacketLossPct:F2}%");
        }
        finally
        {
            // Restore clean LAN + Tailscale prefs for daily use
            RunAdbSu(adbTarget, "am startservice -a com.likhon.brokenphone.STOP_MASTER -n com.likhon.brokenphone/.service.BrokenPhoneService");
            await Task.Delay(300);
            WritePhonePrefs(adbTarget, masterEnabled: false, remoteTs: true, pcLanIp: pcLanIp, pcTsIp: pcTsIp);
        }
    }

    private static void WritePhonePrefs(string adbTarget, bool masterEnabled, bool remoteTs, string pcLanIp, string pcTsIp)
    {
        RunAdbSu(adbTarget,
            "mkdir -p /data/data/com.likhon.brokenphone/shared_prefs\n" +
            "cat > /data/data/com.likhon.brokenphone/shared_prefs/brokenphone_prefs.xml << 'EOF'\n" +
            "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n" +
            "<map>\n" +
            $"    <boolean name=\"master_enabled\" value=\"{(masterEnabled ? "true" : "false")}\" />\n" +
            $"    <boolean name=\"remote_tailscale_mode\" value=\"{(remoteTs ? "true" : "false")}\" />\n" +
            "    <boolean name=\"hw_ns\" value=\"false\" />\n" +
            "    <string name=\"codec\">OPUS</string>\n" +
            $"    <string name=\"pc_lan_ip\">{pcLanIp}</string>\n" +
            $"    <string name=\"pc_tailscale_ip\">{pcTsIp}</string>\n" +
            "    <int name=\"udp_port\" value=\"48820\" />\n" +
            "</map>\n" +
            "EOF\n" +
            "uid=$(stat -c %u /data/data/com.likhon.brokenphone)\n" +
            "chown $uid:$uid /data/data/com.likhon.brokenphone/shared_prefs/brokenphone_prefs.xml\n" +
            "chmod 660 /data/data/com.likhon.brokenphone/shared_prefs/brokenphone_prefs.xml\n" +
            "am force-stop com.likhon.brokenphone");
    }

    private static string RunAdb(string args)
    {
        try
        {
            using var p = Process.Start(new ProcessStartInfo
            {
                FileName = "adb",
                Arguments = args,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true
            });
            if (p != null && p.WaitForExit(4000))
                return p.StandardOutput.ReadToEnd();
        }
        catch { }
        return "";
    }

    private static string RunAdbSu(string target, string cmd)
    {
        try
        {
            using var p = Process.Start(new ProcessStartInfo
            {
                FileName = "adb",
                Arguments = $"-s {target} shell su",
                RedirectStandardInput = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true
            });
            if (p == null) return "";
            p.StandardInput.WriteLine(cmd);
            p.StandardInput.Close();
            p.WaitForExit(4000);
            return p.StandardOutput.ReadToEnd();
        }
        catch { return ""; }
    }
}
