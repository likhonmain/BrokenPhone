package com.likhon.brokenphone.hotspot

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.util.ToastHelper
import java.security.MessageDigest

/**
 * Tier 1 Instant Hotspot Client for UNROOTED Android Tablets / Secondary Phones (e.g. Galaxy Tab S9):
 * 1) Receives live SSID + passphrase from the paired Hotspot Host (e.g. OnePlus 15 over Bluetooth RFCOMM).
 * 2) First time (or if password changed): opens Android's official 1-tap ACTION_WIFI_ADD_NETWORKS sheet
 *    so One UI saves the SSID + passphrase into permanent Saved Networks with zero typing, AND registers
 *    a backup WifiNetworkSuggestion (full system-wide internet, NEVER uses restricted WifiNetworkSpecifier!).
 * 3) Every time after:
 *    - If Wi-Fi is ON and offline (normal class scenario): triggers a quick Wi-Fi scan nudge so One UI
 *      auto-connects to the saved hotspot in ~3-6 seconds with ZERO prompts and FULL system-wide internet!
 *    - If Wi-Fi is OFF or already connected to a different weak Wi-Fi (or doesn't auto-join within 8s):
 *      opens Android's non-intrusive Settings.Panel.ACTION_INTERNET_CONNECTIVITY bottom sheet over the
 *      current app so switching is 1 tap!
 */
