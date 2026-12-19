using System.Diagnostics;
using System.IO.Compression;
using System.Net.Http;
using System.Runtime.InteropServices;
using NAudio.CoreAudioApi;
using NAudio.Wave;

namespace BrokenPhone.Core.Audio;

public sealed class AudioEndpointItem
{
    public string Id { get; init; } = "";
    public string FriendlyName { get; init; } = "";
    public string DeviceFriendlyName { get; init; } = "";
    public bool IsDefault { get; init; }
    public bool IsVirtualCable { get; init; }
    public override string ToString() => IsDefault ? $"{FriendlyName} (Default)" : FriendlyName;
}

public sealed class VirtualMicHealth
{
    public bool DriverInstalled { get; init; }
    public bool RenamedToBrokenPhone { get; init; }
    public bool IsDefaultInput { get; init; }
    public bool WindowsDefaultOutputHijacked { get; init; }
    public string CaptureFriendlyName { get; init; } = "";
    public string CaptureDeviceId { get; init; } = "";
    public string RenderDeviceId { get; init; } = "";
    public string Summary { get; init; } = "";
}

public sealed class LoopbackTestResult
{
    public bool Passed { get; init; }
    public float PeakLevel { get; init; }
    public double MeasuredLatencyMs { get; init; }
    public string Message { get; init; } = "";
}

public static class VirtualCableHelper
{
    public const string VbCableOfficialZipUrl = "https://download.vb-audio.com/Download_CABLE/VBCABLE_Driver_Pack45.zip";

    private static bool IsVbCableDriver(MMDevice d)
    {
        string fn = d.FriendlyName ?? "";
        if (fn.Contains("16ch", StringComparison.OrdinalIgnoreCase)) return false;
        string dfn = "";
        try { dfn = d.DeviceFriendlyName ?? ""; } catch { }
        return dfn.Contains("VB-Audio Virtual Cable", StringComparison.OrdinalIgnoreCase)
            || dfn.Contains("BrokenMic Virtual Audio", StringComparison.OrdinalIgnoreCase)
            || fn.Contains("VB-Audio Virtual Cable", StringComparison.OrdinalIgnoreCase)
            || fn.Contains("Broken Mic", StringComparison.OrdinalIgnoreCase)
            || fn.Contains("CABLE Input", StringComparison.OrdinalIgnoreCase)
            || fn.Contains("CABLE Output", StringComparison.OrdinalIgnoreCase);
    }

    public static List<AudioEndpointItem> ListEndpoints(DataFlow flow)
    {
        var list = new List<AudioEndpointItem>();
        try
        {
            using var en = new MMDeviceEnumerator();
            string defaultId = "";
            try { defaultId = en.GetDefaultAudioEndpoint(flow, Role.Console).ID; } catch { }

            foreach (var dev in en.EnumerateAudioEndPoints(flow, DeviceState.Active))
            {
                using (dev)
                {
                    string name = dev.FriendlyName;
                    string dfn = "";
                    try { dfn = dev.DeviceFriendlyName; } catch { }
                    bool isVirtual = IsVbCableDriver(dev)
                                  || name.Contains("Broken Mic", StringComparison.OrdinalIgnoreCase)
                                  || name.Contains("VoiceMeeter", StringComparison.OrdinalIgnoreCase)
                                  || name.Contains("Virtual", StringComparison.OrdinalIgnoreCase);
                    list.Add(new AudioEndpointItem
                    {
                        Id = dev.ID,
                        FriendlyName = name,
                        DeviceFriendlyName = dfn,
                        IsDefault = dev.ID == defaultId,
                        IsVirtualCable = isVirtual
                    });
                }
            }
        }
        catch { }
        return list;
    }

    public static bool IsVbCableInstalled()
    {
        try
        {
            using var en = new MMDeviceEnumerator();
            using var r = FindBestRenderDevice(en);
            using var c = FindBestCaptureDevice(en);
            return r != null && c != null && IsVbCableDriver(r) && IsVbCableDriver(c);
        }
        catch
        {
            return false;
        }
    }

