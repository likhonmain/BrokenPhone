package com.likhon.brokenphone.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.likhon.brokenphone.R
import com.likhon.brokenphone.audio.MicCaptureEngine
import com.likhon.brokenphone.audio.MicYieldCoordinator
import com.likhon.brokenphone.ble.BleBeaconScanner
import com.likhon.brokenphone.clipboard.ClipboardSyncManager
import com.likhon.brokenphone.clipboard.SyncedClipItem
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.files.ActiveTransferInfo
import com.likhon.brokenphone.files.FileTransferManager
import com.likhon.brokenphone.files.PendingIncomingFile
import com.likhon.brokenphone.hotspot.HotspotClientController
import com.likhon.brokenphone.hotspot.HotspotHostController
import com.likhon.brokenphone.hotspot.HotspotStatusInfo
import com.likhon.brokenphone.protocol.BmicPacket
import com.likhon.brokenphone.protocol.ProtocolConstants
import com.likhon.brokenphone.root.RootHelper
import com.likhon.brokenphone.transport.MeshPeerInfo
import com.likhon.brokenphone.transport.PeerMeshManager
import com.likhon.brokenphone.transport.TransportKind
import com.likhon.brokenphone.transport.TransportManager
import com.likhon.brokenphone.ui.MainActivity
import com.likhon.brokenphone.ui.ShareDispatchActivity
import com.likhon.brokenphone.util.ToastHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

data class PhoneUiState(
    val masterOn: Boolean = false,
    val connected: Boolean = false,
    val transport: TransportKind = TransportKind.NONE,
    val transportLabel: String = "Offline",
    val lanInterfaceMode: String = "WIFI_FIRST",
    val hasDataLane: Boolean = false,
    val hasFileLane: Boolean = false,
    val pcName: String = "",
    val role: String = "STANDBY",
    val roleConfirmed: Boolean = false,
    val micEnabled: Boolean = true,
    val clipboardEnabled: Boolean = true,
    val filesEnabled: Boolean = true,
    // Per-device directional Send / Receive permissions (LOCAL ONLY)
    val sendMic: Boolean = true,
    val sendClipboard: Boolean = true,
    val recvClipboard: Boolean = true,
    val sendFiles: Boolean = true,
    val recvFiles: Boolean = true,
    val shareHotspot: Boolean = false,
    val recvHotspot: Boolean = false,
    // Instant Hotspot live state
    val localHotspotActive: Boolean = false,
    val localHotspotSsid: String = "",
    val remoteHotspotActive: Boolean = false,
    val remoteHotspotSsid: String = "",
    val remoteHotspotHostName: String = "",
    val remoteHotspotBatteryPct: Int = -1,
    val remoteHotspotNetType: String = "",
    val hotspotBusy: Boolean = false,
    val hotspotDetail: String = "",
    val meshPeerCount: Int = 0,
    val themeId: String = "system",
    val fontId: String = "clean_sans",
    val accentHex: String = "",
    // Two-way synced module settings (PC <-> Phone)
    val clipSyncImages: Boolean = true,
    val clipIgnoreSensitive: Boolean = true,
    val clipCompressOnBluetooth: Boolean = true,
    val clipMaxImageMb: Int = 15,
    val micCaptureMode: String = "AUTO",
    val micCodec: String = "OPUS",
    val micInputGain: Float = 1.0f,
    val micHighPass: Boolean = false,
    val micNoiseGate: Boolean = false,
    val micNoiseSuppression: Boolean = false,
    val defaultPhoneToPcMode: String = "ASK",
    val stagingAutoCleanHours: Int = 24,
    val autoCopyTempDropsToClipboard: Boolean = false,
    val pcRequestedCapture: Boolean = false,
    val isLiveStreaming: Boolean = false,
    val isMuted: Boolean = false,
    val isYielded: Boolean = false,
    val yieldedBy: String = "",
    val hookConfirmedAlive: Boolean = false,
    val lastYieldReleaseUs: Long = 0L,
    val rttMs: Double = 0.0,
    val encodeUs: Long = 0L,
    val rmsLevel: Float = 0f,
    val remoteMode: Boolean = false,
    val micFgsArmed: Boolean = false,
    val bgMicBlockedHint: Boolean = false,
    val statusDetail: String = "BrokenPhone is OFF"
)

class BrokenPhoneService : Service() {

    companion object {
        const val ACTION_START_MASTER = "com.likhon.brokenphone.START_MASTER"
        const val ACTION_STOP_MASTER = "com.likhon.brokenphone.STOP_MASTER"
        const val ACTION_TOGGLE_MUTE = "com.likhon.brokenphone.TOGGLE_MUTE"
        const val ACTION_BLE_WAKE = "com.likhon.brokenphone.BLE_WAKE"
        const val ACTION_REFRESH_SETTINGS = "com.likhon.brokenphone.REFRESH_SETTINGS"
        const val ACTION_ARM_MIC_FROM_UI = "com.likhon.brokenphone.ARM_MIC_FROM_UI"
        const val ACTION_TOGGLE_INSTANT_HOTSPOT = "com.likhon.brokenphone.TOGGLE_INSTANT_HOTSPOT"
        const val EXTRA_FROM_USER_ACTION = "from_user_action"

        private const val CHANNEL_ID = "brokenphone_live_channel"
        private const val NOTIF_ID = 48801

        @Volatile var instance: BrokenPhoneService? = null
            private set

        private val _state = MutableStateFlow(PhoneUiState())
        val state: StateFlow<PhoneUiState> = _state

        private val _meshPeers = MutableStateFlow<List<MeshPeerInfo>>(emptyList())
        val meshPeers: StateFlow<List<MeshPeerInfo>> = _meshPeers

        private val _clipHistory = MutableStateFlow<List<SyncedClipItem>>(emptyList())
        val clipHistory: StateFlow<List<SyncedClipItem>> = _clipHistory

        private val _pendingInbox = MutableStateFlow<List<PendingIncomingFile>>(emptyList())
        val pendingInbox: StateFlow<List<PendingIncomingFile>> = _pendingInbox

        private val _activeTransfers = MutableStateFlow<List<ActiveTransferInfo>>(emptyList())
        val activeTransfers: StateFlow<List<ActiveTransferInfo>> = _activeTransfers

        fun publishDirectShareShortcuts(context: Context) {
            try {
                val categories = setOf("com.likhon.brokenphone.category.PC_SHARE_TARGET")
                val icon = IconCompat.createWithResource(context, R.mipmap.ic_launcher)
                val targets = listOf(
                    Triple("bp_share_floating", "Floating Card on PC", ProtocolConstants.ACTION_FLOATING_CARD),
                    Triple("bp_share_default", "Save to PC Default Folder", ProtocolConstants.ACTION_SAVE_DEFAULT),
                    Triple("bp_share_saveas", "Choose PC Save Location", ProtocolConstants.ACTION_SAVE_AS),
                    Triple("bp_share_open", "Open Directly on PC", ProtocolConstants.ACTION_OPEN_DIRECT)
                )
                val shortcuts = targets.mapIndexed { idx, (id, label, action) ->
                    ShortcutInfoCompat.Builder(context, id)
                        .setShortLabel(label)
                        .setLongLabel(label)
                        .setIcon(icon)
                        .setLongLived(true)
                        .setRank(idx)
                        .setCategories(categories)
                        .setIntent(
                            Intent(context, ShareDispatchActivity::class.java).apply {
                                this.action = Intent.ACTION_SEND
                                putExtra(ShareDispatchActivity.EXTRA_DIRECT_PC_ACTION, action)
                            }
                        )
                        .build()
                }
                ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
            } catch (_: Throwable) {}
        }
    }

