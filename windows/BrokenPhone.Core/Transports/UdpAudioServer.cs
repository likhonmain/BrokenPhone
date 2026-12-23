using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using BrokenPhone.Core.Protocol;

namespace BrokenPhone.Core.Transports;

public sealed class UdpAudioServer : IDisposable
{
    private UdpClient? _audioUdp;
    private UdpClient? _discoveryUdp;
    private CancellationTokenSource? _cts;
    private Task? _audioLoop;
    private Task? _discoveryLoop;

    public int AudioPort { get; private set; }
    public int DiscoveryPort { get; private set; }
    public bool IsRunning { get; private set; }

    public event Action<BmicPacket, IPEndPoint, TransportKind>? PacketReceived;
    public Func<DiscoveryReplyPayload>? BuildDiscoveryReply { get; set; }
    public Func<IPEndPoint, DiscoveryReplyPayload>? BuildDiscoveryReplyForEndpoint { get; set; }

    public void Start(int audioPort = ProtocolConstants.DefaultUdpPort, int discoveryPort = ProtocolConstants.DefaultDiscoveryPort)
    {
        Stop();
        AudioPort = audioPort;
        DiscoveryPort = discoveryPort;
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;

        _audioUdp = new UdpClient(new IPEndPoint(IPAddress.Any, audioPort));
        _audioUdp.Client.ReceiveBufferSize = 512 * 1024;
        _audioUdp.Client.SendBufferSize = 128 * 1024;
        DisableUdpConnReset(_audioUdp);

        _audioLoop = Task.Run(() => AudioReceiveLoop(ct), ct);

        if (discoveryPort > 0)
        {
            try
            {
                _discoveryUdp = new UdpClient();
                _discoveryUdp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
                _discoveryUdp.Client.Bind(new IPEndPoint(IPAddress.Any, discoveryPort));
                _discoveryUdp.EnableBroadcast = true;
                DisableUdpConnReset(_discoveryUdp);
                _discoveryLoop = Task.Run(() => DiscoveryReceiveLoop(ct), ct);
            }
            catch
            {
                // Non-fatal if discovery port is busy; direct IP/BLE still works
            }
        }

        IsRunning = true;
    }

    public async Task SendAsync(BmicPacket packet, IPEndPoint target)
    {
        var udp = _audioUdp;
        if (udp == null) return;
        try
        {
            byte[] data = packet.Serialize();
            await udp.SendAsync(data, data.Length, target).ConfigureAwait(false);
        }
        catch { }
    }

    private async Task AudioReceiveLoop(CancellationToken ct)
    {
        var udp = _audioUdp!;
        while (!ct.IsCancellationRequested)
        {
            try
            {
                var res = await udp.ReceiveAsync(ct).ConfigureAwait(false);
                if (BmicPacket.TryParse(res.Buffer, out var pkt) && pkt != null)
                {
                    var kind = NetworkInfoHelper.IsTailscaleIp(res.RemoteEndPoint.Address)
                        ? TransportKind.Tailscale
                        : TransportKind.Lan;
                    PacketReceived?.Invoke(pkt, res.RemoteEndPoint, kind);
                }
            }
            catch (OperationCanceledException) { break; }
            catch (ObjectDisposedException) { break; }
            catch { }
        }
    }

    private async Task DiscoveryReceiveLoop(CancellationToken ct)
    {
        var udp = _discoveryUdp!;
        while (!ct.IsCancellationRequested)
        {
            try
            {
                var res = await udp.ReceiveAsync(ct).ConfigureAwait(false);
                string msg = Encoding.UTF8.GetString(res.Buffer).Trim();
                if (msg == ProtocolConstants.DiscoveryMagic && (BuildDiscoveryReplyForEndpoint != null || BuildDiscoveryReply != null))
                {
                    var replyObj = BuildDiscoveryReplyForEndpoint != null
                        ? BuildDiscoveryReplyForEndpoint(res.RemoteEndPoint)
                        : BuildDiscoveryReply!();
                    byte[] replyBytes = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(replyObj));
                    await udp.SendAsync(replyBytes, replyBytes.Length, res.RemoteEndPoint).ConfigureAwait(false);
                }
            }
            catch (OperationCanceledException) { break; }
            catch (ObjectDisposedException) { break; }
            catch { }
        }
    }

    private static void DisableUdpConnReset(UdpClient udp)
    {
        try
        {
            // SIO_UDP_CONNRESET prevents ICMP Port Unreachable from killing ReceiveAsync on Windows
            const int SIO_UDP_CONNRESET = -1744830452;
            udp.Client.IOControl((IOControlCode)SIO_UDP_CONNRESET, new byte[] { 0, 0, 0, 0 }, null);
        }
        catch { }
    }

    public void Stop()
    {
        IsRunning = false;
        try { _cts?.Cancel(); } catch { }
        try { _audioUdp?.Close(); _audioUdp?.Dispose(); } catch { }
        try { _discoveryUdp?.Close(); _discoveryUdp?.Dispose(); } catch { }
        _audioUdp = null;
        _discoveryUdp = null;
        _cts?.Dispose();
        _cts = null;
    }

    public void Dispose() => Stop();
}
