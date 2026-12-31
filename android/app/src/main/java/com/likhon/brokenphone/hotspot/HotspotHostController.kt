package com.likhon.brokenphone.hotspot

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyManager
import android.util.Log
import com.likhon.brokenphone.audio.MicYieldCoordinator
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.protocol.ProtocolConstants
import com.likhon.brokenphone.root.RootHelper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

data class HotspotStatusInfo(
    val ok: Boolean,
    val active: Boolean,
    val ssid: String = "",
    val passphrase: String = "",
    val security: String = "WPA2",
    val band: String = "5GHz",
    val batteryPct: Int = -1,
    val networkType: String = "",
    val hostDeviceId: String = "",
    val hostDeviceName: String = "",
    val detail: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("ok", ok)
        .put("active", active)
        .put("ssid", ssid)
        .put("passphrase", passphrase)
        .put("security", security)
        .put("band", band)
        .put("batteryPct", batteryPct)
        .put("networkType", networkType)
        .put("hostDeviceId", hostDeviceId)
        .put("hostDeviceName", hostDeviceName)
        .put("detail", detail)

    companion object {
        fun fromJson(j: JSONObject): HotspotStatusInfo = HotspotStatusInfo(
            ok = j.optBoolean("ok", false),
            active = j.optBoolean("active", false),
            ssid = j.optString("ssid", ""),
            passphrase = j.optString("passphrase", ""),
            security = j.optString("security", "WPA2"),
            band = j.optString("band", "5GHz"),
            batteryPct = j.optInt("batteryPct", -1),
            networkType = j.optString("networkType", ""),
            hostDeviceId = j.optString("hostDeviceId", ""),
            hostDeviceName = j.optString("hostDeviceName", ""),
            detail = j.optString("detail", "")
        )
    }
}

/**
 * Host-side Instant Hotspot Controller (for rooted / LSPosed phones like OnePlus 15):
 * 1) Primary path: UID-authenticated loopback IPC to BrokenPhoneHook inside system_server (127.0.0.1:48898),
 *    which invokes real TetheringManager.startTethering / stopTethering + WifiManager.getSoftApConfiguration()
 *    even while screen-off & locked in your pocket!
 * 2) Fallback path: KernelSU root shell (`cmd tethering start/stop` + `dumpsys wifi` SoftAp extraction
 *    + optional saved fallback SSID/passphrase in PrefsManager).
 */