    lateinit var prefs: PrefsManager
        private set
    private lateinit var captureEngine: MicCaptureEngine
    private lateinit var yieldCoordinator: MicYieldCoordinator
    lateinit var transportManager: TransportManager
        private set
    lateinit var peerMeshManager: PeerMeshManager
        private set
    lateinit var hotspotHostController: HotspotHostController
        private set
    lateinit var hotspotClientController: HotspotClientController
        private set
    lateinit var clipboardSyncManager: ClipboardSyncManager
        private set
    lateinit var fileTransferManager: FileTransferManager
        private set
    private lateinit var overlayPill: LiveOverlayPill

    private var wakeLock: PowerManager.WakeLock? = null
    private var standbyWakeLock: PowerManager.WakeLock? = null
    private var wakeBurstLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile private var rootOptAppliedThisRun = false

    private val captureLock = Any()
    @Volatile private var pcWantsCapture = false
    @Volatile private var assignedRole = "STANDBY"
    @Volatile private var roleConfirmedByPc = false
    @Volatile private var pcCaptureReason = ""
    @Volatile private var phoneMuted = false
    @Volatile private var lastNotifUpdateMs = 0L
    @Volatile private var lastNotifSignature = ""
    @Volatile private var lastNotifStateKey = ""
    @Volatile private var lastStatusPushMs = 0L
    @Volatile private var micFgsCurrentlyHeld = false
    @Volatile private var bgMicBlockedByOs = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = PrefsManager(this)
        ensureNotificationChannel()
        publishDirectShareShortcuts(this)

        updateState {
            copy(
                micEnabled = prefs.sendMic,
                clipboardEnabled = prefs.sendClipboard || prefs.recvClipboard,
                filesEnabled = prefs.sendFiles || prefs.recvFiles,
                sendMic = prefs.sendMic,
                sendClipboard = prefs.sendClipboard,
                recvClipboard = prefs.recvClipboard,
                sendFiles = prefs.sendFiles,
                recvFiles = prefs.recvFiles,
                shareHotspot = prefs.shareHotspot,
                recvHotspot = prefs.recvHotspot,
                remoteHotspotHostName = prefs.preferredHotspotHostName,
                themeId = prefs.themeId,
                fontId = prefs.fontId,
                accentHex = prefs.accentHex,
                remoteMode = prefs.remoteTailscaleMode,
                lanInterfaceMode = prefs.lanInterfaceMode,
                clipSyncImages = prefs.clipSyncImages,
                clipIgnoreSensitive = prefs.clipIgnoreSensitive,
                clipCompressOnBluetooth = prefs.clipCompressOnBluetooth,
                clipMaxImageMb = prefs.clipMaxImageMb,
                micCaptureMode = prefs.micCaptureMode,
                micCodec = prefs.codec,
                micInputGain = prefs.micInputGain,
                micHighPass = prefs.micHighPass,
                micNoiseGate = prefs.micNoiseGate,
                micNoiseSuppression = prefs.micNoiseSuppression,
                defaultPhoneToPcMode = prefs.defaultPhoneToPcMode,
                stagingAutoCleanHours = prefs.stagingAutoCleanHours,
                autoCopyTempDropsToClipboard = prefs.autoCopyTempDropsToClipboard
            )
        }

        overlayPill = LiveOverlayPill(this) {
            toggleMute()
        }

        captureEngine = MicCaptureEngine(
            onEncodedPacket = { pkt, rms, encUs ->
                transportManager.sendPacket(pkt)
                val cur = _state.value
                _state.value = cur.copy(rmsLevel = rms, encodeUs = encUs)
                if (prefs.showOverlayPill && cur.isLiveStreaming) {
                    val lbl = if (phoneMuted) "PC Mic MUTED" else "PC Mic LIVE • ${cur.transportLabel}"
                    overlayPill.update(true, lbl, phoneMuted, rms)
                }
                val now = System.currentTimeMillis()
                if (now - lastStatusPushMs > 2500L) {
                    lastStatusPushMs = now
                    pushPhoneStatus(encUs)
                }
            },
            onCaptureError = { err ->
                sendErrorStatus(err)
                updateState { copy(isLiveStreaming = false, statusDetail = err) }
                refreshNotification(force = true)
            }
        )

        yieldCoordinator = MicYieldCoordinator(
            context = this,
            onImmediateRelease = {
                val us = captureEngine.stopAndReleaseSync()
                releaseStreamLocks()
                overlayPill.hide()
                us
            },
            onYieldStateChanged = { yielded, byApp ->
                updateState {
                    copy(
                        isYielded = yielded,
                        yieldedBy = byApp,
                        lastYieldReleaseUs = yieldCoordinator.lastYieldReleaseUs
                    )
                }
                applyEffectiveCaptureState()
                pushPhoneStatus(captureEngine.lastEncodeUs)
            },
            onHookConfirmedAlive = {
                updateState { copy(hookConfirmedAlive = true) }
            }
        )

        transportManager = TransportManager(
            context = this,
            prefs = prefs,
            onPacketFromPc = { pkt -> handlePcPacket(pkt) },
            onHeartbeatFlags = { roleActive, wantCapture ->
                // Self-healing sync on every 1s PC PING so dropped UDP CMD_CAPTURE never leaves phone stuck in Standby!
                val newRole = if (roleActive) "ACTIVE" else "STANDBY"
                val stateChanged = (assignedRole != newRole) || (pcWantsCapture != wantCapture) || !roleConfirmedByPc
                assignedRole = newRole
                roleConfirmedByPc = true
                pcWantsCapture = wantCapture
                if (wantCapture && yieldCoordinator.isYielded()) {
                    yieldCoordinator.refreshSystemCallState()
                }
                val shouldBeStreaming = prefs.masterEnabled && roleActive && wantCapture && !yieldCoordinator.isYielded()
                if (stateChanged || (shouldBeStreaming && !captureEngine.isCapturing && !bgMicBlockedByOs)) {
                    updateState {
                        copy(
                            role = assignedRole,
                            roleConfirmed = true,
                            pcRequestedCapture = pcWantsCapture,
                            statusDetail = buildStatusSummary(connected, transportLabel, pcName)
                        )
                    }
                    applyEffectiveCaptureState()
                    pushPhoneStatus(captureEngine.lastEncodeUs)
                    refreshNotification(force = stateChanged)
                }
            },
            onConnectionChanged = { connected, transport, pcName, rtt ->
                val wasConnected = _state.value.connected
                val prevTransport = _state.value.transport
                val label = if (connected) transportManager.currentTransportLabel else TransportKind.NONE.label
                val prevLabel = _state.value.transportLabel
                if (connected && prefs.masterEnabled) {
                    // Hold lightweight Standby PARTIAL_WAKE_LOCK strictly while linked to PC
                    // so Android never suspends UDP heartbeat/CMD_CAPTURE when the screen turns off.
                    // Released immediately whenever disconnected (away from room) -> 0% remote drain!
                    acquireStandbyWakeLock()
                } else {
                    releaseStandbyWakeLock()
                    pcWantsCapture = false
                    assignedRole = "STANDBY"
                    roleConfirmedByPc = false
                    applyEffectiveCaptureState()
                }
                val resolvedPcName = if (connected) pcName else ""
                val displayRtt = if (connected) kotlin.math.round(rtt * 2.0) / 2.0 else 0.0
                updateState {
                    copy(
                        connected = connected,
                        transport = transport,
                        transportLabel = label,
                        hasDataLane = if (connected) transportManager.hasReliableDataLane else false,
                        hasFileLane = if (connected) transportManager.hasBulkFileLane else false,
                        pcName = resolvedPcName,
                        role = assignedRole,
                        roleConfirmed = if (connected) roleConfirmedByPc else false,
                        rttMs = displayRtt,
                        statusDetail = buildStatusSummary(connected, label, resolvedPcName)
                    )
                }
                val importantTransition = (wasConnected != connected) || (prevTransport != transport) || (prevLabel != label)
                if (importantTransition) {
                    BrokenPhoneTileService.requestTileUpdate(this)
                }
                refreshNotification(force = importantTransition)
            },
            onWakeSignal = {
                acquireWakeBurst(12_000L)
            },
            onReliableLaneReady = {
                if (::clipboardSyncManager.isInitialized) {
                    clipboardSyncManager.flushPendingIfAny()
                }
            }
        )

