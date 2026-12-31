using System.Runtime.InteropServices;
using System.Security;
using System.Text;
using BrokenPhone.Core.Protocol;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Rfcomm;
using Windows.Devices.Enumeration;
using Windows.Networking.Sockets;

namespace BrokenPhone.Core.Transports;

/// <summary>
/// Windows Instant Hotspot Client:
/// 1) Sends HOTSPOT_CMD (START | STOP | STATUS) to a paired Android host either over an active
///    BrokenPhone link OR directly over Bluetooth Classic RFCOMM (MeshRfcommServiceUuid) when offline.
/// 2) Joins the host's Wi-Fi hotspot automatically via native wlanapi.dll using a per-user profile
///    (WLAN_PROFILE_USER — zero UAC / zero Admin elevation required!).
/// </summary>
public sealed class WindowsHotspotClient
{
    private readonly TransportOrchestrator _orchestrator;

    public HotspotStatusPayload? LastKnownStatus { get; private set; }
    public event Action<HotspotStatusPayload>? StatusChanged;

    public WindowsHotspotClient(TransportOrchestrator orchestrator)
    {
        _orchestrator = orchestrator;
        _orchestrator.HotspotStatusReceived += (_, st) =>
        {
            LastKnownStatus = st;
            StatusChanged?.Invoke(st);
        };
    }

    /// <summary>
    /// Requests the paired phone to turn ON its Wi-Fi hotspot (over active link or offline BT RFCOMM),
    /// receives live SSID + passphrase, and auto-connects Windows Wi-Fi with zero UAC prompts.
    /// </summary>
    public async Task<(bool Ok, string Message, HotspotStatusPayload? Status)> ConnectInstantHotspotAsync(
        string? hostDeviceId = null,
        int autoOffMinutes = 15,
        CancellationToken ct = default)
    {
        if (!_orchestrator.Config.RecvHotspot)
            return (false, "Receive Instant Hotspot is turned off on this PC.", null);

        var (reqOk, status, reqErr) = await SendHotspotCommandAndWaitAsync(hostDeviceId, "START", autoOffMinutes, ct).ConfigureAwait(false);
        if (!reqOk || status == null)
            return (false, string.IsNullOrWhiteSpace(reqErr) ? "Could not reach your phone over Wi-Fi or Bluetooth." : reqErr, status);

        if (!status.Ok || !status.Active)
            return (false, string.IsNullOrWhiteSpace(status.Detail) ? "Phone could not start hotspot." : status.Detail, status);

        if (string.IsNullOrWhiteSpace(status.Ssid))
            return (false, "Hotspot started on phone, but SSID was empty. Check LSPosed/Root permissions on phone.", status);

        LastKnownStatus = status;
        StatusChanged?.Invoke(status);

        // Give Android SoftAP 800ms to emit its initial 802.11 beacon, then connect via wlanapi.dll
        await Task.Delay(800, ct).ConfigureAwait(false);

        string lastWifiErr = "";
        for (int attempt = 0; attempt < 3; attempt++)
        {
            var (wifiOk, wifiMsg) = ConnectWindowsWifi(status.Ssid, status.Passphrase ?? "", status.Security ?? "WPA2");
            if (wifiOk)
                return (true, $"Connected to {status.Ssid} ({status.HostDeviceName})", status);
            lastWifiErr = wifiMsg;
            if (attempt < 2)
                await Task.Delay(1500, ct).ConfigureAwait(false);
        }

        return (false, $"Hotspot '{status.Ssid}' is ON on {status.HostDeviceName}, but Wi-Fi auto-join failed: {lastWifiErr}", status);
    }

    /// <summary>Requests the paired phone to turn OFF its Wi-Fi hotspot cleanly.</summary>
    public async Task<(bool Ok, string Message, HotspotStatusPayload? Status)> StopInstantHotspotAsync(
        string? hostDeviceId = null,
        CancellationToken ct = default)
    {
        var (reqOk, status, reqErr) = await SendHotspotCommandAndWaitAsync(hostDeviceId, "STOP", 0, ct).ConfigureAwait(false);
        if (!reqOk || status == null)
            return (false, string.IsNullOrWhiteSpace(reqErr) ? "Could not reach phone to stop hotspot." : reqErr, status);

        LastKnownStatus = status;
        StatusChanged?.Invoke(status);
        return (status.Ok, status.Ok ? "Hotspot turned off on phone." : (status.Detail ?? "Failed to stop hotspot."), status);
    }

