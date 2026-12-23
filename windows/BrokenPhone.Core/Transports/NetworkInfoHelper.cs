using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace BrokenPhone.Core.Transports;

public static class NetworkInfoHelper
{
    private static bool IsVirtualOrExcludedAdapter(NetworkInterface ni)
    {
        if (ni.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel)
            return true;
        string desc = (ni.Name + " " + ni.Description).ToLowerInvariant();
        return desc.Contains("wsl")
            || desc.Contains("hyper-v")
            || desc.Contains("vethernet")
            || desc.Contains("tailscale")
            || desc.Contains("virtualbox")
            || desc.Contains("vmware")
            || desc.Contains("bluetooth")
            || desc.Contains("vgate")
            || desc.Contains("wintun")
            || desc.Contains("wi-fi direct")
            || desc.Contains("wireguard")
            || desc.Contains("zerotier")
            || desc.Contains("hamachi")
            || desc.Contains("nordlynx")
            || desc.Contains("tap-windows")
            || desc.Contains("openvpn")
            || desc.Contains("virtual");
    }

    public static string GetPrimaryLanIpv4()
    {
        try
        {
            string? secondaryPhysical = null;
            string? lastResort = null;
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                bool excluded = IsVirtualOrExcludedAdapter(ni);

                var props = ni.GetIPProperties();
                bool hasGateway = props.GatewayAddresses.Any(g =>
                    g.Address.AddressFamily == AddressFamily.InterNetwork &&
                    !IPAddress.Any.Equals(g.Address));

                foreach (var ua in props.UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    var ip = ua.Address;
                    if (IPAddress.IsLoopback(ip)) continue;
                    byte[] b = ip.GetAddressBytes();
                    if (b[0] == 169 && b[1] == 254) continue; // APIPA
                    if (IsTailscaleIp(ip)) continue;

                    bool isWindowsIcs = b[0] == 192 && b[1] == 168 && b[2] == 137;
                    if (!excluded && !isWindowsIcs && hasGateway &&
                        (ni.NetworkInterfaceType == NetworkInterfaceType.Wireless80211 || ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet))
                    {
                        return ip.ToString();
                    }

                    if (!excluded && !isWindowsIcs)
                        secondaryPhysical ??= ip.ToString();
                    else if (!excluded || isWindowsIcs)
                        lastResort ??= ip.ToString();
                }
            }
            return secondaryPhysical ?? lastResort ?? "";
        }
        catch
        {
            return "";
        }
    }

    /// <summary>
    /// Resolves the exact local IPv4 address sharing the subnet of <paramref name="remoteAddress"/>
    /// (so LAN Discovery &amp; HELLO_ACK always advertise the reachable IP on that exact Wi-Fi / Hotspot / Ethernet link).
    /// </summary>
    public static string GetBestLocalIpForRemote(IPAddress? remoteAddress)
    {
        if (remoteAddress == null || remoteAddress.AddressFamily != AddressFamily.InterNetwork)
            return GetPrimaryLanIpv4();
        if (IPAddress.IsLoopback(remoteAddress))
            return "127.0.0.1";
        if (IsTailscaleIp(remoteAddress))
        {
            string ts = GetTailscaleIpv4();
            return string.IsNullOrWhiteSpace(ts) ? GetPrimaryLanIpv4() : ts;
        }

        try
        {
            byte[] remoteBytes = remoteAddress.GetAddressBytes();
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;

                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    if (IPAddress.IsLoopback(ua.Address) || IsTailscaleIp(ua.Address)) continue;
                    var mask = ua.IPv4Mask;
                    if (mask == null || IPAddress.Any.Equals(mask)) continue;

                    byte[] localBytes = ua.Address.GetAddressBytes();
                    byte[] maskBytes = mask.GetAddressBytes();
                    if (localBytes.Length == 4 && maskBytes.Length == 4 &&
                        (localBytes[0] & maskBytes[0]) == (remoteBytes[0] & maskBytes[0]) &&
                        (localBytes[1] & maskBytes[1]) == (remoteBytes[1] & maskBytes[1]) &&
                        (localBytes[2] & maskBytes[2]) == (remoteBytes[2] & maskBytes[2]) &&
                        (localBytes[3] & maskBytes[3]) == (remoteBytes[3] & maskBytes[3]))
                    {
                        return ua.Address.ToString();
                    }
                }
            }
        }
        catch { }

        return GetPrimaryLanIpv4();
    }

    /// <summary>Returns true if <paramref name="remoteAddress"/> belongs to any currently-Up local IPv4 subnet.</summary>
    public static bool IsRemoteOnAnyActiveLocalSubnet(IPAddress? remoteAddress)
    {
        if (remoteAddress == null || remoteAddress.AddressFamily != AddressFamily.InterNetwork)
            return false;
        if (IPAddress.IsLoopback(remoteAddress))
            return true;
        if (IsTailscaleIp(remoteAddress))
            return !string.IsNullOrWhiteSpace(GetTailscaleIpv4());

        try
        {
            byte[] remoteBytes = remoteAddress.GetAddressBytes();
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;

                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    var mask = ua.IPv4Mask;
                    if (mask == null || IPAddress.Any.Equals(mask)) continue;

                    byte[] localBytes = ua.Address.GetAddressBytes();
                    byte[] maskBytes = mask.GetAddressBytes();
                    if (localBytes.Length == 4 && maskBytes.Length == 4 &&
                        (localBytes[0] & maskBytes[0]) == (remoteBytes[0] & maskBytes[0]) &&
                        (localBytes[1] & maskBytes[1]) == (remoteBytes[1] & maskBytes[1]) &&
                        (localBytes[2] & maskBytes[2]) == (remoteBytes[2] & maskBytes[2]) &&
                        (localBytes[3] & maskBytes[3]) == (remoteBytes[3] & maskBytes[3]))
                    {
                        return true;
                    }
                }
            }
        }
        catch { }

        return false;
    }

    public static string GetTailscaleIpv4()
    {
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily == AddressFamily.InterNetwork && IsTailscaleIp(ua.Address))
                        return ua.Address.ToString();
                }
            }
        }
        catch { }

        // Secondary fallback via tailscale CLI if installed & running
        try
        {
            using var p = Process.Start(new ProcessStartInfo
            {
                FileName = "tailscale",
                Arguments = "ip -4",
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true
            });
            if (p != null && p.WaitForExit(1500))
            {
                string line = (p.StandardOutput.ReadLine() ?? "").Trim();
                if (IPAddress.TryParse(line, out var ip) && IsTailscaleIp(ip))
                    return ip.ToString();
            }
        }
        catch { }

        return "";
    }

    /// <summary>Tailscale uses RFC 6598 CGNAT range 100.64.0.0/10 (100.64.0.0 - 100.127.255.255).</summary>
    public static bool IsTailscaleIp(IPAddress ip)
    {
        if (ip.AddressFamily != AddressFamily.InterNetwork) return false;
        byte[] b = ip.GetAddressBytes();
        return b[0] == 100 && b[1] >= 64 && b[1] <= 127;
    }

    /// <summary>
    /// Resolves the physical hardware MAC address (formatted XX:XX:XX:XX:XX:XX) of the active local NIC
    /// that owns <paramref name="localIp"/>. Returns empty string for loopback, Tailscale, or virtual TUN interfaces.
    /// </summary>
    public static string GetLocalMacForIp(string? localIp)
    {
        if (string.IsNullOrWhiteSpace(localIp) || !IPAddress.TryParse(localIp.Trim(), out var targetIp))
            return "";
        if (targetIp.AddressFamily != AddressFamily.InterNetwork || IPAddress.IsLoopback(targetIp) || IsTailscaleIp(targetIp))
            return "";

        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;

                bool ownsIp = ni.GetIPProperties().UnicastAddresses.Any(ua =>
                    ua.Address.AddressFamily == AddressFamily.InterNetwork &&
                    ua.Address.Equals(targetIp));
                if (!ownsIp) continue;

                byte[] mac = ni.GetPhysicalAddress().GetAddressBytes();
                if (mac.Length == 6 && mac.Any(b => b != 0) && !mac.All(b => b == 0xFF) && (mac[0] & 0x01) == 0)
                    return string.Join(":", mac.Select(x => x.ToString("X2")));
            }
        }
        catch { }
        return "";
    }

    public static string GetLocalBluetoothMac()
    {
        // Prefer the real WinRT Bluetooth Radio hardware MAC address first
        try
        {
            var adapter = Windows.Devices.Bluetooth.BluetoothAdapter.GetDefaultAsync().AsTask().GetAwaiter().GetResult();
            if (adapter != null && adapter.BluetoothAddress != 0)
            {
                string hex = adapter.BluetoothAddress.ToString("X12");
                return $"{hex[0..2]}:{hex[2..4]}:{hex[4..6]}:{hex[6..8]}:{hex[8..10]}:{hex[10..12]}";
            }
        }
        catch { }

        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                string desc = (ni.Name + " " + ni.Description).ToLowerInvariant();
                if (!desc.Contains("bluetooth")) continue;
                var mac = ni.GetPhysicalAddress().GetAddressBytes();
                if (mac.Length == 6 && mac.Any(x => x != 0))
                    return string.Join(":", mac.Select(x => x.ToString("X2")));
            }
        }
        catch { }
        return "";
    }
}