class HotspotClientController(
    private val context: Context,
    private val prefs: PrefsManager
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var monitorGen = 0L

    @SuppressLint("MissingPermission")
    fun applyHotspotReady(status: HotspotStatusInfo, fromUserAction: Boolean = true) {
        if (!prefs.recvHotspot) return
        val ssid = status.ssid.trim()
        val passphrase = status.passphrase
        val security = status.security.trim().uppercase()

        if (!status.active || ssid.isBlank()) {
            if (!status.active) {
                ToastHelper.showNow(context, "Hotspot turned off on ${status.hostDeviceName.ifBlank { "Host" }}")
            } else {
                ToastHelper.showNow(context, status.detail.ifBlank { "Hotspot active, but SSID was empty" }, longDuration = true)
            }
            return
        }

        val wifiMgr = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiMgr == null) {
            ToastHelper.showNow(context, "Wi-Fi service unavailable on this device")
            return
        }

        // Already connected to this exact hotspot? Done!
        if (isConnectedToSsid(ssid)) {
            ToastHelper.showNow(context, "Already connected to $ssid ✓")
            return
        }

        // Build official WifiNetworkSuggestion (gives full system-wide internet, never WifiNetworkSpecifier!)
        val suggestion = buildSuggestion(ssid, passphrase, security)

        // Register background suggestion cleanly (best-effort backup)
        if (suggestion != null) {
            try {
                wifiMgr.removeNetworkSuggestions(listOf(suggestion))
                wifiMgr.addNetworkSuggestions(listOf(suggestion))
            } catch (t: Throwable) {
                Log.d("BrokenPhone", "WifiNetworkSuggestion skipped: ${t.message}")
            }
        }

        val fingerprint = sha256Hex("$ssid|$passphrase|$security")
        val alreadySaved = fingerprint == prefs.lastSavedHotspotFingerprint && prefs.lastSavedHotspotSsid == ssid

        // Step 1: First-time (or changed password) -> launch 1-tap system Save Wi-Fi sheet (zero typing!)
        if (!alreadySaved && Build.VERSION.SDK_INT >= 30 && suggestion != null) {
            val launched = launchAddWifiNetworksSheet(suggestion)
            if (launched) {
                prefs.lastSavedHotspotSsid = ssid
                prefs.lastSavedHotspotFingerprint = fingerprint
                ToastHelper.showNow(context, "Tap Save once to enable auto-connect to $ssid", longDuration = true)
                return
            }
        }

        // Step 2: If Wi-Fi is OFF or stuck on a DIFFERENT active Wi-Fi network -> open 1-tap Internet Panel
        val wifiEnabled = try { wifiMgr.isWifiEnabled } catch (_: Throwable) { true }
        val connectedOtherWifi = isConnectedToAnyOtherWifi(ssid)
        if (!wifiEnabled || connectedOtherWifi) {
            val hint = if (!wifiEnabled) "Turn on Wi-Fi to join $ssid" else "Tap $ssid to switch from current Wi-Fi"
            ToastHelper.showNow(context, hint, longDuration = true)
            if (fromUserAction) launchInternetPanel()
            return
        }

        // Step 3: Everyday Tier 1 flow (Wi-Fi ON & offline in class) -> nudge scan & watch auto-connect!
        @Suppress("DEPRECATION")
        runCatching { wifiMgr.startScan() }
        ToastHelper.showNow(context, "Hotspot '$ssid' is ON — joining automatically…")

        val gen = ++monitorGen
        watchForAutoConnect(gen, ssid, fromUserAction, attempt = 0)
    }

    private fun watchForAutoConnect(gen: Long, ssid: String, allowPanelFallback: Boolean, attempt: Int) {
        if (gen != monitorGen) return
        if (isConnectedToSsid(ssid)) {
            ToastHelper.showNow(context, "Connected to $ssid ✓")
            return
        }
        if (attempt >= 8) {
            // Friendly safety net after ~8 seconds if OS scan hasn't auto-joined yet
            ToastHelper.showNow(context, "Tap $ssid to finish connecting", longDuration = true)
            if (allowPanelFallback) launchInternetPanel()
            return
        }
        mainHandler.postDelayed({
            watchForAutoConnect(gen, ssid, allowPanelFallback, attempt + 1)
        }, 1000L)
    }

    private fun buildSuggestion(ssid: String, passphrase: String, security: String): WifiNetworkSuggestion? {
        return try {
            val b = WifiNetworkSuggestion.Builder()
                .setSsid(ssid)
                .setIsAppInteractionRequired(false)
            if (passphrase.isNotEmpty() && security != "OPEN") {
                if (security.contains("WPA3") && !security.contains("WPA2")) {
                    b.setWpa3Passphrase(passphrase)
                } else {
                    b.setWpa2Passphrase(passphrase)
                }
            }
            if (Build.VERSION.SDK_INT >= 30) {
                b.setPriority(100)
            }
            b.build()
        } catch (t: Throwable) {
            Log.w("BrokenPhone", "Failed building WifiNetworkSuggestion: ${t.message}")
            null
        }
    }

    private fun launchAddWifiNetworksSheet(suggestion: WifiNetworkSuggestion): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        return try {
            val intent = Intent(Settings.ACTION_WIFI_ADD_NETWORKS).apply {
                putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(suggestion))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            Log.w("BrokenPhone", "ACTION_WIFI_ADD_NETWORKS launch failed: ${t.message}")
            false
        }
    }

    fun launchInternetPanel(): Boolean {
        return try {
            val action = if (Build.VERSION.SDK_INT >= 29) {
                Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            } else {
                Settings.ACTION_WIFI_SETTINGS
            }
            val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            try {
                context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun isConnectedToSsid(targetSsid: String): Boolean {
        val current = getCurrentConnectedWifiSsid() ?: return false
        return current.equals(targetSsid, ignoreCase = false)
    }

    @SuppressLint("MissingPermission")
    private fun isConnectedToAnyOtherWifi(targetSsid: String): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return false
        val current = getCurrentConnectedWifiSsid()
        // If connected to Wi-Fi and SSID isn't target (or unknown), treat as connected to another Wi-Fi
        return current.isNullOrBlank() || !current.equals(targetSsid, ignoreCase = false)
    }

    @SuppressLint("MissingPermission")
    private fun getCurrentConnectedWifiSsid(): String? {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null && Build.VERSION.SDK_INT >= 31) {
                val active = cm.activeNetwork
                val caps = active?.let { cm.getNetworkCapabilities(it) }
                val wifiInfo = caps?.transportInfo as? WifiInfo
                val raw = wifiInfo?.ssid?.removeSurrounding("\"")
                if (!raw.isNullOrBlank() && raw != "<unknown ssid>") return raw
            }
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val raw = wm?.connectionInfo?.ssid?.removeSurrounding("\"")
            if (!raw.isNullOrBlank() && raw != "<unknown ssid>") return raw
        } catch (_: Throwable) {}
        return null
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
