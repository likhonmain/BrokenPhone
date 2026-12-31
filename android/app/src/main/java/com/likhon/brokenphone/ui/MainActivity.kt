package com.likhon.brokenphone.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.likhon.brokenphone.BuildConfig
import com.likhon.brokenphone.clipboard.SyncedClipItem
import com.likhon.brokenphone.data.PairedMeshPeer
import com.likhon.brokenphone.data.PairingImportKind
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.files.ActiveTransferInfo
import com.likhon.brokenphone.files.PendingIncomingFile
import com.likhon.brokenphone.protocol.ProtocolConstants
import com.likhon.brokenphone.root.RootHelper
import com.likhon.brokenphone.service.BrokenPhoneService
import com.likhon.brokenphone.service.PhoneUiState
import com.likhon.brokenphone.transport.MeshPeerInfo
import com.likhon.brokenphone.transport.PeerMeshManager
import com.likhon.brokenphone.transport.TransportKind
import com.likhon.brokenphone.util.ToastHelper

class MainActivity : ComponentActivity() {

    private lateinit var prefs: PrefsManager
    private var uiRefreshNonce by mutableIntStateOf(0)

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        uiRefreshNonce++
        val grantedAll = results.values.all { it }
        if (grantedAll && results.isNotEmpty()) {
            ToastHelper.showNow(this, "Permissions granted ✓")
        } else if (results.isNotEmpty()) {
            ToastHelper.showNow(this, "Some permissions were denied — tap App Info to allow")
        }
    }

    private val filePickerLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val i = Intent(this, ShareDispatchActivity::class.java).apply {
                putParcelableArrayListExtra(ShareDispatchActivity.EXTRA_URIS, ArrayList(uris))
            }
            startActivity(i)
        }
    }

    private val qrScannerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == RESULT_OK) {
            val raw = res.data?.getStringExtra(QrScannerActivity.EXTRA_QR_JSON)
            val result = if (!raw.isNullOrBlank()) prefs.applyPairingJsonDetailed(raw) else null
            when (result?.kind) {
                PairingImportKind.PC -> {
                    uiRefreshNonce++
                    if (prefs.masterEnabled) {
                        startService(Intent(this, BrokenPhoneService::class.java).setAction(BrokenPhoneService.ACTION_REFRESH_SETTINGS))
                    }
                    ToastHelper.showNow(this, "Paired with ${result.label} via QR ✓")
                }
                PairingImportKind.ANDROID_PEER -> {
                    uiRefreshNonce++
                    BrokenPhoneService.instance?.peerMeshManager?.triggerReconnectNow()
                    ToastHelper.showNow(this, "Paired with ${result.label} in Mesh ✓")
                }
                else -> {
                    ToastHelper.showNow(this, "Invalid BrokenPhone pairing QR")
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        prefs = PrefsManager(this)
        requestMissingCorePermissionsSilentlyOnFirstRun()

        if (prefs.masterEnabled && BrokenPhoneService.instance == null) {
            ContextCompat.startForegroundService(
                this,
                Intent(this, BrokenPhoneService::class.java)
                    .setAction(BrokenPhoneService.ACTION_START_MASTER)
                    .putExtra(BrokenPhoneService.EXTRA_FROM_USER_ACTION, true)
            )
        }

        setContent {
            val svcState by BrokenPhoneService.state.collectAsState()
            val meshPeers by BrokenPhoneService.meshPeers.collectAsState()
            val clipHistory by BrokenPhoneService.clipHistory.collectAsState()
            val pendingInbox by BrokenPhoneService.pendingInbox.collectAsState()
            val activeTransfers by BrokenPhoneService.activeTransfers.collectAsState()
            val nonce = uiRefreshNonce

            var localTheme by remember { mutableStateOf(prefs.themeId) }
            var localFont by remember { mutableStateOf(prefs.fontId) }
            var localAccent by remember { mutableStateOf(prefs.accentHex) }

            LaunchedEffect(svcState.themeId, svcState.fontId, svcState.accentHex) {
                if (svcState.themeId.isNotBlank()) localTheme = svcState.themeId
                if (svcState.fontId.isNotBlank()) localFont = svcState.fontId
                localAccent = svcState.accentHex
            }

            BrokenPhoneTheme(themeId = localTheme, fontId = localFont, accentHex = localAccent) {
                val p = LocalBpPalette.current
                LaunchedEffect(p.isLight) {
                    if (p.isLight) {
                        enableEdgeToEdge(
                            statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
                            navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                        )
                    } else {
                        enableEdgeToEdge(
                            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
                            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        )
                    }
                }

                BrokenPhoneRootUi(
                    state = svcState,
                    meshPeers = meshPeers,
                    clipHistory = clipHistory,
                    pendingInbox = pendingInbox,
                    activeTransfers = activeTransfers,
                    refreshNonce = nonce,
                    currentTheme = localTheme,
                    currentFont = localFont,
                    currentAccent = localAccent,
                    onUpdateAppearance = { t, f, a ->
                        localTheme = t
                        localFont = f
                        localAccent = a
                        val svc = BrokenPhoneService.instance
                        if (svc != null) {
                            svc.setAppearance(t, f, a)
                        } else {
                            prefs.themeId = t
                            prefs.fontId = f
                            prefs.accentHex = a
                            prefs.appearanceRevision = maxOf(System.currentTimeMillis(), prefs.appearanceRevision + 1L)
                        }
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        uiRefreshNonce++
    }

    private fun requestMissingCorePermissionsSilentlyOnFirstRun() {
        val needed = getMissingCorePermissions()
        if (needed.isNotEmpty() && !prefs.rootDetectedCached) {
            permLauncher.launch(needed.toTypedArray())
        }
    }

    private fun getMissingCorePermissions(): List<String> {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            needed.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)
                needed.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return needed
    }

    private fun hasPerm(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hasBluetoothPerms(): Boolean =
        if (Build.VERSION.SDK_INT >= 31) hasPerm(Manifest.permission.BLUETOOTH_CONNECT) && hasPerm(Manifest.permission.BLUETOOTH_SCAN)
        else true

    private fun hasNotifPerm(): Boolean =
        if (Build.VERSION.SDK_INT >= 33) hasPerm(Manifest.permission.POST_NOTIFICATIONS) else true

    private fun hasAllFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true

    private fun isBatteryUnrestricted(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    @SuppressLint("MissingPermission")
    private fun queryBluetoothPairStatus(): Pair<Boolean, String> {
        if (!hasBluetoothPerms()) return false to "Grant Bluetooth permission to inspect pairing"
        return try {
            val bm = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = bm?.adapter ?: return false to "Bluetooth unavailable on device"
            if (!adapter.isEnabled) return false to "Bluetooth is OFF — enable for offline fallback"
            val bonded = adapter.bondedDevices ?: emptySet()
            val savedMac = prefs.pcBtMac.uppercase()
            val savedName = prefs.pcName.trim()
            val match = bonded.firstOrNull { savedMac.isNotBlank() && it.address.equals(savedMac, ignoreCase = true) }
                ?: bonded.firstOrNull { savedName.isNotBlank() && it.name?.equals(savedName, ignoreCase = true) == true }
                ?: bonded.firstOrNull { it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER }
            if (match != null) {
                val label = match.name?.ifBlank { match.address } ?: savedName.ifBlank { match.address }
                true to "Bluetooth paired with $label"
            } else {
                false to "Pair your PC once in Android Bluetooth Settings for offline fallback"
            }
        } catch (_: Throwable) {
            false to "Bluetooth pairing check unavailable"
        }
    }

    private fun toggleMaster(enable: Boolean) {
        prefs.masterEnabled = enable
        val i = Intent(this, BrokenPhoneService::class.java).apply {
            action = if (enable) BrokenPhoneService.ACTION_START_MASTER else BrokenPhoneService.ACTION_STOP_MASTER
            putExtra(BrokenPhoneService.EXTRA_FROM_USER_ACTION, true)
        }
        if (enable) ContextCompat.startForegroundService(this, i) else startService(i)
    }

    private fun applyFeatureToggle(mic: Boolean? = null, clip: Boolean? = null, files: Boolean? = null) {
        applyDirectionalPermission(
            sendMic = mic,
            sendClipboard = clip,
            recvClipboard = clip,
            sendFiles = files,
            recvFiles = files
        )
    }

    private fun applyDirectionalPermission(
        sendMic: Boolean? = null,
        sendClipboard: Boolean? = null,
        recvClipboard: Boolean? = null,
        sendFiles: Boolean? = null,
        recvFiles: Boolean? = null,
        shareHotspot: Boolean? = null,
        recvHotspot: Boolean? = null
    ) {
        val svc = BrokenPhoneService.instance
        if (svc != null) {
            svc.setDirectionalPermissions(
                sendMic = sendMic,
                sendClipboard = sendClipboard,
                recvClipboard = recvClipboard,
                sendFiles = sendFiles,
                recvFiles = recvFiles,
                shareHotspot = shareHotspot,
                recvHotspot = recvHotspot
            )
        } else {
            if (sendMic != null) prefs.sendMic = sendMic
            if (sendClipboard != null) prefs.sendClipboard = sendClipboard
            if (recvClipboard != null) prefs.recvClipboard = recvClipboard
            if (sendFiles != null) prefs.sendFiles = sendFiles
            if (recvFiles != null) prefs.recvFiles = recvFiles
            if (shareHotspot != null) prefs.shareHotspot = shareHotspot
            if (recvHotspot != null) prefs.recvHotspot = recvHotspot
            prefs.capsRevision = maxOf(System.currentTimeMillis(), prefs.capsRevision + 1L)
        }
        uiRefreshNonce++
    }

    @SuppressLint("MissingPermission")
    private fun queryBondedBluetoothAndroidCandidates(): List<Pair<String, String>> {
        if (!hasBluetoothPerms()) return emptyList()
        return try {
            val bm = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val bonded = bm?.adapter?.bondedDevices ?: emptySet()
            bonded.map { dev ->
                val name = dev.name?.ifBlank { dev.address } ?: dev.address
                name to dev.address.uppercase()
            }.sortedBy { it.first.lowercase() }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun generateQrImageBitmap(payload: String, sizePx: Int = 460): ImageBitmap? {
        return try {
            val matrix = MultiFormatWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val bmp = android.graphics.Bitmap.createBitmap(sizePx, sizePx, android.graphics.Bitmap.Config.ARGB_8888)
            for (y in 0 until sizePx) {
                for (x in 0 until sizePx) {
                    bmp.setPixel(x, y, if (matrix.get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE)
                }
            }
            bmp.asImageBitmap()
        } catch (_: Throwable) {
            null
        }
    }

    private fun applyLanInterfaceMode(mode: String) {
        val svc = BrokenPhoneService.instance
        if (svc != null) {
            svc.setLanInterfaceMode(mode)
        } else {
            prefs.lanInterfaceMode = mode
            uiRefreshNonce++
        }
        val msg = when (mode) {
            "WIFI_ONLY" -> "LAN priority: Wi-Fi Only ✓"
            "HOTSPOT_FIRST" -> "LAN priority: Hotspot First ✓"
            else -> "LAN priority: Wi-Fi First ✓"
        }
        ToastHelper.showNow(this, msg)
    }

    private fun applySyncedSetting(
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
        val svc = BrokenPhoneService.instance
        if (svc != null) {
            svc.updateSyncedSettings(
                tailscaleEnabled = tailscaleEnabled,
                clipSyncImages = clipSyncImages,
                clipIgnoreSensitive = clipIgnoreSensitive,
                clipCompressOnBluetooth = clipCompressOnBluetooth,
                clipMaxImageMb = clipMaxImageMb,
                micCaptureMode = micCaptureMode,
                micCodec = micCodec,
                micInputGain = micInputGain,
                micHighPass = micHighPass,
                micNoiseGate = micNoiseGate,
                micNoiseSuppression = micNoiseSuppression,
                defaultPhoneToPcMode = defaultPhoneToPcMode,
                stagingAutoCleanHours = stagingAutoCleanHours,
                autoCopyTempDropsToClipboard = autoCopyTempDropsToClipboard
            )
        } else {
            if (tailscaleEnabled != null) prefs.remoteTailscaleMode = tailscaleEnabled
            if (clipSyncImages != null) prefs.clipSyncImages = clipSyncImages
            if (clipIgnoreSensitive != null) prefs.clipIgnoreSensitive = clipIgnoreSensitive
            if (clipCompressOnBluetooth != null) prefs.clipCompressOnBluetooth = clipCompressOnBluetooth
            if (clipMaxImageMb != null) prefs.clipMaxImageMb = clipMaxImageMb
            if (micCaptureMode != null) prefs.micCaptureMode = micCaptureMode
            if (micCodec != null) prefs.codec = micCodec
            if (micInputGain != null) prefs.micInputGain = micInputGain
            if (micHighPass != null) prefs.micHighPass = micHighPass
            if (micNoiseGate != null) prefs.micNoiseGate = micNoiseGate
            if (micNoiseSuppression != null) prefs.micNoiseSuppression = micNoiseSuppression
            if (defaultPhoneToPcMode != null) prefs.defaultPhoneToPcMode = defaultPhoneToPcMode
            if (stagingAutoCleanHours != null) prefs.stagingAutoCleanHours = stagingAutoCleanHours
            if (autoCopyTempDropsToClipboard != null) prefs.autoCopyTempDropsToClipboard = autoCopyTempDropsToClipboard
            prefs.settingsSyncRevision = maxOf(System.currentTimeMillis(), prefs.settingsSyncRevision + 1L)
            uiRefreshNonce++
        }
    }

    private fun openExternalUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Throwable) {
            ToastHelper.showNow(this, "Could not open browser")
        }
    }

    private fun openAppSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: Throwable) {}
    }

    private fun openAllFilesPermissionSettings() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Throwable) {
                openAppSettings()
            }
        }
    }

    private fun openOverlayPermissionSettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Throwable) {
            openAppSettings()
        }
    }

    // ========================================================================
    //  ROOT SHELL: CALM SOLID CANVAS + DIRECTIONAL SPRING TABS + GLASS DOCK
    // ========================================================================
    @Composable
    private fun BrokenPhoneRootUi(
        state: PhoneUiState,
        meshPeers: List<MeshPeerInfo>,
        clipHistory: List<SyncedClipItem>,
        pendingInbox: List<PendingIncomingFile>,
        activeTransfers: List<ActiveTransferInfo>,
        refreshNonce: Int,
        currentTheme: String,
        currentFont: String,
        currentAccent: String,
        onUpdateAppearance: (String, String, String) -> Unit
    ) {
        val p = LocalBpPalette.current
        var selectedTab by remember { mutableIntStateOf(0) }
        var showWorkstationSheet by remember { mutableStateOf(false) }
        var showMyQrSheet by remember { mutableStateOf(false) }
        var showBtPeerPicker by remember { mutableStateOf(false) }

        var rootAvailable by remember { mutableStateOf<Boolean?>(if (prefs.rootDetectedCached) true else null) }
        var dozeExempt by remember { mutableStateOf(isBatteryUnrestricted()) }
        var rootStatusMsg by remember { mutableStateOf("") }

        LaunchedEffect(refreshNonce) {
            dozeExempt = isBatteryUnrestricted()
            Thread({
                val hasRoot = RootHelper.isRootAvailable()
                prefs.rootDetectedCached = hasRoot
                val doze = if (hasRoot) RootHelper.isDozeWhitelisted(packageName) || isBatteryUnrestricted() else isBatteryUnrestricted()
                runOnUiThread {
                    rootAvailable = hasRoot
                    dozeExempt = doze
                }
            }, "BrokenPhone-DiagProbe").apply { isDaemon = true; start() }
        }

        BackHandler(enabled = showWorkstationSheet || showMyQrSheet || showBtPeerPicker) {
            showWorkstationSheet = false
            showMyQrSheet = false
            showBtPeerPicker = false
        }

        val effectiveMaster = state.masterOn || (BrokenPhoneService.instance == null && prefs.masterEnabled)
        val btPairInfo = remember(refreshNonce, prefs.pcBtMac, prefs.pcName) { queryBluetoothPairStatus() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(p.bg)
        ) {
            // Directional spring-animated tab host
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    val forward = targetState > initialState
                    val slideSpec = spring<IntOffset>(dampingRatio = 0.86f, stiffness = 430f)
                    if (forward) {
                        (slideInHorizontally(slideSpec) { it / 6 } + fadeIn(tween(180))) togetherWith
                            (slideOutHorizontally(slideSpec) { -it / 8 } + fadeOut(tween(140)))
                    } else {
                        (slideInHorizontally(slideSpec) { -it / 6 } + fadeIn(tween(180))) togetherWith
                            (slideOutHorizontally(slideSpec) { it / 8 } + fadeOut(tween(140)))
                    }
                },
                label = "MainTabTransition",
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
            ) { tab ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                ) {
                    Spacer(Modifier.height(10.dp))
                    when (tab) {
                        0 -> CoreTab(
                            state = state,
                            meshPeers = meshPeers,
                            effectiveMaster = effectiveMaster,
                            btPairInfo = btPairInfo,
                            rootAvailable = rootAvailable,
                            dozeExempt = dozeExempt,
                            onOpenWorkstationSheet = { showWorkstationSheet = true },
                            onOpenMyQrSheet = { showMyQrSheet = true },
                            onOpenBtPeerPicker = { showBtPeerPicker = true },
                            onOpenDiagnostics = { selectedTab = 4 }
                        )
                        1 -> MicTab(state = state, effectiveMaster = effectiveMaster)
                        2 -> ClipboardTab(state = state, history = clipHistory)
                        3 -> FilesTab(state = state, pendingInbox = pendingInbox, activeTransfers = activeTransfers)
                        4 -> SettingsTab(
                            state = state,
                            refreshNonce = refreshNonce,
                            currentTheme = currentTheme,
                            currentFont = currentFont,
                            currentAccent = currentAccent,
                            rootAvailable = rootAvailable,
                            dozeExempt = dozeExempt,
                            rootStatusMsg = rootStatusMsg,
                            onUpdateAppearance = onUpdateAppearance,
                            onApplyRoot = {
                                rootStatusMsg = "Applying KernelSU & OxygenOS shield…"
                                Thread({
                                    val hasRoot = RootHelper.isRootAvailable()
                                    prefs.rootDetectedCached = hasRoot
                                    if (!hasRoot) {
                                        runOnUiThread {
                                            rootAvailable = false
                                            rootStatusMsg = "KernelSU root not granted — allow BrokenPhone in KernelSU Manager."
                                            ToastHelper.showNow(this@MainActivity, "Grant root for BrokenPhone in KernelSU")
                                        }
                                        return@Thread
                                    }
                                    val res = RootHelper.applyRootOptimizations(packageName)
                                    val dozeNow = RootHelper.isDozeWhitelisted(packageName) || isBatteryUnrestricted()
                                    runOnUiThread {
                                        rootAvailable = true
                                        dozeExempt = dozeNow
                                        uiRefreshNonce++
                                        rootStatusMsg = if (res.ok) {
                                            "Applied ✓ Doze whitelisted, AppOps Clipboard & All-Files granted."
                                        } else {
                                            "Partial apply: ${res.output.take(90)}"
                                        }
                                        ToastHelper.showNow(
                                            this@MainActivity,
                                            if (res.ok) "KernelSU optimizations applied ✓" else "Applied with warnings"
                                        )
                                    }
                                }, "BrokenPhone-ApplyRoot").apply { isDaemon = true; start() }
                            }
                        )
                    }
                    Spacer(Modifier.height(114.dp))
                }
            }

            // Soft scroll-edge dissolve behind the floating Liquid Glass dock
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(112.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                p.scrollFadeColor.copy(alpha = 0.86f),
                                p.scrollFadeColor
                            )
                        )
                    )
            )

            // Floating Liquid Glass Dock (gliding spring active pill)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                FloatingGlassDock(
                    selectedTab = selectedTab,
                    pendingInboxCount = pendingInbox.size,
                    onSelectTab = { selectedTab = it }
                )
            }

            // Progressive-Disclosure Workstation Details Modal Sheet
            WorkstationDetailsSheet(
                visible = showWorkstationSheet,
                state = state,
                refreshNonce = refreshNonce,
                btPairInfo = btPairInfo,
                onDismiss = { showWorkstationSheet = false }
            )

            // Share This Device QR Modal Sheet (Android <-> Android Mesh Pairing)
            MyMeshQrSheet(
                visible = showMyQrSheet,
                refreshNonce = refreshNonce,
                onDismiss = { showMyQrSheet = false }
            )

            // Pick Already-Paired Bluetooth Device Modal Sheet (Offline Instant Hotspot / BT Mesh)
            BluetoothPeerPickerSheet(
                visible = showBtPeerPicker,
                refreshNonce = refreshNonce,
                onDismiss = { showBtPeerPicker = false }
            )
        }
    }

    @Composable
    private fun LargeTabHeader(
        title: String,
        subtitle: String? = null,
        trailing: @Composable () -> Unit
    ) {
        val p = LocalBpPalette.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 2.dp, end = 2.dp, top = 6.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = title,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.6).sp,
                    color = p.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        fontSize = 13.sp,
                        color = p.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            trailing()
        }
    }

    // ========================================================================
    //  TAB 0: CORE HUB
    // ========================================================================
    @Composable
    private fun CoreTab(
        state: PhoneUiState,
        meshPeers: List<MeshPeerInfo>,
        effectiveMaster: Boolean,
        btPairInfo: Pair<Boolean, String>,
        rootAvailable: Boolean?,
        dozeExempt: Boolean,
        onOpenWorkstationSheet: () -> Unit,
        onOpenMyQrSheet: () -> Unit,
        onOpenBtPeerPicker: () -> Unit,
        onOpenDiagnostics: () -> Unit
    ) {
        val p = LocalBpPalette.current
        val tsEnabled = if (BrokenPhoneService.instance != null) state.remoteMode else prefs.remoteTailscaleMode
        val tsIpConfigured = prefs.pcTailscaleIp.isNotBlank()
        val lanMode = if (BrokenPhoneService.instance != null) state.lanInterfaceMode else prefs.lanInterfaceMode
        val sendMicOn = if (BrokenPhoneService.instance != null) state.sendMic else prefs.sendMic
        val sendClipOn = if (BrokenPhoneService.instance != null) state.sendClipboard else prefs.sendClipboard
        val recvClipOn = if (BrokenPhoneService.instance != null) state.recvClipboard else prefs.recvClipboard
        val sendFilesOn = if (BrokenPhoneService.instance != null) state.sendFiles else prefs.sendFiles
        val recvFilesOn = if (BrokenPhoneService.instance != null) state.recvFiles else prefs.recvFiles
        val shareHsOn = if (BrokenPhoneService.instance != null) state.shareHotspot else prefs.shareHotspot
        val recvHsOn = if (BrokenPhoneService.instance != null) state.recvHotspot else prefs.recvHotspot

        val isConnectedWarn = state.connected && (state.isYielded || state.isMuted || state.bgMicBlockedHint)
        val (pillText, pillBg, pillFg, pillPulse) = when {
            !effectiveMaster -> Quad("Off", p.fillSubtle, p.textSecondary, false)
            !state.connected -> Quad("Searching", p.accentSoft, p.accentText, true)
            state.bgMicBlockedHint -> Quad("Arm Mic", p.amberSoft, p.amberText, false)
            state.isLiveStreaming -> Quad("Live", p.redSoft, p.redText, true)
            state.isMuted -> Quad("Muted", p.amberSoft, p.amberText, false)
            state.isYielded -> Quad("Mic Paused", p.amberSoft, p.amberText, false)
            else -> Quad("Connected", p.greenSoft, p.greenText, false)
        }

        LargeTabHeader(
            title = "BrokenPhone",
            subtitle = prefs.deviceName.ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}" }
        ) {
            AppleStatusPill(
                text = pillText,
                bgColor = pillBg,
                fgColor = pillFg,
                showDot = effectiveMaster,
                pulseDot = pillPulse,
                prominent = true
            )
        }

        // 1. Hero Continuity Card — NEVER displays a stale PC name unless actively connected!
        val linkLabel = state.transportLabel.ifBlank { state.transport.label }
        val lanProbeHint = when (lanMode) {
            "WIFI_ONLY" -> "Wi-Fi"
            "HOTSPOT_FIRST" -> "Hotspot & Wi-Fi"
            else -> "Wi-Fi & Hotspot"
        }
        val heroTitle = when {
            !effectiveMaster -> "Not Connected"
            state.connected -> state.pcName.ifBlank { "Windows PC" }
            else -> "Searching…"
        }
        val heroSub = when {
            !effectiveMaster -> "Tap power to connect via Wi-Fi, Hotspot, USB or BT"
            state.connected -> buildString {
                if (state.roleConfirmed && !state.role.equals("ACTIVE", ignoreCase = true)) {
                    append("Standby · Another phone active for mic")
                } else {
                    append("Data ${if (state.hasDataLane) "✓" else "…"}")
                    append(" · Files ${if (state.hasFileLane) "✓" else "…"}")
                    if (state.rttMs > 0.1) append(" · ${"%.1f".format(state.rttMs)} ms")
                }
            }
            else -> "Probing $lanProbeHint · USB · Tailscale · Bluetooth"
        }

        val bannerBg = when {
            !effectiveMaster -> p.fillSubtle
            !state.connected -> p.accentSoft
            state.isLiveStreaming -> p.redSoft
            isConnectedWarn || (state.roleConfirmed && !state.role.equals("ACTIVE", ignoreCase = true)) -> p.amberSoft
            else -> p.greenSoft
        }
        val bannerFg = when {
            !effectiveMaster -> p.textSecondary
            !state.connected -> p.accentText
            state.isLiveStreaming -> p.redText
            isConnectedWarn || (state.roleConfirmed && !state.role.equals("ACTIVE", ignoreCase = true)) -> p.amberText
            else -> p.greenText
        }
        val bannerText = when {
            !effectiveMaster -> "Bridge Off"
            !state.connected -> "Waiting for PC…"
            state.bgMicBlockedHint -> "Connected · Tap to arm mic"
            state.isLiveStreaming -> "Connected · Live Mic ($linkLabel)"
            state.isMuted -> "Connected · $linkLabel (Muted)"
            state.isYielded -> "Connected · $linkLabel (Mic Paused)"
            state.roleConfirmed && !state.role.equals("ACTIVE", ignoreCase = true) -> "Connected · $linkLabel (Standby)"
            else -> "Connected · $linkLabel"
        }

        InsetCard(padding = PaddingValues(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (state.connected) {
                    GreenSquircle(sizeDp = 44.dp, cornerDp = 13.dp) { c ->
                        LaptopVectorIcon(c, 22)
                    }
                } else {
                    BlueSquircle(sizeDp = 44.dp, cornerDp = 13.dp) { c ->
                        LaptopVectorIcon(c, 22)
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = heroTitle,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = p.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = heroSub,
                        fontSize = 12.5.sp,
                        color = p.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                ApplePowerCircleButton(
                    isOn = effectiveMaster,
                    isLive = state.isLiveStreaming,
                    isWarn = isConnectedWarn,
                    onClick = { toggleMaster(!effectiveMaster) }
                )
            }

            Spacer(Modifier.height(12.dp))

            // Prominent Connection State Banner (instant at-a-glance Connected / Searching clarity)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(13.dp))
                    .background(bannerBg)
                    .padding(horizontal = 13.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(bannerFg)
                    )
                    Text(
                        text = bannerText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = bannerFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (effectiveMaster && !state.connected) {
                    Text(
                        text = "Retry",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = p.accentText,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.surface.copy(alpha = 0.85f))
                            .applePressClickable(pressedScale = 0.94f) {
                                BrokenPhoneService.instance?.forceReconnectNow()
                                ToastHelper.showNow(this@MainActivity, "Re-probing PC now…")
                            }
                            .padding(horizontal = 11.dp, vertical = 5.dp)
                    )
                } else if (state.connected && state.rttMs > 0.1) {
                    Text(
                        text = "${"%.0f".format(state.rttMs)} ms",
                        fontFamily = BrokenPhoneThemes.MonoFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = bannerFg
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AppleProminentButton(
                    text = "Send Files",
                    leadingIcon = { c -> SendUpVectorIcon(c, 16) },
                    onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f)
                )
                AppleTintedButton(
                    text = if (tsEnabled) "Tailscale On" else "Tailscale Off",
                    bgColor = if (tsEnabled) p.tealSoft else p.fillSubtle,
                    fgColor = if (tsEnabled) p.tealText else p.textSecondary,
                    leadingIcon = { c -> GlobeVectorIcon(c, 15) },
                    onClick = {
                        applySyncedSetting(tailscaleEnabled = !tsEnabled)
                        ToastHelper.showNow(
                            this@MainActivity,
                            if (!tsEnabled) "Tailscale remote link ON ✓" else "Tailscale link OFF (Room/BT only)"
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 2. Instant Hotspot Quick Card (Tier 1 Unrooted Client & Root/LSPosed Host)
        if (recvHsOn || shareHsOn) {
            InsetSectionHeader(
                title = "Instant Hotspot",
                trailing = if (shareHsOn && !recvHsOn) "Host Ready" else "Tier 1 · Auto-Join",
                trailingColor = p.accentText
            )
            InsetCard(padding = PaddingValues(15.dp)) {
                if (recvHsOn) {
                    val hostName = state.remoteHotspotHostName.ifBlank {
                        prefs.preferredHotspotHostName.ifBlank {
                            prefs.pairedMeshPeers.firstOrNull { it.shareHotspot }?.deviceName ?: "Paired Phone"
                        }
                    }
                    val hsSub = when {
                        state.hotspotBusy -> state.hotspotDetail.ifBlank { "Waking $hostName over Bluetooth…" }
                        state.remoteHotspotActive -> buildString {
                            append(state.remoteHotspotSsid.ifBlank { "Hotspot Active" })
                            if (state.remoteHotspotNetType.isNotBlank()) append(" · ${state.remoteHotspotNetType}")
                            if (state.remoteHotspotBatteryPct >= 0) append(" · ${state.remoteHotspotBatteryPct}%")
                        }
                        else -> "Wakes $hostName via Bluetooth & auto-joins saved Wi-Fi"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (state.remoteHotspotActive) {
                            GreenSquircle(sizeDp = 40.dp, cornerDp = 12.dp) { c -> WifiVectorIcon(c, 20) }
                        } else {
                            BlueSquircle(sizeDp = 40.dp, cornerDp = 12.dp) { c -> WifiVectorIcon(c, 20) }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (state.remoteHotspotActive) "Connected to $hostName" else hostName,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = p.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = hsSub,
                                fontSize = 12.sp,
                                color = p.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(11.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        AppleProminentButton(
                            text = when {
                                state.hotspotBusy -> "Working…"
                                state.remoteHotspotActive -> "Turn Off Hotspot"
                                else -> "Connect Hotspot"
                            },
                            enabled = !state.hotspotBusy,
                            onClick = {
                                if (!effectiveMaster) toggleMaster(true)
                                val svc = BrokenPhoneService.instance
                                if (svc != null) {
                                    svc.requestRemoteHotspot(enable = !state.remoteHotspotActive, fromUserAction = true)
                                } else {
                                    val i = Intent(this@MainActivity, BrokenPhoneService::class.java).apply {
                                        action = BrokenPhoneService.ACTION_TOGGLE_INSTANT_HOTSPOT
                                        putExtra(BrokenPhoneService.EXTRA_FROM_USER_ACTION, true)
                                    }
                                    ContextCompat.startForegroundService(this@MainActivity, i)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        AppleTintedButton(
                            text = "Wi-Fi Panel",
                            bgColor = p.fillSubtle,
                            fgColor = p.textPrimary,
                            onClick = {
                                BrokenPhoneService.instance?.hotspotClientController?.launchInternetPanel()
                                    ?: runCatching {
                                        startActivity(Intent(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIFI_SETTINGS))
                                    }
                            }
                        )
                    }
                    Text(
                        text = "Tip: Add the 'Instant Hotspot' Quick Settings tile for 1-tap wake from any app.",
                        fontSize = 11.sp,
                        color = p.textMuted,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                } else {
                    val hostReady = state.hookConfirmedAlive || rootAvailable == true
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (state.localHotspotActive) {
                            GreenSquircle(sizeDp = 40.dp, cornerDp = 12.dp) { c -> WifiVectorIcon(c, 20) }
                        } else {
                            TealSquircle(sizeDp = 40.dp, cornerDp = 12.dp) { c -> WifiVectorIcon(c, 20) }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (state.localHotspotActive) "Sharing ${state.localHotspotSsid.ifBlank { "Hotspot" }}" else "Hotspot Host Armed",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = p.textPrimary
                            )
                            Text(
                                text = if (hostReady) "LSPosed/Root active · Tab & PC can wake hotspot even screen-off"
                                else "Enable BrokenPhone in LSPosed (or KernelSU) for screen-off hotspot sharing",
                                fontSize = 12.sp,
                                color = p.textSecondary,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                }
            }
        }

        // 3. Directional SEND Section (Local to THIS device only)
        InsetSectionHeader(title = "Send (From This Device)", trailing = "Local Only", trailingColor = p.tealText)
        InsetCard {
            AppleToggleRow(
                title = "Send Clipboard",
                subtitle = "Push copies made here to connected devices",
                checked = sendClipOn,
                onCheckedChange = { applyDirectionalPermission(sendClipboard = it) },
                leading = { IndigoSquircle { c -> ClipboardVectorIcon(c, 16) } }
            )
            InsetHairline(58.dp)
            AppleToggleRow(
                title = "Send Files",
                subtitle = "Share files to PC, Tab, or paired phones",
                checked = sendFilesOn,
                onCheckedChange = { applyDirectionalPermission(sendFiles = it) },
                leading = { GreenSquircle { c -> FilesVectorIcon(c, 16) } }
            )
            InsetHairline(58.dp)
            AppleToggleRow(
                title = "Send Microphone",
                subtitle = if (state.isLiveStreaming) "Streaming 48 kHz live to PC" else "Stream this device's mic to Windows PC",
                checked = sendMicOn,
                onCheckedChange = { applyDirectionalPermission(sendMic = it) },
                leading = { CoralSquircle { c -> MicVectorIcon(c, 16) } }
            )
            InsetHairline(58.dp)
            AppleToggleRow(
                title = "Share Instant Hotspot",
                subtitle = if (state.hookConfirmedAlive || rootAvailable == true)
                    "Let paired Tab/PC wake & turn on this hotspot"
                else "Requires LSPosed or Root on host phone",
                checked = shareHsOn,
                onCheckedChange = { applyDirectionalPermission(shareHotspot = it) },
                leading = { TealSquircle { c -> WifiVectorIcon(c, 16) } }
            )
        }

        // 4. Directional RECEIVE Section (Local to THIS device only)
        InsetSectionHeader(title = "Receive (On This Device)", trailing = "Local Only", trailingColor = p.accentText)
        InsetCard {
            AppleToggleRow(
                title = "Receive Clipboard",
                subtitle = "Accept text, links & images from paired devices",
                checked = recvClipOn,
                onCheckedChange = { applyDirectionalPermission(recvClipboard = it) },
                leading = { IndigoSquircle { c -> ClipboardVectorIcon(c, 16) } }
            )
            InsetHairline(58.dp)
            AppleToggleRow(
                title = "Receive Files",
                subtitle = "Show Quick-Folder overlay for incoming files",
                checked = recvFilesOn,
                onCheckedChange = { applyDirectionalPermission(recvFiles = it) },
                leading = { GreenSquircle { c -> FilesVectorIcon(c, 16) } }
            )
            InsetHairline(58.dp)
            AppleToggleRow(
                title = "Receive Instant Hotspot",
                subtitle = "Wake a paired host phone & auto-join Wi-Fi",
                checked = recvHsOn,
                onCheckedChange = { applyDirectionalPermission(recvHotspot = it) },
                leading = { BlueSquircle { c -> WifiVectorIcon(c, 16) } }
            )
            InsetHairline(58.dp)
            AppleNavRow(
                title = "Receive Microphone",
                subtitle = "PC Only · Android apps use built-in mic",
                leading = { CoralSquircle { c -> MicVectorIcon(c, 16) } },
                trailing = {
                    AppleStatusPill(
                        text = "PC Only",
                        bgColor = p.fillSubtle,
                        fgColor = p.textMuted
                    )
                },
                showChevron = false
            )
        }

        // 5. Paired Mesh Devices (Phone <-> Tab <-> Future Phones)
        val pairedPeers = remember(uiRefreshNonce, meshPeers) { prefs.pairedMeshPeers }
        val connectedById = remember(meshPeers) { meshPeers.associateBy { it.deviceId } }
        InsetSectionHeader(
            title = "Paired Android Devices",
            trailing = "${meshPeers.size} online",
            trailingColor = if (meshPeers.isNotEmpty()) p.greenText else p.textMuted
        )
        InsetCard(padding = PaddingValues(14.dp)) {
            if (pairedPeers.isEmpty()) {
                Text(
                    text = "Pair your OnePlus phone, Galaxy Tab, or extra phones to sync Clipboard, Files & Instant Hotspot directly over Wi-Fi, Tailscale, or Bluetooth.",
                    fontSize = 12.5.sp,
                    color = p.textSecondary,
                    lineHeight = 17.sp
                )
            } else {
                pairedPeers.forEachIndexed { idx, peer ->
                    val live = connectedById[peer.deviceId]
                    val isOnline = live != null
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (isOnline) p.green else p.textMuted)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${live?.deviceName ?: peer.deviceName} (${if (peer.deviceType == "TABLET") "Tab" else "Phone"})",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = p.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val sub = buildString {
                                append(if (isOnline) "Online · ${live!!.transport}" else "Offline · Ready via BT/LAN")
                                if (live?.shareHotspot == true || peer.shareHotspot) append(" · Hotspot Host")
                            }
                            Text(
                                text = sub,
                                fontSize = 11.5.sp,
                                color = p.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (recvHsOn && (live?.shareHotspot == true || peer.shareHotspot)) {
                            Text(
                                text = if (live?.hotspotActive == true) "Stop" else "Hotspot",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = p.accentText,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(p.accentSoft)
                                    .applePressClickable(pressedScale = 0.94f) {
                                        if (!effectiveMaster) toggleMaster(true)
                                        BrokenPhoneService.instance?.requestRemoteHotspot(
                                            hostDeviceId = peer.deviceId,
                                            enable = live?.hotspotActive != true,
                                            fromUserAction = true
                                        )
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                        Text(
                            text = "✕",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = p.textMuted,
                            modifier = Modifier
                                .clip(CircleShape)
                                .applePressClickable {
                                    prefs.removeMeshPeer(peer.deviceId)
                                    uiRefreshNonce++
                                    ToastHelper.showNow(this@MainActivity, "Removed ${peer.deviceName}")
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                    if (idx < pairedPeers.lastIndex) InsetHairline(18.dp)
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppleTintedButton(
                    text = "Show My QR",
                    bgColor = p.accentSoft,
                    fgColor = p.accentText,
                    onClick = onOpenMyQrSheet,
                    modifier = Modifier.weight(1f)
                )
                AppleTintedButton(
                    text = "Scan QR",
                    bgColor = p.tealSoft,
                    fgColor = p.tealText,
                    onClick = { qrScannerLauncher.launch(Intent(this@MainActivity, QrScannerActivity::class.java)) },
                    modifier = Modifier.weight(1f)
                )
                AppleTintedButton(
                    text = "Add BT",
                    bgColor = p.fillSubtle,
                    fgColor = p.textPrimary,
                    onClick = onOpenBtPeerPicker
                )
            }
        }

        // 3. Transport Mesh (4-column strip + Wi-Fi vs Hotspot LAN Priority selector)
        InsetSectionHeader(title = "Transport Mesh", trailing = "Auto-Switch")
        InsetCard(padding = PaddingValues(6.dp)) {
            val isHotspotActive = state.connected && state.transport == TransportKind.LAN && state.transportLabel == "Hotspot"
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TransportSlot(
                    title = "USB",
                    status = if (state.transport == TransportKind.USB) "Active" else "Plug-in",
                    active = state.transport == TransportKind.USB,
                    ready = false,
                    icon = { c -> UsbVectorIcon(c, 16) },
                    modifier = Modifier.weight(1f)
                )
                TransportVerticalRule()
                TransportSlot(
                    title = if (isHotspotActive) "Hotspot" else "Wi-Fi",
                    status = if (state.transport == TransportKind.LAN) "Active" else when (lanMode) {
                        "WIFI_ONLY" -> "Wi-Fi"
                        "HOTSPOT_FIRST" -> "Hotspot"
                        else -> "LAN"
                    },
                    active = state.transport == TransportKind.LAN,
                    ready = true,
                    icon = { c -> WifiVectorIcon(c, 16) },
                    modifier = Modifier.weight(1f)
                )
                TransportVerticalRule()
                TransportSlot(
                    title = "Tailscale",
                    status = when {
                        state.transport == TransportKind.TAILSCALE -> "Active"
                        tsEnabled && tsIpConfigured -> "Ready"
                        tsEnabled -> "No IP"
                        else -> "Off"
                    },
                    active = state.transport == TransportKind.TAILSCALE,
                    ready = tsEnabled && tsIpConfigured,
                    icon = { c -> GlobeVectorIcon(c, 16) },
                    onClick = { applySyncedSetting(tailscaleEnabled = !tsEnabled) },
                    modifier = Modifier.weight(1f)
                )
                TransportVerticalRule()
                TransportSlot(
                    title = "BT",
                    status = when {
                        state.transport == TransportKind.BLUETOOTH -> "Active"
                        btPairInfo.first -> "Paired"
                        else -> "Unpaired"
                    },
                    active = state.transport == TransportKind.BLUETOOTH,
                    ready = btPairInfo.first,
                    icon = { c -> BluetoothVectorIcon(c, 16) },
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(6.dp))
            InsetHairline(8.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "LAN Priority",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = p.textPrimary
                    )
                    Text(
                        text = when (lanMode) {
                            "WIFI_ONLY" -> "Ignores Mobile Hotspot"
                            "HOTSPOT_FIRST" -> "Prefers Phone Hotspot"
                            else -> "Router Wi-Fi before Hotspot"
                        },
                        fontSize = 11.5.sp,
                        color = p.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                AppleSegmentedControl(
                    options = listOf(
                        "WIFI_FIRST" to "Wi-Fi First",
                        "WIFI_ONLY" to "Wi-Fi Only",
                        "HOTSPOT_FIRST" to "Hotspot"
                    ),
                    selected = lanMode,
                    onSelect = { applyLanInterfaceMode(it) }
                )
            }
        }

        // 4. Workstation & Readiness (Progressive Disclosure)
        InsetSectionHeader(title = "Workstation & Readiness")
        InsetCard {
            val savedPcName = prefs.pcName.trim()
            val savedLan = prefs.pcLanIp.trim()
            val connSub = when {
                savedPcName.isNotBlank() && savedLan.isNotBlank() -> "$savedPcName · $savedLan"
                savedLan.isNotBlank() -> "$savedLan · ${if (btPairInfo.first) "BT paired" else "Tap to edit"}"
                savedPcName.isNotBlank() -> savedPcName
                else -> "Tap to configure PC"
            }
            AppleNavRow(
                title = "PC Connection",
                subtitle = connSub,
                subtitleMono = savedLan.isNotBlank(),
                leading = { BlueSquircle { c -> LaptopVectorIcon(c, 16) } },
                trailing = {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.accentSoft)
                            .applePressClickable(pressedScale = 0.94f) {
                                qrScannerLauncher.launch(Intent(this@MainActivity, QrScannerActivity::class.java))
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        QrScanVectorIcon(p.accentText, 13)
                        Text("Scan QR", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = p.accentText)
                    }
                },
                showChevron = true,
                onClick = onOpenWorkstationSheet
            )
            InsetHairline(58.dp)
            AppleNavRow(
                title = "Wake-on-Packet",
                subtitle = "Screen-off TCP/UDP :${ProtocolConstants.DEFAULT_WAKE_PORT}",
                subtitleMono = true,
                leading = { AmberSquircle { c -> BoltVectorIcon(c, 16) } },
                trailing = {
                    AppleStatusPill(
                        text = if (effectiveMaster) "Armed" else "Idle",
                        bgColor = if (effectiveMaster) p.greenSoft else p.fillSubtle,
                        fgColor = if (effectiveMaster) p.greenText else p.textSecondary
                    )
                },
                showChevron = false
            )
            InsetHairline(58.dp)
            val shieldOk = state.hookConfirmedAlive || (rootAvailable == true && dozeExempt)
            val shieldSub = buildString {
                append(if (rootAvailable == true) "KernelSU granted" else "Tap to inspect permissions")
                if (dozeExempt) append(" · Doze whitelisted")
                if (state.hookConfirmedAlive) append(" · LSPosed ok")
            }
            AppleNavRow(
                title = "Root & Doze Shield",
                subtitle = shieldSub,
                leading = {
                    if (shieldOk) GreenSquircle { c -> ShieldVectorIcon(c, 16) }
                    else AmberSquircle { c -> ShieldVectorIcon(c, 16) }
                },
                trailing = {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (shieldOk) p.green else p.amber)
                    )
                },
                showChevron = true,
                onClick = onOpenDiagnostics
            )
        }
    }

    @Composable
    private fun TransportVerticalRule() {
        val p = LocalBpPalette.current
        Box(
            modifier = Modifier
                .width(0.6.dp)
                .height(42.dp)
                .background(p.separator)
        )
    }

    @Composable
    private fun TransportSlot(
        title: String,
        status: String,
        active: Boolean,
        ready: Boolean,
        icon: @Composable (Color) -> Unit,
        onClick: (() -> Unit)? = null,
        modifier: Modifier = Modifier
    ) {
        val p = LocalBpPalette.current
        val slotBg by animateColorAsState(
            targetValue = if (active) p.accentSoft else Color.Transparent,
            animationSpec = tween(200),
            label = "TransportSlotBg"
        )
        val iconColor = when {
            active -> p.accentText
            ready -> p.textPrimary
            else -> p.textMuted
        }
        val statusColor = when {
            active -> p.accentText
            ready -> p.textSecondary
            else -> p.textMuted
        }
        Column(
            modifier = modifier
                .clip(RoundedCornerShape(14.dp))
                .background(slotBg)
                .let { if (onClick != null) it.applePressClickable(pressedScale = 0.95f, onClick = onClick) else it }
                .padding(vertical = 9.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            icon(iconColor)
            Text(
                text = title,
                fontSize = 12.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = if (active) p.textPrimary else p.textSecondary,
                maxLines = 1
            )
            Text(
                text = status,
                fontSize = 10.5.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                color = statusColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    // ========================================================================
    //  WORKSTATION DETAILS MODAL SHEET (Spring Entry + Scrim Fade)
    // ========================================================================
    @Composable
    private fun MyMeshQrSheet(
        visible: Boolean,
        refreshNonce: Int,
        onDismiss: () -> Unit
    ) {
        val p = LocalBpPalette.current
        if (!visible) return
        val payload = remember(visible, refreshNonce) {
            prefs.buildSelfMeshPairingJson(
                lanIp = PeerMeshManager.getPrimaryLanIp(),
                tailscaleIp = PeerMeshManager.getTailscaleIp(),
                btMac = prefs.localBtMacHint
            )
        }
        val qrBmp = remember(payload) { generateQrImageBitmap(payload, 440) }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.52f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(p.surface)
                    .border(1.dp, p.separator, RoundedCornerShape(26.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Pair ${prefs.deviceName}",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = p.textPrimary
                )
                Text(
                    text = "Scan this QR from BrokenPhone on your Galaxy Tab or another phone",
                    fontSize = 12.5.sp,
                    color = p.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp, bottom = 14.dp)
                )
                if (qrBmp != null) {
                    Box(
                        modifier = Modifier
                            .size(216.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White)
                            .padding(10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(bitmap = qrBmp, contentDescription = "Device Pairing QR", modifier = Modifier.fillMaxSize())
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "LAN: ${PeerMeshManager.getPrimaryLanIp().ifBlank { "Offline" }} · TS: ${PeerMeshManager.getTailscaleIp().ifBlank { "None" }}",
                    fontFamily = BrokenPhoneThemes.MonoFamily,
                    fontSize = 11.sp,
                    color = p.textSecondary
                )
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AppleTintedButton(
                        text = "Copy JSON",
                        bgColor = p.fillSubtle,
                        fgColor = p.textPrimary,
                        onClick = {
                            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("BrokenPhone Peer", payload))
                            ToastHelper.showNow(this@MainActivity, "Peer pairing JSON copied ✓")
                        },
                        modifier = Modifier.weight(1f)
                    )
                    AppleProminentButton(
                        text = "Done",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    @Composable
    private fun BluetoothPeerPickerSheet(
        visible: Boolean,
        refreshNonce: Int,
        onDismiss: () -> Unit
    ) {
        val p = LocalBpPalette.current
        if (!visible) return
        val devices = remember(visible, refreshNonce) { queryBondedBluetoothAndroidCandidates() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.52f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(p.surface)
                    .border(1.dp, p.separator, RoundedCornerShape(26.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
                    .padding(18.dp)
            ) {
                Text(
                    text = "Add Paired Bluetooth Device",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = p.textPrimary
                )
                Text(
                    text = "Pick your Bluetooth-paired OnePlus phone or Galaxy Tab for offline Instant Hotspot & Mesh",
                    fontSize = 12.sp,
                    color = p.textSecondary,
                    modifier = Modifier.padding(top = 3.dp, bottom = 12.dp)
                )
                if (devices.isEmpty()) {
                    Text(
                        text = "No paired Bluetooth devices found (or grant Bluetooth permission first).",
                        fontSize = 12.5.sp,
                        color = p.textMuted,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        devices.forEach { (name, mac) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(p.fillSubtle)
                                    .applePressClickable {
                                        val peerId = "bt_${mac.replace(":", "").lowercase()}"
                                        prefs.upsertMeshPeer(
                                            PairedMeshPeer(
                                                deviceId = peerId,
                                                deviceName = name,
                                                deviceType = "PHONE",
                                                btMac = mac,
                                                shareHotspot = true
                                            )
                                        )
                                        prefs.preferredHotspotHostId = peerId
                                        prefs.preferredHotspotHostName = name
                                        prefs.preferredHotspotBtMac = mac
                                        BrokenPhoneService.instance?.peerMeshManager?.triggerReconnectNow()
                                        uiRefreshNonce++
                                        ToastHelper.showNow(this@MainActivity, "Added $name as Instant Hotspot & Mesh peer ✓")
                                        onDismiss()
                                    }
                                    .padding(horizontal = 13.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = p.textPrimary)
                                    Text(mac, fontFamily = BrokenPhoneThemes.MonoFamily, fontSize = 11.sp, color = p.textSecondary)
                                }
                                Text("Add", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = p.accentText)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                AppleProminentButton(text = "Close", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    @Composable
    private fun WorkstationDetailsSheet(
        visible: Boolean,
        state: PhoneUiState,
        refreshNonce: Int,
        btPairInfo: Pair<Boolean, String>,
        onDismiss: () -> Unit
    ) {
        val p = LocalBpPalette.current
        var lanIp by remember(refreshNonce, visible) { mutableStateOf(prefs.pcLanIp) }
        var tsIp by remember(refreshNonce, visible) { mutableStateOf(prefs.pcTailscaleIp) }
        var btMac by remember(refreshNonce, visible) { mutableStateOf(prefs.pcBtMac) }

        LaunchedEffect(state.connected, state.pcName) {
            if (prefs.pcLanIp.isNotBlank()) lanIp = prefs.pcLanIp
            if (prefs.pcTailscaleIp.isNotBlank()) tsIp = prefs.pcTailscaleIp
            if (prefs.pcBtMac.isNotBlank()) btMac = prefs.pcBtMac
        }

        val saveAndReconnect = {
            prefs.pcLanIp = lanIp.trim()
            prefs.pcTailscaleIp = tsIp.trim()
            prefs.pcBtMac = btMac.trim().uppercase()
            uiRefreshNonce++
            if (prefs.masterEnabled) {
                startService(Intent(this@MainActivity, BrokenPhoneService::class.java).setAction(BrokenPhoneService.ACTION_REFRESH_SETTINGS))
            } else {
                toggleMaster(true)
            }
            ToastHelper.showNow(this@MainActivity, "Saved & reconnecting…")
            onDismiss()
        }

        Box(modifier = Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(tween(210)),
                exit = fadeOut(tween(170))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.44f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss
                        )
                )
            }

            AnimatedVisibility(
                visible = visible,
                enter = slideInVertically(
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
                    initialOffsetY = { it }
                ) + fadeIn(tween(160)),
                exit = slideOutVertically(
                    animationSpec = tween(200),
                    targetOffsetY = { it }
                ) + fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                val wsSheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
                val wsGlassBrush = if (p.isLight) {
                    Brush.linearGradient(
                        colors = listOf(Color(0xE2F8FBFF), Color(0xD4ECF3FC), Color(0xDEF4F8FE)),
                        start = Offset(0f, 0f),
                        end = Offset(900f, 1100f)
                    )
                } else {
                    Brush.linearGradient(
                        colors = listOf(Color(0xDC242731), Color(0xCE171922), Color(0xDC1B1D26)),
                        start = Offset(0f, 0f),
                        end = Offset(900f, 1100f)
                    )
                }
                val wsRimBrush = if (p.isLight) {
                    Brush.verticalGradient(listOf(Color(0xEBFFFFFF), Color(0x36FFFFFF)))
                } else {
                    Brush.verticalGradient(listOf(Color(0x48FFFFFF), Color(0x12FFFFFF)))
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(wsSheetShape)
                        .background(wsGlassBrush)
                        .border(1.1.dp, wsRimBrush, wsSheetShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                        .navigationBarsPadding()
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Grabber
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .width(36.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(p.textMuted.copy(alpha = 0.38f))
                    )

                    // Cancel · Workstation · Done
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Cancel",
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = p.textSecondary,
                            modifier = Modifier
                                .applePressClickable { onDismiss() }
                                .padding(horizontal = 4.dp, vertical = 6.dp)
                        )
                        Text(
                            text = "Workstation",
                            fontSize = 16.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = p.textPrimary
                        )
                        Text(
                            text = "Done",
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = p.accentText,
                            modifier = Modifier
                                .applePressClickable { saveAndReconnect() }
                                .padding(horizontal = 4.dp, vertical = 6.dp)
                        )
                    }

                    // Quick Pairing Actions
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AppleTintedButton(
                            text = "Scan PC QR",
                            leadingIcon = { c -> QrScanVectorIcon(c, 16) },
                            onClick = {
                                qrScannerLauncher.launch(Intent(this@MainActivity, QrScannerActivity::class.java))
                            },
                            modifier = Modifier.weight(1f)
                        )
                        AppleNeutralButton(
                            text = "Paste JSON",
                            leadingIcon = { c -> ClipboardVectorIcon(c, 15) },
                            onClick = {
                                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                                val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString().orEmpty()
                                if (txt.isNotBlank() && prefs.applyPairingJson(txt)) {
                                    lanIp = prefs.pcLanIp
                                    tsIp = prefs.pcTailscaleIp
                                    btMac = prefs.pcBtMac
                                    uiRefreshNonce++
                                    if (prefs.masterEnabled) {
                                        startService(Intent(this@MainActivity, BrokenPhoneService::class.java).setAction(BrokenPhoneService.ACTION_REFRESH_SETTINGS))
                                    }
                                    ToastHelper.showNow(this@MainActivity, "Imported PC pairing JSON ✓")
                                } else {
                                    ToastHelper.showNow(this@MainActivity, "Copy Pairing JSON in BrokenPhone PC first")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Grouped Endpoint Fields
                    InsetCard {
                        AppleInsetTextField(
                            label = "PC LAN IP (Room Wi-Fi)",
                            value = lanIp,
                            placeholder = "192.168.10.223"
                        ) { lanIp = it }
                        InsetHairline(14.dp)
                        AppleInsetTextField(
                            label = "PC Tailscale IP (Mobile Data / Remote)",
                            value = tsIp,
                            placeholder = "100.x.x.x"
                        ) { tsIp = it }
                        InsetHairline(14.dp)
                        AppleInsetTextField(
                            label = "PC Bluetooth MAC (Offline RFCOMM)",
                            value = btMac,
                            placeholder = "AA:BB:CC:DD:EE:FF"
                        ) { btMac = it }
                    }

                    // Live Bluetooth Pairing Status Banner
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (btPairInfo.first) p.greenSoft else p.amberSoft)
                            .padding(horizontal = 13.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (btPairInfo.first) p.green else p.amber)
                        )
                        Text(
                            text = btPairInfo.second,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (btPairInfo.first) p.greenText else p.amberText
                        )
                    }

                    AppleProminentButton(
                        text = "Save & Reconnect",
                        onClick = saveAndReconnect,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }

    // ========================================================================
    //  TAB 1: MICROPHONE
    // ========================================================================
    @Composable
    private fun MicTab(state: PhoneUiState, effectiveMaster: Boolean) {
        val p = LocalBpPalette.current
        val micOn = if (BrokenPhoneService.instance != null) state.micEnabled else prefs.micEnabled
        val captureMode = if (BrokenPhoneService.instance != null) state.micCaptureMode else prefs.micCaptureMode
        val codec = if (BrokenPhoneService.instance != null) state.micCodec else prefs.codec
        val gain = if (BrokenPhoneService.instance != null) state.micInputGain else prefs.micInputGain
        val hpf = if (BrokenPhoneService.instance != null) state.micHighPass else prefs.micHighPass
        val gate = if (BrokenPhoneService.instance != null) state.micNoiseGate else prefs.micNoiseGate
        val rnnoise = if (BrokenPhoneService.instance != null) state.micNoiseSuppression else prefs.micNoiseSuppression

        var hwNs by remember { mutableStateOf(prefs.hardwareNoiseSuppressor) }
        var overlayPill by remember { mutableStateOf(prefs.showOverlayPill) }
        var haptics by remember { mutableStateOf(prefs.hapticFeedback) }

        LargeTabHeader(title = "Microphone") {
            AppleSwitch(checked = micOn, onCheckedChange = { applyFeatureToggle(mic = it) })
        }

        val (statusLabel, statusBg, statusFg, pulse) = when {
            !effectiveMaster -> Quad("Engine Off", p.fillSubtle, p.textSecondary, false)
            !micOn -> Quad("Paused", p.fillSubtle, p.textSecondary, false)
            !state.connected -> Quad("Waiting for PC", p.accentSoft, p.accentText, true)
            state.isYielded -> Quad("Yielded to ${state.yieldedBy.ifBlank { "Phone App" }}", p.amberSoft, p.amberText, false)
            state.isMuted -> Quad("Muted", p.amberSoft, p.amberText, false)
            state.isLiveStreaming -> Quad("Live · Streaming", p.redSoft, p.redText, true)
            else -> Quad("Connected · Mic Free", p.greenSoft, p.greenText, false)
        }

        // Hero Acoustic Instrument Card
        InsetCard(padding = PaddingValues(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppleStatusPill(
                    text = statusLabel,
                    bgColor = statusBg,
                    fgColor = statusFg,
                    showDot = effectiveMaster && micOn,
                    pulseDot = pulse
                )
                Text(
                    text = if (state.connected) "${state.pcName} · 48 kHz $codec" else "48 kHz $codec",
                    fontSize = 12.sp,
                    color = p.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }

            Spacer(Modifier.height(14.dp))

            StudioAcousticVisualizer(
                rmsLevel = state.rmsLevel,
                isLive = state.isLiveStreaming,
                isStandby = effectiveMaster && micOn && state.connected && !state.isLiveStreaming,
                isMuted = state.isMuted,
                isYielded = state.isYielded,
                isMasterOn = effectiveMaster && micOn
            )

            Spacer(Modifier.height(12.dp))

            HairlineTelemetryStrip(
                items = listOf(
                    Triple("Link", if (state.connected) state.transportLabel else "Offline", if (state.connected) p.textPrimary else p.textMuted),
                    Triple("RTT", if (state.connected && state.rttMs > 0.1) "${"%.1f".format(state.rttMs)}ms" else "—", null),
                    Triple("Encode", if (state.encodeUs > 0) "${"%.1f".format(state.encodeUs / 1000.0)}ms" else "—", null),
                    Triple("Role", if (state.connected) state.role else "—", if (state.connected && state.role == "ACTIVE") p.greenText else p.textSecondary)
                )
            )

            Spacer(Modifier.height(12.dp))

            AppleTintedButton(
                text = if (state.isMuted) "Unmute Microphone" else "Mute Microphone",
                bgColor = if (state.isMuted) p.amberSoft else p.fillSubtle,
                fgColor = if (state.isMuted) p.amberText else p.textPrimary,
                leadingIcon = { c -> MuteVectorIcon(c, state.isMuted, 16) },
                onClick = { BrokenPhoneService.instance?.toggleMute() },
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Audio Engine (Synced with PC)
        InsetSectionHeader(title = "Audio Engine", trailing = "Synced with PC", trailingColor = p.accentText)
        InsetCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Capture Mode", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = p.textSecondary)
                    AppleSegmentedControl(
                        options = listOf("AUTO" to "Auto On-Demand", "ALWAYS" to "Always Active"),
                        selected = if (captureMode == "ALWAYS") "ALWAYS" else "AUTO",
                        onSelect = { applySyncedSetting(micCaptureMode = it) }
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Audio Codec", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = p.textSecondary)
                    AppleSegmentedControl(
                        options = listOf("OPUS" to "Opus 48 kHz", "PCM16" to "Raw PCM16"),
                        selected = if (codec == "PCM16") "PCM16" else "OPUS",
                        onSelect = { applySyncedSetting(micCodec = it) }
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("PC Input Gain", fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = p.textPrimary)
                        Text(
                            text = "${"%.0f".format(gain * 100f)}%",
                            fontFamily = BrokenPhoneThemes.MonoFamily,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = p.accentText
                        )
                    }
                    Slider(
                        value = gain.coerceIn(0.2f, 3.0f),
                        onValueChange = { applySyncedSetting(micInputGain = it) },
                        valueRange = 0.2f..3.0f,
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = p.accent,
                            inactiveTrackColor = p.segTrack
                        )
                    )
                }
            }

            InsetHairline(14.dp)
            AppleToggleRow(
                title = "High-Pass Filter (80 Hz)",
                subtitle = "Removes desk rumble & fan hum",
                checked = hpf,
                onCheckedChange = { applySyncedSetting(micHighPass = it) }
            )
            InsetHairline(14.dp)
            AppleToggleRow(
                title = "Adaptive Noise Gate",
                subtitle = "Silences quiet pauses automatically",
                checked = gate,
                onCheckedChange = { applySyncedSetting(micNoiseGate = it) }
            )
            InsetHairline(14.dp)
            AppleToggleRow(
                title = "PC AI Noise Suppression",
                subtitle = "Reduces room background noise on PC DSP",
                checked = rnnoise,
                onCheckedChange = { applySyncedSetting(micNoiseSuppression = it) }
            )
        }

        // This Phone Hardware
        InsetSectionHeader(title = "This Phone Hardware")
        InsetCard {
            AppleToggleRow(
                title = "Hardware Noise Suppressor",
                subtitle = "Android AudioFX · OFF preserves clean raw voice",
                checked = hwNs,
                onCheckedChange = {
                    hwNs = it
                    prefs.hardwareNoiseSuppressor = it
                    if (prefs.masterEnabled) {
                        startService(Intent(this@MainActivity, BrokenPhoneService::class.java).setAction(BrokenPhoneService.ACTION_REFRESH_SETTINGS))
                    }
                }
            )
            InsetHairline(14.dp)
            AppleToggleRow(
                title = "Floating Live Pill",
                subtitle = "Compact draggable overlay while PC records",
                checked = overlayPill,
                onCheckedChange = {
                    overlayPill = it
                    prefs.showOverlayPill = it
                    if (it && !Settings.canDrawOverlays(this@MainActivity)) {
                        openOverlayPermissionSettings()
                    }
                    if (prefs.masterEnabled) {
                        startService(Intent(this@MainActivity, BrokenPhoneService::class.java).setAction(BrokenPhoneService.ACTION_REFRESH_SETTINGS))
                    }
                }
            )
            InsetHairline(14.dp)
            AppleToggleRow(
                title = "Subtle Haptic Pulse",
                subtitle = "Gentle feedback on mic capture start & stop",
                checked = haptics,
                onCheckedChange = { haptics = it; prefs.hapticFeedback = it }
            )
        }
    }

    // ========================================================================
    //  TAB 2: CLIPBOARD
    // ========================================================================
    @Composable
    private fun ClipboardTab(state: PhoneUiState, history: List<SyncedClipItem>) {
        val p = LocalBpPalette.current
        val clipOn = if (BrokenPhoneService.instance != null) state.clipboardEnabled else prefs.clipboardEnabled
        val syncImg = if (BrokenPhoneService.instance != null) state.clipSyncImages else prefs.clipSyncImages
        val ignoreSens = if (BrokenPhoneService.instance != null) state.clipIgnoreSensitive else prefs.clipIgnoreSensitive
        val compressBt = if (BrokenPhoneService.instance != null) state.clipCompressOnBluetooth else prefs.clipCompressOnBluetooth
        val maxMb = if (BrokenPhoneService.instance != null) state.clipMaxImageMb else prefs.clipMaxImageMb

        LargeTabHeader(
            title = "Clipboard",
            subtitle = if (clipOn) "Two-way text, links & images · SHA-256 guard" else "Clipboard sync paused"
        ) {
            AppleSwitch(checked = clipOn, onCheckedChange = { applyFeatureToggle(clip = it) })
        }

        // Quick Actions Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AppleProminentButton(
                text = "Push Clipboard",
                leadingIcon = { c -> SendUpVectorIcon(c, 16) },
                onClick = {
                    val svc = BrokenPhoneService.instance
                    if (svc != null && svc.transportManager.isConnected) {
                        svc.clipboardSyncManager.pushCurrentClipboardNow()
                    } else {
                        ToastHelper.showNow(this@MainActivity, "Connect to PC first")
                    }
                },
                modifier = Modifier.weight(1f)
            )
            AppleNeutralButton(
                text = "Clear",
                onClick = { BrokenPhoneService.instance?.clipboardSyncManager?.clearHistory() }
            )
        }

        // Recent Synced Clips
        InsetSectionHeader(title = "Recent Synced Clips", trailing = "${history.size} items")
        InsetCard {
            if (history.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Copy text, links, or images on either device and they sync automatically.",
                        fontSize = 13.sp,
                        color = p.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                history.take(10).forEachIndexed { idx, item ->
                    if (idx > 0) InsetHairline(58.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        when (item.kind) {
                            "LINK" -> BlueSquircle { c -> GlobeVectorIcon(c, 16) }
                            "IMAGE" -> TealSquircle { c -> ImageVectorIcon(c, 16) }
                            else -> IndigoSquircle { c -> DocVectorIcon(c, 16) }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${item.kind} · ${item.direction}",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = p.textSecondary
                            )
                            Text(
                                text = item.preview,
                                fontSize = 14.sp,
                                color = p.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 1.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(p.fillSubtle)
                                .applePressClickable(pressedScale = 0.90f) {
                                    BrokenPhoneService.instance?.clipboardSyncManager?.recopyHistoryItem(item)
                                    ToastHelper.showNow(this@MainActivity, "Copied to phone clipboard ✓")
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            CopyVectorIcon(p.accentText, 16)
                        }
                    }
                }
            }
        }

        // Clipboard Settings
        InsetSectionHeader(title = "Clipboard Settings", trailing = "Synced PC ↔ Phone", trailingColor = p.accentText)
        InsetCard {
            AppleToggleRow(
                title = "Sync Images & Screenshots",
                subtitle = "Transfers copied images both ways",
                checked = syncImg,
                onCheckedChange = { applySyncedSetting(clipSyncImages = it) }
            )
            InsetHairline(14.dp)
            AppleToggleRow(
                title = "Ignore Passwords & Sensitive Clips",
                subtitle = "Respects Android & password-manager privacy flags",
                checked = ignoreSens,
                onCheckedChange = { applySyncedSetting(clipIgnoreSensitive = it) }
            )
            InsetHairline(14.dp)
            AppleToggleRow(
                title = "Compress Images on Bluetooth",
                subtitle = "Auto-compresses large images over BT RFCOMM",
                checked = compressBt,
                onCheckedChange = { applySyncedSetting(clipCompressOnBluetooth = it) }
            )
            InsetHairline(14.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Max Synced Image Size", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = p.textPrimary)
                AppleSegmentedControl(
                    options = listOf(5 to "5 MB", 10 to "10 MB", 15 to "15 MB", 25 to "25 MB"),
                    selected = if (maxMb in listOf(5, 10, 15, 25)) maxMb else 15,
                    onSelect = { applySyncedSetting(clipMaxImageMb = it) }
                )
            }
        }
    }

    // ========================================================================
    //  TAB 3: FILES
    // ========================================================================
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun FilesTab(
        state: PhoneUiState,
        pendingInbox: List<PendingIncomingFile>,
        activeTransfers: List<ActiveTransferInfo>
    ) {
        val p = LocalBpPalette.current
        val filesOn = if (BrokenPhoneService.instance != null) state.filesEnabled else prefs.filesEnabled
        val defaultAction = if (BrokenPhoneService.instance != null) state.defaultPhoneToPcMode else prefs.defaultPhoneToPcMode
        val pcAutoClean = if (BrokenPhoneService.instance != null) state.stagingAutoCleanHours else prefs.stagingAutoCleanHours
        val autoCopyTemp = if (BrokenPhoneService.instance != null) state.autoCopyTempDropsToClipboard else prefs.autoCopyTempDropsToClipboard

        var defaultFolder by remember { mutableStateOf(prefs.defaultPhoneSaveFolder) }
        var pinned by remember { mutableStateOf(prefs.pinnedPhoneFolders) }
        var newPinned by remember { mutableStateOf("") }
        var autoPopup by remember { mutableStateOf(prefs.autoShowIncomingSaveSheet) }
        var phoneAutoClean by remember { mutableStateOf(prefs.inboxAutoCleanHours) }

        LargeTabHeader(
            title = "Files",
            subtitle = if (filesOn) "Parallel TCP :${ProtocolConstants.DEFAULT_FILE_PORT} · Zero Downloads clutter" else "File transfer paused"
        ) {
            AppleSwitch(checked = filesOn, onCheckedChange = { applyFeatureToggle(files = it) })
        }

        // Send Card
        InsetCard(padding = PaddingValues(16.dp)) {
            AppleProminentButton(
                text = "Send Files to PC",
                leadingIcon = { c -> SendUpVectorIcon(c, 17) },
                onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Tip: Share any photo, PDF, or file from Gallery or Files → BrokenPhone for 1-tap Floating Card or Permanent Save on PC.",
                fontSize = 12.5.sp,
                color = p.textSecondary
            )

            if (activeTransfers.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                InsetHairline(0.dp)
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    activeTransfers.forEach { t ->
                        val animProgress by animateFloatAsState(
                            targetValue = t.progressFraction.coerceIn(0f, 1f),
                            animationSpec = tween(220),
                            label = "TransferProg"
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${t.direction} · ${t.fileName}",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = p.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                Text(
                                    text = t.status,
                                    fontFamily = BrokenPhoneThemes.MonoFamily,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = p.accentText
                                )
                            }
                            LinearProgressIndicator(
                                progress = { animProgress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(CircleShape),
                                color = p.accent,
                                trackColor = p.segTrack
                            )
                        }
                    }
                }
            }
        }

        // Pending Inbox (From PC)
        InsetSectionHeader(
            title = "Pending Inbox (From PC)",
            trailing = if (pendingInbox.isEmpty()) "Spotless" else "${pendingInbox.size} waiting",
            trailingColor = if (pendingInbox.isEmpty()) p.textSecondary else p.accentText
        )
        InsetCard {
            if (pendingInbox.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 18.dp)
                ) {
                    Text(
                        text = "Files sent from your PC wait cleanly here until you pick a folder, share, or open temporarily — never dumped into Downloads.",
                        fontSize = 13.sp,
                        color = p.textSecondary
                    )
                }
            } else {
                pendingInbox.forEachIndexed { idx, item ->
                    if (idx > 0) InsetHairline(58.dp)
                    val lower = item.fileName.lowercase()
                    AppleNavRow(
                        title = item.fileName,
                        subtitle = "Tap to save, share, or open temporarily",
                        leading = {
                            when {
                                lower.endsWith(".apk") -> GreenSquircle { c -> ApkVectorIcon(c, 16) }
                                lower.endsWith(".pdf") -> RedSquircle { c -> DocVectorIcon(c, 16) }
                                lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp") ->
                                    TealSquircle { c -> ImageVectorIcon(c, 16) }
                                else -> BlueSquircle { c -> FilesVectorIcon(c, 16) }
                            }
                        },
                        trailing = {
                            AppleStatusPill(text = "Open", bgColor = p.accentSoft, fgColor = p.accentText)
                        },
                        showChevron = true,
                        onClick = {
                            startActivity(
                                Intent(this@MainActivity, IncomingFileActivity::class.java)
                                    .putExtra(IncomingFileActivity.EXTRA_TRANSFER_ID, item.transferId)
                            )
                        }
                    )
                }
            }
        }

        // Phone -> PC Behavior
        InsetSectionHeader(title = "Phone → PC Behavior", trailing = "Synced PC ↔ Phone", trailingColor = p.accentText)
        InsetCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Default Share Action", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = p.textPrimary)
                val modes = listOf(
                    Triple("ASK", "Always Ask", "Smart sheet"),
                    Triple(ProtocolConstants.ACTION_FLOATING_CARD, "Floating Card", "Drag + Ctrl+Alt+V"),
                    Triple(ProtocolConstants.ACTION_SAVE_DEFAULT, "PC Default", "Permanent folder"),
                    Triple(ProtocolConstants.ACTION_SAVE_AS, "Pick on PC", "Save As dialog"),
                    Triple(ProtocolConstants.ACTION_COPY_CLIPBOARD, "PC Clipboard", "Ctrl+V paste"),
                    Triple(ProtocolConstants.ACTION_OPEN_DIRECT, "Open Direct", "Default viewer")
                )
                modes.chunked(2).forEach { pair ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { (id, title, sub) ->
                            val selected = defaultAction == id
                            val tileBg by animateColorAsState(
                                targetValue = if (selected) p.accentSoft else p.well,
                                animationSpec = tween(180),
                                label = "ShareModeBg"
                            )
                            val tileBorder by animateColorAsState(
                                targetValue = if (selected) p.accentBorder else Color.Transparent,
                                animationSpec = tween(180),
                                label = "ShareModeBorder"
                            )
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(tileBg)
                                    .border(1.dp, tileBorder, RoundedCornerShape(13.dp))
                                    .applePressClickable(pressedScale = 0.965f) {
                                        applySyncedSetting(defaultPhoneToPcMode = id)
                                    }
                                    .padding(horizontal = 11.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = title,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) p.accentText else p.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = sub,
                                        fontSize = 11.sp,
                                        color = p.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (selected) {
                                    CheckVectorIcon(p.accentText, 14)
                                }
                            }
                        }
                    }
                }
            }

            InsetHairline(14.dp)
            AppleToggleRow(
                title = "Auto-Copy Temp Drops to PC Clipboard",
                subtitle = "Arms standard Ctrl+V alongside Floating Card",
                checked = autoCopyTemp,
                onCheckedChange = { applySyncedSetting(autoCopyTempDropsToClipboard = it) }
            )
            InsetHairline(14.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("PC Temp Staging Auto-Clean", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = p.textPrimary)
                AppleSegmentedControl(
                    options = listOf(12 to "12h", 24 to "24h", 48 to "48h", 168 to "7d"),
                    selected = if (pcAutoClean in listOf(12, 24, 48, 168)) pcAutoClean else 24,
                    onSelect = { applySyncedSetting(stagingAutoCleanHours = it) }
                )
            }
        }

        // This Phone Storage
        InsetSectionHeader(title = "This Phone Storage (PC → Phone)")
        InsetCard {
            AppleInsetTextField(
                label = "Default Phone Save Folder",
                value = defaultFolder,
                placeholder = "Documents/BrokenPhone"
            ) {
                defaultFolder = it
                prefs.defaultPhoneSaveFolder = it
            }
            InsetHairline(14.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Text("Pinned Quick-Save Folders", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = p.textSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    pinned.forEach { folder ->
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(p.well)
                                .applePressClickable(pressedScale = 0.94f) {
                                    val updated = pinned.filterNot { it == folder }
                                    pinned = updated
                                    prefs.pinnedPhoneFolders = updated
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(folder, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = p.textPrimary)
                            CloseVectorIcon(p.textMuted, 10)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.well)
                            .padding(horizontal = 12.dp, vertical = 11.dp)
                    ) {
                        if (newPinned.isEmpty()) {
                            Text("Documents/Study", fontSize = 13.5.sp, color = p.textMuted)
                        }
                        BasicTextField(
                            value = newPinned,
                            onValueChange = { newPinned = it },
                            singleLine = true,
                            cursorBrush = SolidColor(p.accent),
                            textStyle = TextStyle(fontSize = 13.5.sp, color = p.textPrimary),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    AppleTintedButton(
                        text = "Add",
                        onClick = {
                            val clean = newPinned.trim().trimStart('/')
                            if (clean.isNotBlank()) {
                                val updated = (pinned + clean).distinct().take(6)
                                pinned = updated
                                prefs.pinnedPhoneFolders = updated
                                newPinned = ""
                            }
                        }
                    )
                }
            }
            InsetHairline(14.dp)
            AppleToggleRow(
                title = "Auto-Show Save Sheet When Unlocked",
                subtitle = "Opens Quick-Folder sheet when PC sends a file",
                checked = autoPopup,
                onCheckedChange = { autoPopup = it; prefs.autoShowIncomingSaveSheet = it }
            )
            InsetHairline(14.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Unclaimed Inbox Auto-Clean", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = p.textPrimary)
                AppleSegmentedControl(
                    options = listOf(12 to "12h", 24 to "24h", 48 to "48h", 168 to "7d"),
                    selected = if (phoneAutoClean in listOf(12, 24, 48, 168)) phoneAutoClean else 24,
                    onSelect = { phoneAutoClean = it; prefs.inboxAutoCleanHours = it }
                )
            }
        }
    }

    // ========================================================================
    //  TAB 4: SETTINGS
    // ========================================================================
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun SettingsTab(
        state: PhoneUiState,
        refreshNonce: Int,
        currentTheme: String,
        currentFont: String,
        currentAccent: String,
        rootAvailable: Boolean?,
        dozeExempt: Boolean,
        rootStatusMsg: String,
        onUpdateAppearance: (String, String, String) -> Unit,
        onApplyRoot: () -> Unit
    ) {
        val p = LocalBpPalette.current
        var showToasts by remember { mutableStateOf(prefs.showSyncToasts) }

        val micPerm = remember(refreshNonce) { hasPerm(Manifest.permission.RECORD_AUDIO) }
        val btPerm = remember(refreshNonce) { hasBluetoothPerms() }
        val notifPerm = remember(refreshNonce) { hasNotifPerm() }
        val storagePerm = remember(refreshNonce) { hasAllFilesAccess() }
        val overlayPerm = remember(refreshNonce) { Settings.canDrawOverlays(this@MainActivity) }

        LargeTabHeader(title = "Settings") {}

        // 1. Appearance Studio
        InsetSectionHeader(title = "Appearance", trailing = "Synced PC ↔ Phone", trailingColor = p.accentText, topPadding = 4.dp)
        InsetCard {
            // Miniature Visual Theme Cards
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Theme", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = p.textPrimary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BrokenPhoneThemes.presets.forEach { preset ->
                        val active = currentTheme == preset.id || (currentTheme.isBlank() && preset.id == "system")
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .applePressClickable(pressedScale = 0.94f) {
                                    onUpdateAppearance(preset.id, currentFont, currentAccent)
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(
                                        width = if (active) 2.2.dp else 1.dp,
                                        color = if (active) p.accent else p.separator,
                                        shape = RoundedCornerShape(12.dp)
                                    )
                            ) {
                                if (preset.isAdaptiveSplit) {
                                    Canvas(modifier = Modifier.fillMaxSize()) {
                                        drawRect(color = Color(0xFFF2F2F7))
                                        val darkTri = Path().apply {
                                            moveTo(size.width, 0f)
                                            lineTo(size.width, size.height)
                                            lineTo(0f, size.height)
                                            close()
                                        }
                                        drawPath(darkTri, Color(0xFF141416))
                                        drawCircle(Color(0xFF007AFF), 4.dp.toPx(), Offset(size.width * 0.28f, size.height * 0.34f))
                                        drawCircle(Color(0xFF0A84FF), 4.dp.toPx(), Offset(size.width * 0.72f, size.height * 0.68f))
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(preset.bgPreview)
                                            .padding(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(14.dp)
                                                .clip(RoundedCornerShape(5.dp))
                                                .background(preset.secondaryPreview)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomStart)
                                                .width(18.dp)
                                                .height(7.dp)
                                                .clip(CircleShape)
                                                .background(if (preset.id == "graphite_mono") Color(0xFFE4E4E7) else Color(0xFF007AFF))
                                        )
                                    }
                                }
                            }
                            Text(
                                text = preset.shortName,
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) p.accentText else p.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            InsetHairline(14.dp)

            // Typography (Sliding Segmented Control!)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Typography", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = p.textPrimary)
                AppleSegmentedControl(
                    options = BrokenPhoneThemes.fonts.map { it.id to it.name },
                    selected = BrokenPhoneThemes.fonts.firstOrNull { it.id == currentFont }?.id ?: "clean_sans",
                    onSelect = { onUpdateAppearance(currentTheme, it, currentAccent) }
                )
            }

            InsetHairline(14.dp)

            // Circular Accent Swatch Dots
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val activeName = BrokenPhoneThemes.accentSwatches.firstOrNull {
                    it.second.equals(currentAccent, ignoreCase = true)
                }?.first ?: "Custom"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Accent Color", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = p.textPrimary)
                    Text(activeName, fontSize = 12.5.sp, color = p.textSecondary)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BrokenPhoneThemes.accentSwatches.forEach { (_, hex) ->
                        val active = currentAccent.equals(hex, ignoreCase = true)
                        val dotColor = if (hex.isBlank()) Color(0xFF007AFF)
                        else Color((0xFF000000L or hex.removePrefix("#").toLong(16)).toInt())

                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .border(
                                    width = if (active) 2.2.dp else 0.dp,
                                    color = if (active) dotColor else Color.Transparent,
                                    shape = CircleShape
                                )
                                .applePressClickable(pressedScale = 0.88f) {
                                    onUpdateAppearance(currentTheme, currentFont, hex)
                                }
                                .padding(3.5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .background(dotColor),
                                contentAlignment = Alignment.Center
                            ) {
                                if (active) {
                                    CheckVectorIcon(Color.White, 13)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. General
        InsetSectionHeader(title = "General")
        InsetCard {
            AppleToggleRow(
                title = "Sync Completion Toasts",
                subtitle = "Subtle Android toast when clipboard or files sync",
                checked = showToasts,
                onCheckedChange = {
                    showToasts = it
                    prefs.showSyncToasts = it
                    if (it) ToastHelper.showNow(this@MainActivity, "Sync completion toasts enabled ✓")
                },
                leading = { RedSquircle { c -> BellVectorIcon(c, 16) } }
            )
        }

        // 3. Permissions
        val allCoreOk = micPerm && btPerm && notifPerm && storagePerm
        InsetSectionHeader(
            title = "Permissions",
            trailing = if (allCoreOk) "All Ready" else "Tap to Grant",
            trailingColor = if (allCoreOk) p.greenText else p.amberText
        )
        InsetCard {
            AppleNavRow(
                title = "Microphone",
                subtitle = "48 kHz wireless voice streaming",
                leading = { CoralSquircle { c -> MicVectorIcon(c, 16) } },
                trailing = {
                    AppleStatusPill(
                        text = if (micPerm) "Granted" else "Missing",
                        bgColor = if (micPerm) p.greenSoft else p.amberSoft,
                        fgColor = if (micPerm) p.greenText else p.amberText
                    )
                },
                showChevron = !micPerm,
                onClick = {
                    if (!micPerm) permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                    else ToastHelper.showNow(this@MainActivity, "Microphone permission granted ✓")
                }
            )
            InsetHairline(58.dp)
            AppleNavRow(
                title = "Bluetooth",
                subtitle = "Offline RFCOMM fallback & wake",
                leading = { BlueSquircle { c -> BluetoothVectorIcon(c, 16) } },
                trailing = {
                    AppleStatusPill(
                        text = if (btPerm) "Granted" else "Missing",
                        bgColor = if (btPerm) p.greenSoft else p.amberSoft,
                        fgColor = if (btPerm) p.greenText else p.amberText
                    )
                },
                showChevron = !btPerm,
                onClick = {
                    val missing = getMissingCorePermissions()
                    if (missing.isNotEmpty()) permLauncher.launch(missing.toTypedArray())
                    else ToastHelper.showNow(this@MainActivity, "Bluetooth permissions granted ✓")
                }
            )
            InsetHairline(58.dp)
            AppleNavRow(
                title = "Notifications",
                subtitle = "Live service status & incoming file prompts",
                leading = { RedSquircle { c -> BellVectorIcon(c, 16) } },
                trailing = {
                    AppleStatusPill(
                        text = if (notifPerm) "Granted" else "Missing",
                        bgColor = if (notifPerm) p.greenSoft else p.amberSoft,
                        fgColor = if (notifPerm) p.greenText else p.amberText
                    )
                },
                showChevron = !notifPerm,
                onClick = {
                    if (!notifPerm && Build.VERSION.SDK_INT >= 33) permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                    else ToastHelper.showNow(this@MainActivity, "Notification permission granted ✓")
                }
            )
            InsetHairline(58.dp)
            AppleNavRow(
                title = "All-Files Storage",
                subtitle = "Direct saving to pinned folders without Downloads clutter",
                leading = { GreenSquircle { c -> FilesVectorIcon(c, 16) } },
                trailing = {
                    AppleStatusPill(
                        text = if (storagePerm) "Granted" else "Missing",
                        bgColor = if (storagePerm) p.greenSoft else p.amberSoft,
                        fgColor = if (storagePerm) p.greenText else p.amberText
                    )
                },
                showChevron = !storagePerm,
                onClick = {
                    if (storagePerm) ToastHelper.showNow(this@MainActivity, "Direct folder saving granted ✓")
                    else openAllFilesPermissionSettings()
                }
            )
            InsetHairline(58.dp)
            AppleNavRow(
                title = "Floating Overlay Pill",
                subtitle = "Optional compact capsule while PC records",
                leading = { IndigoSquircle { c -> LayersVectorIcon(c, 16) } },
                trailing = {
                    AppleStatusPill(
                        text = if (overlayPerm) "Allowed" else "Optional",
                        bgColor = if (overlayPerm) p.tealSoft else p.fillSubtle,
                        fgColor = if (overlayPerm) p.tealText else p.textSecondary
                    )
                },
                showChevron = true,
                onClick = { openOverlayPermissionSettings() }
            )
        }

        // 4. KernelSU & LSPosed Shield
        InsetSectionHeader(title = "KernelSU & LSPosed Shield")
        InsetCard {
            AppleNavRow(
                title = "KernelSU Root",
                trailing = {
                    AppleStatusPill(
                        text = when (rootAvailable) {
                            true -> "Granted"
                            false -> "No Root"
                            null -> "Checking"
                        },
                        bgColor = if (rootAvailable == true) p.greenSoft else p.fillSubtle,
                        fgColor = if (rootAvailable == true) p.greenText else p.textSecondary
                    )
                },
                showChevron = false
            )
            InsetHairline(14.dp)
            AppleNavRow(
                title = "OxygenOS Doze Exemption",
                trailing = {
                    AppleStatusPill(
                        text = if (dozeExempt) "Whitelisted" else "Standard",
                        bgColor = if (dozeExempt) p.greenSoft else p.amberSoft,
                        fgColor = if (dozeExempt) p.greenText else p.amberText
                    )
                },
                showChevron = false
            )
            InsetHairline(14.dp)
            AppleNavRow(
                title = "LSPosed Clipboard Hook",
                trailing = {
                    AppleStatusPill(
                        text = if (state.hookConfirmedAlive) "Verified" else "Standby",
                        bgColor = if (state.hookConfirmedAlive) p.tealSoft else p.fillSubtle,
                        fgColor = if (state.hookConfirmedAlive) p.tealText else p.textSecondary
                    )
                },
                showChevron = false
            )

            if (rootStatusMsg.isNotBlank()) {
                InsetHairline(14.dp)
                Text(
                    text = rootStatusMsg,
                    fontFamily = BrokenPhoneThemes.MonoFamily,
                    fontSize = 11.5.sp,
                    color = p.tealText,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }

            InsetHairline(14.dp)
            Box(modifier = Modifier.padding(14.dp)) {
                AppleTintedButton(
                    text = "Apply 1-Tap KernelSU Optimizations",
                    leadingIcon = { c -> ShieldVectorIcon(c, 16) },
                    onClick = onApplyRoot,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // 5. About
        InsetSectionHeader(title = "About")
        InsetCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                BlueSquircle(sizeDp = 46.dp, cornerDp = 13.dp) { c ->
                    LaptopVectorIcon(c, 22)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "BrokenPhone v${BuildConfig.VERSION_NAME}",
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = p.textPrimary
                    )
                    Text(
                        text = "Created by Tanvir Ahamed Likhon",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = p.accentText
                    )
                    Text(
                        text = "Wireless Mic · Two-Way Clipboard · Clean Files",
                        fontSize = 12.sp,
                        color = p.textSecondary
                    )
                }
            }
            InsetHairline(58.dp)
            AppleNavRow(
                title = "GitHub Repository",
                subtitle = "github.com/likhonmain/BrokenPhone",
                leading = { SlateSquircle { c -> CodeRepoVectorIcon(c, 15) } },
                onClick = { openExternalUrl(BrokenPhoneThemes.GITHUB_REPO_URL) }
            )
            InsetHairline(58.dp)
            AppleNavRow(
                title = "Star BrokenPhone",
                subtitle = "Support the project on GitHub",
                leading = { AmberSquircle { c -> StarVectorIcon(c, 15) } },
                onClick = {
                    ToastHelper.showNow(this@MainActivity, "Thank you for starring BrokenPhone ★")
                    openExternalUrl(BrokenPhoneThemes.GITHUB_REPO_URL)
                }
            )
        }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
