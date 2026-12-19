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
/// Real hardware-in-the-loop end-to-end verification against a live Android phone (e.g. OnePlus 15).
/// Enabled when environment variable BROKENMIC_LIVE_TEST=1 is set.
/// Never fakes or assumes latency: records exact measured RTT, encode time, decode time, jitter, loss, and audio frames.
/// </summary>
[Collection("LiveHardware")]
public class LiveDeviceTests
{
    private readonly ITestOutputHelper _out;
    public LiveDeviceTests(ITestOutputHelper output) => _out = output;

    [Fact]
    public async Task LiveEndToEnd_MeasuresRealPhoneToPcAudioAndLatency()
    {
        if (Environment.GetEnvironmentVariable("BROKENMIC_LIVE_TEST") != "1")
        {
            _out.WriteLine("Skipped live hardware test (set BROKENMIC_LIVE_TEST=1 to run against a real phone).");
            return;
        }

        int durationSec = int.TryParse(Environment.GetEnvironmentVariable("BROKENMIC_LIVE_SEC"), out var s) ? s : 12;
        var cfg = new AppConfig
        {
            MasterEnabled = true,
            CaptureMode = CaptureMode.AlwaysActive,
            UdpPort = ProtocolConstants.DefaultUdpPort,
            TcpPort = ProtocolConstants.DefaultTcpPort,
            EnableBleBeacon = true,
            EnableBluetoothRfcomm = true,
            EnableUsbAdbBridge = false,
            EnableNoiseSuppression = true,
            EnableHighPassFilter = true
        };

        using var orch = new TransportOrchestrator(cfg);
        await orch.StartAsync(headless: false);
        _out.WriteLine($"PC Server Ready: LAN={orch.CurrentLanIp}:{cfg.UdpPort}, TCP={cfg.TcpPort}, BT={orch.BtServerRunning} ({orch.BtStatus}), BLE={orch.BleAdvertising} ({orch.BleStatus})");

        var rttSamples = new List<double>();
        var jitterSamples = new List<double>();
        var decodeSamples = new List<double>();
        var encodeUsSamples = new List<long>();
        float maxPeakSeen = 0f;
        float maxRmsSeen = 0f;
        long totalPackets = 0;
        long totalLost = 0;
        string connectedDevice = "";
        TransportKind transportSeen = TransportKind.None;

        var sw = Stopwatch.StartNew();
        while (sw.Elapsed.TotalSeconds < durationSec)
        {
            await Task.Delay(500);
            var snap = orch.GetSnapshot();
            if (!string.IsNullOrWhiteSpace(snap.ActivePhoneName))
            {
                connectedDevice = snap.ActivePhoneName;
                transportSeen = snap.ActiveTransport;
                if (snap.RttMs > 0) rttSamples.Add(snap.RttMs);
                if (snap.PacketsReceived > 0)
                {
                    jitterSamples.Add(snap.JitterMs);
                    decodeSamples.Add(snap.DecodeMs);
                    if (snap.PhoneEncodeUs > 0) encodeUsSamples.Add(snap.PhoneEncodeUs);
                }
                if (snap.PeakLevel > maxPeakSeen) maxPeakSeen = snap.PeakLevel;
                if (snap.RmsLevel > maxRmsSeen) maxRmsSeen = snap.RmsLevel;
                totalPackets = snap.PacketsReceived;
                totalLost = snap.PacketsLost;

                _out.WriteLine($"[t={sw.Elapsed.TotalSeconds:F1}s] state={snap.IndicatorState} phone='{snap.ActivePhoneName}' via {snap.ActiveTransport} | RTT={snap.RttMs:F2}ms Jitter={snap.JitterMs:F2}ms Enc={snap.PhoneEncodeUs / 1000.0:F2}ms Dec={snap.DecodeMs:F2}ms | rx={snap.PacketsReceived} lost={snap.PacketsLost} | peak={snap.PeakLevel:F4} dBFS={snap.DbFs:F1}");
            }
            else
            {
                _out.WriteLine($"[t={sw.Elapsed.TotalSeconds:F1}s] waiting for phone... ({snap.StatusText})");
            }
        }

        Assert.False(string.IsNullOrWhiteSpace(connectedDevice), "No live Android phone connected during test window!");
        Assert.True(totalPackets >= 50, $"Expected >= 50 live audio packets from phone, got {totalPackets}");

        double avgRtt = rttSamples.Count > 0 ? rttSamples.Average() : 0;
        double minRtt = rttSamples.Count > 0 ? rttSamples.Min() : 0;
        double maxRtt = rttSamples.Count > 0 ? rttSamples.Max() : 0;
        double avgEncMs = encodeUsSamples.Count > 0 ? encodeUsSamples.Average() / 1000.0 : 0;
        double avgDecMs = decodeSamples.Count > 0 ? decodeSamples.Average() : 0;
        double avgJitMs = jitterSamples.Count > 0 ? jitterSamples.Average() : 0;

        _out.WriteLine("=== LIVE MEASURED BENCHMARK SUMMARY ===");
        _out.WriteLine($"Device:          {connectedDevice}");
        _out.WriteLine($"Transport:       {transportSeen}");
        _out.WriteLine($"Packets RX/Lost: {totalPackets} / {totalLost} ({(totalPackets + totalLost > 0 ? totalLost * 100.0 / (totalPackets + totalLost) : 0):F2}%)");
        _out.WriteLine($"Measured RTT:    min={minRtt:F2}ms, avg={avgRtt:F2}ms, max={maxRtt:F2}ms");
        _out.WriteLine($"Phone Encode:    avg={avgEncMs:F2}ms (Opus 48kHz 20ms frame)");
        _out.WriteLine($"PC Decode+DSP:   avg={avgDecMs:F2}ms");
        _out.WriteLine($"Measured Jitter: avg={avgJitMs:F2}ms");
        _out.WriteLine($"Max Audio Peak:  {maxPeakSeen:F4} (RMS={maxRmsSeen:F4})");
    }
}
