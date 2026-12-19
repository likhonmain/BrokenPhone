using System.Buffers.Binary;
using System.Diagnostics;
using BrokenPhone.Core.Protocol;
using Concentus;

namespace BrokenPhone.Core.Audio;

/// <summary>
/// Receives Opus or PCM16 audio frames from any transport, buffers them through an adaptive
/// sequence-ordered jitter buffer with Opus FEC/PLC loss concealment, applies DSP, updates the
/// level meter, and emits ready-to-render 48 kHz mono float frames.
/// </summary>
public sealed class AudioPipeline : IDisposable
{
    private readonly object _lock = new();
    private readonly IOpusDecoder _decoder;
    private readonly Dictionary<ushort, BmicPacket> _jitterMap = new();
    private readonly short[] _decodePcm = new short[ProtocolConstants.FrameSamples * 2];
    private readonly float[] _floatFrame = new float[ProtocolConstants.FrameSamples];

    private bool _hasExpectedSeq;
    private ushort _expectedSeq;
    private int _targetDepthFrames = 2; // 40ms default; dynamically adapts 1..6
    private int _consecutiveMissing;
    private bool _primed;

    // Measured stats (RFC 3550 interarrival jitter + decode time + packet loss)
    private long _lastArrivalTicks;
    private uint _lastSenderTsMs;
    private double _jitterMs;
    private double _avgDecodeMs;
    private long _packetsReceived;
    private long _packetsLost;

    public DspProcessor Dsp { get; } = new(ProtocolConstants.SampleRate);
    public LevelMeter Meter { get; } = new();
    public bool Muted { get; set; }

    public event Action<float[]>? FrameDecoded;

    public AudioPipeline()
    {
        _decoder = OpusCodecFactory.CreateDecoder(ProtocolConstants.SampleRate, ProtocolConstants.Channels);
    }

    public void Reset()
    {
        lock (_lock)
        {
            _jitterMap.Clear();
            _hasExpectedSeq = false;
            _expectedSeq = 0;
            _primed = false;
            _consecutiveMissing = 0;
            _lastArrivalTicks = 0;
            _lastSenderTsMs = 0;
            _jitterMs = 0;
            _packetsReceived = 0;
            _packetsLost = 0;
            _decoder.ResetState();
            Dsp.Reset();
        }
        Meter.DecayToSilence();
    }

    public void SetTransportHint(TransportKind transport)
    {
        lock (_lock)
        {
            _targetDepthFrames = transport switch
            {
                TransportKind.Usb => 1,
                TransportKind.Lan => 2,
                TransportKind.Tailscale => 3,
                TransportKind.Bluetooth => 4,
                _ => 2
            };
        }
    }

    public void EnqueueAudioPacket(BmicPacket packet)
    {
        long nowTicks = Stopwatch.GetTimestamp();

        lock (_lock)
        {
            _packetsReceived++;

            // RFC 3550 interarrival jitter estimator (measured in ms)
            if (_lastArrivalTicks != 0)
            {
                double arrivalDeltaMs = (nowTicks - _lastArrivalTicks) * 1000.0 / Stopwatch.Frequency;
                double senderDeltaMs = unchecked((int)(packet.TimestampMs - _lastSenderTsMs));
                if (Math.Abs(senderDeltaMs) < 500)
                {
                    double d = Math.Abs(arrivalDeltaMs - senderDeltaMs);
                    _jitterMs += (d - _jitterMs) / 16.0;
                }
            }
            _lastArrivalTicks = nowTicks;
            _lastSenderTsMs = packet.TimestampMs;

            if (!_hasExpectedSeq)
            {
                _expectedSeq = packet.Seq;
                _hasExpectedSeq = true;
                _primed = false;
            }

            // Detect large jump / reconnect reset (> 50 packets away)
            short diff = unchecked((short)(packet.Seq - _expectedSeq));
            if (diff < -25 || diff > 100)
            {
                _jitterMap.Clear();
                _expectedSeq = packet.Seq;
                _primed = false;
            }
            else if (diff < 0)
            {
                // Too late; already played past this seq
                return;
            }

            _jitterMap[packet.Seq] = packet;

            // Cap buffer strictly to prevent unbounded latency buildup (max 10 frames = 200ms)
            const int maxFrames = 10;
            while (_jitterMap.Count > maxFrames)
            {
                _jitterMap.Remove(_expectedSeq);
                _expectedSeq++;
            }

            // Adapt target depth gently to real measured jitter
            int desired = Math.Clamp((int)Math.Ceiling(_jitterMs / ProtocolConstants.FrameMs) + 1, 1, 6);
            if (desired > _targetDepthFrames) _targetDepthFrames = desired;

            if (!_primed && _jitterMap.Count >= _targetDepthFrames)
                _primed = true;
        }
    }

