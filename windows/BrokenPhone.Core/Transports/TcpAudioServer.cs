using System.Collections.Concurrent;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using BrokenPhone.Core.Protocol;

namespace BrokenPhone.Core.Transports;

public sealed class StreamPeerSession : IDisposable
{
    public string SessionKey { get; }
    public TransportKind Transport { get; }
    public string EndpointLabel { get; }
    public bool IsBroken => _broken;
    private readonly Stream _stream;
    private readonly SemaphoreSlim _writeLock = new(1, 1);
    private readonly Action? _onDispose;
    private volatile bool _broken;
    private const int SendTimeoutMs = 12_000;

    public StreamPeerSession(string sessionKey, TransportKind transport, string endpointLabel, Stream stream, Action? onDispose = null)
    {
        SessionKey = sessionKey;
        Transport = transport;
        EndpointLabel = endpointLabel;
        _stream = stream;
        _onDispose = onDispose;
    }

    public async Task<bool> SendAsync(BmicPacket packet, CancellationToken ct = default)
    {
        if (_broken) return false;
        byte[] bytes = packet.Serialize();
        bool locked = false;
        try
        {
            await _writeLock.WaitAsync(ct).ConfigureAwait(false);
            locked = true;
            if (_broken) return false;
            using var sendCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            sendCts.CancelAfter(SendTimeoutMs);
            await _stream.WriteAsync(bytes, sendCts.Token).ConfigureAwait(false);
            await _stream.FlushAsync(sendCts.Token).ConfigureAwait(false);
            return true;
        }
        catch
        {
            _broken = true;
            try { _stream.Dispose(); } catch { }
            return false;
        }
        finally
        {
            if (locked)
            {
                try { _writeLock.Release(); } catch { }
            }
        }
    }

    public void Dispose()
    {
        _broken = true;
        try { _stream.Dispose(); } catch { }
        try { _onDispose?.Invoke(); } catch { }
        try { _writeLock.Dispose(); } catch { }
    }
}

/// <summary>
/// Accepts framed BMIC v1 TCP connections (primarily USB ADB reverse on 127.0.0.1:48821)
/// and automatically runs `adb reverse tcp:48821 tcp:48821` whenever an Android device is attached.
/// </summary>
public sealed class TcpAudioServer : IDisposable
{
    private TcpListener? _listener;
    private CancellationTokenSource? _cts;
    private readonly ConcurrentDictionary<string, StreamPeerSession> _sessions = new();
    private readonly HashSet<string> _reversedSerials = new();

    public int Port { get; private set; }
    public bool IsRunning { get; private set; }
    public bool EnableAutoAdbReverse { get; set; } = true;
    public int[] ExtraAdbReversePorts { get; set; } = Array.Empty<int>();

    public event Action<BmicPacket, StreamPeerSession>? PacketReceived;
    public event Action<StreamPeerSession>? PeerDisconnected;

    public void Start(int port = ProtocolConstants.DefaultTcpPort)
    {
        Stop();
        Port = port;
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;

        _listener = new TcpListener(IPAddress.Any, port);
        _listener.Start();
        IsRunning = true;

        _ = Task.Run(() => AcceptLoop(ct), ct);
        _ = Task.Run(() => AdbReverseWatcherLoop(ct), ct);
    }

