using BrokenPhone.Core.Protocol;
using NAudio.CoreAudioApi;
using NAudio.Wave;

namespace BrokenPhone.Core.Audio;

/// <summary>
/// Renders decoded 48 kHz mono float frames into the selected Windows WASAPI render endpoint
/// (typically VB-CABLE "CABLE Input") with low latency and bounded buffering so delay never drifts.
/// </summary>
public sealed class WasapiAudioOutput : IDisposable
{
    private readonly object _lock = new();
    private WasapiOut? _wasapiOut;
    private BufferedWaveProvider? _buffer;
    private string _deviceId = "";
    private string _deviceName = "";
    private int _targetChannels = 2;
    private int _targetSampleRate = ProtocolConstants.SampleRate;
    private bool _running;

    public bool IsRunning => _running;
    public string DeviceId => _deviceId;
    public string DeviceName => _deviceName;
    public string? LastError { get; private set; }

    public bool Start(string? renderDeviceId = null)
    {
        lock (_lock)
        {
            StopInternal();
            try
            {
                using var enumerator = new MMDeviceEnumerator();
                MMDevice? device = null;

                if (!string.IsNullOrWhiteSpace(renderDeviceId))
                {
                    try { device = enumerator.GetDevice(renderDeviceId); } catch { }
                }

                device ??= VirtualCableHelper.FindBestRenderDevice(enumerator);
                if (device == null)
                {
                    LastError = "No Windows playback endpoint available.";
                    return false;
                }

                _deviceId = device.ID;
                _deviceName = device.FriendlyName;

                var mixFormat = device.AudioClient.MixFormat;
                _targetSampleRate = mixFormat.SampleRate;
                _targetChannels = Math.Max(1, mixFormat.Channels);

                var waveFormat = WaveFormat.CreateIeeeFloatWaveFormat(_targetSampleRate, _targetChannels);
                _buffer = new BufferedWaveProvider(waveFormat)
                {
                    DiscardOnBufferOverflow = true,
                    ReadFully = true, // outputs clean silence when idle / underrun
                    BufferDuration = TimeSpan.FromMilliseconds(160) // strict upper cap so latency never drifts
                };

                // 20 ms shared-mode WASAPI render latency
                _wasapiOut = new WasapiOut(device, AudioClientShareMode.Shared, useEventSync: true, latency: 20);
                _wasapiOut.Init(_buffer);
                _wasapiOut.Play();
                _running = true;
                LastError = null;
                return true;
            }
            catch (Exception ex)
            {
                LastError = ex.Message;
                StopInternal();
                return false;
            }
        }
    }

    public void WriteMono48kFrame(ReadOnlySpan<float> monoSamples)
    {
        if (monoSamples.IsEmpty) return;
        lock (_lock)
        {
            if (!_running || _buffer == null) return;

            // Keep queued playback audio <= 80ms to avoid latency creep
            if (_buffer.BufferedDuration.TotalMilliseconds > 80)
                _buffer.ClearBuffer();

            if (_targetSampleRate == ProtocolConstants.SampleRate)
            {
                WriteInterleaved(monoSamples, _targetChannels);
            }
            else
            {
                // Linear resample to device mix sample rate (e.g. 44100 Hz)
                int outCount = (int)Math.Round(monoSamples.Length * ((double)_targetSampleRate / ProtocolConstants.SampleRate));
                Span<float> resampled = outCount <= 2048 ? stackalloc float[outCount] : new float[outCount];
                double ratio = (double)(monoSamples.Length - 1) / Math.Max(1, outCount - 1);
                for (int i = 0; i < outCount; i++)
                {
                    double srcIdx = i * ratio;
                    int i0 = (int)srcIdx;
                    int i1 = Math.Min(i0 + 1, monoSamples.Length - 1);
                    float frac = (float)(srcIdx - i0);
                    resampled[i] = monoSamples[i0] * (1f - frac) + monoSamples[i1] * frac;
                }
                WriteInterleaved(resampled, _targetChannels);
            }
        }
    }

    private void WriteInterleaved(ReadOnlySpan<float> mono, int channels)
    {
        if (_buffer == null) return;
        int totalFloats = mono.Length * channels;
        byte[] bytes = new byte[totalFloats * sizeof(float)];
        int offset = 0;
        for (int i = 0; i < mono.Length; i++)
        {
            int bits = BitConverter.SingleToInt32Bits(mono[i]);
            for (int ch = 0; ch < channels; ch++)
            {
                bytes[offset++] = (byte)(bits & 0xFF);
                bytes[offset++] = (byte)((bits >> 8) & 0xFF);
                bytes[offset++] = (byte)((bits >> 16) & 0xFF);
                bytes[offset++] = (byte)((bits >> 24) & 0xFF);
            }
        }
        _buffer.AddSamples(bytes, 0, bytes.Length);
    }

    public void WriteSilenceFrame()
    {
        Span<float> zeros = stackalloc float[ProtocolConstants.FrameSamples];
        WriteMono48kFrame(zeros);
    }

    public void Stop()
    {
        lock (_lock) StopInternal();
    }

    private void StopInternal()
    {
        _running = false;
        try { _wasapiOut?.Stop(); } catch { }
        try { _wasapiOut?.Dispose(); } catch { }
        _wasapiOut = null;
        _buffer = null;
    }

    public void Dispose() => Stop();
}
