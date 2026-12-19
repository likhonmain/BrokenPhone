using System.Diagnostics;
using BrokenPhone.Core.Audio;
using BrokenPhone.Core.Protocol;
using Concentus;
using Concentus.Enums;
using Xunit;
using Xunit.Abstractions;

namespace BrokenPhone.Tests;

public class AudioPipelineTests
{
    private readonly ITestOutputHelper _out;
    public AudioPipelineTests(ITestOutputHelper output) => _out = output;

    [Fact]
    public void OpusEndToEnd_ReordersOutOfOrderAndRecoversDroppedPackets()
    {
        using var pipeline = new AudioPipeline();
        pipeline.Dsp.EnableNoiseSuppression = false; // measure clean codec fidelity
        pipeline.Dsp.EnableHighPass = false;
        pipeline.SetTransportHint(TransportKind.Lan); // depth 2

        var encoder = OpusCodecFactory.CreateEncoder(ProtocolConstants.SampleRate, ProtocolConstants.Channels, OpusApplication.OPUS_APPLICATION_VOIP);
        encoder.Bitrate = 48000;
        encoder.UseInbandFEC = true;
        encoder.PacketLossPercent = 10;

        short[] pcm = new short[ProtocolConstants.FrameSamples];
        byte[] opusBuf = new byte[1276];
        double phase = 0;
        double inc = 2.0 * Math.PI * 440.0 / ProtocolConstants.SampleRate;

        var packets = new List<BmicPacket>();
        long encTicks = 0;
        for (int i = 0; i < 30; i++)
        {
            for (int s = 0; s < pcm.Length; s++)
            {
                pcm[s] = (short)(14000 * Math.Sin(phase));
                phase += inc;
            }
            long t0 = Stopwatch.GetTimestamp();
            int len = encoder.Encode(pcm, ProtocolConstants.FrameSamples, opusBuf, opusBuf.Length);
            encTicks += Stopwatch.GetTimestamp() - t0;

            packets.Add(new BmicPacket
            {
                Type = PacketType.AudioOpus,
                Flags = PacketFlags.Fec,
                Seq = unchecked((ushort)(65530 + i)), // tests uint16 wrap-around across 65535 -> 0!
                TimestampMs = (uint)(i * 20),
                Payload = opusBuf[..len]
            });
        }

        // Simulate out-of-order swap (10 <-> 11) and dropped packets (15 and 22)
        (packets[10], packets[11]) = (packets[11], packets[10]);

        int decodedFrames = 0;
        float maxRms = 0;
        for (int i = 0; i < packets.Count; i++)
        {
            if (i != 15 && i != 22)
                pipeline.EnqueueAudioPacket(packets[i]);

            var outFrame = pipeline.PullNextFrame();
            if (outFrame != null)
            {
                decodedFrames++;
                Assert.Equal(ProtocolConstants.FrameSamples, outFrame.Length);
                Assert.DoesNotContain(outFrame, v => float.IsNaN(v) || float.IsInfinity(v));
                float rms = MathF.Sqrt(outFrame.Sum(v => v * v) / outFrame.Length);
                if (rms > maxRms) maxRms = rms;
            }
        }

        var stats = pipeline.GetStats();
        double avgEncMs = (encTicks * 1000.0 / Stopwatch.Frequency) / 30.0;
        _out.WriteLine($"Opus 48kHz test: avgEncode={avgEncMs:F3}ms, avgDecode={stats.DecodeMs:F3}ms, decodedFrames={decodedFrames}, maxRMS={maxRms:F3}, lost={stats.Lost}");

        Assert.True(decodedFrames >= 25, $"Expected >=25 decoded frames, got {decodedFrames}");
        Assert.True(maxRms > 0.25f, $"Expected clear 440Hz tone after Opus decode, got RMS={maxRms:F4}");
        Assert.True(stats.Lost >= 2, $"Expected >=2 lost packets tracked, got {stats.Lost}");
    }

    [Fact]
    public void JitterBuffer_CapsUnboundedBacklog()
    {
        using var pipeline = new AudioPipeline();
        var dummy = new byte[ProtocolConstants.FrameSamples * 2];
        for (int i = 0; i < 60; i++)
        {
            pipeline.EnqueueAudioPacket(new BmicPacket
            {
                Type = PacketType.AudioPcm,
                Seq = (ushort)i,
                TimestampMs = (uint)(i * 20),
                Payload = dummy
            });
        }
        var stats = pipeline.GetStats();
        Assert.True(stats.BufferedFrames <= 10, $"Jitter buffer exceeded cap: {stats.BufferedFrames}");
    }

    [Fact]
    public void MutedAndYieldedFlags_OutputCleanSilence()
    {
        using var pipeline = new AudioPipeline();
        pipeline.Dsp.EnableNoiseSuppression = false;
        pipeline.SetTransportHint(TransportKind.Usb); // depth 1

        var loudPcm = new byte[ProtocolConstants.FrameSamples * 2];
        for (int i = 0; i < ProtocolConstants.FrameSamples; i++)
        {
            loudPcm[i * 2] = 0xFF;
            loudPcm[i * 2 + 1] = 0x3F;
        }

        pipeline.EnqueueAudioPacket(new BmicPacket { Type = PacketType.AudioPcm, Flags = PacketFlags.Yielded, Seq = 0, Payload = loudPcm });
        var frame = pipeline.PullNextFrame();
        Assert.NotNull(frame);
        Assert.All(frame!, s => Assert.Equal(0f, s));
    }
}