    public static VirtualMicHealth GetVirtualMicHealth()
    {
        try
        {
            using var en = new MMDeviceEnumerator();
            string defCaptureId = "";
            string defRenderName = "";
            try { defCaptureId = en.GetDefaultAudioEndpoint(DataFlow.Capture, Role.Console).ID; } catch { }
            try { defRenderName = en.GetDefaultAudioEndpoint(DataFlow.Render, Role.Console).FriendlyName; } catch { }

            using var render = FindBestRenderDevice(en);
            using var capture = FindBestCaptureDevice(en);

            bool installed = render != null && capture != null && IsVbCableDriver(render) && IsVbCableDriver(capture);
            bool hijackedOut = defRenderName.Contains("CABLE In", StringComparison.OrdinalIgnoreCase)
                            || defRenderName.Contains("VB-Audio", StringComparison.OrdinalIgnoreCase);

            if (!installed || capture == null || render == null)
            {
                return new VirtualMicHealth
                {
                    DriverInstalled = false,
                    WindowsDefaultOutputHijacked = hijackedOut,
                    Summary = "Virtual microphone driver not installed yet. Click 'Install Virtual Mic Driver' once."
                };
            }

            bool renamed = capture.FriendlyName.Contains("Broken Mic", StringComparison.OrdinalIgnoreCase);
            bool isDefIn = capture.ID == defCaptureId;

            string summary = isDefIn
                ? $"Active Windows Microphone: {capture.FriendlyName}"
                : $"Ready ({capture.FriendlyName}) — select it as Input in Windows Sound Settings / Discord";

            return new VirtualMicHealth
            {
                DriverInstalled = true,
                RenamedToBrokenPhone = renamed,
                IsDefaultInput = isDefIn,
                WindowsDefaultOutputHijacked = hijackedOut,
                CaptureFriendlyName = capture.FriendlyName,
                CaptureDeviceId = capture.ID,
                RenderDeviceId = render.ID,
                Summary = summary
            };
        }
        catch (Exception ex)
        {
            return new VirtualMicHealth { DriverInstalled = false, Summary = $"Audio check failed: {ex.Message}" };
        }
    }

    /// <summary>
    /// Internal feeder endpoint for VB-CABLE (matches the 2-ch CABLE Input, ignoring CABLE In 16ch).
    /// Hidden from end users so they never have to deal with "Output" cable confusion.
    /// </summary>
    public static MMDevice? FindBestRenderDevice(MMDeviceEnumerator en)
    {
        var all = en.EnumerateAudioEndPoints(DataFlow.Render, DeviceState.Active).ToList();
        MMDevice? pick =
            all.FirstOrDefault(d => IsVbCableDriver(d) && !d.FriendlyName.Contains("16ch", StringComparison.OrdinalIgnoreCase))
            ?? all.FirstOrDefault(d => d.FriendlyName.Contains("CABLE Input", StringComparison.OrdinalIgnoreCase))
            ?? all.FirstOrDefault(d => d.FriendlyName.Contains("VoiceMeeter Input", StringComparison.OrdinalIgnoreCase))
            ?? all.FirstOrDefault(d => d.FriendlyName.Contains("Virtual Speakers", StringComparison.OrdinalIgnoreCase))
            ?? all.FirstOrDefault();

        foreach (var d in all)
            if (d != pick) d.Dispose();
        return pick;
    }

    /// <summary>
    /// Virtual microphone capture endpoint (works even after renaming "CABLE Output" to "Broken Mic"!).
    /// </summary>
    public static MMDevice? FindBestCaptureDevice(MMDeviceEnumerator en)
    {
        var all = en.EnumerateAudioEndPoints(DataFlow.Capture, DeviceState.Active).ToList();
        MMDevice? pick =
            all.FirstOrDefault(d => d.FriendlyName.Contains("Broken Mic", StringComparison.OrdinalIgnoreCase))
            ?? all.FirstOrDefault(d => IsVbCableDriver(d))
            ?? all.FirstOrDefault(d => d.FriendlyName.Contains("CABLE Output", StringComparison.OrdinalIgnoreCase))
            ?? all.FirstOrDefault(d => d.FriendlyName.Contains("VoiceMeeter Out", StringComparison.OrdinalIgnoreCase))
            ?? all.FirstOrDefault(d => d.FriendlyName.Contains("Virtual Mic", StringComparison.OrdinalIgnoreCase));

        foreach (var d in all)
            if (d != pick) d.Dispose();
        return pick;
    }

