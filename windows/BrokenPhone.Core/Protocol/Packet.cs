using System.Buffers.Binary;
using System.Text;
using System.Text.Json;

namespace BrokenPhone.Core.Protocol;

public sealed class BmicPacket
{
    public PacketType Type { get; init; }
    public PacketFlags Flags { get; init; }
    public ushort Seq { get; init; }
    public uint TimestampMs { get; init; }
    public byte[] Payload { get; init; } = Array.Empty<byte>();

    public byte[] Serialize()
    {
        if (Payload.Length > ProtocolConstants.MaxPayloadSize)
            throw new ArgumentOutOfRangeException(nameof(Payload), "Payload exceeds max frame size.");

        var buf = new byte[ProtocolConstants.HeaderSize + Payload.Length];
        buf[0] = ProtocolConstants.Magic0;
        buf[1] = ProtocolConstants.Magic1;
        buf[2] = ProtocolConstants.Version;
        buf[3] = (byte)Type;
        BinaryPrimitives.WriteUInt16LittleEndian(buf.AsSpan(4, 2), (ushort)Flags);
        BinaryPrimitives.WriteUInt16LittleEndian(buf.AsSpan(6, 2), Seq);
        BinaryPrimitives.WriteUInt32LittleEndian(buf.AsSpan(8, 4), TimestampMs);
        BinaryPrimitives.WriteUInt32LittleEndian(buf.AsSpan(12, 4), (uint)Payload.Length);
        if (Payload.Length > 0)
            Buffer.BlockCopy(Payload, 0, buf, ProtocolConstants.HeaderSize, Payload.Length);
        return buf;
    }

    public static bool TryParse(ReadOnlySpan<byte> data, out BmicPacket? packet)
    {
        packet = null;
        if (data.Length < ProtocolConstants.HeaderSize)
            return false;
        if (data[0] != ProtocolConstants.Magic0 || data[1] != ProtocolConstants.Magic1)
            return false;
        if (data[2] != ProtocolConstants.Version)
            return false;

        var type = (PacketType)data[3];
        var flags = (PacketFlags)BinaryPrimitives.ReadUInt16LittleEndian(data.Slice(4, 2));
        var seq = BinaryPrimitives.ReadUInt16LittleEndian(data.Slice(6, 2));
        var ts = BinaryPrimitives.ReadUInt32LittleEndian(data.Slice(8, 4));
        var len = BinaryPrimitives.ReadUInt32LittleEndian(data.Slice(12, 4));

        if (len > ProtocolConstants.MaxPayloadSize)
            return false;
        if (data.Length < ProtocolConstants.HeaderSize + (int)len)
            return false;

        var payload = len == 0
            ? Array.Empty<byte>()
            : data.Slice(ProtocolConstants.HeaderSize, (int)len).ToArray();

        packet = new BmicPacket
        {
            Type = type,
            Flags = flags,
            Seq = seq,
            TimestampMs = ts,
            Payload = payload
        };
        return true;
    }

    public static async Task<BmicPacket?> ReadFromStreamAsync(Stream stream, CancellationToken ct)
    {
        var header = new byte[ProtocolConstants.HeaderSize];
        if (!await ReadExactAsync(stream, header, ct).ConfigureAwait(false))
            return null;

        if (header[0] != ProtocolConstants.Magic0 || header[1] != ProtocolConstants.Magic1 || header[2] != ProtocolConstants.Version)
            return null;

        var len = BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(12, 4));
        if (len > ProtocolConstants.MaxPayloadSize)
            return null;

        var payload = len == 0 ? Array.Empty<byte>() : new byte[len];
        if (len > 0 && !await ReadExactAsync(stream, payload, ct).ConfigureAwait(false))
            return null;

        return new BmicPacket
        {
            Type = (PacketType)header[3],
            Flags = (PacketFlags)BinaryPrimitives.ReadUInt16LittleEndian(header.AsSpan(4, 2)),
            Seq = BinaryPrimitives.ReadUInt16LittleEndian(header.AsSpan(6, 2)),
            TimestampMs = BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(8, 4)),
            Payload = payload
        };
    }

    private static async Task<bool> ReadExactAsync(Stream stream, byte[] buffer, CancellationToken ct)
    {
        int offset = 0;
        while (offset < buffer.Length)
        {
            int n = await stream.ReadAsync(buffer.AsMemory(offset, buffer.Length - offset), ct).ConfigureAwait(false);
            if (n <= 0) return false;
            offset += n;
        }
        return true;
    }

    public static BmicPacket CreateJson<T>(PacketType type, T obj, ushort seq = 0, PacketFlags flags = PacketFlags.None)
    {
        var json = JsonSerializer.Serialize(obj);
        return new BmicPacket
        {
            Type = type,
            Flags = flags,
            Seq = seq,
            TimestampMs = (uint)(Environment.TickCount64 & 0xFFFFFFFF),
            Payload = Encoding.UTF8.GetBytes(json)
        };
    }

    public T? DeserializeJson<T>()
    {
        if (Payload.Length == 0) return default;
        try
        {
            return JsonSerializer.Deserialize<T>(Payload);
        }
        catch
        {
            return default;
        }
    }

    public static BmicPacket CreatePing(long highResTimestampUs, ushort seq = 0, PacketFlags flags = PacketFlags.None)
    {
        var payload = new byte[8];
        BinaryPrimitives.WriteInt64LittleEndian(payload, highResTimestampUs);
        return new BmicPacket
        {
            Type = PacketType.Ping,
            Flags = flags,
            Seq = seq,
            TimestampMs = (uint)(Environment.TickCount64 & 0xFFFFFFFF),
            Payload = payload
        };
    }

    public static BmicPacket CreatePong(byte[] pingPayload, ushort seq = 0) => new()
    {
        Type = PacketType.Pong,
        Seq = seq,
        TimestampMs = (uint)(Environment.TickCount64 & 0xFFFFFFFF),
        Payload = pingPayload
    };
}