        hotspotHostController = HotspotHostController(
            context = this,
            prefs = prefs,
            onStatusChanged = { hs ->
                updateState {
                    copy(
                        localHotspotActive = hs.active,
                        localHotspotSsid = hs.ssid,
                        hotspotDetail = hs.detail
                    )
                }
                InstantHotspotTileService.requestTileUpdate(this)
                if (::transportManager.isInitialized && transportManager.isConnected) {
                    val pkt = BmicPacket.createJson(ProtocolConstants.TYPE_HOTSPOT_STATUS, hs.toJson(), transportManager.nextSequence())
                    if (!transportManager.sendReliablePacket(pkt)) transportManager.sendPacket(pkt)
                    transportManager.sendLocalCapabilitiesNow()
                }
                if (::peerMeshManager.isInitialized) {
                    peerMeshManager.broadcastHotspotStatus(hs)
                    peerMeshManager.broadcastCapabilities()
                }
            }
        )
        hotspotClientController = HotspotClientController(this, prefs)

        transportManager.setLocalHotspotActiveProvider { hotspotHostController.lastStatus.active }

        peerMeshManager = PeerMeshManager(
            context = this,
            prefs = prefs,
            onPacketFromPeer = { peerId, peerName, pkt -> handleMeshPeerPacket(peerId, peerName, pkt) },
            onHotspotCmdReceived = { _, action, autoOff ->
                acquireWakeBurst(15_000L)
                hotspotHostController.handleRemoteCommand(action, autoOff)
            },
            onLocalHotspotActiveProvider = { hotspotHostController.lastStatus.active }
        )

        clipboardSyncManager = ClipboardSyncManager(this, prefs, transportManager, peerMeshManager)
        fileTransferManager = FileTransferManager(this, prefs, transportManager, peerMeshManager)

        // Bridge manager flows to companion StateFlows so UI activities observe live updates cleanly
        Thread({
            while (instance === this) {
                _clipHistory.value = clipboardSyncManager.history.value
                _pendingInbox.value = fileTransferManager.pendingInbox.value
                _activeTransfers.value = fileTransferManager.activeTransfers.value
                val peersNow = peerMeshManager.connectedPeers.value
                _meshPeers.value = peersNow
                if (peersNow.size != _state.value.meshPeerCount) {
                    updateState { copy(meshPeerCount = peersNow.size) }
                }
                if (_state.value.connected) {
                    val d = transportManager.hasReliableDataLane
                    val f = transportManager.hasBulkFileLane
                    if (d != _state.value.hasDataLane || f != _state.value.hasFileLane) {
                        updateState { copy(hasDataLane = d, hasFileLane = f) }
                    }
                }
                try { Thread.sleep(250L) } catch (_: InterruptedException) { break }
            }
        }, "BrokenPhone-StateSync").apply {
            isDaemon = true
            start()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_MASTER -> {
                turnMasterOff()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MUTE -> {
                toggleMute()
                return START_STICKY
            }
            ACTION_BLE_WAKE -> {
                if (!prefs.masterEnabled) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                acquireWakeBurst(12_000L)
                startStandbyForeground()
                val lanIp = intent.getStringExtra("lanIp") ?: ""
                val udpPort = intent.getIntExtra("udpPort", ProtocolConstants.DEFAULT_UDP_PORT)
                ensureMasterRunning()
                transportManager.notifyBleBeaconSeen(lanIp, udpPort)
                return START_STICKY
            }
            ACTION_ARM_MIC_FROM_UI -> {
                if (!prefs.masterEnabled) return START_NOT_STICKY
                startStandbyForeground(fromUserAction = true)
                ensureMasterRunning()
                applyEffectiveCaptureState()
                refreshNotification(force = true)
                return START_STICKY
            }
            ACTION_TOGGLE_INSTANT_HOTSPOT -> {
                prefs.masterEnabled = true
                startStandbyForeground(fromUserAction = true)
                ensureMasterRunning()
                val enable = !_state.value.remoteHotspotActive
                requestRemoteHotspot(enable = enable, fromUserAction = true)
                return START_STICKY
            }
            ACTION_REFRESH_SETTINGS -> {
                captureEngine.codec = prefs.codec
                captureEngine.useHardwareNs = prefs.hardwareNoiseSuppressor
                updateState {
                    copy(
                        remoteMode = prefs.remoteTailscaleMode,
                        lanInterfaceMode = prefs.lanInterfaceMode
                    )
                }
                if (!prefs.showOverlayPill) overlayPill.hide()
                if (prefs.masterEnabled) transportManager.triggerImmediateReconnect(forceReprobeLan = true)
                return START_STICKY
            }
            else -> {
                // ACTION_START_MASTER or system restart
                val fromUser = intent?.getBooleanExtra(EXTRA_FROM_USER_ACTION, false) == true
                prefs.masterEnabled = true
                startStandbyForeground(fromUserAction = fromUser)
                ensureMasterRunning()
                return START_STICKY
            }
        }
    }

