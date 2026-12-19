namespace BrokenPhone.Core.Audio;

public sealed class LevelMeter
{
    private readonly object _lock = new();
    private float _rms;
    private float _peak;
    private float _dbFs = -96f;
    private readonly float[] _bars = new float[12];
    private DateTime _lastAudioUtc = DateTime.MinValue;

    public void Update(ReadOnlySpan<float> samples)
    {
        if (samples.Length == 0) return;

        double sumSq = 0;
        float peak = 0;
        int barCount = _bars.Length;
        int chunkSize = Math.Max(1, samples.Length / barCount);

        Span<float> instantBars = stackalloc float[12];
        for (int b = 0; b < barCount; b++)
        {
            int start = b * chunkSize;
            int end = (b == barCount - 1) ? samples.Length : Math.Min(samples.Length, start + chunkSize);
            double cSum = 0;
            int count = Math.Max(1, end - start);
            for (int i = start; i < end; i++)
            {
                float v = samples[i];
                float a = Math.Abs(v);
                if (a > peak) peak = a;
                sumSq += v * v;
                cSum += v * v;
            }
            float cRms = MathF.Sqrt((float)(cSum / count));
            // Perceptual loudness mapping (-60 dBFS..0 dBFS -> 0..1)
            float db = cRms > 1e-6f ? 20f * MathF.Log10(cRms) : -96f;
            instantBars[b] = Math.Clamp((db + 54f) / 50f, 0f, 1f);
        }

        float rms = MathF.Sqrt((float)(sumSq / samples.Length));
        float dbFs = rms > 1e-6f ? 20f * MathF.Log10(rms) : -96f;

        lock (_lock)
        {
            _rms = _rms * 0.35f + rms * 0.65f;
            _peak = Math.Max(peak, _peak * 0.85f);
            _dbFs = Math.Clamp(dbFs, -96f, 0f);
            for (int b = 0; b < barCount; b++)
            {
                // Smooth attack/decay for pleasing live HUD animation
                float target = instantBars[b];
                _bars[b] = target > _bars[b]
                    ? _bars[b] * 0.25f + target * 0.75f
                    : _bars[b] * 0.72f + target * 0.28f;
            }
            _lastAudioUtc = DateTime.UtcNow;
        }
    }

    public void DecayToSilence()
    {
        lock (_lock)
        {
            _rms *= 0.5f;
            _peak *= 0.5f;
            if (_rms < 1e-4f)
            {
                _rms = 0;
                _peak = 0;
                _dbFs = -96f;
            }
            for (int i = 0; i < _bars.Length; i++)
                _bars[i] *= 0.6f;
        }
    }

    public (float Rms, float Peak, float DbFs, float[] Bars, DateTime LastAudioUtc) Snapshot()
    {
        lock (_lock)
        {
            var copy = new float[_bars.Length];
            Array.Copy(_bars, copy, _bars.Length);
            return (_rms, _peak, _dbFs, copy, _lastAudioUtc);
        }
    }
}