    public async Task<(bool Ok, HotspotStatusPayload? Status, string Error)> SendHotspotCommandAndWaitAsync(
        string? hostDeviceId,
        string action,
        int autoOffMinutes,
        CancellationToken ct)
    {
        // Path 1: Fast path over already-connected BrokenPhone link
        var tcs = new TaskCompletionSource<HotspotStatusPayload>(TaskCreationOptions.RunContinuationsAsynchronously);
        void Handler(string _, HotspotStatusPayload st) => tcs.TrySetResult(st);
        _orchestrator.HotspotStatusReceived += Handler;
        try
        {
            if (await _orchestrator.SendHotspotCommandAsync(hostDeviceId, action, autoOffMinutes, ct).ConfigureAwait(false))
            {
                try
                {
                    using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                    timeoutCts.CancelAfter(TimeSpan.FromSeconds(10));
                    var st = await tcs.Task.WaitAsync(timeoutCts.Token).ConfigureAwait(false);
                    return (true, st, "");
                }
                catch (OperationCanceledException)
                {
                    // Fall through to direct BT RFCOMM dial if connected path timed out
                }
            }
        }
        finally
        {
            _orchestrator.HotspotStatusReceived -= Handler;
        }

        // Path 2: Offline Bluetooth Classic RFCOMM dial directly to phone's passive MeshRfcommServiceUuid
        return await SendHotspotCommandOverBluetoothAsync(hostDeviceId, action, autoOffMinutes, ct).ConfigureAwait(false);
    }

    private async Task<(bool Ok, HotspotStatusPayload? Status, string Error)> SendHotspotCommandOverBluetoothAsync(
        string? hostDeviceId,
        string action,
        int autoOffMinutes,
        CancellationToken ct)
    {
        try
        {
            string? targetMac = _orchestrator.GetPreferredHotspotBtMac(hostDeviceId);
            RfcommDeviceService? service = null;

            if (!string.IsNullOrWhiteSpace(targetMac) && TryParseBtMac(targetMac, out ulong btAddr))
            {
                try
                {
                    using var btDev = await BluetoothDevice.FromBluetoothAddressAsync(btAddr).AsTask(ct).ConfigureAwait(false);
                    if (btDev != null)
                    {
                        var res = await btDev.GetRfcommServicesForIdAsync(
                            RfcommServiceId.FromUuid(ProtocolConstants.MeshRfcommServiceUuid),
                            BluetoothCacheMode.Uncached).AsTask(ct).ConfigureAwait(false);
                        service = res.Services.FirstOrDefault();
                    }
                }
                catch { }
            }

            if (service == null)
            {
                string selector = RfcommDeviceService.GetDeviceSelector(
                    RfcommServiceId.FromUuid(ProtocolConstants.MeshRfcommServiceUuid));
                var devs = await DeviceInformation.FindAllAsync(selector).AsTask(ct).ConfigureAwait(false);
                foreach (var info in devs)
                {
                    try
                    {
                        service = await RfcommDeviceService.FromIdAsync(info.Id).AsTask(ct).ConfigureAwait(false);
                        if (service != null) break;
                    }
                    catch { }
                }
            }

            if (service == null)
                return (false, null, "No paired BrokenPhone Hotspot Host found over Bluetooth. Keep BrokenPhone ON and paired in Bluetooth Settings.");

            using (service)
            using (var socket = new StreamSocket())
            {
                using var dialCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                dialCts.CancelAfter(TimeSpan.FromSeconds(12));

                await socket.ConnectAsync(
                    service.ConnectionHostName,
                    service.ConnectionServiceName,
                    SocketProtectionLevel.BluetoothEncryptionAllowNullAuthentication).AsTask(dialCts.Token).ConfigureAwait(false);

                using var outStream = socket.OutputStream.AsStreamForWrite();
                using var inStream = socket.InputStream.AsStreamForRead();

                // Identify PC first so Android peer verifies it cleanly
                var hello = BmicPacket.CreateJson(PacketType.Hello, new HelloPayload
                {
                    DeviceId = _orchestrator.Config.PcId,
                    DeviceName = Environment.MachineName,
                    DeviceType = "PC",
                    Transport = "BT",
                    Channel = "MESH",
                    Capabilities = _orchestrator.GetLocalCapabilities()
                }, seq: 1).Serialize();
                await outStream.WriteAsync(hello, dialCts.Token).ConfigureAwait(false);

                var cmd = BmicPacket.CreateJson(PacketType.HotspotCmd, new HotspotCmdPayload
                {
                    Action = action,
                    RequesterDeviceId = _orchestrator.Config.PcId,
                    RequesterName = Environment.MachineName,
                    AutoOffMinutes = autoOffMinutes
                }, seq: 2).Serialize();
                await outStream.WriteAsync(cmd, dialCts.Token).ConfigureAwait(false);
                await outStream.FlushAsync(dialCts.Token).ConfigureAwait(false);

                // Read frames until we receive HotspotStatus (skip HelloAck / PeerCaps)
                for (int i = 0; i < 8; i++)
                {
                    var rx = await BmicPacket.ReadFromStreamAsync(inStream, dialCts.Token).ConfigureAwait(false);
                    if (rx == null) break;
                    if (rx.Type == PacketType.HotspotStatus)
                    {
                        var st = rx.DeserializeJson<HotspotStatusPayload>();
                        if (st != null)
                        {
                            LastKnownStatus = st;
                            StatusChanged?.Invoke(st);
                            return (true, st, "");
                        }
                    }
                }
                return (false, null, "Phone closed Bluetooth link before replying with Hotspot status.");
            }
        }
        catch (OperationCanceledException)
        {
            return (false, null, "Timed out waiting for phone over Bluetooth.");
        }
        catch (Exception ex)
        {
            return (false, null, $"Bluetooth Hotspot request failed: {ex.Message}");
        }
    }