    /// <summary>
    /// Renames VB-CABLE's capture microphone endpoint ("CABLE Output") to "Broken Mic" in Windows.
    /// Uses Windows CoreAudio COM IPropertyStore(STGM_READWRITE) first — instant, zero UAC,
    /// zero Audiosrv restart, and updates Windows Sound Settings / Discord / Zoom live!
    /// Falls back to an elevated registry helper only if COM denies access.
    /// </summary>
    public static (bool Renamed, string Message) RenameVirtualMicToBrokenPhone()
    {
        try
        {
            var health = GetVirtualMicHealth();
            if (!health.DriverInstalled || string.IsNullOrWhiteSpace(health.CaptureDeviceId))
                return (false, "Install the virtual microphone driver first.");

            // Primary: Windows CoreAudio COM IPropertyStore (same API Windows Settings uses — instant & UAC-free!)
            if (TryRenameViaCoreAudioPropertyStore(health.CaptureDeviceId, "Broken Mic"))
                return (true, "Renamed Windows microphone to 'Broken Mic'!");

            int dot = health.CaptureDeviceId.LastIndexOf('.');
            string capGuid = dot >= 0 ? health.CaptureDeviceId[(dot + 1)..] : "";
            if (!capGuid.StartsWith("{") || !capGuid.EndsWith("}"))
                return (false, "Could not parse virtual microphone device GUID.");

            string psScript = $@"
$ErrorActionPreference = 'Stop'
$propPath = 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\MMDevices\Audio\Capture\{capGuid}\Properties'
Set-ItemProperty -Path $propPath -Name '{{a45c254e-df1c-4efd-8020-67d146a850e0}},2' -Value 'Broken Mic'
Restart-Service -Name Audiosrv -Force
";
            string scriptPath = Path.Combine(Path.GetTempPath(), "brokenphone_rename.ps1");
            File.WriteAllText(scriptPath, psScript);

            var proc = Process.Start(new ProcessStartInfo
            {
                FileName = "powershell.exe",
                Arguments = $"-NoProfile -ExecutionPolicy Bypass -File \"{scriptPath}\"",
                UseShellExecute = true,
                Verb = "runas",
                WindowStyle = ProcessWindowStyle.Hidden
            });
            proc?.WaitForExit(10000);

            bool ok = proc != null && proc.ExitCode == 0;
            return ok
                ? (true, "Renamed Windows microphone to 'Broken Mic'!")
                : (false, "Rename was cancelled. You can also rename it in Windows Sound Settings -> CABLE Output -> Rename.");
        }
        catch (Exception ex)
        {
            return (false, $"Rename failed: {ex.Message}");
        }
    }

