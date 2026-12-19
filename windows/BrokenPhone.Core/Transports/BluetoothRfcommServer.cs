using System.Collections.Concurrent;
using BrokenPhone.Core.Protocol;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Rfcomm;
using Windows.Networking.Sockets;
using Windows.Storage.Streams;

namespace BrokenPhone.Core.Transports;

/// <summary>
/// WinRT Bluetooth Classic RFCOMM (SPP-style) server using BrokenPhone's custom Service UUID.
/// Lets the Android phone stream Opus audio directly to the laptop even when the phone has
/// ZERO internet and ZERO Wi-Fi, without touching the laptop's room Wi-Fi connection.
/// </summary>
public sealed class BluetoothRfcommServer : IDisposable
{
    private RfcommServiceProvider? _provider;
    private StreamSocketListener? _listener;
    private readonly ConcurrentDictionary<string, StreamPeerSession> _sessions = new();
    private CancellationTokenSource? _cts;

    public bool IsRunning { get; private set; }
    public string StatusMessage { get; private set; } = "Stopped";

    public event Action<BmicPacket, StreamPeerSession>? PacketReceived;
    public event Action<StreamPeerSession>? PeerDisconnected;

    public async Task<bool> StartAsync()
    {
        Stop();
        try
        {
            _cts = new CancellationTokenSource();
            var adapter = await BluetoothAdapter.GetDefaultAsync();
            if (adapter == null || !adapter.IsClassicSupported)
            {
                StatusMessage = "No Classic Bluetooth adapter found";
                return false;
            }

            _provider = await RfcommServiceProvider.CreateAsync(
                RfcommServiceId.FromUuid(ProtocolConstants.RfcommServiceUuid));

            _listener = new StreamSocketListener();
            _listener.ConnectionReceived += OnConnectionReceived;

            await _listener.BindServiceNameAsync(
                _provider.ServiceId.AsString(),
                SocketProtectionLevel.BluetoothEncryptionAllowNullAuthentication);

            // Add SDP service name attribute (0x0100) so Android discovers it cleanly
            using (var writer = new DataWriter())
            {
                writer.WriteByte(0x25); // UTF-8 string descriptor
                const string svcName = "BrokenPhone Audio";
                writer.WriteByte((byte)svcName.Length);
                writer.UnicodeEncoding = UnicodeEncoding.Utf8;
                writer.WriteString(svcName);
                _provider.SdpRawAttributes[0x0100] = writer.DetachBuffer();
            }

            _provider.StartAdvertising(_listener, false);
            IsRunning = true;
            StatusMessage = "Listening (RFCOMM)";
            return true;
        }
        catch (Exception ex)
        {
            StatusMessage = $"BT RFCOMM unavailable: {ex.Message}";
            Stop();
            return false;
        }
    }

    private void OnConnectionReceived(StreamSocketListener sender, StreamSocketListenerConnectionReceivedEventArgs args)
    {
        var socket = args.Socket;
        string remoteLabel = socket.Information.RemoteHostName?.DisplayName ?? "Bluetooth Phone";
        string key = $"bt:{Guid.NewGuid():N}";
        var netStream = new BidirectionalWinRtStream(socket);
        var session = new StreamPeerSession(key, TransportKind.Bluetooth, remoteLabel, netStream, () =>
        {
            try { socket.Dispose(); } catch { }
        });
        _sessions[key] = session;

        var ct = _cts?.Token ?? CancellationToken.None;
        _ = Task.Run(() => ReadLoopAsync(session, netStream, ct), ct);
    }

    private async Task ReadLoopAsync(StreamPeerSession session, Stream stream, CancellationToken ct)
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

    public void Stop()
    {
        IsRunning = false;
        try { _cts?.Cancel(); } catch { }
        try { _provider?.StopAdvertising(); } catch { }
        try
        {
            if (_listener != null)
            {
                _listener.ConnectionReceived -= OnConnectionReceived;
                _listener.Dispose();
            }
        }
        catch { }
        foreach (var s in _sessions.Values) s.Dispose();
        _sessions.Clear();
        _provider = null;
        _listener = null;
        _cts?.Dispose();
        _cts = null;
        if (!StatusMessage.StartsWith("BT RFCOMM unavailable", StringComparison.Ordinal))
            StatusMessage = "Stopped";
    }

    public void Dispose() => Stop();

    /// <summary>Wraps WinRT StreamSocket InputStream + OutputStream into a standard .NET Stream.</summary>
    private sealed class BidirectionalWinRtStream : Stream
    {
        private readonly Stream _inStream;
        private readonly Stream _outStream;

        public BidirectionalWinRtStream(StreamSocket socket)
        {
            _inStream = socket.InputStream.AsStreamForRead();
            _outStream = socket.OutputStream.AsStreamForWrite();
        }

        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => true;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
        public override void Flush() => _outStream.Flush();
        public override Task FlushAsync(CancellationToken ct) => _outStream.FlushAsync(ct);
        public override int Read(byte[] buffer, int offset, int count) => _inStream.Read(buffer, offset, count);
        public override Task<int> ReadAsync(byte[] buffer, int offset, int count, CancellationToken ct) => _inStream.ReadAsync(buffer, offset, count, ct);
        public override ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken ct = default) => _inStream.ReadAsync(buffer, ct);
        public override void Write(byte[] buffer, int offset, int count) => _outStream.Write(buffer, offset, count);
        public override Task WriteAsync(byte[] buffer, int offset, int count, CancellationToken ct) => _outStream.WriteAsync(buffer, offset, count, ct);
        public override ValueTask WriteAsync(ReadOnlyMemory<byte> buffer, CancellationToken ct = default) => _outStream.WriteAsync(buffer, ct);
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();

        protected override void Dispose(bool disposing)
        {
            if (disposing)
            {
                try { _inStream.Dispose(); } catch { }
                try { _outStream.Dispose(); } catch { }
            }
            base.Dispose(disposing);
        }
    }
}
