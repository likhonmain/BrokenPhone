package com.likhon.brokenphone.data

import android.content.Context
import android.os.Build
import com.likhon.brokenphone.protocol.ProtocolConstants
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class PairedMeshPeer(
    val deviceId: String,
    val deviceName: String,
    val deviceType: String = "PHONE", // PHONE | TABLET
    val lanIp: String = "",
    val tailscaleIp: String = "",
    val btMac: String = "",
    val meshPort: Int = ProtocolConstants.DEFAULT_MESH_TCP_PORT,
    val shareHotspot: Boolean = false
)

enum class PairingImportKind {
    INVALID, PC, ANDROID_PEER
}

data class PairingImportResult(
    val kind: PairingImportKind,
    val label: String = ""
)

class PrefsManager(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("brokenphone_prefs", Context.MODE_PRIVATE)

    val isTabletHardware: Boolean
        get() = try {
            appContext.resources.configuration.smallestScreenWidthDp >= 600
        } catch (_: Throwable) {
            false
        }

    var deviceType: String
        get() {
            val saved = prefs.getString("device_type", null)
            return if (!saved.isNullOrBlank()) saved else if (isTabletHardware) "TABLET" else "PHONE"
        }
        set(v) = prefs.edit().putString("device_type", if (v.equals("TABLET", true)) "TABLET" else "PHONE").apply()

    init {
        ensureDirectionalCapsMigrated()
    }

    private fun ensureDirectionalCapsMigrated() {
        if (prefs.getBoolean("directional_caps_v3_init", false)) return
        val tablet = isTabletHardware
        val rootCached = prefs.getBoolean("root_detected_cached", false)
        val oldMic = prefs.getBoolean("mic_enabled", true)
        val oldClip = prefs.getBoolean("clipboard_enabled", true)
        val oldFiles = prefs.getBoolean("files_enabled", true)
        prefs.edit()
            .putBoolean("send_mic", if (tablet) false else oldMic)
            .putBoolean("send_clipboard", oldClip)
            .putBoolean("recv_clipboard", oldClip)
            .putBoolean("send_files", oldFiles)
            .putBoolean("recv_files", oldFiles)
            .putBoolean("share_hotspot", !tablet && rootCached)
            .putBoolean("recv_hotspot", tablet || !rootCached)
            .putBoolean("directional_caps_v3_init", true)
            .apply()
    }

    val deviceId: String
        get() {
            var id = prefs.getString("device_id", null)
            if (id.isNullOrBlank()) {
                id = UUID.randomUUID().toString().replace("-", "").take(16)
                prefs.edit().putString("device_id", id).apply()
            }
            return id
        }

    var deviceName: String
        get() = prefs.getString("device_name", null) ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        set(v) = prefs.edit().putString("device_name", v.trim()).apply()

    var masterEnabled: Boolean
        get() = prefs.getBoolean("master_enabled", false)
        set(v) = prefs.edit().putBoolean("master_enabled", v).apply()

    // Legacy aggregate toggles (kept coherent with per-device directional Send/Receive permissions)
    var micEnabled: Boolean
        get() = sendMic
        set(v) {
            sendMic = v
            prefs.edit().putBoolean("mic_enabled", v).apply()
        }

    var clipboardEnabled: Boolean
        get() = sendClipboard || recvClipboard
        set(v) {
            sendClipboard = v
            recvClipboard = v
            prefs.edit().putBoolean("clipboard_enabled", v).apply()
        }

    var filesEnabled: Boolean
        get() = sendFiles || recvFiles
        set(v) {
            sendFiles = v
            recvFiles = v
            prefs.edit().putBoolean("files_enabled", v).apply()
        }

    // Per-Device Directional Send / Receive Controls (LOCAL ONLY — never overwritten by other devices!)
    var sendMic: Boolean
        get() = prefs.getBoolean("send_mic", !isTabletHardware)
        set(v) = prefs.edit().putBoolean("send_mic", v).putBoolean("mic_enabled", v).apply()

    var sendClipboard: Boolean
        get() = prefs.getBoolean("send_clipboard", true)
        set(v) = prefs.edit().putBoolean("send_clipboard", v).apply()

    var recvClipboard: Boolean
        get() = prefs.getBoolean("recv_clipboard", true)
        set(v) = prefs.edit().putBoolean("recv_clipboard", v).apply()

    var sendFiles: Boolean
        get() = prefs.getBoolean("send_files", true)
        set(v) = prefs.edit().putBoolean("send_files", v).apply()

    var recvFiles: Boolean
        get() = prefs.getBoolean("recv_files", true)
        set(v) = prefs.edit().putBoolean("recv_files", v).apply()

    var shareHotspot: Boolean
        get() = prefs.getBoolean("share_hotspot", !isTabletHardware && rootDetectedCached)
        set(v) = prefs.edit().putBoolean("share_hotspot", v).apply()

    var recvHotspot: Boolean
        get() = prefs.getBoolean("recv_hotspot", isTabletHardware || !rootDetectedCached)
        set(v) = prefs.edit().putBoolean("recv_hotspot", v).apply()

    var capsRevision: Long
        get() = prefs.getLong("caps_rev", 0L)
        set(v) = prefs.edit().putLong("caps_rev", v).apply()

    // Instant Hotspot host & Tier-1 client preferences
    var hotspotFallbackSsid: String
        get() = prefs.getString("hotspot_fallback_ssid", "") ?: ""
        set(v) = prefs.edit().putString("hotspot_fallback_ssid", v.trim()).apply()

    var hotspotFallbackPassphrase: String
        get() = prefs.getString("hotspot_fallback_pass", "") ?: ""
        set(v) = prefs.edit().putString("hotspot_fallback_pass", v).apply()

    var hotspotAutoOffMinutes: Int
        get() = prefs.getInt("hotspot_auto_off_min", 15).coerceIn(0, 180)
        set(v) = prefs.edit().putInt("hotspot_auto_off_min", v.coerceIn(0, 180)).apply()

    var lastSavedHotspotSsid: String
        get() = prefs.getString("last_saved_hs_ssid", "") ?: ""
        set(v) = prefs.edit().putString("last_saved_hs_ssid", v.trim()).apply()

    var lastSavedHotspotFingerprint: String
        get() = prefs.getString("last_saved_hs_fp", "") ?: ""
        set(v) = prefs.edit().putString("last_saved_hs_fp", v.trim()).apply()

    var preferredHotspotHostId: String
        get() = prefs.getString("pref_hs_host_id", "") ?: ""
        set(v) = prefs.edit().putString("pref_hs_host_id", v.trim()).apply()

    var preferredHotspotHostName: String
        get() = prefs.getString("pref_hs_host_name", "") ?: ""
        set(v) = prefs.edit().putString("pref_hs_host_name", v.trim()).apply()

    var preferredHotspotBtMac: String
        get() = prefs.getString("pref_hs_bt_mac", "") ?: ""
        set(v) = prefs.edit().putString("pref_hs_bt_mac", v.trim().uppercase()).apply()

    var localBtMacHint: String
        get() = prefs.getString("local_bt_mac_hint", "") ?: ""
        set(v) = prefs.edit().putString("local_bt_mac_hint", normalizeLanMac(v)).apply()

    // Paired Android Mesh Peers (OnePlus 15 <-> Galaxy Tab S9 <-> future phones!)
    var pairedMeshPeers: List<PairedMeshPeer>
        get() {
            val raw = prefs.getString("paired_mesh_peers_v1", null) ?: return emptyList()
            return try {
                val arr = JSONArray(raw)
                val out = mutableListOf<PairedMeshPeer>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("deviceId", "").trim()
                    if (id.isBlank() || id == deviceId) continue
                    out.add(
                        PairedMeshPeer(
                            deviceId = id,
                            deviceName = o.optString("deviceName", "Android Device").ifBlank { "Android Device" },
                            deviceType = o.optString("deviceType", "PHONE").ifBlank { "PHONE" },
                            lanIp = o.optString("lanIp", "").trim(),
                            tailscaleIp = o.optString("tailscaleIp", "").trim(),
                            btMac = o.optString("btMac", "").trim().uppercase(),
                            meshPort = o.optInt("meshPort", ProtocolConstants.DEFAULT_MESH_TCP_PORT),
                            shareHotspot = o.optBoolean("shareHotspot", false)
                        )
                    )
                }
                out
            } catch (_: Throwable) {
                emptyList()
            }
        }
        set(list) {
            val arr = JSONArray()
            list.distinctBy { it.deviceId }.filter { it.deviceId.isNotBlank() && it.deviceId != deviceId }.take(12).forEach { p ->
                arr.put(
                    JSONObject()
                        .put("deviceId", p.deviceId)
                        .put("deviceName", p.deviceName)
                        .put("deviceType", p.deviceType)
                        .put("lanIp", p.lanIp)
                        .put("tailscaleIp", p.tailscaleIp)
                        .put("btMac", p.btMac.uppercase())
                        .put("meshPort", p.meshPort)
                        .put("shareHotspot", p.shareHotspot)
                )
            }
            prefs.edit().putString("paired_mesh_peers_v1", arr.toString()).apply()
        }

    fun upsertMeshPeer(peer: PairedMeshPeer) {
        if (peer.deviceId.isBlank() || peer.deviceId == deviceId) return
        val cur = pairedMeshPeers.toMutableList()
        val idx = cur.indexOfFirst { it.deviceId == peer.deviceId || (peer.btMac.isNotBlank() && it.btMac.equals(peer.btMac, ignoreCase = true)) }
        var replacedOldId: String? = null
        val merged = if (idx >= 0) {
            val old = cur[idx]
            if (old.deviceId != peer.deviceId) replacedOldId = old.deviceId
            val m = PairedMeshPeer(
                deviceId = peer.deviceId,
                deviceName = peer.deviceName.ifBlank { old.deviceName },
                deviceType = peer.deviceType.ifBlank { old.deviceType },
                lanIp = peer.lanIp.ifBlank { old.lanIp },
                tailscaleIp = peer.tailscaleIp.ifBlank { old.tailscaleIp },
                btMac = peer.btMac.ifBlank { old.btMac }.uppercase(),
                meshPort = if (peer.meshPort in 1024..65535) peer.meshPort else old.meshPort,
                shareHotspot = peer.shareHotspot || old.shareHotspot
            )
            cur[idx] = m
            m
        } else {
            cur.add(peer)
            peer
        }
        pairedMeshPeers = cur
        if (replacedOldId != null && preferredHotspotHostId == replacedOldId) {
            preferredHotspotHostId = merged.deviceId
        }
        if (merged.shareHotspot && preferredHotspotHostId.isBlank()) {
            preferredHotspotHostId = merged.deviceId
            preferredHotspotHostName = merged.deviceName
            if (merged.btMac.isNotBlank()) preferredHotspotBtMac = merged.btMac
        } else if (preferredHotspotHostId == merged.deviceId) {
            preferredHotspotHostName = merged.deviceName
            if (merged.btMac.isNotBlank()) preferredHotspotBtMac = merged.btMac
        }
    }

    fun removeMeshPeer(targetDeviceId: String) {
        val next = pairedMeshPeers.filterNot { it.deviceId == targetDeviceId }
        pairedMeshPeers = next
        if (preferredHotspotHostId == targetDeviceId) {
            val alt = next.firstOrNull { it.shareHotspot }
            preferredHotspotHostId = alt?.deviceId ?: ""
            preferredHotspotHostName = alt?.deviceName ?: ""
            preferredHotspotBtMac = alt?.btMac ?: ""
        }
    }

    fun buildCapabilitiesJson(hotspotActive: Boolean = false, btMacOverride: String = ""): JSONObject = JSONObject()
        .put("deviceId", deviceId)
        .put("deviceName", deviceName)
        .put("deviceType", deviceType)
        .put("sendMic", sendMic)
        .put("recvMic", false)
        .put("sendClipboard", sendClipboard)
        .put("recvClipboard", recvClipboard)
        .put("sendFiles", sendFiles)
        .put("recvFiles", recvFiles)
        .put("shareHotspot", shareHotspot)
        .put("recvHotspot", recvHotspot)
        .put("hotspotActive", hotspotActive)
        .put("btMac", btMacOverride.ifBlank { localBtMacHint })
        .put("meshPort", ProtocolConstants.DEFAULT_MESH_TCP_PORT)
        .put("revision", capsRevision)

    fun buildSelfMeshPairingJson(lanIp: String, tailscaleIp: String, btMac: String): String {
        return JSONObject()
            .put("kind", "ANDROID_PEER")
            .put("deviceId", deviceId)
            .put("deviceName", deviceName)
            .put("deviceType", deviceType)
            .put("lanIp", lanIp.trim())
            .put("tailscaleIp", tailscaleIp.trim())
            .put("btMac", btMac.ifBlank { localBtMacHint }.trim().uppercase())
            .put("meshPort", ProtocolConstants.DEFAULT_MESH_TCP_PORT)
            .put("shareHotspot", shareHotspot)
            .toString()
    }

    var featureSyncRevision: Long
        get() = prefs.getLong("feature_sync_rev", 0L)
        set(v) = prefs.edit().putLong("feature_sync_rev", v).apply()

    // Two-way synced Appearance settings (Phone <-> PC)
    var themeId: String
        get() = prefs.getString("theme_id", "system") ?: "system"
        set(v) = prefs.edit().putString("theme_id", v.trim()).apply()

    var fontId: String
        get() = prefs.getString("font_id", "clean_sans") ?: "clean_sans"
        set(v) = prefs.edit().putString("font_id", v.trim()).apply()

    var accentHex: String
        get() = prefs.getString("accent_hex", "") ?: ""
        set(v) = prefs.edit().putString("accent_hex", v.trim()).apply()

    var appearanceRevision: Long
        get() = prefs.getLong("appearance_rev", 0L)
        set(v) = prefs.edit().putLong("appearance_rev", v).apply()

    // Two-way synced Module Settings revision (Tailscale, Clipboard, Mic DSP/Mode/Codec, Shared File defaults)
    var settingsSyncRevision: Long
        get() = prefs.getLong("settings_sync_rev", 0L)
        set(v) = prefs.edit().putLong("settings_sync_rev", v).apply()

    // Synced Mic controls (shared with Windows)
    var micCaptureMode: String
        get() = prefs.getString("mic_capture_mode", "AUTO") ?: "AUTO" // AUTO | ALWAYS
        set(v) = prefs.edit().putString("mic_capture_mode", if (v.equals("ALWAYS", true)) "ALWAYS" else "AUTO").apply()

    var micInputGain: Float
        get() = prefs.getFloat("mic_input_gain", 1.0f).coerceIn(0.2f, 4.0f)
        set(v) = prefs.edit().putFloat("mic_input_gain", v.coerceIn(0.2f, 4.0f)).apply()

    var micHighPass: Boolean
        get() = prefs.getBoolean("mic_high_pass", false)
        set(v) = prefs.edit().putBoolean("mic_high_pass", v).apply()

    var micNoiseGate: Boolean
        get() = prefs.getBoolean("mic_noise_gate", false)
        set(v) = prefs.edit().putBoolean("mic_noise_gate", v).apply()

    var micNoiseSuppression: Boolean
        get() = prefs.getBoolean("mic_noise_suppression", false)
        set(v) = prefs.edit().putBoolean("mic_noise_suppression", v).apply()

    // Synced PC-side staging settings (editable cleanly from either side)
    var stagingAutoCleanHours: Int
        get() = prefs.getInt("staging_auto_clean_hours", 24).coerceIn(1, 720)
        set(v) = prefs.edit().putInt("staging_auto_clean_hours", v.coerceIn(1, 720)).apply()

    var autoCopyTempDropsToClipboard: Boolean
        get() = prefs.getBoolean("auto_copy_temp_drops", false)
        set(v) = prefs.edit().putBoolean("auto_copy_temp_drops", v).apply()

    // Android-only UI feedback toggle (ON by default per user request)
    var showSyncToasts: Boolean
        get() = prefs.getBoolean("show_sync_toasts", true)
        set(v) = prefs.edit().putBoolean("show_sync_toasts", v).apply()

    // Connectivity endpoints
    var remoteTailscaleMode: Boolean
        get() = prefs.getBoolean("remote_tailscale_mode", true)
        set(v) = prefs.edit().putBoolean("remote_tailscale_mode", v).apply()

    /** LAN interface preference when both Router Wi-Fi and Mobile Hotspot are active: WIFI_FIRST | WIFI_ONLY | HOTSPOT_FIRST */
    var lanInterfaceMode: String
        get() = when (prefs.getString("lan_interface_mode", "WIFI_FIRST")?.uppercase()) {
            "WIFI_ONLY" -> "WIFI_ONLY"
            "HOTSPOT_FIRST" -> "HOTSPOT_FIRST"
            else -> "WIFI_FIRST"
        }
        set(v) {
            val clean = when (v.trim().uppercase()) {
                "WIFI_ONLY" -> "WIFI_ONLY"
                "HOTSPOT_FIRST" -> "HOTSPOT_FIRST"
                else -> "WIFI_FIRST"
            }
            prefs.edit().putString("lan_interface_mode", clean).apply()
        }

    var pcLanIp: String
        get() = prefs.getString("pc_lan_ip", "") ?: ""
        set(v) {
            val clean = v.trim()
            prefs.edit().putString("pc_lan_ip", clean).apply()
            if (clean.isNotBlank()) rememberPcLanIp(clean)
        }

    var recentPcLanIps: List<String>
        get() {
            val raw = prefs.getString("recent_pc_lan_ips", null)
            val out = mutableListOf<String>()
            if (!raw.isNullOrBlank()) {
                try {
                    val arr = JSONArray(raw)
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i).trim()
                        if (s.isNotBlank() && !out.contains(s)) out.add(s)
                    }
                } catch (_: Throwable) {}
            }
            val primary = prefs.getString("pc_lan_ip", "")?.trim().orEmpty()
            if (primary.isNotBlank() && !out.contains(primary)) out.add(0, primary)
            return out
        }
        set(list) {
            val arr = JSONArray()
            list.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(6).forEach { arr.put(it) }
            prefs.edit().putString("recent_pc_lan_ips", arr.toString()).apply()
        }

    fun rememberPcLanIp(ip: String) {
        val clean = ip.trim()
        if (clean.isBlank() || clean == "127.0.0.1" || clean.contains(':')) return
        val parts = clean.split('.')
        if (parts.size != 4) return
        val a = parts[0].toIntOrNull() ?: return
        val b = parts[1].toIntOrNull() ?: return
        if (a == 100 && b in 64..127) return // Tailscale IP belongs in pcTailscaleIp
        if (a == 169 && b == 254) return // APIPA
        val current = recentPcLanIps.toMutableList()
        if (current.firstOrNull() == clean) return
        current.removeAll { it == clean }
        current.add(0, clean)
        recentPcLanIps = current.take(6)
    }

    var pcTailscaleIp: String
        get() = prefs.getString("pc_tailscale_ip", "") ?: ""
        set(v) = prefs.edit().putString("pc_tailscale_ip", v.trim()).apply()

    var pcBtMac: String
        get() = prefs.getString("pc_bt_mac", "") ?: ""
        set(v) = prefs.edit().putString("pc_bt_mac", v.trim().uppercase()).apply()

    var pcLanMac: String
        get() = normalizeLanMac(prefs.getString("pc_lan_mac", "") ?: "")
        set(v) {
            val clean = normalizeLanMac(v)
            if (clean.isNotBlank()) prefs.edit().putString("pc_lan_mac", clean).apply()
        }

    fun normalizeLanMac(raw: String): String {
        val clean = raw.trim().replace('-', ':').uppercase()
        if (!LAN_MAC_REGEX.matches(clean)) return ""
        if (clean == "00:00:00:00:00:00" || clean == "FF:FF:FF:FF:FF:FF") return ""
        val firstOctet = clean.substring(0, 2).toIntOrNull(16) ?: return ""
        if ((firstOctet and 1) != 0) return "" // reject multicast MAC
        return clean
    }

    fun rememberPcLanMac(ip: String, mac: String) {
        val cleanMac = normalizeLanMac(mac)
        if (cleanMac.isBlank()) return
        val cleanIp = ip.trim()
        val editor = prefs.edit().putString("pc_lan_mac", cleanMac)
        if (isStorableLanIpv4(cleanIp)) {
            val mapObj = try {
                JSONObject(prefs.getString("pc_lan_mac_by_ip", "{}") ?: "{}")
            } catch (_: Throwable) {
                JSONObject()
            }
            mapObj.put(cleanIp, cleanMac)
            // Keep cache compact (at most 8 IP -> MAC entries)
            val keys = mutableListOf<String>()
            val it = mapObj.keys()
            while (it.hasNext()) keys.add(it.next())
            while (keys.size > 8) {
                val oldest = keys.removeAt(0)
                if (oldest != cleanIp) mapObj.remove(oldest)
            }
            editor.putString("pc_lan_mac_by_ip", mapObj.toString())
        }
        editor.apply()
    }

    fun getPcLanMacForIp(ip: String): String {
        val cleanIp = ip.trim()
        if (cleanIp.isBlank()) return ""
        try {
            val mapObj = JSONObject(prefs.getString("pc_lan_mac_by_ip", "{}") ?: "{}")
            val exact = normalizeLanMac(mapObj.optString(cleanIp, ""))
            if (exact.isNotBlank()) return exact
        } catch (_: Throwable) {}
        return if (cleanIp == pcLanIp) pcLanMac else ""
    }

    private fun isStorableLanIpv4(ip: String): Boolean {
        if (ip.isBlank() || ip == "127.0.0.1" || ip.contains(':')) return false
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        val c = parts[2].toIntOrNull() ?: return false
        val d = parts[3].toIntOrNull() ?: return false
        if (a !in 1..223 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
        if (a == 127) return false
        if (a == 169 && b == 254) return false
        if (a == 100 && b in 64..127) return false
        return true
    }

    var pcName: String
        get() = prefs.getString("pc_name", "") ?: ""
        set(v) = prefs.edit().putString("pc_name", v.trim()).apply()

    var udpPort: Int
        get() = prefs.getInt("udp_port", ProtocolConstants.DEFAULT_UDP_PORT)
        set(v) = prefs.edit().putInt("udp_port", v).apply()

    var tcpPort: Int
        get() = prefs.getInt("tcp_port", ProtocolConstants.DEFAULT_TCP_PORT)
        set(v) = prefs.edit().putInt("tcp_port", v).apply()

    var filePort: Int
        get() = prefs.getInt("file_port", ProtocolConstants.DEFAULT_FILE_PORT)
        set(v) = prefs.edit().putInt("file_port", v).apply()

    // Section 1: Mic settings
    var codec: String
        get() = prefs.getString("codec", "OPUS") ?: "OPUS"
        set(v) = prefs.edit().putString("codec", v).apply()

    var hardwareNoiseSuppressor: Boolean
        get() = prefs.getBoolean("hw_ns", false)
        set(v) = prefs.edit().putBoolean("hw_ns", v).apply()

    var showOverlayPill: Boolean
        get() = prefs.getBoolean("show_overlay_pill", true)
        set(v) = prefs.edit().putBoolean("show_overlay_pill", v).apply()

    var hapticFeedback: Boolean
        get() = prefs.getBoolean("haptic_feedback", true)
        set(v) = prefs.edit().putBoolean("haptic_feedback", v).apply()

    // Section 2: Clipboard settings
    var clipSyncImages: Boolean
        get() = prefs.getBoolean("clip_sync_images", true)
        set(v) = prefs.edit().putBoolean("clip_sync_images", v).apply()

    var clipIgnoreSensitive: Boolean
        get() = prefs.getBoolean("clip_ignore_sensitive", true)
        set(v) = prefs.edit().putBoolean("clip_ignore_sensitive", v).apply()

    var clipMaxImageMb: Int
        get() = prefs.getInt("clip_max_image_mb", 15).coerceIn(1, 50)
        set(v) = prefs.edit().putInt("clip_max_image_mb", v.coerceIn(1, 50)).apply()

    var clipCompressOnBluetooth: Boolean
        get() = prefs.getBoolean("clip_compress_bt", true)
        set(v) = prefs.edit().putBoolean("clip_compress_bt", v).apply()

    // Section 3: File Transfer settings (minimalist anti-clutter!)
    /** Relative path under /sdcard/ for default saves — never dumps into Downloads unless user explicitly chooses it! */
    var defaultPhoneSaveFolder: String
        get() = prefs.getString("default_phone_save_folder", "Documents/BrokenPhone") ?: "Documents/BrokenPhone"
        set(v) = prefs.edit().putString("default_phone_save_folder", v.trim().trimStart('/').ifBlank { "Documents/BrokenPhone" }).apply()

    var pinnedPhoneFolders: List<String>
        get() {
            val raw = prefs.getString("pinned_phone_folders", null)
            if (raw.isNullOrBlank()) {
                return listOf("Documents/Study", "Pictures/Saved", "Documents/Work")
            }
            return try {
                val arr = JSONArray(raw)
                val out = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i).trim().trimStart('/')
                    if (s.isNotBlank() && !out.contains(s)) out.add(s)
                }
                out
            } catch (_: Throwable) {
                listOf("Documents/Study", "Pictures/Saved", "Documents/Work")
            }
        }
        set(list) {
            val arr = JSONArray()
            list.map { it.trim().trimStart('/') }.filter { it.isNotBlank() }.distinct().take(6).forEach { arr.put(it) }
            prefs.edit().putString("pinned_phone_folders", arr.toString()).apply()
        }

    var autoShowIncomingSaveSheet: Boolean
        get() = prefs.getBoolean("auto_show_save_sheet", true)
        set(v) = prefs.edit().putBoolean("auto_show_save_sheet", v).apply()

    var inboxAutoCleanHours: Int
        get() = prefs.getInt("inbox_auto_clean_hours", 48).coerceIn(1, 720)
        set(v) = prefs.edit().putInt("inbox_auto_clean_hours", v.coerceIn(1, 720)).apply()

    /** ASK (show sleek smart-choice sheet) | FLOATING_CARD | SAVE_DEFAULT | SAVE_AS | COPY_CLIPBOARD | OPEN_DIRECT */
    var defaultPhoneToPcMode: String
        get() = prefs.getString("default_phone_to_pc_mode", "ASK") ?: "ASK"
        set(v) = prefs.edit().putString("default_phone_to_pc_mode", v.trim()).apply()

    /** Cached root detection flag so rooted devices strictly keep the LSPosed standby path. */
    var rootDetectedCached: Boolean
        get() = prefs.getBoolean("root_detected_cached", false)
        set(v) = prefs.edit().putBoolean("root_detected_cached", v).apply()

    fun buildFeaturesJson(): JSONObject = JSONObject()
        .put("micEnabled", micEnabled)
        .put("clipboardEnabled", clipboardEnabled)
        .put("filesEnabled", filesEnabled)
        .put("revision", featureSyncRevision)
        .put("sender", "PHONE")

    fun buildAppearanceJson(): JSONObject = JSONObject()
        .put("themeId", themeId)
        .put("fontId", fontId)
        .put("accentHex", accentHex)
        .put("revision", appearanceRevision)
        .put("sender", "PHONE")

    fun buildSettingsJson(): JSONObject = JSONObject()
        .put("tailscaleEnabled", remoteTailscaleMode)
        .put("clipSyncImages", clipSyncImages)
        .put("clipIgnoreSensitive", clipIgnoreSensitive)
        .put("clipCompressOnBluetooth", clipCompressOnBluetooth)
        .put("clipMaxImageMb", clipMaxImageMb)
        .put("micCaptureMode", micCaptureMode)
        .put("micCodec", codec)
        .put("micInputGain", micInputGain.toDouble())
        .put("micHighPass", micHighPass)
        .put("micNoiseGate", micNoiseGate)
        .put("micNoiseSuppression", micNoiseSuppression)
        .put("defaultPhoneToPcMode", defaultPhoneToPcMode)
        .put("stagingAutoCleanHours", stagingAutoCleanHours)
        .put("autoCopyTempDropsToClipboard", autoCopyTempDropsToClipboard)
        .put("revision", settingsSyncRevision)
        .put("sender", "PHONE")

    fun applyPairingJsonDetailed(jsonStr: String): PairingImportResult {
        return try {
            val obj = JSONObject(jsonStr.trim())
            val kind = obj.optString("kind", "").trim().uppercase()
            if (kind == "ANDROID_PEER" || (obj.has("deviceId") && !obj.has("pcName"))) {
                val peerId = obj.optString("deviceId", "").trim()
                if (peerId.isBlank() || peerId == deviceId) return PairingImportResult(PairingImportKind.INVALID)
                val peerName = obj.optString("deviceName", "Android Device").ifBlank { "Android Device" }
                val peer = PairedMeshPeer(
                    deviceId = peerId,
                    deviceName = peerName,
                    deviceType = obj.optString("deviceType", "PHONE").ifBlank { "PHONE" },
                    lanIp = obj.optString("lanIp", "").trim(),
                    tailscaleIp = obj.optString("tailscaleIp", "").trim(),
                    btMac = obj.optString("btMac", "").trim().uppercase(),
                    meshPort = obj.optInt("meshPort", ProtocolConstants.DEFAULT_MESH_TCP_PORT),
                    shareHotspot = obj.optBoolean("shareHotspot", false)
                )
                upsertMeshPeer(peer)
                return PairingImportResult(PairingImportKind.ANDROID_PEER, peerName)
            }

            val lan = obj.optString("lanIp", "")
            val lanMac = normalizeLanMac(obj.optString("lanMac", ""))
            val ts = obj.optString("tailscaleIp", "")
            val bt = obj.optString("btMac", "")
            val name = obj.optString("pcName", "")
            val udp = obj.optInt("udpPort", ProtocolConstants.DEFAULT_UDP_PORT)
            val tcp = obj.optInt("tcpPort", ProtocolConstants.DEFAULT_TCP_PORT)
            val fileP = obj.optInt("filePort", ProtocolConstants.DEFAULT_FILE_PORT)
            prefs.edit().apply {
                if (lan.isNotBlank()) putString("pc_lan_ip", lan)
                if (lanMac.isNotBlank()) putString("pc_lan_mac", lanMac)
                if (ts.isNotBlank()) putString("pc_tailscale_ip", ts)
                if (bt.isNotBlank()) putString("pc_bt_mac", bt.uppercase())
                if (name.isNotBlank()) putString("pc_name", name)
                putInt("udp_port", udp)
                putInt("tcp_port", tcp)
                putInt("file_port", fileP)
                apply()
            }
            if (lan.isNotBlank()) rememberPcLanIp(lan)
            if (lanMac.isNotBlank()) rememberPcLanMac(lan, lanMac)
            PairingImportResult(PairingImportKind.PC, name.ifBlank { "Windows PC" })
        } catch (_: Throwable) {
            PairingImportResult(PairingImportKind.INVALID)
        }
    }

    fun applyPairingJson(jsonStr: String): Boolean =
        applyPairingJsonDetailed(jsonStr).kind != PairingImportKind.INVALID

    companion object {
        private val LAN_MAC_REGEX = Regex("^[0-9A-F]{2}(:[0-9A-F]{2}){5}$")
    }
}