    private static bool TryParseBtMac(string mac, out ulong addr)
    {
        addr = 0;
        string hex = mac.Replace(":", "").Replace("-", "").Trim();
        return hex.Length == 12 && ulong.TryParse(hex, System.Globalization.NumberStyles.HexNumber, null, out addr);
    }

    // =========================================================================
    //  NATIVE WINDOWS WLAN API (wlanapi.dll — Per-User Profile, ZERO UAC!)
    // =========================================================================
    public static (bool Ok, string Message) ConnectWindowsWifi(string ssid, string passphrase, string security)
    {
        if (string.IsNullOrWhiteSpace(ssid))
            return (false, "SSID is empty.");

        IntPtr clientHandle = IntPtr.Zero;
        IntPtr ifaceListPtr = IntPtr.Zero;
        try
        {
            uint err = WlanOpenHandle(2, IntPtr.Zero, out _, out clientHandle);
            if (err != 0)
                return (false, $"WlanOpenHandle failed (code {err}).");

            err = WlanEnumInterfaces(clientHandle, IntPtr.Zero, out ifaceListPtr);
            if (err != 0 || ifaceListPtr == IntPtr.Zero)
                return (false, $"No Wi-Fi adapter found (code {err}).");

            uint count = (uint)Marshal.ReadInt32(ifaceListPtr, 0);
            if (count == 0)
                return (false, "No Wi-Fi interfaces available.");

            // Take first Wi-Fi interface GUID (struct WLAN_INTERFACE_INFO_LIST header is 8 bytes: dwNumberOfItems + dwIndex)
            Guid ifaceGuid = Marshal.PtrToStructure<Guid>(IntPtr.Add(ifaceListPtr, 8));

            // Trigger a quick fresh scan so Windows sees the newly-activated phone hotspot
            WlanScan(clientHandle, ref ifaceGuid, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero);

            string profileXml = BuildWlanProfileXml(ssid, passphrase, security);
            // Try per-user profile first (WLAN_PROFILE_USER = 0x2, works without Admin/UAC!), fallback to all-user (0)
            uint setErr = WlanSetProfile(clientHandle, ref ifaceGuid, WLAN_PROFILE_USER, profileXml, null, true, IntPtr.Zero, out uint reasonCode);
            if (setErr != 0)
                setErr = WlanSetProfile(clientHandle, ref ifaceGuid, 0, profileXml, null, true, IntPtr.Zero, out reasonCode);

            if (setErr != 0)
                return (false, $"WlanSetProfile failed (err={setErr}, reason={reasonCode}).");

            var connParams = new WLAN_CONNECTION_PARAMETERS
            {
                wlanConnectionMode = WLAN_CONNECTION_MODE.wlan_connection_mode_profile,
                strProfile = ssid,
                pDot11Ssid = IntPtr.Zero,
                pDesiredBssidList = IntPtr.Zero,
                dot11BssType = DOT11_BSS_TYPE.dot11_BSS_type_infrastructure,
                dwFlags = 0
            };

            uint connErr = WlanConnect(clientHandle, ref ifaceGuid, ref connParams, IntPtr.Zero);
            if (connErr != 0)
                return (false, $"WlanConnect failed (code {connErr}).");

            return (true, $"Connecting to {ssid}");
        }
        catch (Exception ex)
        {
            return (false, ex.Message);
        }
        finally
        {
            if (ifaceListPtr != IntPtr.Zero) WlanFreeMemory(ifaceListPtr);
            if (clientHandle != IntPtr.Zero) WlanCloseHandle(clientHandle, IntPtr.Zero);
        }
    }

