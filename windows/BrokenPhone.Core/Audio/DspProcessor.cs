using System.Runtime.InteropServices;

namespace BrokenPhone.Core.Audio;

/// <summary>
/// Clean, transparent voice audio processor (all filters OFF by default = raw clean mic audio):
/// 1. Optional 80 Hz 2nd-order Butterworth High-Pass Filter (pure IIR, zero crackle)
/// 2. Optional Native rnnoise.dll (ONLY if user explicitly drops rnnoise.dll beside BrokenPhone.exe)
/// 3. Optional Smooth Noise Gate (envelope follower, zero FFT artifacts)
/// 4. Input Gain + Soft-Knee Limiter (bit-transparent at Gain=1.0 below 0.85 peak)
/// </summary>
public sealed class DspProcessor : IDisposable
{
    private volatile bool _enableHighPass = false;
    private volatile bool _enableNoiseSuppression = false;
    private volatile bool _enableNoiseGate = false;
    private volatile float _noiseGateThresholdDb = -48f;
    private volatile float _gain = 1.0f;

    public bool EnableHighPass { get => _enableHighPass; set => _enableHighPass = value; }
    public bool EnableNoiseSuppression { get => _enableNoiseSuppression; set => _enableNoiseSuppression = value; }
    public bool EnableNoiseGate { get => _enableNoiseGate; set => _enableNoiseGate = value; }
    public float NoiseGateThresholdDb { get => _noiseGateThresholdDb; set => _noiseGateThresholdDb = value; }
    public float Gain { get => _gain; set => _gain = value; }

    // 80 Hz 2nd-order Butterworth HPF @ 48 kHz
    private readonly float _b0, _b1, _b2, _a1, _a2;
    private float _hpZ1, _hpZ2;

    // Smooth noise gate envelope
    private float _gateEnv = 1f;

    // Optional native rnnoise.dll support (only active if user drops rnnoise.dll beside exe)
    private IntPtr _rnnoiseState = IntPtr.Zero;
    private readonly float[] _rnInBuf = new float[480];
    private readonly float[] _rnOutBuf = new float[480];
    private int _rnFill;
    public bool UsingNativeRnnoise => _rnnoiseState != IntPtr.Zero;

    public DspProcessor(int sampleRate = 48000)
    {
        double fc = 80.0;
        double k = Math.Tan(Math.PI * fc / sampleRate);
        double norm = 1.0 / (1.0 + Math.Sqrt(2.0) * k + k * k);
        _b0 = (float)(1.0 * norm);
        _b1 = (float)(-2.0 * norm);
        _b2 = (float)(1.0 * norm);
        _a1 = (float)(2.0 * (k * k - 1.0) * norm);
        _a2 = (float)((1.0 - Math.Sqrt(2.0) * k + k * k) * norm);

        TryInitNativeRnnoise();
    }

    private void TryInitNativeRnnoise()
    {
        try
        {
            if (NativeLibrary.TryLoad("rnnoise", out _))
                _rnnoiseState = rnnoise_create(IntPtr.Zero);
        }
        catch
        {
            _rnnoiseState = IntPtr.Zero;
        }
    }

    public void Reset()
    {
        _hpZ1 = 0;
        _hpZ2 = 0;
        _gateEnv = 1f;
        _rnFill = 0;
        Array.Clear(_rnInBuf);
        Array.Clear(_rnOutBuf);
    }

    /// <summary>Processes mono float samples in-place in range [-1, 1].</summary>
    public void ProcessInPlace(Span<float> samples)
    {
        if (samples.Length == 0) return;

        // 1. Optional 80 Hz Butterworth High-Pass Filter
        if (EnableHighPass)
        {
            for (int i = 0; i < samples.Length; i++)
            {
                float x = samples[i];
                float y = _b0 * x + _hpZ1;
                _hpZ1 = _b1 * x - _a1 * y + _hpZ2;
                _hpZ2 = _b2 * x - _a2 * y;
                samples[i] = y;
            }
        }

        // 2. Optional native RNNoise (only if rnnoise.dll is actually loaded)
        if (EnableNoiseSuppression && _rnnoiseState != IntPtr.Zero)
        {
            ProcessNativeRnnoise(samples);
        }

        // 3. Optional Smooth Noise Gate
        if (EnableNoiseGate)
        {
            float threshLin = MathF.Pow(10f, NoiseGateThresholdDb / 20f);
            double sumSq = 0;
            for (int i = 0; i < samples.Length; i++) sumSq += samples[i] * samples[i];
            float rms = MathF.Sqrt((float)(sumSq / samples.Length));
            float target = rms >= threshLin ? 1f : 0.02f;
            float coeff = target > _gateEnv ? 0.30f : 0.03f;
            for (int i = 0; i < samples.Length; i++)
            {
                _gateEnv += (target - _gateEnv) * coeff;
                samples[i] *= _gateEnv;
            }
        }

        // 4. Gain + Soft-Knee Limiter (passes raw audio untouched at Gain == 1.0 when below 0.85)
        float g = Math.Clamp(Gain, 0f, 6f);
        if (MathF.Abs(g - 1.0f) < 0.001f)
        {
            for (int i = 0; i < samples.Length; i++)
            {
                float v = samples[i];
                float abs = MathF.Abs(v);
                if (abs > 0.85f)
                {
                    float sign = v >= 0f ? 1f : -1f;
                    samples[i] = Math.Clamp(sign * (0.85f + 0.145f * MathF.Tanh((abs - 0.85f) / 0.15f)), -1f, 1f);
                }
            }
        }
        else
        {
            for (int i = 0; i < samples.Length; i++)
            {
                float v = samples[i] * g;
                float abs = MathF.Abs(v);
                if (abs > 0.85f)
                {
                    float sign = v >= 0f ? 1f : -1f;
                    v = sign * (0.85f + 0.145f * MathF.Tanh((abs - 0.85f) / 0.15f));
                }
                samples[i] = Math.Clamp(v, -1f, 1f);
            }
        }
    }

    private void ProcessNativeRnnoise(Span<float> samples)
    {
        for (int i = 0; i < samples.Length; i++)
        {
            _rnInBuf[_rnFill] = samples[i] * 32768f;
            samples[i] = _rnOutBuf[_rnFill] / 32768f;
            _rnFill++;
            if (_rnFill == 480)
            {
                unsafe
                {
                    fixed (float* pIn = _rnInBuf)
                    fixed (float* pOut = _rnOutBuf)
                    {
                        rnnoise_process_frame(_rnnoiseState, pOut, pIn);
                    }
                }
                _rnFill = 0;
            }
        }
    }

    [DllImport("rnnoise", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr rnnoise_create(IntPtr model);

    [DllImport("rnnoise", CallingConvention = CallingConvention.Cdecl)]
    private static extern void rnnoise_destroy(IntPtr st);

    [DllImport("rnnoise", CallingConvention = CallingConvention.Cdecl)]
    private static extern unsafe float rnnoise_process_frame(IntPtr st, float* output, float* input);

    public void Dispose()
    {
        if (_rnnoiseState != IntPtr.Zero)
        {
            try { rnnoise_destroy(_rnnoiseState); } catch { }
            _rnnoiseState = IntPtr.Zero;
        }
    }
}