class HotspotHostController(
    private val context: Context,
    private val prefs: PrefsManager,
    private val onStatusChanged: (HotspotStatusInfo) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var autoOffRunnable: Runnable? = null

    @Volatile var lastStatus: HotspotStatusInfo = HotspotStatusInfo(
        ok = true,
        active = false,
        hostDeviceId = prefs.deviceId,
        hostDeviceName = prefs.deviceName
    )
        private set

    fun queryStatus(): HotspotStatusInfo {
        val raw = callHookBridge("HOTSPOT_STATUS") ?: queryViaRootFallback()
        val enriched = enrichTelemetry(raw)
        lastStatus = enriched
        return enriched
    }

    fun handleRemoteCommand(action: String, autoOffMinutes: Int = 0): HotspotStatusInfo {
        if (!prefs.shareHotspot) {
            return enrichTelemetry(
                HotspotStatusInfo(
                    ok = false,
                    active = lastStatus.active,
                    detail = "Share Instant Hotspot (Send) is turned off on ${prefs.deviceName}."
                )
            )
        }

        val normalized = action.trim().uppercase()
        val result = when (normalized) {
            "START" -> {
                cancelAutoOff()
                val res = callHookBridge("HOTSPOT_START") ?: toggleViaRootFallback(enable = true)
                val enriched = enrichTelemetry(res)
                if (enriched.ok && enriched.active && autoOffMinutes > 0) {
                    scheduleAutoOff(autoOffMinutes.coerceIn(1, 180))
                }
                enriched
            }
            "STOP" -> {
                cancelAutoOff()
                val res = callHookBridge("HOTSPOT_STOP") ?: toggleViaRootFallback(enable = false)
                enrichTelemetry(res)
            }
            else -> queryStatus()
        }

        lastStatus = result
        onStatusChanged(result)
        return result
    }

    private fun scheduleAutoOff(minutes: Int) {
        cancelAutoOff()
        val r = Runnable {
            Thread({
                try {
                    val res = callHookBridge("HOTSPOT_STOP") ?: toggleViaRootFallback(enable = false)
                    val enriched = enrichTelemetry(res)
                    lastStatus = enriched
                    onStatusChanged(enriched)
                } catch (_: Throwable) {}
            }, "BrokenPhone-HotspotAutoOff").apply {
                isDaemon = true
                start()
            }
        }
        autoOffRunnable = r
        mainHandler.postDelayed(r, minutes * 60_000L)
    }

    fun cancelAutoOff() {
        autoOffRunnable?.let { mainHandler.removeCallbacks(it) }
        autoOffRunnable = null
    }

    private fun callHookBridge(cmd: String): HotspotStatusInfo? {
        for (attempt in 0..1) {
            try {
                Socket().use { s ->
                    s.tcpNoDelay = true
                    s.connect(InetSocketAddress("127.0.0.1", ProtocolConstants.HOTSPOT_IPC_PORT), 400)
                    s.soTimeout = 5500
                    val tok = MicYieldCoordinator.hotspotIpcToken
                    val wire = if (tok.isNotBlank()) "$cmd|$tok\n" else "$cmd\n"
                    s.getOutputStream().write(wire.toByteArray(Charsets.UTF_8))
                    s.getOutputStream().flush()
                    val line = BufferedReader(InputStreamReader(s.getInputStream())).readLine() ?: return null
                    val j = JSONObject(line)
                    val info = HotspotStatusInfo.fromJson(j)
                    if (!info.ok && info.detail.contains("Unauthorized", ignoreCase = true) && attempt == 0) {
                        // Hook just pushed its per-boot token over 48899 — wait briefly and retry once!
                        try { Thread.sleep(120L) } catch (_: InterruptedException) {}
                        return@use
                    }
                    if (info.ssid.isNotBlank()) {
                        prefs.hotspotFallbackSsid = info.ssid
                        if (info.passphrase.isNotBlank()) prefs.hotspotFallbackPassphrase = info.passphrase
                    }
                    return info
                }
            } catch (t: Throwable) {
                Log.d("BrokenPhone", "Hotspot LSPosed bridge unavailable for $cmd: ${t.message}")
                return null
            }
        }
        return null
    }

    private fun toggleViaRootFallback(enable: Boolean): HotspotStatusInfo {
        if (!RootHelper.isRootAvailable()) {
            return HotspotStatusInfo(
                ok = false,
                active = false,
                detail = "Requires LSPosed (recommended) or Root on ${prefs.deviceName} to toggle Hotspot."
            )
        }
        val verb = if (enable) "start" else "stop"
        var r = RootHelper.runSu("cmd tethering $verb wifi 2>&1 || cmd tethering $verb 0 2>&1")
        if (!r.ok && enable) {
            r = RootHelper.runSu("cmd tethering $verb 0 2>&1")
        }
        try { Thread.sleep(if (enable) 1500L else 800L) } catch (_: InterruptedException) {}
        val status = queryViaRootFallback()
        return status.copy(
            ok = if (enable) status.active else !status.active,
            detail = if (enable && status.active) "Hotspot active (root)" else if (!enable && !status.active) "Hotspot stopped (root)" else r.output.take(120)
        )
    }

    private fun queryViaRootFallback(): HotspotStatusInfo {
        var active = false
        var ssid = prefs.hotspotFallbackSsid
        var passphrase = prefs.hotspotFallbackPassphrase
        var security = "WPA2"

        if (RootHelper.isRootAvailable()) {
            val dump = RootHelper.runSu("dumpsys wifi | grep -E 'SoftApConfiguration|mWifiApState|curState=StartedState|SSID=|Passphrase=' | head -n 40")
            if (dump.ok) {
                val text = dump.output
                if (text.contains("StartedState", ignoreCase = true) || text.contains("mWifiApState: 13")) {
                    active = true
                }
                Regex("SSID=\\\"?([^,\\\"\\n]+)\\\"?").find(text)?.groupValues?.getOrNull(1)?.trim()?.let {
                    if (it.isNotBlank() && it != "null") ssid = it
                }
                Regex("Passphrase=\\\"?([^,\\\"\\n]+)\\\"?").find(text)?.groupValues?.getOrNull(1)?.trim()?.let {
                    if (it.isNotBlank() && it != "null" && it != "<hidden>" && it != "*") passphrase = it
                }
                if (text.contains("WPA3_SAE", ignoreCase = true) && !text.contains("TRANSITION", ignoreCase = true)) {
                    security = "WPA3"
                }
            }
        }

        return HotspotStatusInfo(
            ok = true,
            active = active,
            ssid = ssid,
            passphrase = passphrase,
            security = security,
            band = "5GHz",
            detail = if (active) "Hotspot active" else "Hotspot off"
        )
    }

    @SuppressLint("MissingPermission")
    private fun enrichTelemetry(raw: HotspotStatusInfo): HotspotStatusInfo {
        val bat = try {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        } catch (_: Throwable) { -1 }

        val netType = try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNet = cm?.activeNetwork
            val caps = activeNet?.let { cm.getNetworkCapabilities(it) }
            when {
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> {
                    val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                    @Suppress("DEPRECATION")
                    when (tm?.dataNetworkType) {
                        TelephonyManager.NETWORK_TYPE_NR -> "5G"
                        TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
                        else -> "Mobile Data"
                    }
                }
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
                else -> "Cellular"
            }
        } catch (_: Throwable) { "Mobile" }

        return raw.copy(
            ssid = raw.ssid.ifBlank { prefs.hotspotFallbackSsid },
            passphrase = raw.passphrase.ifBlank { prefs.hotspotFallbackPassphrase },
            batteryPct = if (bat in 0..100) bat else raw.batteryPct,
            networkType = netType,
            hostDeviceId = prefs.deviceId,
            hostDeviceName = prefs.deviceName
        )
    }
}