    /// <summary>
    /// Pops and decodes the next 20 ms frame (960 samples). Returns null if jitter buffer is not primed yet.
    /// Called every 20 ms by the audio pump (or immediately in tests).
    /// </summary>
    public float[]? PullNextFrame()
    {
        BmicPacket? current = null;
        BmicPacket? nextForFec = null;
        bool usePlc = false;

        lock (_lock)
        {
            if (!_hasExpectedSeq || !_primed)
                return null;

            if (_jitterMap.Remove(_expectedSeq, out current))
            {
                _expectedSeq++;
                _consecutiveMissing = 0;
            }
            else if (_jitterMap.Count > 0)
            {
                // Missing expected seq, check if next seq is available for Opus FEC
                ushort nextSeq = unchecked((ushort)(_expectedSeq + 1));
                _jitterMap.TryGetValue(nextSeq, out nextForFec);
                _expectedSeq++;
                _packetsLost++;
                _consecutiveMissing++;
                usePlc = true;
            }
            else
            {
                _consecutiveMissing++;
                if (_consecutiveMissing > 4)
                {
                    // Stream paused/stopped; re-prime cleanly on next audio burst
                    _primed = false;
                    return null;
                }
                _packetsLost++;
                usePlc = true;
            }
        }

        long t0 = Stopwatch.GetTimestamp();
        int decodedSamples = ProtocolConstants.FrameSamples;

        if (current != null && (current.Flags.HasFlag(PacketFlags.Muted) || current.Flags.HasFlag(PacketFlags.Yielded)))
        {
            Array.Clear(_floatFrame, 0, ProtocolConstants.FrameSamples);
        }
        else if (current != null && current.Type == PacketType.AudioPcm)
        {
            int count = Math.Min(ProtocolConstants.FrameSamples, current.Payload.Length / 2);
            for (int i = 0; i < count; i++)
            {
                short s = BinaryPrimitives.ReadInt16LittleEndian(current.Payload.AsSpan(i * 2, 2));
                _floatFrame[i] = s / 32768f;
            }
            if (count < ProtocolConstants.FrameSamples)
                Array.Clear(_floatFrame, count, ProtocolConstants.FrameSamples - count);
        }
        else
        {
            // Opus decode (normal, FEC, or PLC)
            try
            {
                int n;
                if (current != null)
                {
                    n = _decoder.Decode(current.Payload.AsSpan(), _decodePcm.AsSpan(), ProtocolConstants.FrameSamples, false);
                }
                else if (usePlc && nextForFec != null && nextForFec.Type == PacketType.AudioOpus)
                {
                    // Recover lost frame using next packet's in-band FEC
                    n = _decoder.Decode(nextForFec.Payload.AsSpan(), _decodePcm.AsSpan(), ProtocolConstants.FrameSamples, true);
                }
                else
                {
                    // Opus Packet Loss Concealment (empty span)
                    n = _decoder.Decode(ReadOnlySpan<byte>.Empty, _decodePcm.AsSpan(), ProtocolConstants.FrameSamples, false);
                }
                decodedSamples = Math.Clamp(n, 0, ProtocolConstants.FrameSamples);
                for (int i = 0; i < decodedSamples; i++)
                    _floatFrame[i] = _decodePcm[i] / 32768f;
                if (decodedSamples < ProtocolConstants.FrameSamples)
                    Array.Clear(_floatFrame, decodedSamples, ProtocolConstants.FrameSamples - decodedSamples);
            }
            catch
            {
                Array.Clear(_floatFrame, 0, ProtocolConstants.FrameSamples);
            }
        }

        if (Muted)
        {
            Array.Clear(_floatFrame, 0, ProtocolConstants.FrameSamples);
            Meter.DecayToSilence();
        }
        else
        {
            Dsp.ProcessInPlace(_floatFrame.AsSpan(0, ProtocolConstants.FrameSamples));
            Meter.Update(_floatFrame.AsSpan(0, ProtocolConstants.FrameSamples));
        }

        double decMs = (Stopwatch.GetTimestamp() - t0) * 1000.0 / Stopwatch.Frequency;
        lock (_lock)
        {
            _avgDecodeMs = _avgDecodeMs == 0 ? decMs : _avgDecodeMs * 0.9 + decMs * 0.1;
        }

        var output = new float[ProtocolConstants.FrameSamples];
        Array.Copy(_floatFrame, output, ProtocolConstants.FrameSamples);
        FrameDecoded?.Invoke(output);
        return output;
    }

    public (double JitterMs, double DecodeMs, double PacketLossPct, long Received, long Lost, int BufferedFrames) GetStats()
    {
        lock (_lock)
        {
            long total = _packetsReceived + _packetsLost;
            double lossPct = total > 0 ? (_packetsLost * 100.0 / total) : 0.0;
            return (_jitterMs, _avgDecodeMs, lossPct, _packetsReceived, _packetsLost, _jitterMap.Count);
        }
    }

    public void Dispose()
    {
        Dsp.Dispose();
    }
}
