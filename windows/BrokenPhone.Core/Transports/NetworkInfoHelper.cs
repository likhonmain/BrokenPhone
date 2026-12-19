using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace BrokenPhone.Core.Transports;

public static class NetworkInfoHelper
{
    public static string GetPrimaryLanIpv4()
    {
        try
        {
            string? fallback = null;
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;
                string desc = (ni.Name + " " + ni.Description).ToLowerInvariant();
                if (desc.Contains("wsl") || desc.Contains("hyper-v") || desc.Contains("vethernet")
                    || desc.Contains("tailscale") || desc.Contains("virtualbox") || desc.Contains("vmware")
                    || desc.Contains("bluetooth") || desc.Contains("vgate"))
                    continue;

                var props = ni.GetIPProperties();
                bool hasGateway = props.GatewayAddresses.Any(g => g.Address.AddressFamily == AddressFamily.InterNetwork);

                foreach (var ua in props.UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    var ip = ua.Address;
                    if (IPAddress.IsLoopback(ip)) continue;
                    byte[] b = ip.GetAddressBytes();
                    if (b[0] == 169 && b[1] == 254) continue; // APIPA
                    if (IsTailscaleIp(ip)) continue;

                    if (hasGateway && (ni.NetworkInterfaceType == NetworkInterfaceType.Wireless80211 || ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet))
                        return ip.ToString();
                    fallback ??= ip.ToString();
                }
            }
            return fallback ?? "";
        }
        catch
        {
            return "";
        }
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
