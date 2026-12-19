using System.Buffers.Binary;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using BrokenPhone.Core.Protocol;
using Windows.Devices.Bluetooth.Advertisement;
using Windows.Storage.Streams;

namespace BrokenPhone.Core.Transports;

/// <summary>
/// Advertises a tiny 15-byte BLE manufacturer beacon ("BPHN" + flags + LAN IPv4 + UDP port + PC hash)
/// so the Android phone's hardware-offloaded BLE ScanFilter wakes up with ~0% battery drain the
/// moment you walk into your room — even if your phone is offline or on mobile data.
/// </summary>
public sealed class BleBeaconPublisher : IDisposable
{
    private BluetoothLEAdvertisementPublisher? _publisher;
    private readonly object _lock = new();
    private byte[] _lastPayload = Array.Empty<byte>();

    public bool IsAdvertising { get; private set; }
    public string StatusMessage { get; private set; } = "Stopped";

    public bool StartOrUpdate(string pcId, string lanIpv4, ushort udpPort, bool pcEnabled, bool micNeeded, bool hasTailscale)
    {
        byte[] payload = BuildPayload(pcId, lanIpv4, udpPort, pcEnabled, micNeeded, hasTailscale);
        lock (_lock)
        {
            if (IsAdvertising && payload.AsSpan().SequenceEqual(_lastPayload))
                return true;

            StopInternal();
            try
            {
                var adv = new BluetoothLEAdvertisement();
                var mfg = new BluetoothLEManufacturerData { CompanyId = ProtocolConstants.BleCompanyId };
                using (var writer = new DataWriter())
                {
                    writer.WriteBytes(payload);
                    mfg.Data = writer.DetachBuffer();
                }
                adv.ManufacturerData.Add(mfg);

                _publisher = new BluetoothLEAdvertisementPublisher(adv);
                _publisher.StatusChanged += (_, args) =>
                {
                    IsAdvertising = args.Status == BluetoothLEAdvertisementPublisherStatus.Started;
                    StatusMessage = args.Error == Windows.Devices.Bluetooth.BluetoothError.Success
                        ? args.Status.ToString()
                        : $"{args.Status} ({args.Error})";
                };
                _publisher.Start();
                _lastPayload = payload;
                IsAdvertising = _publisher.Status == BluetoothLEAdvertisementPublisherStatus.Started;
                StatusMessage = _publisher.Status.ToString();
                return true;
            }
            catch (Exception ex)
            {
                IsAdvertising = false;
                StatusMessage = $"BLE Beacon unavailable: {ex.Message}";
                StopInternal();
                return false;
            }
        }
    }

    public static byte[] BuildPayload(string pcId, string lanIpv4, ushort udpPort, bool pcEnabled, bool micNeeded, bool hasTailscale)
    {
        var buf = new byte[15];
        buf[0] = (byte)'B';
        buf[1] = (byte)'P';
        buf[2] = (byte)'H';
        buf[3] = (byte)'N';
        buf[4] = ProtocolConstants.Version;

        byte flags = 0;
        if (pcEnabled) flags |= 0x01;
        if (micNeeded) flags |= 0x02;
        if (hasTailscale) flags |= 0x04;
        buf[5] = flags;

        if (IPAddress.TryParse(lanIpv4, out var ip) && ip.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork)
        {
            var octets = ip.GetAddressBytes();
            System.Buffer.BlockCopy(octets, 0, buf, 6, 4);
        }

        BinaryPrimitives.WriteUInt16LittleEndian(buf.AsSpan(10, 2), udpPort);

        byte[] hash = SHA256.HashData(Encoding.UTF8.GetBytes(pcId ?? ""));
        buf[12] = hash[0];
        buf[13] = hash[1];
        buf[14] = hash[2];

        return buf;
    }

    public void Stop()
    {
        lock (_lock) StopInternal();
    }

    private void StopInternal()
    {
        IsAdvertising = false;
        try { _publisher?.Stop(); } catch { }
        _publisher = null;
        _lastPayload = Array.Empty<byte>();
        if (!StatusMessage.StartsWith("BLE Beacon unavailable", StringComparison.Ordinal))
            StatusMessage = "Stopped";
    }

    public void Dispose() => Stop();
}
