using System.Diagnostics;
using BrokenPhone.Core.Audio;
using BrokenPhone.Core.Protocol;
using Xunit;
using Xunit.Abstractions;

namespace BrokenPhone.Tests;

public class DspProcessorTests
{
    private readonly ITestOutputHelper _out;
    public DspProcessorTests(ITestOutputHelper output) => _out = output;

    [Fact]
    public void RawDefaultMode_IsBitTransparentAndZeroArtifact()
    {
        using var dsp = new DspProcessor(48000);
        Assert.False(dsp.EnableHighPass);
        Assert.False(dsp.EnableNoiseSuppression);
        Assert.False(dsp.EnableNoiseGate);
        Assert.Equal(1.0f, dsp.Gain);

        float[] orig = new float[ProtocolConstants.FrameSamples];
        float[] proc = new float[ProtocolConstants.FrameSamples];
        for (int i = 0; i < orig.Length; i++)
        {
            orig[i] = (float)(0.45 * Math.Sin(2 * Math.PI * 440.0 * i / 48000.0));
            proc[i] = orig[i];
        }

        dsp.ProcessInPlace(proc);

        for (int i = 0; i < orig.Length; i++)
            Assert.Equal(orig[i], proc[i]);
    }

    [Fact]
    public void HighPassFilter_Attenuates30HzRumble_Passes1kHzVoice()
    {
        using var dsp = new DspProcessor(48000)
        {
            EnableHighPass = true,
            EnableNoiseSuppression = false,
            EnableNoiseGate = false,
            Gain = 1.0f
        };

        float lowRms = MeasureToneAfterDsp(dsp, 30.0, 0.5f);
        dsp.Reset();
        float voiceRms = MeasureToneAfterDsp(dsp, 1000.0, 0.5f);

        _out.WriteLine($"HPF 30Hz RMS={lowRms:F4}, 1000Hz RMS={voiceRms:F4}");
        Assert.True(lowRms < voiceRms * 0.25f, $"Expected 30Hz rumble attenuated (low={lowRms}, voice={voiceRms})");
        Assert.True(voiceRms > 0.30f, $"Expected 1kHz voice clean (voice={voiceRms})");
    }

    [Fact]
    public void SmoothNoiseGate_SuppressesQuietFloor_PassesSpeechCleanly()
    {
        using var dsp = new DspProcessor(48000)
        {
            EnableHighPass = false,
            EnableNoiseSuppression = false,
            EnableNoiseGate = true,
            NoiseGateThresholdDb = -40f,
            Gain = 1.0f
        };

        float[] quiet = new float[ProtocolConstants.FrameSamples];
        float[] loud = new float[ProtocolConstants.FrameSamples];

        // Feed quiet frames (-60 dB) so gate closes smoothly
        for (int f = 0; f < 10; f++)
        {
            for (int i = 0; i < quiet.Length; i++) quiet[i] = 0.001f * (i % 2 == 0 ? 1 : -1);
            dsp.ProcessInPlace(quiet);
        }
        float quietOutRms = MathF.Sqrt(quiet.Sum(v => v * v) / quiet.Length);

        // Feed speech-level frame (-12 dB) so gate opens smoothly
        for (int f = 0; f < 5; f++)
        {
            for (int i = 0; i < loud.Length; i++) loud[i] = (float)(0.25 * Math.Sin(2 * Math.PI * 440.0 * i / 48000.0));
            dsp.ProcessInPlace(loud);
        }
        float loudOutRms = MathF.Sqrt(loud.Sum(v => v * v) / loud.Length);

        _out.WriteLine($"NoiseGate quietOutRMS={quietOutRms:F6}, loudOutRMS={loudOutRms:F4}");
        Assert.True(quietOutRms < 0.0002f, $"Expected quiet floor gated, got {quietOutRms}");
        Assert.True(loudOutRms > 0.16f, $"Expected speech to pass cleanly, got {loudOutRms}");
    }

    [Fact]
    public void SoftLimiter_PreventsDigitalClippingUnderHighGain()
    {
        using var dsp = new DspProcessor(48000)
        {
            EnableHighPass = false,
            EnableNoiseSuppression = false,
            EnableNoiseGate = false,
            Gain = 4.0f
        };

        float[] frame = new float[ProtocolConstants.FrameSamples];
        for (int i = 0; i < frame.Length; i++)
            frame[i] = (float)(0.8 * Math.Sin(2 * Math.PI * 440.0 * i / 48000.0));

        dsp.ProcessInPlace(frame);

        float maxAbs = frame.Max(MathF.Abs);
        Assert.True(maxAbs <= 1.0f, $"Limiter allowed clipping: {maxAbs}");
        Assert.True(maxAbs > 0.85f, $"Expected strong signal near soft knee, got {maxAbs}");
        Assert.DoesNotContain(frame, f => float.IsNaN(f) || float.IsInfinity(f));
    }

    [Fact]
    public void GainScaling_AppliesAccuratelyAcrossSliderRange()
    {
        using var dsp = new DspProcessor(48000);
        float baseRms = MeasureToneAfterDsp(dsp, 1000.0, 0.1f);

        dsp.Gain = 0.5f;
        float halfRms = MeasureToneAfterDsp(dsp, 1000.0, 0.1f);

        dsp.Gain = 2.0f;
        float doubleRms = MeasureToneAfterDsp(dsp, 1000.0, 0.1f);

        dsp.Gain = 3.0f;
        float tripleRms = MeasureToneAfterDsp(dsp, 1000.0, 0.1f);

        Assert.InRange(halfRms / baseRms, 0.49f, 0.51f);
        Assert.InRange(doubleRms / baseRms, 1.98f, 2.02f);
        Assert.InRange(tripleRms / baseRms, 2.97f, 3.03f);
    }

    private static float MeasureToneAfterDsp(DspProcessor dsp, double freqHz, float amp)
    {
        float[] frame = new float[ProtocolConstants.FrameSamples];
        double phase = 0;
        double inc = 2.0 * Math.PI * freqHz / 48000.0;
        double sumSq = 0;
        int measured = 0;

        for (int f = 0; f < 15; f++)
        {
            for (int i = 0; i < frame.Length; i++)
            {
                frame[i] = (float)(amp * Math.Sin(phase));
                phase += inc;
            }
            dsp.ProcessInPlace(frame);
            if (f >= 5)
            {
                foreach (var s in frame) { sumSq += s * s; measured++; }
            }
        }
        return (float)Math.Sqrt(sumSq / measured);
    }
}
