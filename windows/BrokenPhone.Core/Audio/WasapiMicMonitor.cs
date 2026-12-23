using System.Diagnostics;
using Microsoft.Win32;
using NAudio.CoreAudioApi;
using NAudio.CoreAudioApi.Interfaces;

namespace BrokenPhone.Core.Audio;

/// <summary>
/// Watches the selected Windows microphone capture endpoint (eCapture) via WASAPI IAudioSessionManager2
/// to detect in real time when any Windows app (Discord, Chrome/Meet, Zoom, OBS, Sound Recorder, etc.)
/// opens or closes the microphone. Excludes BrokenPhone's own PID to prevent feedback loops.
/// </summary>
public sealed class WasapiMicMonitor : IDisposable
{
    private readonly int _selfPid = Environment.ProcessId;
    private CancellationTokenSource? _cts;
    private Task? _workerTask;
    private string _targetCaptureDeviceId = "";
    private int _gracePeriodMs = 1500;
    private bool _isActive;
    private string _activeAppName = "";
    private DateTime _lastActiveSeenUtc = DateTime.MinValue;
    private DateTime _lastRegCheckUtc = DateTime.MinValue;
    private bool _cachedRegActive;
    private string _cachedRegApp = "";
    private volatile bool _includeSelfForTest;

    public bool IsMicRequested => _isActive;
    public string ActiveAppName => _activeAppName;
    public string MonitoredDeviceName { get; private set; } = "";
    public string MonitoredDeviceId { get; private set; } = "";

    public event Action<bool, string>? MicUsageChanged;

    public int GracePeriodMs
    {
        get => _gracePeriodMs;
        set => _gracePeriodMs = Math.Clamp(value, 0, 10000);
    }

    /// <summary>Used exclusively by automated integration tests simulating a capture session in-process.</summary>
    public bool IncludeSelfProcessForTesting
    {
        get => _includeSelfForTest;
        set => _includeSelfForTest = value;
    }

    public void Start(string? captureDeviceId = null)
    {
        Stop();
        _targetCaptureDeviceId = captureDeviceId ?? "";
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;
        _workerTask = Task.Run(() => MonitorLoop(ct), ct);
    }

    public void Stop()
    {
        try { _cts?.Cancel(); } catch { }
        try { _workerTask?.Wait(1000); } catch { }
        _cts?.Dispose();
        _cts = null;
        _workerTask = null;
    }

    /// <summary>One-shot query returning (isActive, appName) for a specific capture device.</summary>
    public (bool Active, string AppName) ProbeOnce(string? captureDeviceId = null)
    {
        using var enumerator = new MMDeviceEnumerator();
        using var device = ResolveCaptureDevice(enumerator, captureDeviceId ?? _targetCaptureDeviceId);
        if (device == null) return (false, "");
        return CheckSessions(device);
    }

    private void MonitorLoop(CancellationToken ct)
    {
        MMDeviceEnumerator? enumerator = null;
        MMDevice? device = null;
        SessionNotificationHook? hook = null;
        var wakeup = new AutoResetEvent(false);

        try
        {
            enumerator = new MMDeviceEnumerator();

            while (!ct.IsCancellationRequested)
            {
                try
                {
                    if (device == null)
                    {
                        device = ResolveCaptureDevice(enumerator, _targetCaptureDeviceId);
                        if (device != null)
                        {
                            MonitoredDeviceId = device.ID;
                            MonitoredDeviceName = device.FriendlyName;
                            hook = new SessionNotificationHook(() => wakeup.Set());
                            try
                            {
                                device.AudioSessionManager.OnSessionCreated += hook.OnSessionCreated;
                            }
                            catch { }
                        }
                    }

                    bool rawActive = false;
                    string appName = "";

                    if (device != null)
                    {
                        (rawActive, appName) = CheckSessions(device);
                    }

                    DateTime now = DateTime.UtcNow;
                    bool effectiveActive;
                    if (rawActive)
                    {
                        _lastActiveSeenUtc = now;
                        effectiveActive = true;
                    }
                    else if (_isActive && (now - _lastActiveSeenUtc).TotalMilliseconds < _gracePeriodMs)
                    {
                        effectiveActive = true;
                        appName = _activeAppName;
                    }
                    else
                    {
                        effectiveActive = false;
                        appName = "";
                    }

                    if (effectiveActive != _isActive || (effectiveActive && appName != _activeAppName))
                    {
                        _isActive = effectiveActive;
                        _activeAppName = appName;
                        MicUsageChanged?.Invoke(_isActive, _activeAppName);
                    }
                }
                catch
                {
                    // Device invalidated or switched; re-acquire on next iteration
                    try
                    {
                        if (device != null && hook != null)
                            device.AudioSessionManager.OnSessionCreated -= hook.OnSessionCreated;
                    }
                    catch { }
                    device?.Dispose();
                    device = null;
                    hook = null;
                }

                // Wait up to 120ms (or wake instantly when IAudioSessionNotification fires)
                WaitHandle.WaitAny(new[] { wakeup, ct.WaitHandle }, 120);
            }
        }
        finally
        {
            try
            {
                if (device != null && hook != null)
                    device.AudioSessionManager.OnSessionCreated -= hook.OnSessionCreated;
            }
            catch { }
            device?.Dispose();
            enumerator?.Dispose();
            wakeup.Dispose();
        }
    }