    private fun ensureMasterRunning() {
        captureEngine.codec = prefs.codec
        captureEngine.useHardwareNs = prefs.hardwareNoiseSuppressor
        yieldCoordinator.start()
        BleBeaconScanner.startPassiveScan(this)
        transportManager.start()
        peerMeshManager.start()
        if (prefs.sendClipboard || prefs.recvClipboard) clipboardSyncManager.start() else clipboardSyncManager.stop()
        fileTransferManager.cleanupExpiredInbox()
        if (!rootOptAppliedThisRun) {
            rootOptAppliedThisRun = true
            Thread({
                try {
                    val hasRoot = RootHelper.isRootAvailable()
                    prefs.rootDetectedCached = hasRoot
                    if (hasRoot) {
                        RootHelper.applyRootOptimizations(packageName)
                        synchronized(captureLock) {
                            if (micFgsCurrentlyHeld && !captureEngine.isCapturing) {
                                demoteToStandbyForeground()
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }, "BrokenPhone-RootOpt").apply {
                isDaemon = true
                start()
            }
        }
        updateState {
            copy(
                masterOn = true,
                remoteMode = prefs.remoteTailscaleMode,
                lanInterfaceMode = prefs.lanInterfaceMode,
                statusDetail = if (connected) statusDetail else "Waiting for Wi-Fi, Hotspot, USB, Tailscale, or Bluetooth..."
            )
        }
        BrokenPhoneTileService.requestTileUpdate(this)
        refreshNotification(force = true)
    }

    private fun turnMasterOff() {
        prefs.masterEnabled = false
        pcWantsCapture = false
        assignedRole = "STANDBY"
        roleConfirmedByPc = false
        micFgsCurrentlyHeld = false
        bgMicBlockedByOs = false
        captureEngine.stopAndReleaseSync()
        releaseStreamLocks()
        releaseStandbyWakeLock()
        releaseWakeBurst()
        overlayPill.hide()
        BleBeaconScanner.stopPassiveScan(this)
        clipboardSyncManager.stop()
        peerMeshManager.stop()
        hotspotHostController.cancelAutoOff()
        transportManager.stop("USER_OFF")
        yieldCoordinator.stop()
        _meshPeers.value = emptyList()
        _state.value = PhoneUiState(
            masterOn = false,
            micEnabled = prefs.sendMic,
            clipboardEnabled = prefs.sendClipboard || prefs.recvClipboard,
            filesEnabled = prefs.sendFiles || prefs.recvFiles,
            sendMic = prefs.sendMic,
            sendClipboard = prefs.sendClipboard,
            recvClipboard = prefs.recvClipboard,
            sendFiles = prefs.sendFiles,
            recvFiles = prefs.recvFiles,
            shareHotspot = prefs.shareHotspot,
            recvHotspot = prefs.recvHotspot,
            remoteHotspotHostName = prefs.preferredHotspotHostName,
            themeId = prefs.themeId,
            fontId = prefs.fontId,
            accentHex = prefs.accentHex,
            remoteMode = prefs.remoteTailscaleMode,
            lanInterfaceMode = prefs.lanInterfaceMode,
            clipSyncImages = prefs.clipSyncImages,
            clipIgnoreSensitive = prefs.clipIgnoreSensitive,
            clipCompressOnBluetooth = prefs.clipCompressOnBluetooth,
            clipMaxImageMb = prefs.clipMaxImageMb,
            micCaptureMode = prefs.micCaptureMode,
            micCodec = prefs.codec,
            micInputGain = prefs.micInputGain,
            micHighPass = prefs.micHighPass,
            micNoiseGate = prefs.micNoiseGate,
            micNoiseSuppression = prefs.micNoiseSuppression,
            defaultPhoneToPcMode = prefs.defaultPhoneToPcMode,
            stagingAutoCleanHours = prefs.stagingAutoCleanHours,
            autoCopyTempDropsToClipboard = prefs.autoCopyTempDropsToClipboard,
            hookConfirmedAlive = yieldCoordinator.hookAlive,
            statusDetail = "BrokenPhone is OFF"
        )
        fileTransferManager.dismissOverlay()
        BrokenPhoneTileService.requestTileUpdate(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    fun toggleMute() {
        phoneMuted = !phoneMuted
        captureEngine.setMuted(phoneMuted)
        updateState { copy(isMuted = phoneMuted) }
        pushPhoneStatus(captureEngine.lastEncodeUs)
        refreshNotification(force = true)
    }

    fun setLanInterfaceMode(mode: String) {
        prefs.lanInterfaceMode = mode
        val clean = prefs.lanInterfaceMode
        updateState { copy(lanInterfaceMode = clean) }
        if (prefs.masterEnabled) {
            transportManager.triggerImmediateReconnect(forceReprobeLan = true)
        }
    }

    fun forceReconnectNow() {
        if (prefs.masterEnabled) {
            transportManager.triggerImmediateReconnect(forceReprobeLan = true)
            peerMeshManager.triggerReconnectNow()
        }
    }

    /**
     * Updates THIS device's local Send / Receive directional permissions (never overwrites other devices!)
     * and advertises updated read-only PEER_CAPS to PC and all connected Android mesh peers.
     */
    fun setDirectionalPermissions(
        sendMic: Boolean? = null,
        sendClipboard: Boolean? = null,
        recvClipboard: Boolean? = null,
        sendFiles: Boolean? = null,
        recvFiles: Boolean? = null,
        shareHotspot: Boolean? = null,
        recvHotspot: Boolean? = null
    ) {
        val nextSendMic = sendMic ?: prefs.sendMic
        val nextSendClip = sendClipboard ?: prefs.sendClipboard
        val nextRecvClip = recvClipboard ?: prefs.recvClipboard
        val nextSendFiles = sendFiles ?: prefs.sendFiles
        val nextRecvFiles = recvFiles ?: prefs.recvFiles
        val nextShareHs = shareHotspot ?: prefs.shareHotspot
        val nextRecvHs = recvHotspot ?: prefs.recvHotspot

        if (nextSendMic == prefs.sendMic &&
            nextSendClip == prefs.sendClipboard &&
            nextRecvClip == prefs.recvClipboard &&
            nextSendFiles == prefs.sendFiles &&
            nextRecvFiles == prefs.recvFiles &&
            nextShareHs == prefs.shareHotspot &&
            nextRecvHs == prefs.recvHotspot
        ) return

        prefs.sendMic = nextSendMic
        prefs.sendClipboard = nextSendClip
        prefs.recvClipboard = nextRecvClip
        prefs.sendFiles = nextSendFiles
        prefs.recvFiles = nextRecvFiles
        prefs.shareHotspot = nextShareHs
        prefs.recvHotspot = nextRecvHs
        prefs.capsRevision = maxOf(System.currentTimeMillis(), prefs.capsRevision + 1L)

        if ((nextSendClip || nextRecvClip) && prefs.masterEnabled) {
            clipboardSyncManager.start()
        } else {
            clipboardSyncManager.stop()
        }
        applyEffectiveCaptureState()

        updateState {
            copy(
                micEnabled = nextSendMic,
                clipboardEnabled = nextSendClip || nextRecvClip,
                filesEnabled = nextSendFiles || nextRecvFiles,
                sendMic = nextSendMic,
                sendClipboard = nextSendClip,
                recvClipboard = nextRecvClip,
                sendFiles = nextSendFiles,
                recvFiles = nextRecvFiles,
                shareHotspot = nextShareHs,
                recvHotspot = nextRecvHs,
                statusDetail = buildStatusSummary(connected, transportLabel, pcName)
            )
        }
        transportManager.sendLocalCapabilitiesNow()
        peerMeshManager.broadcastCapabilities()
        InstantHotspotTileService.requestTileUpdate(this)
        refreshNotification(force = true)
    }

    fun requestRemoteHotspot(
        hostDeviceId: String? = null,
        enable: Boolean = true,
        fromUserAction: Boolean = true
    ) {
        if (!prefs.recvHotspot) {
            ToastHelper.showNow(this, "Turn ON 'Instant Hotspot (Receive)' first")
            return
        }
        if (_state.value.hotspotBusy) return
        updateState { copy(hotspotBusy = true, hotspotDetail = if (enable) "Waking phone hotspot…" else "Stopping phone hotspot…") }
        InstantHotspotTileService.requestTileUpdate(this)

        Thread({
            try {
                val action = if (enable) "START" else "STOP"
                val (ok, st) = peerMeshManager.sendHotspotCommandAndAwait(
                    preferredHostId = hostDeviceId,
                    action = action,
                    autoOffMinutes = prefs.hotspotAutoOffMinutes
                )
                updateState {
                    copy(
                        hotspotBusy = false,
                        remoteHotspotActive = st.active,
                        remoteHotspotSsid = st.ssid.ifBlank { remoteHotspotSsid },
                        remoteHotspotHostName = st.hostDeviceName.ifBlank { remoteHotspotHostName },
                        remoteHotspotBatteryPct = if (st.batteryPct >= 0) st.batteryPct else remoteHotspotBatteryPct,
                        remoteHotspotNetType = st.networkType.ifBlank { remoteHotspotNetType },
                        hotspotDetail = st.detail
                    )
                }
                InstantHotspotTileService.requestTileUpdate(this@BrokenPhoneService)
                if (ok && st.ssid.isNotBlank()) {
                    hotspotClientController.applyHotspotReady(st, fromUserAction = fromUserAction)
                } else if (!ok) {
                    ToastHelper.showNow(this@BrokenPhoneService, st.detail.ifBlank { "Instant Hotspot request failed" }, longDuration = true)
                } else if (!enable) {
                    ToastHelper.showNow(this@BrokenPhoneService, "Hotspot stopped on ${st.hostDeviceName.ifBlank { "Host" }} ✓")
                }
            } catch (t: Throwable) {
                updateState { copy(hotspotBusy = false, hotspotDetail = t.message ?: "Error") }
                InstantHotspotTileService.requestTileUpdate(this@BrokenPhoneService)
            }
        }, "BrokenPhone-HotspotClient").apply {
            isDaemon = true
            start()
        }
    }

    fun setFeatureToggles(mic: Boolean? = null, clipboard: Boolean? = null, files: Boolean? = null) {
        setDirectionalPermissions(
            sendMic = mic,
            sendClipboard = clipboard,
            recvClipboard = clipboard,
            sendFiles = files,
            recvFiles = files
        )
    }

    fun setAppearance(themeId: String, fontId: String, accentHex: String) {
        val cleanTheme = themeId.trim().ifBlank { "obsidian_lime" }
        val cleanFont = fontId.trim().ifBlank { "jakarta" }
        val cleanAccent = accentHex.trim()
        if (cleanTheme == prefs.themeId && cleanFont == prefs.fontId && cleanAccent.equals(prefs.accentHex, ignoreCase = true)) return

        prefs.themeId = cleanTheme
        prefs.fontId = cleanFont
        prefs.accentHex = cleanAccent
        val nowMs = System.currentTimeMillis()
        prefs.appearanceRevision = maxOf(nowMs, prefs.appearanceRevision + 1L)

        updateState { copy(themeId = cleanTheme, fontId = cleanFont, accentHex = cleanAccent) }
        val pkt = BmicPacket.createJson(ProtocolConstants.TYPE_APPEARANCE_SYNC, prefs.buildAppearanceJson(), transportManager.nextSequence())
        if (!transportManager.sendReliablePacket(pkt)) transportManager.sendPacket(pkt)
    }

    fun updateSyncedSettings(
        tailscaleEnabled: Boolean? = null,
        clipSyncImages: Boolean? = null,
        clipIgnoreSensitive: Boolean? = null,
        clipCompressOnBluetooth: Boolean? = null,
        clipMaxImageMb: Int? = null,
        micCaptureMode: String? = null,
        micCodec: String? = null,
        micInputGain: Float? = null,
        micHighPass: Boolean? = null,
        micNoiseGate: Boolean? = null,
        micNoiseSuppression: Boolean? = null,
        defaultPhoneToPcMode: String? = null,
        stagingAutoCleanHours: Int? = null,
        autoCopyTempDropsToClipboard: Boolean? = null
    ) {
        var changed = false
        var tailscaleChanged = false
        var codecChanged = false

        if (tailscaleEnabled != null && prefs.remoteTailscaleMode != tailscaleEnabled) {
            prefs.remoteTailscaleMode = tailscaleEnabled
            tailscaleChanged = true
            changed = true
        }
        if (clipSyncImages != null && prefs.clipSyncImages != clipSyncImages) {
            prefs.clipSyncImages = clipSyncImages
            changed = true
        }
        if (clipIgnoreSensitive != null && prefs.clipIgnoreSensitive != clipIgnoreSensitive) {
            prefs.clipIgnoreSensitive = clipIgnoreSensitive
            changed = true
        }
        if (clipCompressOnBluetooth != null && prefs.clipCompressOnBluetooth != clipCompressOnBluetooth) {
            prefs.clipCompressOnBluetooth = clipCompressOnBluetooth
            changed = true
        }
        if (clipMaxImageMb != null) {
            val clamped = clipMaxImageMb.coerceIn(1, 50)
            if (prefs.clipMaxImageMb != clamped) {
                prefs.clipMaxImageMb = clamped
                changed = true
            }
        }
        if (micCaptureMode != null) {
            val clean = if (micCaptureMode.equals("ALWAYS", true)) "ALWAYS" else "AUTO"
            if (prefs.micCaptureMode != clean) {
                prefs.micCaptureMode = clean
                changed = true
            }
        }
        if (micCodec != null) {
            val clean = if (micCodec.equals("PCM16", true)) "PCM16" else "OPUS"
            if (prefs.codec != clean) {
                prefs.codec = clean
                codecChanged = true
                changed = true
            }
        }
        if (micInputGain != null && !micInputGain.isNaN() && !micInputGain.isInfinite()) {
            val clamped = micInputGain.coerceIn(0.2f, 4.0f)
            if (kotlin.math.abs(prefs.micInputGain - clamped) > 0.005f) {
                prefs.micInputGain = clamped
                changed = true
            }
        }
        if (micHighPass != null && prefs.micHighPass != micHighPass) {
            prefs.micHighPass = micHighPass
            changed = true
        }
        if (micNoiseGate != null && prefs.micNoiseGate != micNoiseGate) {
            prefs.micNoiseGate = micNoiseGate
            changed = true
        }
        if (micNoiseSuppression != null && prefs.micNoiseSuppression != micNoiseSuppression) {
            prefs.micNoiseSuppression = micNoiseSuppression
            changed = true
        }
        if (defaultPhoneToPcMode != null) {
            val clean = defaultPhoneToPcMode.trim().uppercase()
            if (clean.isNotBlank() && prefs.defaultPhoneToPcMode != clean) {
                prefs.defaultPhoneToPcMode = clean
                changed = true
            }
        }
        if (stagingAutoCleanHours != null) {
            val clamped = stagingAutoCleanHours.coerceIn(1, 720)
            if (prefs.stagingAutoCleanHours != clamped) {
                prefs.stagingAutoCleanHours = clamped
                changed = true
            }
        }
        if (autoCopyTempDropsToClipboard != null && prefs.autoCopyTempDropsToClipboard != autoCopyTempDropsToClipboard) {
            prefs.autoCopyTempDropsToClipboard = autoCopyTempDropsToClipboard
            changed = true
        }

        if (!changed) return

        val nowMs = System.currentTimeMillis()
        prefs.settingsSyncRevision = maxOf(nowMs, prefs.settingsSyncRevision + 1L)
        if (codecChanged) captureEngine.codec = prefs.codec

        syncUiStateFromSettingsPrefs()

        val pkt = BmicPacket.createJson(ProtocolConstants.TYPE_SETTINGS_SYNC, prefs.buildSettingsJson(), transportManager.nextSequence())
        if (!transportManager.sendReliablePacket(pkt)) transportManager.sendPacket(pkt)

        if (tailscaleChanged && prefs.masterEnabled) {
            transportManager.triggerImmediateReconnect()
        }
    }

    private fun syncUiStateFromSettingsPrefs() {
        updateState {
            copy(
                remoteMode = prefs.remoteTailscaleMode,
                clipSyncImages = prefs.clipSyncImages,
                clipIgnoreSensitive = prefs.clipIgnoreSensitive,
                clipCompressOnBluetooth = prefs.clipCompressOnBluetooth,
                clipMaxImageMb = prefs.clipMaxImageMb,
                micCaptureMode = prefs.micCaptureMode,
                micCodec = prefs.codec,
                micInputGain = prefs.micInputGain,
                micHighPass = prefs.micHighPass,
                micNoiseGate = prefs.micNoiseGate,
                micNoiseSuppression = prefs.micNoiseSuppression,
                defaultPhoneToPcMode = prefs.defaultPhoneToPcMode,
                stagingAutoCleanHours = prefs.stagingAutoCleanHours,
                autoCopyTempDropsToClipboard = prefs.autoCopyTempDropsToClipboard
            )
        }
    }

    private fun reconcileSettingsFromJson(obj: JSONObject?) {
        if (obj == null) return
        val remoteRev = obj.optLong("revision", 0L)
        if (remoteRev > prefs.settingsSyncRevision) {
            val prevTs = prefs.remoteTailscaleMode
            val prevCodec = prefs.codec

            prefs.remoteTailscaleMode = obj.optBoolean("tailscaleEnabled", prefs.remoteTailscaleMode)
            prefs.clipSyncImages = obj.optBoolean("clipSyncImages", prefs.clipSyncImages)
            prefs.clipIgnoreSensitive = obj.optBoolean("clipIgnoreSensitive", prefs.clipIgnoreSensitive)
            prefs.clipCompressOnBluetooth = obj.optBoolean("clipCompressOnBluetooth", prefs.clipCompressOnBluetooth)
            prefs.clipMaxImageMb = obj.optInt("clipMaxImageMb", prefs.clipMaxImageMb).coerceIn(1, 50)
            prefs.micCaptureMode = obj.optString("micCaptureMode", prefs.micCaptureMode)
            prefs.codec = if (obj.optString("micCodec", prefs.codec).equals("PCM16", true)) "PCM16" else "OPUS"
            val gain = obj.optDouble("micInputGain", prefs.micInputGain.toDouble()).toFloat()
            if (!gain.isNaN() && !gain.isInfinite()) prefs.micInputGain = gain.coerceIn(0.2f, 4.0f)
            prefs.micHighPass = obj.optBoolean("micHighPass", prefs.micHighPass)
            prefs.micNoiseGate = obj.optBoolean("micNoiseGate", prefs.micNoiseGate)
            prefs.micNoiseSuppression = obj.optBoolean("micNoiseSuppression", prefs.micNoiseSuppression)
            val mode = obj.optString("defaultPhoneToPcMode", prefs.defaultPhoneToPcMode).trim()
            if (mode.isNotBlank()) prefs.defaultPhoneToPcMode = mode.uppercase()
            prefs.stagingAutoCleanHours = obj.optInt("stagingAutoCleanHours", prefs.stagingAutoCleanHours).coerceIn(1, 720)
            prefs.autoCopyTempDropsToClipboard = obj.optBoolean("autoCopyTempDropsToClipboard", prefs.autoCopyTempDropsToClipboard)
            prefs.settingsSyncRevision = remoteRev

            if (prevCodec != prefs.codec) captureEngine.codec = prefs.codec
            syncUiStateFromSettingsPrefs()
            if (prevTs != prefs.remoteTailscaleMode && prefs.masterEnabled) {
                transportManager.triggerImmediateReconnect()
            }
        } else if (prefs.settingsSyncRevision > remoteRev) {
            val pkt = BmicPacket.createJson(ProtocolConstants.TYPE_SETTINGS_SYNC, prefs.buildSettingsJson(), transportManager.nextSequence())
            if (!transportManager.sendReliablePacket(pkt)) transportManager.sendPacket(pkt)
        }
    }

    private fun reconcileFeaturesFromJson(obj: JSONObject?) {
        // v3.0: Per-device directional Send/Receive controls stay strictly local to each device
        // so turning Mic/Clipboard/Files off on Tab NEVER clobbers OnePlus or PC!
        if (obj == null) return
        val remoteRev = obj.optLong("revision", 0L)
        if (remoteRev > prefs.featureSyncRevision) {
            prefs.featureSyncRevision = remoteRev
        }
    }

    private fun reconcileAppearanceFromJson(obj: JSONObject?) {
        if (obj == null) return
        val remoteRev = obj.optLong("revision", 0L)
        if (remoteRev > prefs.appearanceRevision) {
            val tid = obj.optString("themeId", prefs.themeId).ifBlank { prefs.themeId }
            val fid = obj.optString("fontId", prefs.fontId).ifBlank { prefs.fontId }
            val acc = obj.optString("accentHex", "")
            prefs.themeId = tid
            prefs.fontId = fid
            prefs.accentHex = acc
            prefs.appearanceRevision = remoteRev
            updateState { copy(themeId = tid, fontId = fid, accentHex = acc) }
        } else if (prefs.appearanceRevision > remoteRev) {
            val pkt = BmicPacket.createJson(ProtocolConstants.TYPE_APPEARANCE_SYNC, prefs.buildAppearanceJson(), transportManager.nextSequence())
            if (!transportManager.sendReliablePacket(pkt)) transportManager.sendPacket(pkt)
        }
    }

    private fun handlePcPacket(pkt: BmicPacket) {
        when (pkt.type) {
            ProtocolConstants.TYPE_HELLO_ACK -> {
                val j = pkt.payloadAsJson() ?: return
                assignedRole = j.optString("role", "ACTIVE")
                roleConfirmedByPc = true
                pcWantsCapture = j.optBoolean("captureActive", false)
                pcCaptureReason = ""
                reconcileFeaturesFromJson(j.optJSONObject("features"))
                reconcileAppearanceFromJson(j.optJSONObject("appearance"))
                reconcileSettingsFromJson(j.optJSONObject("settings"))
                if (pcWantsCapture && yieldCoordinator.isYielded()) {
                    yieldCoordinator.refreshSystemCallState()
                }
                updateState {
                    copy(
                        role = assignedRole,
                        roleConfirmed = true,
                        pcRequestedCapture = pcWantsCapture,
                        statusDetail = buildStatusSummary(connected, transportLabel, pcName)
                    )
                }
                applyEffectiveCaptureState()
                pushPhoneStatus(captureEngine.lastEncodeUs)
                refreshNotification(force = true)
            }
            ProtocolConstants.TYPE_CMD_CAPTURE -> {
                val j = pkt.payloadAsJson() ?: return
                assignedRole = j.optString("role", assignedRole)
                roleConfirmedByPc = true
                pcWantsCapture = j.optBoolean("capture", false)
                pcCaptureReason = j.optString("reason", "")
                if (pcWantsCapture && yieldCoordinator.isYielded()) {
                    yieldCoordinator.refreshSystemCallState()
                }
                updateState {
                    copy(
                        role = assignedRole,
                        roleConfirmed = true,
                        pcRequestedCapture = pcWantsCapture,
                        statusDetail = buildStatusSummary(connected, transportLabel, pcName)
                    )
                }
                applyEffectiveCaptureState()
                pushPhoneStatus(captureEngine.lastEncodeUs)
                refreshNotification(force = true)
            }
            ProtocolConstants.TYPE_FEATURE_SYNC -> reconcileFeaturesFromJson(pkt.payloadAsJson())
            ProtocolConstants.TYPE_APPEARANCE_SYNC -> reconcileAppearanceFromJson(pkt.payloadAsJson())
            ProtocolConstants.TYPE_SETTINGS_SYNC -> reconcileSettingsFromJson(pkt.payloadAsJson())
            ProtocolConstants.TYPE_PEER_CAPS -> {
                transportManager.updatePcCapabilitiesFromJson(pkt.payloadAsJson())
            }
            ProtocolConstants.TYPE_HOTSPOT_CMD -> {
                val j = pkt.payloadAsJson()
                val action = j?.optString("action", "STATUS") ?: "STATUS"
                val autoOff = j?.optInt("autoOffMinutes", prefs.hotspotAutoOffMinutes) ?: prefs.hotspotAutoOffMinutes
                acquireWakeBurst(15_000L)
                Thread({
                    val st = hotspotHostController.handleRemoteCommand(action, autoOff)
                    val reply = BmicPacket.createJson(ProtocolConstants.TYPE_HOTSPOT_STATUS, st.toJson(), transportManager.nextSequence())
                    if (!transportManager.sendReliablePacket(reply)) transportManager.sendPacket(reply)
                }, "BrokenPhone-PcHsCmd").apply {
                    isDaemon = true
                    start()
                }
            }
            ProtocolConstants.TYPE_CLIP_TEXT,
            ProtocolConstants.TYPE_CLIP_IMAGE_META,
            ProtocolConstants.TYPE_CLIP_IMAGE_CHUNK -> clipboardSyncManager.handleIncomingPacket(
                pkt,
                senderDeviceId = "PC",
                senderLabel = transportManager.pcName.ifBlank { "PC" }
            )
            ProtocolConstants.TYPE_FILE_OFFER,
            ProtocolConstants.TYPE_FILE_CHUNK,
            ProtocolConstants.TYPE_FILE_COMPLETE,
            ProtocolConstants.TYPE_FILE_ACK -> fileTransferManager.handleIncomingPacket(
                pkt,
                senderDeviceId = "PC",
                senderLabel = transportManager.pcName.ifBlank { "PC" }
            )
        }
    }

    private fun handleMeshPeerPacket(peerId: String, peerName: String, pkt: BmicPacket) {
        when (pkt.type) {
            ProtocolConstants.TYPE_CLIP_TEXT,
            ProtocolConstants.TYPE_CLIP_IMAGE_META,
            ProtocolConstants.TYPE_CLIP_IMAGE_CHUNK -> clipboardSyncManager.handleIncomingPacket(
                pkt,
                senderDeviceId = peerId,
                senderLabel = peerName
            )
            ProtocolConstants.TYPE_FILE_OFFER,
            ProtocolConstants.TYPE_FILE_CHUNK,
            ProtocolConstants.TYPE_FILE_COMPLETE,
            ProtocolConstants.TYPE_FILE_ACK -> fileTransferManager.handleIncomingPacket(
                pkt,
                senderDeviceId = peerId,
                senderLabel = peerName
            )
            ProtocolConstants.TYPE_HOTSPOT_STATUS -> {
                val j = pkt.payloadAsJson() ?: return
                val st = HotspotStatusInfo.fromJson(j)
                updateState {
                    copy(
                        hotspotBusy = false,
                        remoteHotspotActive = st.active,
                        remoteHotspotSsid = st.ssid.ifBlank { remoteHotspotSsid },
                        remoteHotspotHostName = st.hostDeviceName.ifBlank { peerName },
                        remoteHotspotBatteryPct = if (st.batteryPct >= 0) st.batteryPct else remoteHotspotBatteryPct,
                        remoteHotspotNetType = st.networkType.ifBlank { remoteHotspotNetType },
                        hotspotDetail = st.detail
                    )
                }
                InstantHotspotTileService.requestTileUpdate(this)
                if (st.active && st.ssid.isNotBlank() && prefs.recvHotspot) {
                    hotspotClientController.applyHotspotReady(st, fromUserAction = true)
                }
            }
        }
    }

    private fun applyEffectiveCaptureState() = synchronized(captureLock) {
        val shouldStream = prefs.masterEnabled
                && prefs.sendMic
                && transportManager.isConnected
                && transportManager.pcAcceptsMic
                && assignedRole.equals("ACTIVE", ignoreCase = true)
                && pcWantsCapture
                && !yieldCoordinator.isYielded()

        val wasStreaming = captureEngine.isCapturing
        if (shouldStream && !wasStreaming) {
            if (!promoteToMicrophoneForeground()) {
                return@synchronized
            }
            acquireStreamLocks()
            val ok = captureEngine.start()
            if (ok) {
                bgMicBlockedByOs = false
                vibrateSubtle(isStart = true)
                updateState {
                    copy(
                        isLiveStreaming = true,
                        bgMicBlockedHint = false,
                        statusDetail = buildStatusSummary(connected, transportLabel, pcName)
                    )
                }
                if (prefs.showOverlayPill) {
                    overlayPill.update(true, "PC Mic LIVE • ${transportManager.currentTransportLabel}", phoneMuted, 0f)
                }
            } else {
                releaseStreamLocks()
                demoteToStandbyForeground()
            }
            refreshNotification(force = true)
        } else if (!shouldStream && wasStreaming) {
            captureEngine.stopAndReleaseSync()
            releaseStreamLocks()
            overlayPill.hide()
            demoteToStandbyForeground()
            vibrateSubtle(isStart = false)
            updateState {
                copy(
                    isLiveStreaming = false,
                    rmsLevel = 0f,
                    statusDetail = buildStatusSummary(connected, transportLabel, pcName)
                )
            }
            refreshNotification(force = true)
        } else if (!shouldStream) {
            overlayPill.hide()
            updateState {
                copy(
                    isLiveStreaming = false,
                    rmsLevel = 0f,
                    statusDetail = buildStatusSummary(connected, transportLabel, pcName)
                )
            }
            refreshNotification(force = false)
        }
    }

    /**
     * Rooted / LSPosed phones use BrokenPhoneHook to promote/demote seamlessly on demand -> keep original path 100% untouched.
     * Non-rooted Android 14-16 phones MUST hold FOREGROUND_SERVICE_TYPE_MICROPHONE from when the user taps Power ON,
     * otherwise Android blocks background promotion when Windows Auto On-Demand requests the mic later.
     */
    private fun shouldKeepMicFgsInStandby(): Boolean =
        !prefs.rootDetectedCached && !yieldCoordinator.hookAlive

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun startStandbyForeground(fromUserAction: Boolean = false) {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            shouldKeepMicFgsInStandby() &&
            hasRecordAudioPermission() &&
            (fromUserAction || micFgsCurrentlyHeld)
        ) {
            try {
                startForeground(
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
                micFgsCurrentlyHeld = true
                bgMicBlockedByOs = false
                updateState { copy(micFgsArmed = true, bgMicBlockedHint = false) }
                return
            } catch (t: Throwable) {
                android.util.Log.w("BrokenPhone", "Non-root standby mic FGS arm deferred: ${t.message}")
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } catch (_: Throwable) {
                startForeground(NOTIF_ID, notif)
            }
        } else {
            startForeground(NOTIF_ID, notif)
        }
        if (!shouldKeepMicFgsInStandby()) {
            micFgsCurrentlyHeld = false
        }
    }

    private fun promoteToMicrophoneForeground(): Boolean {
        if (!hasRecordAudioPermission()) {
            bgMicBlockedByOs = true
            updateState {
                copy(
                    micFgsArmed = false,
                    bgMicBlockedHint = true,
                    isLiveStreaming = false,
                    statusDetail = "Grant Microphone permission inside BrokenPhone"
                )
            }
            sendErrorStatus("Microphone permission not granted on phone")
            refreshNotification(force = true)
            return false
        }

        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // On non-root where MICROPHONE FGS is already held from UI start, no risky background re-promotion needed!
            if (shouldKeepMicFgsInStandby() && micFgsCurrentlyHeld) {
                bgMicBlockedByOs = false
                return true
            }
            return try {
                startForeground(
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
                micFgsCurrentlyHeld = true
                bgMicBlockedByOs = false
                updateState { copy(micFgsArmed = true, bgMicBlockedHint = false) }
                true
            } catch (t: Throwable) {
                android.util.Log.w("BrokenPhone", "promoteToMicrophoneForeground blocked by OS: ${t.message}")
                if (shouldKeepMicFgsInStandby()) {
                    // Android 14-16 blocked background mic promotion on non-root!
                    // Avoid starting a silently-muted AudioRecord (which would trigger false "Another App" yield).
                    micFgsCurrentlyHeld = false
                    bgMicBlockedByOs = true
                    updateState {
                        copy(
                            micFgsArmed = false,
                            bgMicBlockedHint = true,
                            isLiveStreaming = false,
                            statusDetail = "Tap to open BrokenPhone once to arm background mic"
                        )
                    }
                    sendErrorStatus("Open BrokenPhone on phone once to arm background mic")
                    refreshNotification(force = true)
                    false
                } else {
                    try { startForeground(NOTIF_ID, notif) } catch (_: Throwable) {}
                    true
                }
            }
        }
        micFgsCurrentlyHeld = true
        return true
    }

    private fun demoteToStandbyForeground() {
        // CRITICAL FOR NON-ROOT AUTO ON-DEMAND:
        // On non-rooted Android 14-16, keep FOREGROUND_SERVICE_TYPE_MICROPHONE attached in Standby
        // (AudioRecord is stopped & released -> mic hardware 100% closed, no green dot, zero drain)
        // so subsequent Windows Auto On-Demand requests wake Standby -> LIVE reliably in the background.
        // On rooted / LSPosed phones, demote back to CONNECTED_DEVICE exactly as before.
        if (shouldKeepMicFgsInStandby() && micFgsCurrentlyHeld) {
            refreshNotification(force = true)
            return
        }
        micFgsCurrentlyHeld = false
        startStandbyForeground(fromUserAction = false)
    }

    private fun acquireStandbyWakeLock() {
        try {
            if (standbyWakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                standbyWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BrokenPhone::StandbyLinkLock").apply {
                    setReferenceCounted(false)
                }
            }
            standbyWakeLock?.acquire(12 * 60 * 60 * 1000L)
        } catch (_: Throwable) {}
    }

    private fun releaseStandbyWakeLock() {
        try { if (standbyWakeLock?.isHeld == true) standbyWakeLock?.release() } catch (_: Throwable) {}
    }

    private fun acquireWakeBurst(durationMs: Long) {
        try {
            if (wakeBurstLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeBurstLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BrokenPhone::WakeBurst").apply {
                    setReferenceCounted(false)
                }
            }
            wakeBurstLock?.acquire(durationMs)
        } catch (_: Throwable) {}
    }

    private fun releaseWakeBurst() {
        try { if (wakeBurstLock?.isHeld == true) wakeBurstLock?.release() } catch (_: Throwable) {}
    }

    private fun acquireStreamLocks() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BrokenPhone::CaptureWakeLock")
            }
            if (wakeLock?.isHeld == false) wakeLock?.acquire(4 * 60 * 60 * 1000L)
        } catch (_: Throwable) {}

        try {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "BrokenPhone::LowLatencyWifi")
            }
            if (wifiLock?.isHeld == false) wifiLock?.acquire()
        } catch (_: Throwable) {}
    }

    private fun releaseStreamLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Throwable) {}
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Throwable) {}
    }

    private fun vibrateSubtle(isStart: Boolean) {
        if (!prefs.hapticFeedback) return
        try {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (isStart) {
                vib.vibrate(VibrationEffect.createOneShot(25, 110))
            } else {
                vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 15, 45, 15), intArrayOf(0, 80, 0, 80), -1))
            }
        } catch (_: Throwable) {}
    }

    private fun pushPhoneStatus(encodeUs: Long) {
        val stateName = when {
            yieldCoordinator.isYielded() -> "YIELDED"
            phoneMuted -> "MUTED"
            captureEngine.isCapturing -> "STREAMING"
            else -> "IDLE"
        }
        val bat = try {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        } catch (_: Throwable) { -1 }

        val json = JSONObject()
            .put("state", stateName)
            .put("yieldedBy", yieldCoordinator.yieldReason())
            .put("batteryPct", bat)
            .put("encodeUs", encodeUs)
            .put("detail", "")
        transportManager.sendPacket(BmicPacket.createJson(ProtocolConstants.TYPE_STATUS, json))
    }

    private fun sendErrorStatus(detail: String) {
        val json = JSONObject()
            .put("state", "ERROR")
            .put("detail", detail)
        transportManager.sendPacket(BmicPacket.createJson(ProtocolConstants.TYPE_STATUS, json))
    }

    private fun buildStatusSummary(connected: Boolean, transportLabel: String, pcName: String): String {
        val target = pcName.ifBlank { "PC" }
        return when {
            !prefs.masterEnabled -> "BrokenPhone is OFF"
            !connected -> "Waiting for Wi-Fi, Hotspot, USB, Tailscale, or Bluetooth..."
            bgMicBlockedByOs -> "Connected to $target ($transportLabel) — Tap to arm background mic"
            yieldCoordinator.isYielded() -> "${yieldCoordinator.yieldReason()} using mic · Clipboard & Files active"
            phoneMuted -> "Connected to $target ($transportLabel) · Mic muted"
            captureEngine.isCapturing -> {
                val appPart = if (pcCaptureReason.isNotBlank()) " → $pcCaptureReason" else ""
                "Streaming mic via $transportLabel$appPart"
            }
            roleConfirmedByPc && !assignedRole.equals("ACTIVE", ignoreCase = true) ->
                "Another phone is active for mic on $target"
            !prefs.micEnabled -> "Clipboard & Files active · Mic disabled"
            else -> "Ready · Mic free · Clipboard & Files active"
        }
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "BrokenPhone Live Status", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shows whether BrokenPhone is in Standby, LIVE streaming, or Paused"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val st = _state.value
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val muteIntent = PendingIntent.getService(
            this, 1, Intent(this, BrokenPhoneService::class.java).setAction(ACTION_TOGGLE_MUTE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val offIntent = PendingIntent.getService(
            this, 2, Intent(this, BrokenPhoneService::class.java).setAction(ACTION_STOP_MASTER),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val targetPc = st.pcName.ifBlank { "PC" }
        val linkTag = st.transportLabel.ifBlank { st.transport.label }
        val title = when {
            !st.connected -> "BrokenPhone · Searching for PC"
            st.bgMicBlockedHint -> "Connected · $targetPc (Arm Mic)"
            st.isLiveStreaming -> "LIVE · Connected to $targetPc ($linkTag)"
            st.isMuted -> "Connected · $targetPc (Muted)"
            st.isYielded -> "Connected · $targetPc (Mic Paused)"
            st.roleConfirmed && !st.role.equals("ACTIVE", ignoreCase = true) -> "Connected · $targetPc (Standby)"
            else -> "Connected · $targetPc ($linkTag)"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_brokenphone)
            .setContentTitle(title)
            .setContentText(st.statusDetail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, if (phoneMuted) "Unmute" else "Mute", muteIntent)
            .addAction(0, "Turn Off", offIntent)
            .build()
    }

    private fun refreshNotification(force: Boolean) {
        val st = _state.value
        val stateKey = "${st.connected}|${st.pcName}|${st.transportLabel}|${st.role}|${st.roleConfirmed}|${st.isLiveStreaming}|${st.isMuted}|${st.isYielded}|${st.bgMicBlockedHint}"
        val sig = "$stateKey|${st.statusDetail}|$phoneMuted"
        val now = System.currentTimeMillis()
        val stateChanged = stateKey != lastNotifStateKey
        if (!force && !stateChanged && sig == lastNotifSignature) return
        if (!force && !stateChanged && now - lastNotifUpdateMs < 900L) return
        lastNotifStateKey = stateKey
        lastNotifSignature = sig
        lastNotifUpdateMs = now
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification())
        } catch (_: Throwable) {}
    }

    private fun updateState(transform: PhoneUiState.() -> PhoneUiState) {
        _state.value = _state.value.transform()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        micFgsCurrentlyHeld = false
        bgMicBlockedByOs = false
        captureEngine.stopAndReleaseSync()
        releaseStreamLocks()
        releaseStandbyWakeLock()
        releaseWakeBurst()
        overlayPill.hide()
        fileTransferManager.dismissOverlay()
        clipboardSyncManager.stop()
        peerMeshManager.stop()
        hotspotHostController.cancelAutoOff()
        transportManager.stop("SERVICE_DESTROY")
        yieldCoordinator.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