    private async Task AcceptLoop(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested && _listener != null)
        {
            try
            {
                var client = await _listener.AcceptTcpClientAsync(ct).ConfigureAwait(false);
                client.NoDelay = true;
                client.ReceiveBufferSize = 512 * 1024;
                client.SendBufferSize = 512 * 1024;
                try
                {
                    // 15s idle + 3s*4 retries = 27s (> 22s UDP peer expiry) so brief Android Wi-Fi
                    // DTIM naps never prematurely tear down DATA (48821) or FILE (48823) lanes.
                    client.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.KeepAlive, true);
                    client.Client.SetSocketOption(SocketOptionLevel.Tcp, SocketOptionName.TcpKeepAliveTime, 15);
                    client.Client.SetSocketOption(SocketOptionLevel.Tcp, SocketOptionName.TcpKeepAliveInterval, 3);
                    client.Client.SetSocketOption(SocketOptionLevel.Tcp, SocketOptionName.TcpKeepAliveRetryCount, 4);
                }
                catch { }

                var ep = client.Client.RemoteEndPoint as IPEndPoint;
                bool isLoopback = ep != null && IPAddress.IsLoopback(ep.Address);
                var kind = isLoopback ? TransportKind.Usb :
                    (ep != null && NetworkInfoHelper.IsTailscaleIp(ep.Address) ? TransportKind.Tailscale : TransportKind.Lan);
                string key = $"tcp:{Guid.NewGuid():N}";
                var session = new StreamPeerSession(key, kind, ep?.ToString() ?? "usb", client.GetStream(), () =>
                {
                    try { client.Close(); client.Dispose(); } catch { }
                });
                _sessions[key] = session;

                _ = Task.Run(() => ClientReadLoop(session, client.GetStream(), ct), ct);
            }
            catch (OperationCanceledException) { break; }
            catch (ObjectDisposedException) { break; }
            catch { }
        }
    }

    private async Task ClientReadLoop(StreamPeerSession session, NetworkStream stream, CancellationToken ct)
    {
        try
        {
            while (!ct.IsCancellationRequested)
            {
                var pkt = await BmicPacket.ReadFromStreamAsync(stream, ct).ConfigureAwait(false);
                if (pkt == null) break;
                PacketReceived?.Invoke(pkt, session);
            }
        }
        catch { }
        finally
        {
            _sessions.TryRemove(session.SessionKey, out _);
            PeerDisconnected?.Invoke(session);
            session.Dispose();
        }
    }

    private async Task AdbReverseWatcherLoop(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            try
            {
                if (EnableAutoAdbReverse)
                    EnsureAdbReverseForConnectedDevices(Port);
            }
            catch { }

            try { await Task.Delay(3500, ct).ConfigureAwait(false); }
            catch (OperationCanceledException) { break; }
        }
    }

    private void EnsureAdbReverseForConnectedDevices(int port)
    {
        string output = RunAdb("devices");
        if (string.IsNullOrWhiteSpace(output)) return;

        var currentSerials = new HashSet<string>();
        foreach (var rawLine in output.Split('\n'))
        {
            string line = rawLine.Trim();
            if (line.Length == 0 || line.StartsWith("List of devices", StringComparison.OrdinalIgnoreCase)) continue;
            var parts = line.Split('\t', StringSplitOptions.RemoveEmptyEntries);
            if (parts.Length >= 2 && parts[1].Trim() == "device")
            {
                string serial = parts[0].Trim();
                currentSerials.Add(serial);
                // Only auto-reverse physical USB devices (skip wireless IP:5555 so Wi-Fi stays on UDP!)
                bool isWirelessAdb = serial.Contains(':') && IPAddress.TryParse(serial.Split(':')[0], out _);
                if (!isWirelessAdb && !_reversedSerials.Contains(serial))
                {
                    RunAdb($"-s {serial} reverse tcp:{port} tcp:{port}");
                    foreach (int extra in ExtraAdbReversePorts)
                    {
                        if (extra > 0 && extra != port)
                            RunAdb($"-s {serial} reverse tcp:{extra} tcp:{extra}");
                    }
                    _reversedSerials.Add(serial);
                }
            }
        }

        _reversedSerials.RemoveWhere(s => !currentSerials.Contains(s));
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
            if (p != null && p.WaitForExit(2000))
                return p.StandardOutput.ReadToEnd();
        }
        catch { }
        return "";
    }

    public void Stop()
    {
        IsRunning = false;
        try { _cts?.Cancel(); } catch { }
        try { _listener?.Stop(); } catch { }
        foreach (var s in _sessions.Values) s.Dispose();
        _sessions.Clear();
        _reversedSerials.Clear();
        _listener = null;
        _cts?.Dispose();
        _cts = null;
    }

    public void Dispose() => Stop();
}