    [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
    private sealed class MMDeviceEnumeratorCom { }

    [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDeviceEnumeratorCom
    {
        int EnumAudioEndpoints(int dataFlow, int dwStateMask, out IntPtr ppDevices);
        int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDeviceCom ppEndpoint);
        int GetDevice([MarshalAs(UnmanagedType.LPWStr)] string pwstrId, out IMMDeviceCom ppDevice);
    }

    [Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDeviceCom
    {
        int Activate(ref Guid iid, int dwClsCtx, IntPtr pActivationParams, [MarshalAs(UnmanagedType.IUnknown)] out object ppInterface);
        int OpenPropertyStore(int stgmAccess, out IPropertyStoreCom ppProperties);
        int GetId([MarshalAs(UnmanagedType.LPWStr)] out string ppstrId);
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct NativePropertyKey { public Guid FmtId; public uint Pid; }

    [StructLayout(LayoutKind.Explicit)]
    private struct NativePropVariant
    {
        [FieldOffset(0)] public ushort Vt;
        [FieldOffset(8)] public IntPtr Ptr;
    }

    [Guid("886d8eeb-8cf2-4446-8d02-cdba1dbdcf99"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IPropertyStoreCom
    {
        int GetCount(out uint cProps);
        int GetAt(uint iProp, out NativePropertyKey pkey);
        int GetValue(ref NativePropertyKey key, out NativePropVariant pv);
        int SetValue(ref NativePropertyKey key, ref NativePropVariant pv);
        int Commit();
    }

    private static bool TryRenameViaCoreAudioPropertyStore(string deviceId, string newName)
    {
        IntPtr pStr = IntPtr.Zero;
        object? enumObj = null;
        IMMDeviceCom? dev = null;
        IPropertyStoreCom? store = null;
        try
        {
            enumObj = new MMDeviceEnumeratorCom();
            var en = (IMMDeviceEnumeratorCom)enumObj;
            if (en.GetDevice(deviceId, out dev) != 0 || dev == null) return false;
            // STGM_READWRITE = 2
            if (dev.OpenPropertyStore(2, out store) != 0 || store == null) return false;

            // PKEY_Device_DeviceDesc = {a45c254e-df1c-4efd-8020-67d146a850e0}, 2
            var key = new NativePropertyKey { FmtId = new Guid("a45c254e-df1c-4efd-8020-67d146a850e0"), Pid = 2 };
            pStr = Marshal.StringToCoTaskMemUni(newName);
            var pv = new NativePropVariant { Vt = 31 /* VT_LPWSTR */, Ptr = pStr };

            if (store.SetValue(ref key, ref pv) != 0) return false;
            return store.Commit() == 0;
        }
        catch
        {
            return false;
        }
        finally
        {
            if (pStr != IntPtr.Zero) Marshal.FreeCoTaskMem(pStr);
            if (store != null) Marshal.ReleaseComObject(store);
            if (dev != null) Marshal.ReleaseComObject(dev);
            if (enumObj != null) Marshal.ReleaseComObject(enumObj);
        }
    }

    /// <summary>Verifies that audio fed into renderDeviceId loops back into captureDeviceId.</summary>
    public static LoopbackTestResult TestLoopbackPair(string renderDeviceId, string captureDeviceId)
    {
        try
        {
            using var en = new MMDeviceEnumerator();
            using var renderDev = en.GetDevice(renderDeviceId);
            using var capDev = en.GetDevice(captureDeviceId);

            using var capture = new WasapiCapture(capDev, useEventSync: true, audioBufferMillisecondsLength: 10);
            float maxPeak = 0;
            double firstDetectMs = -1;
            long toneStartTick = 0;

            capture.DataAvailable += (_, e) =>
            {
                if (e.BytesRecorded <= 0) return;
                int samples = e.BytesRecorded / 4;
                for (int i = 0; i < samples; i++)
                {
                    float v = MathF.Abs(BitConverter.ToSingle(e.Buffer, i * 4));
                    if (v > maxPeak) maxPeak = v;
                    if (firstDetectMs < 0 && toneStartTick > 0 && v > 0.05f)
                        firstDetectMs = (Stopwatch.GetTimestamp() - toneStartTick) * 1000.0 / Stopwatch.Frequency;
                }
            };

            var mix = renderDev.AudioClient.MixFormat;
            var provider = new BufferedWaveProvider(WaveFormat.CreateIeeeFloatWaveFormat(mix.SampleRate, mix.Channels))
            {
                ReadFully = true
            };

            using var output = new WasapiOut(renderDev, AudioClientShareMode.Shared, useEventSync: true, latency: 15);
            output.Init(provider);

            capture.StartRecording();
            output.Play();
            Thread.Sleep(60);

            int frames = mix.SampleRate / 4;
            byte[] toneBytes = new byte[frames * mix.Channels * 4];
            int idx = 0;
            double inc = 2.0 * Math.PI * 440.0 / mix.SampleRate;
            for (int f = 0; f < frames; f++)
            {
                float s = (float)(0.45 * Math.Sin(f * inc));
                int bits = BitConverter.SingleToInt32Bits(s);
                for (int c = 0; c < mix.Channels; c++)
                {
                    toneBytes[idx++] = (byte)(bits & 0xFF);
                    toneBytes[idx++] = (byte)((bits >> 8) & 0xFF);
                    toneBytes[idx++] = (byte)((bits >> 16) & 0xFF);
                    toneBytes[idx++] = (byte)((bits >> 24) & 0xFF);
                }
            }

            toneStartTick = Stopwatch.GetTimestamp();
            provider.AddSamples(toneBytes, 0, toneBytes.Length);
            Thread.Sleep(350);

            output.Stop();
            capture.StopRecording();

            if (maxPeak > 0.05f)
            {
                return new LoopbackTestResult
                {
                    Passed = true,
                    PeakLevel = maxPeak,
                    MeasuredLatencyMs = Math.Max(0, firstDetectMs),
                    Message = $"Virtual microphone verified! Driver latency {firstDetectMs:F1} ms."
                };
            }

            return new LoopbackTestResult
            {
                Passed = false,
                PeakLevel = maxPeak,
                Message = "Virtual microphone driver loopback did not respond."
            };
        }
        catch (Exception ex)
        {
            return new LoopbackTestResult { Passed = false, Message = $"Verification error: {ex.Message}" };
        }
    }

    public static async Task<(bool Launched, string Message)> DownloadAndLaunchVbCableInstallerAsync()
    {
        try
        {
            string dir = Path.Combine(Path.GetTempPath(), "BrokenPhone_VBCable");
            Directory.CreateDirectory(dir);
            string zipPath = Path.Combine(dir, "VBCABLE_Driver_Pack45.zip");
            string extractDir = Path.Combine(dir, "extracted");

            using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(30) };
            byte[] data = await http.GetByteArrayAsync(VbCableOfficialZipUrl).ConfigureAwait(false);
            await File.WriteAllBytesAsync(zipPath, data).ConfigureAwait(false);

            if (Directory.Exists(extractDir)) Directory.Delete(extractDir, true);
            ZipFile.ExtractToDirectory(zipPath, extractDir);

            string setupExe = Path.Combine(extractDir, "VBCABLE_Setup_x64.exe");
            if (!File.Exists(setupExe))
                setupExe = Directory.GetFiles(extractDir, "*Setup_x64*.exe", SearchOption.AllDirectories).FirstOrDefault() ?? "";

            if (string.IsNullOrEmpty(setupExe))
                return (false, "Could not locate VBCABLE_Setup_x64.exe inside downloaded archive.");

            Process.Start(new ProcessStartInfo
            {
                FileName = setupExe,
                UseShellExecute = true,
                Verb = "runas"
            });

            return (true, "Launched VB-CABLE installer. After installing, keep your real Speakers/Earbuds selected as Windows Output and pick Broken Mic / CABLE Output as Input.");
        }
        catch (Exception ex)
        {
            return (false, $"Failed to launch installer: {ex.Message}");
        }
    }
}
