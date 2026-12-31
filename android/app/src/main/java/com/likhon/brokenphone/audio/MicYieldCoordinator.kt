package com.likhon.brokenphone.audio

import android.content.Context
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import com.likhon.brokenphone.protocol.ProtocolConstants
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 3-Tier Mic Yield Coordinator:
 * 1) LSPosed/Vector Pre-Emptive Yield IPC Server (127.0.0.1:48899):
 *    Receives synchronous "YIELD:<pkg>" BEFORE another app opens the HAL, executes onImmediateRelease(),
 *    writes "ACK" back in <15ms, and tracks "RESUME:<pkg>" when that app finishes.
 * 2) Android AudioManager.AudioRecordingCallback (detects isClientSilenced() fallback).
 * 3) Telephony & AudioMode monitor (detects phone calls / VoIP ringtone / MODE_IN_CALL / MODE_IN_COMMUNICATION).
 */
class MicYieldCoordinator(
    private val context: Context,
    private val onImmediateRelease: () -> Long, // returns release duration in microseconds
    private val onYieldStateChanged: (yielded: Boolean, yieldedBy: String) -> Unit,
    private val onHookConfirmedAlive: () -> Unit
) {
    companion object {
        @Volatile var hotspotIpcToken: String = ""
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val running = AtomicBoolean(false)
    private val activeCompetingApps = ConcurrentHashMap<String, Long>()
    @Volatile private var inCallOrComm = false
    @Volatile private var silencedByFramework = false
    @Volatile private var currentlyYielded = false
    @Volatile private var currentYieldReason = ""
    @Volatile var hookAlive = false
        private set
    @Volatile var lastYieldReleaseUs: Long = 0L
        private set

    private var ipcServer: ServerSocket? = null
    private var ipcThread: Thread? = null
    private var modeListener: AudioManager.OnModeChangedListener? = null
    private var telephonyCb: Any? = null
    private var pendingResumeRunnable: Runnable? = null
    private var pendingSilenceClearRunnable: Runnable? = null
    @Volatile private var lastSilenceTriggerMs: Long = 0L
    @Volatile private var silenceHoldUntilMs: Long = 0L
    @Volatile private var consecutiveSilenceCount: Int = 0

    private val staleYieldWatchdog = object : Runnable {
        override fun run() {
            if (!running.get()) return
            refreshSystemCallState()
            if (activeCompetingApps.isNotEmpty() && !inCallOrComm) {
                val cutoff = System.currentTimeMillis() - 15_000L
                val anyActiveRec = try {
                    audioManager.activeRecordingConfigurations.isNotEmpty()
                } catch (_: Throwable) { true }
                if (!anyActiveRec && audioManager.mode == AudioManager.MODE_NORMAL) {
                    if (activeCompetingApps.entries.removeIf { it.value < cutoff }) {
                        reevaluateYieldState()
                    }
                }
            }
            mainHandler.postDelayed(this, 3000L)
        }
    }

    /**
     * Re-polls live AudioManager mode, TelephonyManager call state, and recording silence flags.
     * Prevents BrokenPhone from staying permanently stuck in "Paused (Phone / VoIP Call)" if a
     * call ended while the OS proxied or dropped async Binder mode/telephony callbacks.
     */
    fun refreshSystemCallState() {
        var changed = false
        try {
            val mode = audioManager.mode
            val modeBusy = (mode == AudioManager.MODE_IN_CALL
                    || mode == AudioManager.MODE_RINGTONE
                    || mode == AudioManager.MODE_IN_COMMUNICATION)
            var telBusy = false
            try {
                @Suppress("DEPRECATION")
                val cs = telephonyManager?.callState ?: TelephonyManager.CALL_STATE_IDLE
                telBusy = cs != TelephonyManager.CALL_STATE_IDLE
            } catch (_: Throwable) {}

            val liveInCall = modeBusy || telBusy
            if (liveInCall != inCallOrComm) {
                inCallOrComm = liveInCall
                if (liveInCall) onImmediateRelease()
                changed = true
            }
        } catch (_: Throwable) {}

        if (silencedByFramework) {
            val now = System.currentTimeMillis()
            val canClear = (hookAlive || activeCompetingApps.isNotEmpty()) || now >= silenceHoldUntilMs
            if (canClear) {
                val stillSilenced = try {
                    audioManager.activeRecordingConfigurations.any { it.isClientSilenced }
                } catch (_: Throwable) { false }
                if (!stillSilenced) {
                    silencedByFramework = false
                    changed = true
                }
            }
        }

        if (changed) {
            reevaluateYieldState()
        }
    }

    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            val silenced = configs.any { it.isClientSilenced }
            if (silenced) {
                if (!silencedByFramework) {
                    silencedByFramework = true
                    onImmediateRelease()
                    cancelPendingSilenceClear()
                    // On rooted LSPosed phones, YIELD/RESUME IPC handles exact handoff (1500ms safety fallback).
                    // On non-rooted phones, stopping our own AudioRecord immediately fires onRecordingConfigChanged([])
                    // (~20ms later), so we MUST enforce silenceHoldUntilMs (4s -> 8s -> 12s) and ignore the empty
                    // config callback caused by our own release instead of thrashing while WhatsApp/Camera records.
                    val now = System.currentTimeMillis()
                    val delayMs = if (hookAlive || activeCompetingApps.isNotEmpty()) {
                        silenceHoldUntilMs = 0L
                        1500L
                    } else {
                        if (now - lastSilenceTriggerMs < 25_000L) {
                            consecutiveSilenceCount = (consecutiveSilenceCount + 1).coerceAtMost(3)
                        } else {
                            consecutiveSilenceCount = 1
                        }
                        lastSilenceTriggerMs = now
                        val backoff = 4_000L * consecutiveSilenceCount
                        silenceHoldUntilMs = now + backoff
                        backoff
                    }
                    val r = Runnable {
                        if (silencedByFramework && activeCompetingApps.isEmpty() && !inCallOrComm) {
                            val stillSilenced = try {
                                audioManager.activeRecordingConfigurations.any { it.isClientSilenced }
                            } catch (_: Throwable) { false }
                            if (!stillSilenced) {
                                silencedByFramework = false
                                silenceHoldUntilMs = 0L
                                reevaluateYieldState()
                            }
                        }
                    }
                    pendingSilenceClearRunnable = r
                    mainHandler.postDelayed(r, delayMs)
                    reevaluateYieldState()
                }
            } else if (silencedByFramework) {
                // Ignore empty-config callback immediately following our own release during non-root backoff hold.
                val now = System.currentTimeMillis()
                if (hookAlive || activeCompetingApps.isNotEmpty() || now >= silenceHoldUntilMs) {
                    silencedByFramework = false
                    silenceHoldUntilMs = 0L
                    reevaluateYieldState()
                }
            }
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return

        // Tier 1: AudioRecordingCallback
        try {
            audioManager.registerAudioRecordingCallback(recordingCallback, mainHandler)
        } catch (_: Throwable) {}

        // Tier 1b: AudioMode listener (phone call / VoIP mode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val ml = AudioManager.OnModeChangedListener { mode ->
                    inCallOrComm = (mode == AudioManager.MODE_IN_CALL
                            || mode == AudioManager.MODE_RINGTONE
                            || mode == AudioManager.MODE_IN_COMMUNICATION)
                    if (inCallOrComm) onImmediateRelease()
                    reevaluateYieldState()
                }
                modeListener = ml
                audioManager.addOnModeChangedListener(context.mainExecutor, ml)
            } catch (_: Throwable) {}

            // Tier 1c: TelephonyCallback (if READ_PHONE_STATE granted)
            try {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        val busy = state != TelephonyManager.CALL_STATE_IDLE
                        if (busy) {
                            inCallOrComm = true
                            onImmediateRelease()
                        } else {
                            inCallOrComm = audioManager.mode == AudioManager.MODE_IN_CALL ||
                                    audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
                        }
                        reevaluateYieldState()
                    }
                }
                telephonyCb = cb
                telephonyManager?.registerTelephonyCallback(context.mainExecutor, cb)
            } catch (_: Throwable) {}
        }

        // Tier 3: LSPosed Pre-Emptive Yield Loopback Server (127.0.0.1:48899)
        ipcThread = Thread({ runYieldIpcServer() }, "BrokenPhone-YieldIPC").apply {
            isDaemon = true
            start()
        }
        refreshSystemCallState()
        mainHandler.postDelayed(staleYieldWatchdog, 3000L)
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        mainHandler.removeCallbacks(staleYieldWatchdog)
        cancelPendingResume()
        cancelPendingSilenceClear()
        try { audioManager.unregisterAudioRecordingCallback(recordingCallback) } catch (_: Throwable) {}
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try { modeListener?.let { audioManager.removeOnModeChangedListener(it) } } catch (_: Throwable) {}
            try { (telephonyCb as? TelephonyCallback)?.let { telephonyManager?.unregisterTelephonyCallback(it) } } catch (_: Throwable) {}
        }
        try { ipcServer?.close() } catch (_: Throwable) {}
        ipcServer = null
        activeCompetingApps.clear()
        silencedByFramework = false
        silenceHoldUntilMs = 0L
        consecutiveSilenceCount = 0
        currentlyYielded = false
        currentYieldReason = ""
    }

    private fun cancelPendingSilenceClear() {
        pendingSilenceClearRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSilenceClearRunnable = null
    }

    fun isYielded(): Boolean = currentlyYielded
    fun yieldReason(): String = currentYieldReason

    private fun runYieldIpcServer() {
        try {
            val server = ServerSocket(ProtocolConstants.YIELD_IPC_PORT, 16, InetAddress.getByName("127.0.0.1"))
            ipcServer = server
            while (running.get()) {
                val client = try { server.accept() } catch (_: Throwable) { break }
                try {
                    client.soTimeout = 50
                    val line = BufferedReader(InputStreamReader(client.getInputStream())).readLine()?.trim() ?: ""
                    when {
                        line.startsWith("YIELD:") -> {
                            val pkg = line.removePrefix("YIELD:").trim().ifBlank { "Android App" }
                            if (!hookAlive) {
                                hookAlive = true
                                onHookConfirmedAlive()
                            }
                            // Synchronously drop AudioRecord FIRST before ACKing system_server!
                            lastYieldReleaseUs = onImmediateRelease()
                            activeCompetingApps[pkg] = System.currentTimeMillis()
                            try {
                                client.getOutputStream().write("ACK\n".toByteArray(Charsets.UTF_8))
                                client.getOutputStream().flush()
                            } catch (_: Throwable) {}
                            cancelPendingResume()
                            reevaluateYieldState()
                        }
                        line.startsWith("RESUME:") -> {
                            val pkg = line.removePrefix("RESUME:").trim()
                            activeCompetingApps.remove(pkg)
                            try {
                                client.getOutputStream().write("OK\n".toByteArray(Charsets.UTF_8))
                                client.getOutputStream().flush()
                            } catch (_: Throwable) {}
                            scheduleResumeCheck()
                        }
                        line == "HOOK_ALIVE" || line.startsWith("HOOK_ALIVE:") -> {
                            val tok = line.removePrefix("HOOK_ALIVE").removePrefix(":").trim()
                            if (tok.isNotBlank()) hotspotIpcToken = tok
                            if (!hookAlive) {
                                hookAlive = true
                                onHookConfirmedAlive()
                            }
                            try {
                                client.getOutputStream().write("OK\n".toByteArray(Charsets.UTF_8))
                                client.getOutputStream().flush()
                            } catch (_: Throwable) {}
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    try { client.close() } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun cancelPendingResume() {
        pendingResumeRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingResumeRunnable = null
    }

    private fun scheduleResumeCheck() {
        cancelPendingResume()
        val r = Runnable {
            // Prune stale entries older than 10 minutes just in case a competing app crashed without finishOp
            val cutoff = System.currentTimeMillis() - 600_000L
            activeCompetingApps.entries.removeIf { it.value < cutoff }
            reevaluateYieldState()
        }
        pendingResumeRunnable = r
        mainHandler.postDelayed(r, 400L)
    }

    private fun reevaluateYieldState() {
        val reason = when {
            activeCompetingApps.isNotEmpty() -> friendlyAppName(activeCompetingApps.keys.first())
            inCallOrComm -> "Phone / VoIP Call"
            silencedByFramework -> "Another Android App"
            else -> ""
        }
        val shouldYield = reason.isNotEmpty()
        if (shouldYield != currentlyYielded || (shouldYield && reason != currentYieldReason)) {
            currentlyYielded = shouldYield
            currentYieldReason = reason
            onYieldStateChanged(shouldYield, reason)
        }
    }

    private fun friendlyAppName(pkg: String): String {
        return try {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        } catch (_: Throwable) {
            pkg.substringAfterLast('.')
        }
    }
}
