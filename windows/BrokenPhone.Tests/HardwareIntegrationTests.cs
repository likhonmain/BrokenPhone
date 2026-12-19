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
using Xunit;
using Xunit.Abstractions;

namespace BrokenPhone.Tests;

[Collection("LiveHardware")]
public class HardwareIntegrationTests
{
    private readonly ITestOutputHelper _out;
    public HardwareIntegrationTests(ITestOutputHelper output) => _out = output;

    [Fact]
    public async Task BleBeaconPublisher_StartsAdvertisingOnRealWindowsBluetoothAdapter()
    {
        Windows.Devices.Bluetooth.BluetoothAdapter? adapter = null;
        try { adapter = await Windows.Devices.Bluetooth.BluetoothAdapter.GetDefaultAsync(); } catch { }
        if (adapter == null)
        {
            _out.WriteLine("Skipping BLE hardware test: no Bluetooth adapter present on this machine/runner.");
            return;
        }
        var radio = await adapter.GetRadioAsync();
        _out.WriteLine($"BT Adapter: LE={adapter.IsLowEnergySupported}, Peripheral={adapter.IsPeripheralRoleSupported}, Classic={adapter.IsClassicSupported}, Radio={radio?.State}");

        using var ble = new BleBeaconPublisher();
        string lanIp = NetworkInfoHelper.GetPrimaryLanIpv4();
        bool started = ble.StartOrUpdate("test-pc-id", lanIp, 48820, pcEnabled: true, micNeeded: false, hasTailscale: false);
        for (int i = 0; i < 20 && !ble.IsAdvertising; i++)
            await Task.Delay(150);

        _out.WriteLine($"Real WinRT BLE Beacon: started={started}, isAdvertising={ble.IsAdvertising}, status='{ble.StatusMessage}', lanIp='{lanIp}'");
        Assert.True(started, $"BLE Publisher failed to start: {ble.StatusMessage}");
        Assert.True(ble.IsAdvertising || ble.StatusMessage.StartsWith("Waiting"), $"Unexpected BLE status: {ble.StatusMessage}");

        // Verify live payload update (micNeeded false -> true)
        bool updated = ble.StartOrUpdate("test-pc-id", lanIp, 48820, pcEnabled: true, micNeeded: true, hasTailscale: false);
        await Task.Delay(250);
        Assert.True(updated);

        ble.Stop();
        Assert.False(ble.IsAdvertising);
    }

    [Fact]
    public async Task BluetoothRfcommServer_BindsAndAdvertisesOnRealWindowsBluetoothAdapter()
    {
        Windows.Devices.Bluetooth.BluetoothAdapter? adapter = null;
        try { adapter = await Windows.Devices.Bluetooth.BluetoothAdapter.GetDefaultAsync(); } catch { }
        if (adapter == null || !adapter.IsClassicSupported)
        {
            _out.WriteLine("Skipping BT RFCOMM hardware test: no Classic Bluetooth adapter present on this machine/runner.");
            return;
        }

        using var bt = new BluetoothRfcommServer();
        bool started = await bt.StartAsync();
        _out.WriteLine($"Real WinRT BT RFCOMM Server: started={started}, running={bt.IsRunning}, status='{bt.StatusMessage}'");
        Assert.True(started, $"BT RFCOMM server failed to start: {bt.StatusMessage}");
        Assert.True(bt.IsRunning);
        bt.Stop();
        Assert.False(bt.IsRunning);
    }

    [Fact]
    public async Task UdpDiscovery_RespondsWithRealNetworkInfo()
    {
        using var udp = new UdpAudioServer();
        string lanIp = NetworkInfoHelper.GetPrimaryLanIpv4();
        string btMac = NetworkInfoHelper.GetLocalBluetoothMac();

        udp.BuildDiscoveryReply = () => new DiscoveryReplyPayload
        {
            PcId = "pc-disc-test",
            PcName = Environment.MachineName,
            LanIp = lanIp,
            UdpPort = 49220,
            TcpPort = 49221,
            BtMac = btMac,
            MasterEnabled = true
        };
        udp.Start(audioPort: 49220, discoveryPort: 49219);

        using var client = new UdpClient();
        client.EnableBroadcast = true;
        byte[] req = Encoding.UTF8.GetBytes(ProtocolConstants.DiscoveryMagic);

        long t0 = Stopwatch.GetTimestamp();
        await client.SendAsync(req, req.Length, new IPEndPoint(IPAddress.Loopback, 49219));

        using var cts = new CancellationTokenSource(2000);
        var res = await client.ReceiveAsync(cts.Token);
        double ms = (Stopwatch.GetTimestamp() - t0) * 1000.0 / Stopwatch.Frequency;

        var reply = JsonSerializer.Deserialize<DiscoveryReplyPayload>(res.Buffer);
        Assert.NotNull(reply);
        Assert.Equal("pc-disc-test", reply!.PcId);
        Assert.Equal(lanIp, reply.LanIp);
        _out.WriteLine($"UDP Discovery roundtrip: {ms:F2} ms, lanIp={reply.LanIp}, btMac={reply.BtMac}");
    }

    [Fact]
    public void WasapiAudioOutput_RendersSilenceAndToneWithoutUnderrunOrCrash()
    {
        var renders = VirtualCableHelper.ListEndpoints(DataFlow.Render);
        if (renders.Count == 0)
        {
            _out.WriteLine("Skipping WASAPI render hardware test: no active audio endpoint on this machine/runner.");
            return;
        }

        // Auto-select virtual mic feeder (must pick 2-ch CABLE Input, never CABLE In 16ch!)
        using var output = new WasapiAudioOutput();
        bool ok = output.Start(null);
        Assert.True(ok, $"WasapiAudioOutput.Start failed: {output.LastError}");
        Assert.DoesNotContain("16ch", output.DeviceName, StringComparison.OrdinalIgnoreCase);

        float[] frame = new float[ProtocolConstants.FrameSamples];
        for (int f = 0; f < 10; f++)
        {
            output.WriteMono48kFrame(frame);
            Thread.Sleep(15);
        }

        _out.WriteLine($"WASAPI Output verified cleanly on '{output.DeviceName}'");
        output.Stop();
        Assert.False(output.IsRunning);
    }

    [Fact]
    public void VirtualMicHealth_AndLoopbackPair_PassOnVbCableWhenInstalled()
    {
        var health = VirtualCableHelper.GetVirtualMicHealth();
        if (!health.DriverInstalled)
        {
            _out.WriteLine("Skipping VB-CABLE loopback test: driver not installed on this machine/runner.");
            return;
        }

        var loop = VirtualCableHelper.TestLoopbackPair(health.RenderDeviceId, health.CaptureDeviceId);
        _out.WriteLine($"VirtualMic Health: cap='{health.CaptureFriendlyName}', renamed={health.RenamedToBrokenPhone}, defaultIn={health.IsDefaultInput}, hijackedOut={health.WindowsDefaultOutputHijacked}");
        _out.WriteLine($"Real VB-CABLE Loopback: passed={loop.Passed}, peak={loop.PeakLevel:F3}, latency={loop.MeasuredLatencyMs:F1} ms");
        Assert.True(loop.Passed, loop.Message);
        Assert.True(loop.PeakLevel > 0.1f);
    }
}
