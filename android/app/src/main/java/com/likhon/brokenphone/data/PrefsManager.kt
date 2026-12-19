package com.likhon.brokenphone.data

import android.content.Context
import android.os.Build
import com.likhon.brokenphone.protocol.ProtocolConstants
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class PrefsManager(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("brokenphone_prefs", Context.MODE_PRIVATE)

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

    // Two-way synced feature toggles (Phone <-> PC)
    var micEnabled: Boolean
        get() = prefs.getBoolean("mic_enabled", true)
        set(v) = prefs.edit().putBoolean("mic_enabled", v).apply()

    var clipboardEnabled: Boolean
        get() = prefs.getBoolean("clipboard_enabled", true)
        set(v) = prefs.edit().putBoolean("clipboard_enabled", v).apply()

    var filesEnabled: Boolean
        get() = prefs.getBoolean("files_enabled", true)
        set(v) = prefs.edit().putBoolean("files_enabled", v).apply()

    var featureSyncRevision: Long
        get() = prefs.getLong("feature_sync_rev", 0L)
        set(v) = prefs.edit().putLong("feature_sync_rev", v).apply()

    // Two-way synced Appearance settings (Phone <-> PC)
    var themeId: String
        get() = prefs.getString("theme_id", "obsidian_lime") ?: "obsidian_lime"
        set(v) = prefs.edit().putString("theme_id", v.trim()).apply()

    var fontId: String
        get() = prefs.getString("font_id", "jakarta") ?: "jakarta"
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

    var pcLanIp: String
        get() = prefs.getString("pc_lan_ip", "") ?: ""
        set(v) = prefs.edit().putString("pc_lan_ip", v.trim()).apply()

    var pcTailscaleIp: String
        get() = prefs.getString("pc_tailscale_ip", "") ?: ""
        set(v) = prefs.edit().putString("pc_tailscale_ip", v.trim()).apply()

    var pcBtMac: String
        get() = prefs.getString("pc_bt_mac", "") ?: ""
        set(v) = prefs.edit().putString("pc_bt_mac", v.trim().uppercase()).apply()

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

    fun applyPairingJson(jsonStr: String): Boolean {
        return try {
            val obj = JSONObject(jsonStr.trim())
            val lan = obj.optString("lanIp", "")
            val ts = obj.optString("tailscaleIp", "")
            val bt = obj.optString("btMac", "")
            val name = obj.optString("pcName", "")
            val udp = obj.optInt("udpPort", ProtocolConstants.DEFAULT_UDP_PORT)
            val tcp = obj.optInt("tcpPort", ProtocolConstants.DEFAULT_TCP_PORT)
            val fileP = obj.optInt("filePort", ProtocolConstants.DEFAULT_FILE_PORT)
            prefs.edit().apply {
                if (lan.isNotBlank()) putString("pc_lan_ip", lan)
                if (ts.isNotBlank()) putString("pc_tailscale_ip", ts)
                if (bt.isNotBlank()) putString("pc_bt_mac", bt.uppercase())
                if (name.isNotBlank()) putString("pc_name", name)
                putInt("udp_port", udp)
                putInt("tcp_port", tcp)
                putInt("file_port", fileP)
                apply()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }
}
