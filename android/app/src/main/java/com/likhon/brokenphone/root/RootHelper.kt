package com.likhon.brokenphone.root

import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

object RootHelper {
    data class RootResult(val ok: Boolean, val output: String)

    private val IPV4_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val MAC_REGEX = Regex("^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")
    private val IFACE_REGEX = Regex("^[a-zA-Z0-9_.-]{1,20}$")

    fun isRootAvailable(): Boolean {
        val r = runSuWithTimeout("id", timeoutMs = 2_500L)
        return r.ok && r.output.contains("uid=0")
    }

    /**
     * Seeds or refreshes a Layer-2 ARP neighbor entry (`ip neigh replace`) on a rooted phone.
     * Recovers immediately when a PC Wi-Fi adapter (e.g. MediaTek MT7921) drops incoming broadcast
     * ARP requests (`ReceivedBroadcastPackets == 0`), leaving the phone stuck on `INCOMPLETE` /
     * `Destination Host Unreachable` while PC -> Phone unicast wake packets still arrive.
     */
    fun seedArpNeighbor(ip: String, mac: String, iface: String = "wlan0"): RootResult {
        val cleanIp = ip.trim()
        if (!IPV4_REGEX.matches(cleanIp)) return RootResult(false, "invalid ip")
        val octets = cleanIp.split('.').mapNotNull { it.toIntOrNull() }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return RootResult(false, "invalid ip octets")
        val a = octets[0]
        val b = octets[1]
        if (a !in 1..223 || a == 127 || (a == 169 && b == 254) || (a == 100 && b in 64..127)) {
            return RootResult(false, "non-lan ip")
        }

        val cleanMac = mac.trim().replace('-', ':').lowercase()
        if (!MAC_REGEX.matches(cleanMac) || cleanMac == "00:00:00:00:00:00" || cleanMac == "ff:ff:ff:ff:ff:ff") {
            return RootResult(false, "invalid mac")
        }
        val firstByte = cleanMac.substring(0, 2).toIntOrNull(16) ?: return RootResult(false, "invalid mac")
        if ((firstByte and 1) != 0) return RootResult(false, "multicast mac")

        val cleanIface = iface.trim().ifBlank { "wlan0" }
        if (!IFACE_REGEX.matches(cleanIface)) return RootResult(false, "invalid iface")

        return runSuWithTimeout(
            "ip neigh replace $cleanIp lladdr $cleanMac nud reachable dev $cleanIface",
            timeoutMs = 2_500L
        )
    }

    /**
     * Applies KernelSU Next root optimizations for Android 10-16 / OxygenOS 16:
     * - Whitelists BrokenPhone from Doze & aggressive OEM background freezer (OPlus Athena/Hans)
     * - Grants runtime permissions (RECORD_AUDIO, BLUETOOTH_*, POST_NOTIFICATIONS, READ_PHONE_STATE)
     * - Grants SYSTEM_ALERT_WINDOW, READ_CLIPBOARD, WRITE_CLIPBOARD, MANAGE_EXTERNAL_STORAGE,
     *   and REQUEST_INSTALL_PACKAGES so Mic, Background Clipboard, Direct Folder Saves, and
     *   1-tap APK install work with zero manual hunting in Android Settings.
     */
    fun applyRootOptimizations(packageName: String): RootResult {
        val cmds = listOf(
            "dumpsys deviceidle whitelist +$packageName",
            "cmd appops set $packageName RUN_IN_BACKGROUND allow",
            "cmd appops set $packageName RUN_ANY_IN_BACKGROUND allow",
            "cmd appops set $packageName SYSTEM_ALERT_WINDOW allow",
            "cmd appops set $packageName START_FOREGROUND allow 2>/dev/null || true",
            "cmd appops set $packageName RECORD_AUDIO allow",
            "cmd appops set --uid $packageName RECORD_AUDIO allow",
            "cmd appops set $packageName WAKE_LOCK allow",
            "cmd appops set --uid $packageName WAKE_LOCK allow",
            "cmd appops set $packageName READ_CLIPBOARD allow",
            "cmd appops set $packageName WRITE_CLIPBOARD allow",
            "cmd appops set $packageName MANAGE_EXTERNAL_STORAGE allow",
            "cmd appops set $packageName REQUEST_INSTALL_PACKAGES allow",
            "am set-standby-bucket $packageName active",
            "if [ -f /data/oplus/os/battery/allow_prohibit_app.xml ] && ! grep -q '$packageName' /data/oplus/os/battery/allow_prohibit_app.xml; then sed -i 's|</gs>|<allow>$packageName</allow></gs>|' /data/oplus/os/battery/allow_prohibit_app.xml; fi",
            "for f in /data/oplus/os/battery/not_restrict.xml /data/oplus/os/battery/notify_whitelist.xml /data/oplus/os/battery/startinfo_white.xml; do if [ -f \"\$f\" ] && ! grep -q '$packageName' \"\$f\"; then sed -i 's|</gs>|<p att=\"$packageName\" /></gs>|' \"\$f\"; fi; done",
            "UID=\$(stat -c %u /data/data/$packageName 2>/dev/null); if [ -n \"\$UID\" ] && [ -f \"/sys/fs/cgroup/apps/uid_\$UID/cgroup.freeze\" ]; then echo 0 > \"/sys/fs/cgroup/apps/uid_\$UID/cgroup.freeze\"; fi",
            "pm grant $packageName android.permission.RECORD_AUDIO 2>/dev/null || true",
            "pm grant $packageName android.permission.POST_NOTIFICATIONS 2>/dev/null || true",
            "pm grant $packageName android.permission.BLUETOOTH_CONNECT 2>/dev/null || true",
            "pm grant $packageName android.permission.BLUETOOTH_SCAN 2>/dev/null || true",
            "pm grant $packageName android.permission.READ_PHONE_STATE 2>/dev/null || true"
        ).joinToString(" ; ")
        return runSu(cmds)
    }

    /** Silently installs a staged APK via root (`pm install -r`) so user can 1-tap Install & Delete with zero clutter. */
    fun installApkWithRoot(apkAbsolutePath: String): RootResult {
        val escaped = apkAbsolutePath.replace("'", "'\\''")
        return runSu("pm install -r '$escaped'")
    }

    fun isDozeWhitelisted(packageName: String): Boolean {
        val r = runSu("dumpsys deviceidle whitelist")
        return r.ok && r.output.contains(packageName)
    }

    fun runSu(command: String): RootResult = runSuWithTimeout(command, timeoutMs = 15_000L)

    fun runSuWithTimeout(command: String, timeoutMs: Long): RootResult {
        var proc: Process? = null
        return try {
            proc = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val sb = StringBuilder()
            val reader = Thread({
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                        var line: String?
                        while (br.readLine().also { line = it } != null) {
                            sb.appendLine(line)
                        }
                    }
                } catch (_: Throwable) {}
            }, "BrokenPhone-SuRead").apply {
                isDaemon = true
                start()
            }
            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                reader.join(200)
                return RootResult(false, "su timeout")
            }
            reader.join(300)
            RootResult(proc.exitValue() == 0, sb.toString().trim())
        } catch (t: Throwable) {
            try { proc?.destroyForcibly() } catch (_: Throwable) {}
            RootResult(false, t.message ?: "su failed")
        }
    }
}
