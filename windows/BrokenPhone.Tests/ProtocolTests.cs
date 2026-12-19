using System.Buffers.Binary;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;
using Xunit;

namespace BrokenPhone.Tests;

public class ProtocolTests
{
    [Fact]
    public void Packet_SerializeAndParse_RoundTripAllFields()
    {
        var hello = new HelloPayload
        {
            DeviceId = "oneplus15-abc",
            DeviceName = "OnePlus 15",
            Transport = "LAN",
            Codec = "OPUS",
            SampleRate = 48000,
            Channels = 1,
            FrameMs = 20,
            RemoteMode = true
        };

        var pkt = BmicPacket.CreateJson(PacketType.Hello, hello, seq: 65535, flags: PacketFlags.Fec | PacketFlags.Remote);
        byte[] raw = pkt.Serialize();

        Assert.True(BmicPacket.TryParse(raw, out var parsed));
        Assert.NotNull(parsed);
        Assert.Equal(PacketType.Hello, parsed!.Type);
        Assert.Equal(PacketFlags.Fec | PacketFlags.Remote, parsed.Flags);
        Assert.Equal((ushort)65535, parsed.Seq);

        var decoded = parsed.DeserializeJson<HelloPayload>();
        Assert.NotNull(decoded);
        Assert.Equal("oneplus15-abc", decoded!.DeviceId);
        Assert.Equal("OnePlus 15", decoded.DeviceName);
        Assert.True(decoded.RemoteMode);
    }

    [Fact]
    public async Task Packet_ReadFromStream_HandlesFragmentedStream()
    {
        var p1 = BmicPacket.CreatePing(123456789L, seq: 1);
        var p2 = BmicPacket.CreateJson(PacketType.CmdCapture, new CmdCapturePayload { Capture = true, Role = "ACTIVE", Reason = "Discord" }, seq: 2);

        byte[] combined = p1.Serialize().Concat(p2.Serialize()).ToArray();
        using var trickling = new OneByteAtATimeStream(combined);

        var r1 = await BmicPacket.ReadFromStreamAsync(trickling, CancellationToken.None);
        var r2 = await BmicPacket.ReadFromStreamAsync(trickling, CancellationToken.None);
        var r3 = await BmicPacket.ReadFromStreamAsync(trickling, CancellationToken.None);

        Assert.NotNull(r1);
        Assert.Equal(PacketType.Ping, r1!.Type);
        Assert.Equal(123456789L, BinaryPrimitives.ReadInt64LittleEndian(r1.Payload));

        Assert.NotNull(r2);
        Assert.Equal(PacketType.CmdCapture, r2!.Type);
        var cmd = r2.DeserializeJson<CmdCapturePayload>();
        Assert.NotNull(cmd);
        Assert.True(cmd!.Capture);
        Assert.Equal("Discord", cmd.Reason);

        Assert.Null(r3);
    }

    [Fact]
    public void Packet_RejectsCorruptMagicVersionAndOversized()
    {
        var valid = BmicPacket.CreatePing(42).Serialize();

        var badMagic = (byte[])valid.Clone();
        badMagic[0] = 0x00;
        Assert.False(BmicPacket.TryParse(badMagic, out _));

        var badVer = (byte[])valid.Clone();
        badVer[2] = 99;
        Assert.False(BmicPacket.TryParse(badVer, out _));

        var oversized = (byte[])valid.Clone();
        BinaryPrimitives.WriteUInt32LittleEndian(oversized.AsSpan(12, 4), ProtocolConstants.MaxPayloadSize + 10);
        Assert.False(BmicPacket.TryParse(oversized, out _));

        Assert.False(BmicPacket.TryParse(valid.AsSpan(0, 10), out _));
    }

    [Fact]
    public void BleBeacon_EncodesIpPortAndFlagsCorrectly()
    {
        byte[] payload = BleBeaconPublisher.BuildPayload("pc-test-123", "192.168.10.30", 48820, pcEnabled: true, micNeeded: true, hasTailscale: true);
        Assert.Equal(15, payload.Length);
        Assert.Equal((byte)'B', payload[0]);
        Assert.Equal((byte)'P', payload[1]);
        Assert.Equal((byte)'H', payload[2]);
        Assert.Equal((byte)'N', payload[3]);
        Assert.Equal(1, payload[4]);
        Assert.Equal(0x07, payload[5]);
        Assert.Equal(192, payload[6]);
        Assert.Equal(168, payload[7]);
        Assert.Equal(10, payload[8]);
        Assert.Equal(30, payload[9]);
        Assert.Equal((ushort)48820, BinaryPrimitives.ReadUInt16LittleEndian(payload.AsSpan(10, 2)));
    }

    private sealed class OneByteAtATimeStream : Stream
    {
        private readonly byte[] _data;
        private int _pos;
        public OneByteAtATimeStream(byte[] data) => _data = data;
        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => false;
        public override long Length => _data.Length;
        public override long Position { get => _pos; set => throw new NotSupportedException(); }
        public override void Flush() { }
        public override int Read(byte[] buffer, int offset, int count)
        {
            if (_pos >= _data.Length || count <= 0) return 0;
            buffer[offset] = _data[_pos++];
            return 1;
        }
        public override ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken ct = default)
        {
            if (_pos >= _data.Length || buffer.Length == 0) return ValueTask.FromResult(0);
            buffer.Span[0] = _data[_pos++];
            return ValueTask.FromResult(1);
        }
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
    }
}