    private MMDevice? ResolveCaptureDevice(MMDeviceEnumerator enumerator, string preferredId)
    {
        if (!string.IsNullOrWhiteSpace(preferredId))
        {
            try
            {
                var dev = enumerator.GetDevice(preferredId);
                if (dev.State == DeviceState.Active) return dev;
                dev.Dispose();
            }
            catch { }
        }

        var best = VirtualCableHelper.FindBestCaptureDevice(enumerator);
        if (best != null) return best;

        try { return enumerator.GetDefaultAudioEndpoint(DataFlow.Capture, Role.Communications); } catch { }
        try { return enumerator.GetDefaultAudioEndpoint(DataFlow.Capture, Role.Console); } catch { }
        return null;
    }

    private (bool Active, string AppName) CheckSessions(MMDevice captureDevice)
    {
        var mgr = captureDevice.AudioSessionManager;
        mgr.RefreshSessions();
        var sessions = mgr.Sessions;
        for (int i = 0; i < sessions.Count; i++)
        {
            var s = sessions[i];
            if (s.State == AudioSessionState.AudioSessionStateActive)
            {
                uint pid = s.GetProcessID;
                if (!_includeSelfForTest && pid == (uint)_selfPid)
                    continue;
                string name = ResolveProcessName(pid, s.DisplayName);
                return (true, name);
            }
        }

        // Secondary fallback: Windows native Microphone Privacy ConsentStore
        // (catches UWP/Packaged apps like Windows Sound Recorder or Edge/Teams if WASAPI session list lags;
        //  throttled to 500ms so idle registry enumeration doesn't burn unnecessary CPU.)
        if (!_includeSelfForTest)
        {
            DateTime now = DateTime.UtcNow;
            if ((now - _lastRegCheckUtc).TotalMilliseconds >= 500)
            {
                _lastRegCheckUtc = now;
                (_cachedRegActive, _cachedRegApp) = CheckWindowsMicPrivacyRegistry();
            }
            if (_cachedRegActive)
                return (true, _cachedRegApp);
        }

        return (false, "");
    }

    private static (bool Active, string AppName) CheckWindowsMicPrivacyRegistry()
    {
        const string rootPath = @"SOFTWARE\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\microphone";
        try
        {
            using var root = Registry.CurrentUser.OpenSubKey(rootPath);
            if (root == null) return (false, "");

            foreach (string subName in root.GetSubKeyNames())
            {
                if (subName.Equals("NonPackaged", StringComparison.OrdinalIgnoreCase))
                {
                    using var nonPkg = root.OpenSubKey("NonPackaged");
                    if (nonPkg == null) continue;
                    foreach (string appKey in nonPkg.GetSubKeyNames())
                    {
                        if (appKey.Contains("BrokenPhone", StringComparison.OrdinalIgnoreCase)) continue;
                        if (IsConsentSubKeyActive(nonPkg, appKey))
                        {
                            string exe = Path.GetFileNameWithoutExtension(appKey.Replace('#', '\\'));
                            return (true, string.IsNullOrWhiteSpace(exe) ? "Windows App" : exe);
                        }
                    }
                }
                else
                {
                    if (subName.Contains("BrokenPhone", StringComparison.OrdinalIgnoreCase)) continue;
                    if (IsConsentSubKeyActive(root, subName))
                    {
                        string friendly = subName.Split('_')[0];
                        int dot = friendly.LastIndexOf('.');
                        if (dot >= 0 && dot < friendly.Length - 1) friendly = friendly[(dot + 1)..];
                        return (true, friendly);
                    }
                }
            }
        }
        catch { }
        return (false, "");
    }

    private static bool IsConsentSubKeyActive(RegistryKey parent, string name)
    {
        try
        {
            using var k = parent.OpenSubKey(name);
            if (k == null) return false;
            object? startObj = k.GetValue("LastUsedTimeStart");
            object? stopObj = k.GetValue("LastUsedTimeStop");
            if (startObj is long start && stopObj is long stop && start > 0 && stop == 0)
                return true;
        }
        catch { }
        return false;
    }

    private static string ResolveProcessName(uint pid, string? displayName)
    {
        if (pid > 0)
        {
            try
            {
                using var p = Process.GetProcessById((int)pid);
                if (!string.IsNullOrWhiteSpace(p.ProcessName))
                    return p.ProcessName;
            }
            catch { }
        }
        return !string.IsNullOrWhiteSpace(displayName) ? displayName : "Windows App";
    }

    private sealed class SessionNotificationHook
    {
        private readonly Action _onCreated;
        public SessionNotificationHook(Action onCreated) => _onCreated = onCreated;
        public void OnSessionCreated(object? sender, IAudioSessionControl newSession) => _onCreated();
    }

    public void Dispose() => Stop();
}