    public static string BuildWlanProfileXml(string ssid, string passphrase, string security)
    {
        string escapedSsid = SecurityElement.Escape(ssid) ?? ssid;
        string ssidHex = Convert.ToHexString(Encoding.UTF8.GetBytes(ssid));
        string sec = (security ?? "WPA2").Trim().ToUpperInvariant();

        if (string.IsNullOrEmpty(passphrase) || sec == "OPEN")
        {
            return $@"<?xml version=""1.0""?>
<WLANProfile xmlns=""http://www.microsoft.com/networking/WLAN/profile/v1"">
  <name>{escapedSsid}</name>
  <SSIDConfig>
    <SSID>
      <hex>{ssidHex}</hex>
      <name>{escapedSsid}</name>
    </SSID>
  </SSIDConfig>
  <connectionType>ESS</connectionType>
  <connectionMode>auto</connectionMode>
  <MSM>
    <security>
      <authEncryption>
        <authentication>open</authentication>
        <encryption>none</encryption>
        <useOneX>false</useOneX>
      </authEncryption>
    </security>
  </MSM>
</WLANProfile>";
        }

        string auth = sec.Contains("WPA3", StringComparison.Ordinal) ? "WPA3SAE" : "WPA2PSK";
        string escapedPass = SecurityElement.Escape(passphrase) ?? passphrase;

        return $@"<?xml version=""1.0""?>
<WLANProfile xmlns=""http://www.microsoft.com/networking/WLAN/profile/v1"">
  <name>{escapedSsid}</name>
  <SSIDConfig>
    <SSID>
      <hex>{ssidHex}</hex>
      <name>{escapedSsid}</name>
    </SSID>
  </SSIDConfig>
  <connectionType>ESS</connectionType>
  <connectionMode>auto</connectionMode>
  <MSM>
    <security>
      <authEncryption>
        <authentication>{auth}</authentication>
        <encryption>AES</encryption>
        <useOneX>false</useOneX>
      </authEncryption>
      <sharedKey>
        <keyType>passPhrase</keyType>
        <protected>false</protected>
        <keyMaterial>{escapedPass}</keyMaterial>
      </sharedKey>
    </security>
  </MSM>
</WLANProfile>";
    }

    private const uint WLAN_PROFILE_USER = 0x00000002;

    private enum WLAN_CONNECTION_MODE
    {
        wlan_connection_mode_profile = 0
    }

    private enum DOT11_BSS_TYPE
    {
        dot11_BSS_type_infrastructure = 1,
        dot11_BSS_type_independent = 2,
        dot11_BSS_type_any = 3
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct WLAN_CONNECTION_PARAMETERS
    {
        public WLAN_CONNECTION_MODE wlanConnectionMode;
        [MarshalAs(UnmanagedType.LPWStr)]
        public string strProfile;
        public IntPtr pDot11Ssid;
        public IntPtr pDesiredBssidList;
        public DOT11_BSS_TYPE dot11BssType;
        public uint dwFlags;
    }

    [DllImport("wlanapi.dll")]
    private static extern uint WlanOpenHandle(uint dwClientVersion, IntPtr pReserved, out uint pdwNegotiatedVersion, out IntPtr phClientHandle);

    [DllImport("wlanapi.dll")]
    private static extern uint WlanCloseHandle(IntPtr hClientHandle, IntPtr pReserved);

    [DllImport("wlanapi.dll")]
    private static extern void WlanFreeMemory(IntPtr pMemory);

    [DllImport("wlanapi.dll")]
    private static extern uint WlanEnumInterfaces(IntPtr hClientHandle, IntPtr pReserved, out IntPtr ppInterfaceList);

    [DllImport("wlanapi.dll")]
    private static extern uint WlanScan(IntPtr hClientHandle, ref Guid pInterfaceGuid, IntPtr pDot11Ssid, IntPtr pIeData, IntPtr pReserved);

    [DllImport("wlanapi.dll", CharSet = CharSet.Unicode)]
    private static extern uint WlanSetProfile(
        IntPtr hClientHandle,
        ref Guid pInterfaceGuid,
        uint dwFlags,
        [MarshalAs(UnmanagedType.LPWStr)] string strProfileXml,
        [MarshalAs(UnmanagedType.LPWStr)] string? strAllUserProfileSecurity,
        bool bOverwrite,
        IntPtr pReserved,
        out uint pdwReasonCode);

    [DllImport("wlanapi.dll", CharSet = CharSet.Unicode)]
    private static extern uint WlanConnect(
        IntPtr hClientHandle,
        ref Guid pInterfaceGuid,
        ref WLAN_CONNECTION_PARAMETERS pConnectionParameters,
        IntPtr pReserved);
}
