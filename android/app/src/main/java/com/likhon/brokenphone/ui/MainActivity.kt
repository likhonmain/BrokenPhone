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
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.likhon.brokenphone.BuildConfig
import com.likhon.brokenphone.clipboard.SyncedClipItem
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.files.ActiveTransferInfo
import com.likhon.brokenphone.files.PendingIncomingFile
import com.likhon.brokenphone.protocol.ProtocolConstants
import com.likhon.brokenphone.root.RootHelper
import com.likhon.brokenphone.service.BrokenPhoneService
import com.likhon.brokenphone.service.PhoneUiState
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
            if (!raw.isNullOrBlank() && prefs.applyPairingJson(raw)) {
                uiRefreshNonce++
                if (prefs.masterEnabled) {
                    startService(Intent(this, BrokenPhoneService::class.java).setAction(BrokenPhoneService.ACTION_REFRESH_SETTINGS))
                }
                ToastHelper.showNow(this, "Paired with ${prefs.pcName.ifBlank { "PC" }} via QR ✓")
            } else {
                ToastHelper.showNow(this, "Invalid BrokenPhone pairing QR")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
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
                // Keep Android status bar & nav bar icons crisp white on dark themes and crisp dark on Daylight Paper!
                SideEffect {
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
                true to "Bluetooth paired with $label (ready)"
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
        val svc = BrokenPhoneService.instance
        if (svc != null) {
            svc.setFeatureToggles(mic = mic, clipboard = clip, files = files)
        } else {
            if (mic != null) prefs.micEnabled = mic
            if (clip != null) prefs.clipboardEnabled = clip
            if (files != null) prefs.filesEnabled = files
            prefs.featureSyncRevision = maxOf(System.currentTimeMillis(), prefs.featureSyncRevision + 1L)
            uiRefreshNonce++
        }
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
    //  ROOT SHELL: AURORA + TOP HEADER + 5 LIQUID GLASS TABS + FLOATING DOCK
    // ========================================================================
    @Composable
    private fun BrokenPhoneRootUi(
        state: PhoneUiState,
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

        // Live root/shield diagnostics state
        var rootAvailable by remember { mutableStateOf<Boolean?>(if (prefs.rootDetectedCached) true else null) }
        var dozeExempt by remember { mutableStateOf(isBatteryUnrestricted()) }
        var rootStatusMsg by remember { mutableStateOf("") }

        // Probe root + doze cleanly on IO thread on launch and whenever refreshNonce increments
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

        val effectiveMaster = state.masterOn || (BrokenPhoneService.instance == null && prefs.masterEnabled)
        val isWarn = state.isYielded || state.isMuted || state.bgMicBlockedHint
        val statusPillLabel = when {
            !effectiveMaster -> "OFF"
            state.isLiveStreaming -> "LIVE"
            state.connected -> "STANDBY"
            else -> "ARMED"
        }
        val statusPillColor = when {
            !effectiveMaster -> p.textMuted
            isWarn -> p.amber
            state.isLiveStreaming -> p.accent
            state.connected -> p.secondary
            else -> p.textSecondary
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(p.bg)
        ) {
            LiquidAuroraBackground(
                isMasterOn = effectiveMaster,
                isLive = state.isLiveStreaming,
                isWarn = isWarn
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
            ) {
                // Top Brand Header (BrokenMic v1.5 craft with brand-new BrokenPhone Phone<->PC emblem!)
                TopBrandHeader(
                    statusLabel = statusPillLabel,
                    statusColor = statusPillColor
                )

                // Scrollable Tab Body
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (selectedTab) {
                        0 -> CoreTab(
                            state = state,
                            effectiveMaster = effectiveMaster,
                            refreshNonce = refreshNonce,
                            rootAvailable = rootAvailable,
                            dozeExempt = dozeExempt,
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
                                rootStatusMsg = "Applying KernelSU & OxygenOS shield..."
                                Thread({
                                    val hasRoot = RootHelper.isRootAvailable()
                                    prefs.rootDetectedCached = hasRoot
                                    if (!hasRoot) {
                                        runOnUiThread {
                                            rootAvailable = false
                                            rootStatusMsg = "KernelSU root not granted — grant root in KernelSU Next Manager."
                                            ToastHelper.showNow(this@MainActivity, "Grant root for BrokenPhone in KernelSU Next")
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
                                            "Applied ✓ Doze whitelisted, AppOps Clipboard & All-Files granted!"
                                        } else {
                                            "Partial apply: ${res.output.take(90)}"
                                        }
                                        ToastHelper.showNow(this@MainActivity, if (res.ok) "KernelSU optimizations applied ✓" else "Applied with warnings")
                                    }
                                }, "BrokenPhone-ApplyRoot").apply { isDaemon = true; start() }
                            }
                        )
                    }
                    Spacer(Modifier.height(104.dp))
                }
            }

            // Floating Glass Pill Bottom Dock (5 tabs with crisp vector icons!)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                FloatingGlassDock(
                    selectedTab = selectedTab,
                    pendingInboxCount = pendingInbox.size,
                    onSelectTab = { selectedTab = it }
                )
            }
        }
    }

    @Composable
    private fun TopBrandHeader(statusLabel: String, statusColor: Color) {
        val p = LocalBpPalette.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.accentSoft)
                        .border(1.dp, p.accentBorder, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    BrokenPhoneLogoMark(accent = p.accent, secondary = p.secondary, sizeDp = 24)
                }
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "BrokenPhone",
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = p.textPrimary
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(p.glassSubTileBg)
                                .border(1.dp, p.glassSubTileBorder, RoundedCornerShape(8.dp))
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "v2.0",
                                fontFamily = BrokenPhoneThemes.MonoFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = p.secondary
                            )
                        }
                    }
                    Text(
                        text = prefs.deviceName.ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}" },
                        fontSize = 11.5.sp,
                        color = p.textSecondary
                    )
                }
            }

            // Right Status Capsule Pill
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(statusColor.copy(alpha = 0.14f))
                    .border(1.dp, statusColor.copy(alpha = 0.45f), CircleShape)
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Text(
                    text = statusLabel,
                    fontFamily = BrokenPhoneThemes.MonoFamily,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
            }
        }
    }

    // ========================================================================
    //  TAB 0: CORE CONNECTIVITY ENGINE & HUB
    // ========================================================================
    @Composable
    private fun CoreTab(
        state: PhoneUiState,
        effectiveMaster: Boolean,
        refreshNonce: Int,
        rootAvailable: Boolean?,
        dozeExempt: Boolean,
        onOpenDiagnostics: () -> Unit
    ) {
        val p = LocalBpPalette.current
        val btPairInfo = remember(refreshNonce, prefs.pcBtMac, prefs.pcName) { queryBluetoothPairStatus() }
        val tsEnabled = if (BrokenPhoneService.instance != null) state.remoteMode else prefs.remoteTailscaleMode
        val tsIpConfigured = prefs.pcTailscaleIp.isNotBlank()

        var lanIp by remember(refreshNonce) { mutableStateOf(prefs.pcLanIp) }
        var tsIp by remember(refreshNonce) { mutableStateOf(prefs.pcTailscaleIp) }
        var btMac by remember(refreshNonce) { mutableStateOf(prefs.pcBtMac) }

        LaunchedEffect(state.connected, state.pcName) {
            if (prefs.pcLanIp.isNotBlank()) lanIp = prefs.pcLanIp
            if (prefs.pcTailscaleIp.isNotBlank()) tsIp = prefs.pcTailscaleIp
            if (prefs.pcBtMac.isNotBlank()) btMac = prefs.pcBtMac
        }

        val pcLabel = state.pcName.ifBlank { prefs.pcName.ifBlank { "No PC paired yet" } }
        val heroTitle = when {
            !effectiveMaster -> "BrokenPhone OFF"
            state.isLiveStreaming -> "Live · Streaming Mic"
            state.connected -> "Connected · Ready"
            else -> "Searching for PC…"
        }
        val heroSub = when {
            !effectiveMaster -> "Tap power orb to enable USB, Wi-Fi, Tailscale & BT bridge"
            state.connected -> buildString {
                append("$pcLabel (${state.transport.label}")
                if (state.rttMs > 0.1) append(" · ${"%.1f".format(state.rttMs)} ms")
                append(") · Data ${if (state.hasDataLane) "✓" else "…"} · Files ${if (state.hasFileLane) "✓" else "…"}")
            }
            else -> "Auto-probing USB, LAN Wi-Fi, Tailscale & Bluetooth RFCOMM"
        }

        // 1. Hero Core Control Card with PowerRingOrb
        LiquidGlassCard(
            isHero = true,
            accentBorder = if (state.isLiveStreaming) p.accentBorder else if (state.connected) p.secondaryBorder else null
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = heroTitle,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = p.textPrimary
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = heroSub,
                            fontSize = 12.sp,
                            color = p.textSecondary
                        )
                    }
                    PowerRingOrb(
                        isOn = effectiveMaster,
                        isLive = state.isLiveStreaming,
                        isWarn = state.isYielded || state.isMuted,
                        onClick = { toggleMaster(!effectiveMaster) }
                    )
                }

                // 2 Quick Action Pills: Send Files + Tailscale ON/OFF (exact BrokenMic craft!)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassActionPill(
                        text = "Send Files",
                        highlighted = state.connected,
                        accentColor = p.accent,
                        leadingIcon = { c -> SendUpVectorIcon(c, 15) },
                        onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.weight(1f)
                    )
                    GlassActionPill(
                        text = if (tsEnabled) "Tailscale ON" else "Tailscale OFF",
                        highlighted = tsEnabled,
                        accentColor = p.secondary,
                        leadingIcon = { c -> GlobeVectorIcon(c, 15) },
                        onClick = {
                            applySyncedSetting(tailscaleEnabled = !tsEnabled)
                            ToastHelper.showNow(this@MainActivity, if (!tsEnabled) "Tailscale remote link ON ✓" else "Tailscale link OFF (Room/BT only)")
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 2. Synced Modules Card (PC <-> Phone Live)
        val micOn = if (BrokenPhoneService.instance != null) state.micEnabled else prefs.micEnabled
        val clipOn = if (BrokenPhoneService.instance != null) state.clipboardEnabled else prefs.clipboardEnabled
        val filesOn = if (BrokenPhoneService.instance != null) state.filesEnabled else prefs.filesEnabled

        LiquidGlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionOverline("SYNCED MODULES", trailing = "PC ↔ Phone Live", trailingColor = p.secondary)
                LiquidToggleRow(
                    title = "Wireless Mic",
                    subtitle = if (state.isLiveStreaming) "Streaming 48 kHz live to PC" else "On-demand 48 kHz Opus · Mic free in standby",
                    checked = micOn,
                    onCheckedChange = { applyFeatureToggle(mic = it) },
                    leadingIcon = { c -> MicVectorIcon(c, 17) }
                )
                GlassHairlineDivider()
                LiquidToggleRow(
                    title = "Clipboard Sync",
                    subtitle = "Two-way text, links & images (LSPosed background)",
                    checked = clipOn,
                    onCheckedChange = { applyFeatureToggle(clip = it) },
                    leadingIcon = { c -> ClipboardVectorIcon(c, 17) }
                )
                GlassHairlineDivider()
                LiquidToggleRow(
                    title = "File Transfer",
                    subtitle = "Floating PC drop card & anti-clutter phone inbox",
                    checked = filesOn,
                    onCheckedChange = { applyFeatureToggle(files = it) },
                    leadingIcon = { c -> FilesVectorIcon(c, 17) }
                )
            }
        }

        // 3. 4-Tile Zero-Conflict Transport Mesh (USB / Wi-Fi / Tailscale / BT)
        LiquidGlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                SectionOverline("ZERO-CONFLICT TRANSPORT MESH", trailing = "Auto-Switch", trailingColor = p.accent)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    TransportMeshTile(
                        title = "USB",
                        subtitle = if (state.transport == TransportKind.USB) "Active" else "Plug-in",
                        active = state.transport == TransportKind.USB,
                        ready = false,
                        modifier = Modifier.weight(1f)
                    )
                    TransportMeshTile(
                        title = "Wi-Fi",
                        subtitle = if (state.transport == TransportKind.LAN) "Active" else "LAN",
                        active = state.transport == TransportKind.LAN,
                        ready = true,
                        modifier = Modifier.weight(1f)
                    )
                    TransportMeshTile(
                        title = "Tailscale",
                        subtitle = when {
                            state.transport == TransportKind.TAILSCALE -> "Active"
                            tsEnabled && tsIpConfigured -> "Ready"
                            tsEnabled -> "No IP"
                            else -> "Off"
                        },
                        active = state.transport == TransportKind.TAILSCALE,
                        ready = tsEnabled && tsIpConfigured,
                        onClick = { applySyncedSetting(tailscaleEnabled = !tsEnabled) },
                        modifier = Modifier.weight(1f)
                    )
                    TransportMeshTile(
                        title = "BT",
                        subtitle = when {
                            state.transport == TransportKind.BLUETOOTH -> "Active"
                            btPairInfo.first -> "Paired"
                            else -> "Unpaired"
                        },
                        active = state.transport == TransportKind.BLUETOOTH,
                        ready = btPairInfo.first,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 4. Paired Workstation Card (with Scan QR + Paste JSON + BT MAC + Live BT Status Pill!)
        LiquidGlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "PAIRED WORKSTATION",
                            fontFamily = BrokenPhoneThemes.MonoFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.6.sp,
                            color = p.textSecondary
                        )
                        Text(
                            text = pcLabel,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = p.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        // Built-in QR Scanner button!
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(p.accentSoft)
                                .border(1.dp, p.accentBorder, RoundedCornerShape(12.dp))
                                .clickable {
                                    qrScannerLauncher.launch(Intent(this@MainActivity, QrScannerActivity::class.java))
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            QrScanVectorIcon(p.accent, 15)
                            Text("Scan QR", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = p.accent)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(p.glassSubTileBg)
                                .border(1.dp, p.border, RoundedCornerShape(12.dp))
                                .clickable {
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
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text("Paste JSON", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = p.textPrimary)
                        }
                    }
                }

                GlassTextField("PC LAN IP (Room Wi-Fi)", lanIp, "192.168.10.223") { lanIp = it }
                GlassTextField("PC Tailscale IP (Mobile Data / Remote)", tsIp, "100.x.x.x") { tsIp = it }
                GlassTextField("PC Bluetooth MAC (Offline RFCOMM)", btMac, "AA:BB:CC:DD:EE:FF") { btMac = it }

                // Live Bluetooth Pairing Status Pill
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(if (btPairInfo.first) p.accentSoft else p.amberSoft)
                        .border(1.dp, if (btPairInfo.first) p.accentBorder else p.amberBorder, RoundedCornerShape(13.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (btPairInfo.first) p.accent else p.amber)
                    )
                    Text(
                        text = btPairInfo.second,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (btPairInfo.first) p.accent else p.amber
                    )
                }

                AccentGradientButton(
                    text = "Save & Reconnect",
                    onClick = {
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
                    }
                )
            }
        }

        // 5. Hardware Wake-on-Packet Status Card
        LiquidGlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Hardware Wake-on-Packet",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = p.textPrimary
                    )
                    Text(
                        text = "Screen-off listener on TCP/UDP :${ProtocolConstants.DEFAULT_WAKE_PORT}",
                        fontFamily = BrokenPhoneThemes.MonoFamily,
                        fontSize = 11.sp,
                        color = p.textSecondary,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (effectiveMaster) p.accentSoft else p.glassSubTileBg)
                        .border(1.dp, if (effectiveMaster) p.accentBorder else p.glassSubTileBorder, CircleShape)
                        .padding(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (effectiveMaster) "ARMED" else "IDLE",
                        fontFamily = BrokenPhoneThemes.MonoFamily,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (effectiveMaster) p.accent else p.textSecondary
                    )
                }
            }
        }

        // 6. Shield Summary Card (taps into Settings Diagnostics)
        LiquidGlassCard(onClick = onOpenDiagnostics) {
            val shieldOk = state.hookConfirmedAlive || (rootAvailable == true && dozeExempt)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (shieldOk) p.accentSoft else p.amberSoft)
                            .border(1.dp, if (shieldOk) p.accentBorder else p.amberBorder, RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        ShieldVectorIcon(color = if (shieldOk) p.accent else p.amber, sizeDp = 18)
                    }
                    Column {
                        Text(
                            text = "KernelSU Root, Clipboard & Doze Shield",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = p.textPrimary
                        )
                        val detail = buildString {
                            append(if (rootAvailable == true) "KernelSU Granted" else "Tap to inspect permissions")
                            if (dozeExempt) append(" · Doze whitelisted")
                            if (state.hookConfirmedAlive) append(" · LSPosed verified")
                        }
                        Text(text = detail, fontSize = 11.5.sp, color = p.textSecondary)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(if (state.hookConfirmedAlive) p.accent else if (dozeExempt) p.secondary else p.amber)
                )
            }
        }
    }

    // ========================================================================
    //  TAB 1: WIRELESS MIC (BROKENMIC V1.5 CRAFT + ALL MIC SETTINGS)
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

        val headline = when {
            !effectiveMaster -> "Engine is OFF"
            !micOn -> "Wireless Mic Disabled"
            state.isYielded -> "Yielded to ${state.yieldedBy.ifBlank { "Phone App" }}"
            state.isMuted -> "Microphone Muted"
            state.isLiveStreaming -> "Live · Streaming to PC"
            state.connected -> "Standby · Mic Free"
            else -> "Waiting for PC"
        }

        LiquidGlassCard(
            isHero = true,
            accentBorder = if (state.isLiveStreaming) p.accentBorder else if (state.connected && micOn) p.secondaryBorder else null
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        SectionOverline("WIRELESS MICROPHONE")
                        Spacer(Modifier.height(3.dp))
                        Text(text = headline, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = p.textPrimary)
                        Text(
                            text = if (state.connected) "${state.pcName} (${state.transport.label}) · 48 kHz $codec" else "Auto-switches across USB / Wi-Fi / Tailscale / BT",
                            fontSize = 11.5.sp,
                            color = p.textSecondary
                        )
                    }
                    LiquidGlassSwitch(checked = micOn, onCheckedChange = { applyFeatureToggle(mic = it) })
                }

                // 32-Bar Liquid Acoustic Visualizer (Exact BrokenMic v1.5 craft!)
                LiquidAcousticVisualizer(
                    rmsLevel = state.rmsLevel,
                    isLive = state.isLiveStreaming,
                    isStandby = effectiveMaster && micOn && state.connected && !state.isLiveStreaming,
                    isMuted = state.isMuted,
                    isYielded = state.isYielded,
                    isMasterOn = effectiveMaster && micOn
                )

                // 4 Live Telemetry Tiles (LINK / RTT / ENC / ROLE)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    TelemetryTile(
                        label = "LINK",
                        value = if (state.connected) state.transport.label else "Offline",
                        valueColor = if (state.connected) p.textPrimary else p.textMuted,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryTile(
                        label = "RTT",
                        value = if (state.connected && state.rttMs > 0.1) "${"%.1f".format(state.rttMs)}ms" else "—",
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryTile(
                        label = "ENC",
                        value = if (state.encodeUs > 0) "${"%.1f".format(state.encodeUs / 1000.0)}ms" else "—",
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryTile(
                        label = "ROLE",
                        value = if (state.connected) state.role else "—",
                        valueColor = if (state.connected && state.role == "ACTIVE") p.secondary else p.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }

                GlassActionPill(
                    text = if (state.isMuted) "Unmute Microphone" else "Mute Microphone",
                    highlighted = state.isMuted,
                    accentColor = p.amber,
                    leadingIcon = { c -> MuteVectorIcon(c, state.isMuted, 16) },
                    onClick = { BrokenPhoneService.instance?.toggleMute() },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Consolidated Mic Settings Card (Synced Shared + Local Phone)
        LiquidGlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionOverline("MIC SETTINGS", trailing = "Synced with PC", trailingColor = p.accent)

                // Capture Mode
                Text("Capture Mode", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = p.textSecondary)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassActionPill(
                        text = "Auto On-Demand",
                        highlighted = captureMode != "ALWAYS",
                        accentColor = p.accent,
                        onClick = { applySyncedSetting(micCaptureMode = "AUTO") },
                        modifier = Modifier.weight(1f)
                    )
                    GlassActionPill(
                        text = "Always Active",
                        highlighted = captureMode == "ALWAYS",
                        accentColor = p.accent,
                        onClick = { applySyncedSetting(micCaptureMode = "ALWAYS") },
                        modifier = Modifier.weight(1f)
                    )
                }

                // Codec
                Text("Audio Codec", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = p.textSecondary)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassActionPill(
                        text = "Opus 48 kHz",
                        highlighted = codec == "OPUS",
                        accentColor = p.accent,
                        onClick = { applySyncedSetting(micCodec = "OPUS") },
                        modifier = Modifier.weight(1f)
                    )
                    GlassActionPill(
                        text = "Raw PCM16",
                        highlighted = codec == "PCM16",
                        accentColor = p.accent,
                        onClick = { applySyncedSetting(micCodec = "PCM16") },
                        modifier = Modifier.weight(1f)
                    )
                }

                // Synced PC Input Gain Slider
                Column {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("PC Input Gain", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = p.textPrimary)
                        Text(
                            text = "${"%.0f".format(gain * 100f)}%",
                            fontFamily = BrokenPhoneThemes.MonoFamily,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = p.accent
                        )
                    }
                    Slider(
                        value = gain.coerceIn(0.2f, 3.0f),
                        onValueChange = { applySyncedSetting(micInputGain = it) },
                        valueRange = 0.2f..3.0f,
                        colors = SliderDefaults.colors(
                            thumbColor = p.accent,
                            activeTrackColor = p.accent,
                            inactiveTrackColor = p.glassSubTileBorder
                        )
                    )
                }

                GlassHairlineDivider()
                LiquidToggleRow(
                    title = "High-Pass Filter (80 Hz)",
                    subtitle = "Removes desk rumble & fan hum (synced with PC)",
                    checked = hpf,
                    onCheckedChange = { applySyncedSetting(micHighPass = it) }
                )
                GlassHairlineDivider()
                LiquidToggleRow(
                    title = "Adaptive Noise Gate",
                    subtitle = "Silences quiet pauses automatically (synced with PC)",
                    checked = gate,
                    onCheckedChange = { applySyncedSetting(micNoiseGate = it) }
                )
                GlassHairlineDivider()
                LiquidToggleRow(
                    title = "PC AI Noise Suppression",
                    subtitle = "Reduces background room noise on PC DSP",
                    checked = rnnoise,
                    onCheckedChange = { applySyncedSetting(micNoiseSuppression = it) }
                )
                GlassHairlineDivider()

                SectionOverline("THIS PHONE HARDWARE")
                LiquidToggleRow(
                    title = "Hardware Noise Suppressor",
                    subtitle = "Android AudioFX · OFF = clean raw voice",
                    checked = hwNs,
                    onCheckedChange = {
                        hwNs = it
                        prefs.hardwareNoiseSuppressor = it
                        if (prefs.masterEnabled) {
                            startService(Intent(this@MainActivity, BrokenPhoneService::class.java).setAction(BrokenPhoneService.ACTION_REFRESH_SETTINGS))
                        }
                    }
                )
                GlassHairlineDivider()
                LiquidToggleRow(
                    title = "Floating Live Glass Pill",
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
                GlassHairlineDivider()
                LiquidToggleRow(
                    title = "Subtle Haptic Pulse",
                    subtitle = "Gentle buzz on mic capture start & stop",
                    checked = haptics,
                    onCheckedChange = { haptics = it; prefs.hapticFeedback = it }
                )
            }
        }
    }

    // ========================================================================
    //  TAB 2: TWO-WAY CLIPBOARD SYNC (ALL SETTINGS SYNCED LIVE WITH PC!)
    // ========================================================================
    @Composable
    private fun ClipboardTab(state: PhoneUiState, history: List<SyncedClipItem>) {
        val p = LocalBpPalette.current
        val clipOn = if (BrokenPhoneService.instance != null) state.clipboardEnabled else prefs.clipboardEnabled
        val syncImg = if (BrokenPhoneService.instance != null) state.clipSyncImages else prefs.clipSyncImages
        val ignoreSens = if (BrokenPhoneService.instance != null) state.clipIgnoreSensitive else prefs.clipIgnoreSensitive
        val compressBt = if (BrokenPhoneService.instance != null) state.clipCompressOnBluetooth else prefs.clipCompressOnBluetooth
        val maxMb = if (BrokenPhoneService.instance != null) state.clipMaxImageMb else prefs.clipMaxImageMb

        LiquidGlassCard(isHero = true, accentBorder = if (clipOn && state.connected) p.secondaryBorder else null) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        SectionOverline("CLIPBOARD SYNC")
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = if (clipOn) "Two-Way Sync Active" else "Clipboard Sync Paused",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = p.textPrimary
                        )
                        Text(
                            text = "Instant text, links & images · SHA-256 echo guard",
                            fontSize = 11.5.sp,
                            color = p.textSecondary
                        )
                    }
                    LiquidGlassSwitch(checked = clipOn, onCheckedChange = { applyFeatureToggle(clip = it) })
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    GlassActionPill(
                        text = "Push Clipboard Now",
                        highlighted = true,
                        accentColor = p.accent,
                        leadingIcon = { c -> SendUpVectorIcon(c, 15) },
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
                    GlassActionPill(
                        text = "Clear",
                        onClick = { BrokenPhoneService.instance?.clipboardSyncManager?.clearHistory() }
                    )
                }

                SectionOverline("RECENT SYNCED CLIPS", trailing = "${history.size} items", trailingColor = p.textSecondary)

                if (history.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.glassSubTileBg)
                            .border(1.dp, p.glassSubTileBorder, RoundedCornerShape(14.dp))
                            .padding(14.dp)
                    ) {
                        Text(
                            text = "Copy text, links, or images on either device and they sync automatically.",
                            fontSize = 12.sp,
                            color = p.textSecondary
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        history.take(10).forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(p.glassSubTileBg)
                                    .border(1.dp, p.glassSubTileBorder, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (item.direction.startsWith("PC")) p.secondarySoft else p.accentSoft)
                                        .border(1.dp, if (item.direction.startsWith("PC")) p.secondaryBorder else p.accentBorder, RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = when (item.kind) {
                                            "LINK" -> "URL"
                                            "IMAGE" -> "IMG"
                                            else -> "TXT"
                                        },
                                        fontFamily = BrokenPhoneThemes.MonoFamily,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (item.direction.startsWith("PC")) p.secondary else p.accent
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${item.kind} · ${item.direction}",
                                        fontFamily = BrokenPhoneThemes.MonoFamily,
                                        fontSize = 10.sp,
                                        color = p.textSecondary
                                    )
                                    Text(
                                        text = item.preview,
                                        fontSize = 12.5.sp,
                                        color = p.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(p.accentSoft)
                                        .border(1.dp, p.accentBorder, RoundedCornerShape(10.dp))
                                        .clickable {
                                            BrokenPhoneService.instance?.clipboardSyncManager?.recopyHistoryItem(item)
                                            ToastHelper.showNow(this@MainActivity, "Copied to phone clipboard ✓")
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text("Copy", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = p.accent)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Consolidated Clipboard Settings — ALL 4 SYNC LIVE WITH WINDOWS!
        LiquidGlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionOverline("CLIPBOARD SETTINGS", trailing = "Synced PC ↔ Phone", trailingColor = p.accent)

                LiquidToggleRow(
                    title = "Sync Images & Screenshots",
                    subtitle = "Transfers copied images & screenshots both ways",
                    checked = syncImg,
                    onCheckedChange = { applySyncedSetting(clipSyncImages = it) }
                )
                GlassHairlineDivider()
                LiquidToggleRow(
                    title = "Ignore Passwords & Sensitive Clips",
                    subtitle = "Respects Android & password-manager privacy flags",
                    checked = ignoreSens,
                    onCheckedChange = { applySyncedSetting(clipIgnoreSensitive = it) }
                )
                GlassHairlineDivider()
                LiquidToggleRow(
                    title = "Compress Images on Bluetooth",
                    subtitle = "Auto-compresses large clipboard images over BT RFCOMM",
                    checked = compressBt,
                    onCheckedChange = { applySyncedSetting(clipCompressOnBluetooth = it) }
                )
                GlassHairlineDivider()

                Text("Max Synced Image Size", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = p.textPrimary)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(5, 10, 15, 25).forEach { mb ->
                        GlassActionPill(
                            text = "$mb MB",
                            highlighted = maxMb == mb,
                            accentColor = p.accent,
                            onClick = { applySyncedSetting(clipMaxImageMb = mb) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }

    // ========================================================================
    //  TAB 3: FILE TRANSFER (ANTI-CLUTTER + ICON GRID + CONSOLIDATED SETTINGS)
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

        // Hero Send Card
        LiquidGlassCard(isHero = true, accentBorder = if (filesOn && state.connected) p.secondaryBorder else null) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        SectionOverline("FILE TRANSFER")
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = if (filesOn) "Ready · Zero Downloads Clutter" else "File Transfer Paused",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = p.textPrimary
                        )
                        Text(
                            text = "Dedicated parallel TCP :${ProtocolConstants.DEFAULT_FILE_PORT} · BT fallback",
                            fontFamily = BrokenPhoneThemes.MonoFamily,
                            fontSize = 10.5.sp,
                            color = p.textSecondary
                        )
                    }
                    LiquidGlassSwitch(checked = filesOn, onCheckedChange = { applyFeatureToggle(files = it) })
                }

                AccentGradientButton(
                    text = "Choose Files to Send to PC",
                    leadingIcon = { c -> SendUpVectorIcon(c, 18) },
                    onClick = { filePickerLauncher.launch(arrayOf("*/*")) }
                )

                Text(
                    text = "Tip: Share any photo, PDF, or file from Gallery/Files → BrokenPhone for 1-tap Floating Card or Permanent Save on PC.",
                    fontSize = 11.5.sp,
                    color = p.textSecondary
                )

                if (activeTransfers.isNotEmpty()) {
                    GlassHairlineDivider()
                    activeTransfers.forEach { t ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("${t.direction} · ${t.fileName}", fontSize = 12.sp, color = p.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(t.status, fontFamily = BrokenPhoneThemes.MonoFamily, fontSize = 11.sp, color = p.accent)
                            }
                            LinearProgressIndicator(
                                progress = { t.progressFraction },
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                                color = p.accent,
                                trackColor = p.glassSubTileBorder
                            )
                        }
                    }
                }
            }
        }

        // Pending Anti-Clutter Inbox (From PC)
        LiquidGlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionOverline(
                    "PENDING INBOX (FROM PC)",
                    trailing = if (pendingInbox.isEmpty()) "Spotless" else "${pendingInbox.size} waiting",
                    trailingColor = if (pendingInbox.isEmpty()) p.textSecondary else p.accent
                )
                if (pendingInbox.isEmpty()) {
                    Text(
                        text = "Files sent from your PC wait cleanly here until you confirm a folder, share, or open temporarily — never dumped into Downloads.",
                        fontSize = 12.sp,
                        color = p.textSecondary
                    )
                } else {
                    pendingInbox.forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(p.glassSubTileBg)
                                .border(1.dp, p.glassSubTileBorder, RoundedCornerShape(14.dp))
                                .clickable {
                                    startActivity(
                                        Intent(this@MainActivity, IncomingFileActivity::class.java)
                                            .putExtra(IncomingFileActivity.EXTRA_TRANSFER_ID, item.transferId)
                                    )
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(p.accentSoft)
                                    .border(1.dp, p.accentBorder, RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                FilesVectorIcon(p.accent, 17)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.fileName, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = p.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Tap to pick folder · Share · Open temp", fontSize = 11.sp, color = p.textSecondary)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(p.accentSoft)
                                    .border(1.dp, p.accentBorder, RoundedCornerShape(9.dp))
                                    .padding(horizontal = 9.dp, vertical = 5.dp)
                            ) {
                                Text("Open", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = p.accent)
                            }
                        }
                    }
                }
            }
        }

        // Consolidated File Transfer Settings (Synced Phone->PC + Phone Anti-Clutter Storage)
        LiquidGlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionOverline("PHONE → PC BEHAVIOR", trailing = "Synced PC ↔ Phone", trailingColor = p.accent)

                Text("Default Share Action", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = p.textSecondary)
                // Clean 2-column icon grid (ZERO clipped "Sav..." pills!)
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
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (selected) p.accentSoft else p.glassSubTileBg)
                                    .border(1.dp, if (selected) p.accentBorder else p.glassSubTileBorder, RoundedCornerShape(14.dp))
                                    .clickable { applySyncedSetting(defaultPhoneToPcMode = id) }
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val ic = if (selected) p.accent else p.secondary
                                when (id) {
                                    ProtocolConstants.ACTION_FLOATING_CARD -> FloatingCardVectorIcon(ic, 16)
                                    ProtocolConstants.ACTION_SAVE_DEFAULT -> FolderSaveVectorIcon(ic, 16)
                                    ProtocolConstants.ACTION_SAVE_AS -> FolderPickVectorIcon(ic, 16)
                                    ProtocolConstants.ACTION_COPY_CLIPBOARD -> CopyVectorIcon(ic, 15)
                                    ProtocolConstants.ACTION_OPEN_DIRECT -> OpenExternalVectorIcon(ic, 15)
                                    else -> SendUpVectorIcon(ic, 15)
                                }
                                Column {
                                    Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (selected) p.accent else p.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(sub, fontSize = 10.sp, color = p.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }

                LiquidToggleRow(
                    title = "Auto-Copy Temp Drops to PC Clipboard",
                    subtitle = "Also arms normal Ctrl+V alongside Floating Card",
                    checked = autoCopyTemp,
                    onCheckedChange = { applySyncedSetting(autoCopyTempDropsToClipboard = it) }
                )

                Text("PC Temp Staging Auto-Clean", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = p.textSecondary)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(12 to "12h", 24 to "24h", 48 to "48h", 168 to "7d").forEach { (hrs, lbl) ->
                        GlassActionPill(
                            text = lbl,
                            highlighted = pcAutoClean == hrs,
                            accentColor = p.accent,
                            onClick = { applySyncedSetting(stagingAutoCleanHours = hrs) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                GlassHairlineDivider()
                SectionOverline("THIS PHONE STORAGE (PC → PHONE)")

                GlassTextField(
                    label = "Default Phone Save Folder (internal storage)",
                    value = defaultFolder,
                    placeholder = "Documents/BrokenPhone"
                ) {
                    defaultFolder = it
                    prefs.defaultPhoneSaveFolder = it
                }

                Text("Pinned Quick-Save Folders (shown in 1-tap popup)", fontSize = 12.sp, color = p.textSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    pinned.forEach { folder ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(11.dp))
                                .background(p.glassSubTileBg)
                                .border(1.dp, p.glassSubTileBorder, RoundedCornerShape(11.dp))
                                .clickable {
                                    val updated = pinned.filterNot { it == folder }
                                    pinned = updated
                                    prefs.pinnedPhoneFolders = updated
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(folder, fontSize = 11.5.sp, color = p.textPrimary)
                            Text("×", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = p.textMuted)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        GlassTextField("Add Pinned Folder", newPinned, "Documents/Study") { newPinned = it }
                    }
                    GlassActionPill(
                        text = "Add",
                        highlighted = true,
                        accentColor = p.accent,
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

                LiquidToggleRow(
                    title = "Auto-Show Save Popup When Unlocked",
                    subtitle = "Pops 1-tap Quick-Folder sheet when PC sends a file",
                    checked = autoPopup,
                    onCheckedChange = { autoPopup = it; prefs.autoShowIncomingSaveSheet = it }
                )

                Text("Phone Unclaimed Inbox Auto-Clean", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = p.textSecondary)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(12 to "12h", 24 to "24h", 48 to "48h", 168 to "7d").forEach { (hrs, lbl) ->
                        GlassActionPill(
                            text = lbl,
                            highlighted = phoneAutoClean == hrs,
                            accentColor = p.accent,
                            onClick = { phoneAutoClean = hrs; prefs.inboxAutoCleanHours = hrs },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }

    // ========================================================================
    //  TAB 4: SETTINGS (APPEARANCE + GENERAL + LIVE PERMS/ROOT 2x2 + ABOUT US)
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

        // 1. Appearance Studio (Synced Live PC <-> Phone + OS Light/Dark)
        LiquidGlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionOverline("APPEARANCE", trailing = "Synced PC ↔ Phone", trailingColor = p.accent)
                Text(
                    text = "Themes, fonts, and accent colors apply instantaneously here and sync live to Windows.",
                    fontSize = 12.sp,
                    color = p.textSecondary
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BrokenPhoneThemes.presets.forEach { preset ->
                        val active = currentTheme == preset.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(15.dp))
                                .background(if (active) p.accentSoft else p.glassSubTileBg)
                                .border(1.dp, if (active) p.accentBorder else p.glassSubTileBorder, RoundedCornerShape(15.dp))
                                .clickable { onUpdateAppearance(preset.id, currentFont, currentAccent) }
                                .padding(horizontal = 13.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(Modifier.size(14.dp).clip(CircleShape).background(preset.bgPreview).border(1.dp, p.border, CircleShape))
                                Box(Modifier.size(14.dp).clip(CircleShape).background(preset.accentPreview))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(preset.name, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = p.textPrimary)
                                Text(preset.subtitle, fontSize = 11.sp, color = p.textSecondary)
                            }
                            if (active) {
                                Text("Active", fontFamily = BrokenPhoneThemes.MonoFamily, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = p.accent)
                            }
                        }
                    }
                }

                Text("Typography", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = p.textSecondary)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BrokenPhoneThemes.fonts.forEach { font ->
                        GlassActionPill(
                            text = font.name,
                            highlighted = currentFont == font.id,
                            accentColor = p.accent,
                            onClick = { onUpdateAppearance(currentTheme, font.id, currentAccent) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Text("Accent Color", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = p.textSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    BrokenPhoneThemes.accentSwatches.forEach { (name, hex) ->
                        val active = currentAccent.equals(hex, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) p.accentSoft else p.glassSubTileBg)
                                .border(1.dp, if (active) p.accentBorder else p.glassSubTileBorder, RoundedCornerShape(12.dp))
                                .clickable { onUpdateAppearance(currentTheme, currentFont, hex) }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (hex.isNotBlank()) {
                                val swCol = Color((0xFF000000L or hex.removePrefix("#").toLong(16)).toInt())
                                Box(Modifier.size(10.dp).clip(CircleShape).background(swCol))
                            }
                            Text(name, fontSize = 11.5.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, color = p.textPrimary)
                        }
                    }
                }
            }
        }

        // 2. General Feedback Settings
        LiquidGlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionOverline("GENERAL & INDICATORS")
                LiquidToggleRow(
                    title = "Sync Completion Toasts",
                    subtitle = "Shows a subtle Android toast whenever clipboard or file transfer succeeds",
                    checked = showToasts,
                    onCheckedChange = {
                        showToasts = it
                        prefs.showSyncToasts = it
                        if (it) ToastHelper.showNow(this@MainActivity, "Sync completion toasts enabled ✓")
                    }
                )
            }
        }

        // 3. Live Permissions Diagnostics (Every button does something real + shows live status!)
        LiquidGlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                val allCoreOk = micPerm && btPerm && notifPerm
                SectionOverline(
                    "PERMISSIONS DIAGNOSTICS",
                    trailing = if (allCoreOk && storagePerm) "ALL READY ✓" else "TAP TO GRANT",
                    trailingColor = if (allCoreOk && storagePerm) p.accent else p.amber
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TelemetryTile(
                        label = "MICROPHONE",
                        value = if (micPerm) "GRANTED" else "MISSING",
                        valueColor = if (micPerm) p.accent else p.amber,
                        onClick = {
                            if (!micPerm) permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                            else ToastHelper.showNow(this@MainActivity, "Microphone permission is granted ✓")
                        },
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryTile(
                        label = "BLUETOOTH",
                        value = if (btPerm) "GRANTED" else "MISSING",
                        valueColor = if (btPerm) p.accent else p.amber,
                        onClick = {
                            val missing = getMissingCorePermissions()
                            if (missing.isNotEmpty()) permLauncher.launch(missing.toTypedArray())
                            else ToastHelper.showNow(this@MainActivity, "Bluetooth permissions are granted ✓")
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TelemetryTile(
                        label = "NOTIFICATIONS",
                        value = if (notifPerm) "GRANTED" else "MISSING",
                        valueColor = if (notifPerm) p.accent else p.amber,
                        onClick = {
                            if (!notifPerm && Build.VERSION.SDK_INT >= 33) permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                            else ToastHelper.showNow(this@MainActivity, "Notification permission is granted ✓")
                        },
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryTile(
                        label = "OVERLAY PILL",
                        value = if (overlayPerm) "ALLOWED" else "OPTIONAL",
                        valueColor = if (overlayPerm) p.secondary else p.textSecondary,
                        onClick = { openOverlayPermissionSettings() },
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassActionPill(
                        text = if (allCoreOk) "Mic & BT Perms ✓" else "Grant Mic & BT Perms",
                        highlighted = !allCoreOk,
                        accentColor = if (allCoreOk) p.accent else p.amber,
                        onClick = {
                            val missing = getMissingCorePermissions()
                            if (missing.isNotEmpty()) {
                                permLauncher.launch(missing.toTypedArray())
                            } else {
                                ToastHelper.showNow(this@MainActivity, "All Mic, Bluetooth & Notification permissions granted ✓")
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    GlassActionPill(
                        text = if (storagePerm) "All-Files ✓" else "All-Files Access",
                        highlighted = !storagePerm,
                        accentColor = if (storagePerm) p.secondary else p.amber,
                        onClick = {
                            if (storagePerm) ToastHelper.showNow(this@MainActivity, "Direct folder saving (All-Files) granted ✓")
                            else openAllFilesPermissionSettings()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 4. 2x2 KernelSU Root & Vector / LSPosed Shield Grid (Exact BrokenMic v1.5 craft!)
        LiquidGlassCard(accentBorder = if (rootAvailable == true && dozeExempt) p.accentBorder else null) {
            Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                SectionOverline("KERNELSU ROOT & VECTOR / LSPOSED")

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TelemetryTile(
                        label = "KERNELSU ROOT",
                        value = when (rootAvailable) {
                            true -> "GRANTED"
                            false -> "NO ROOT"
                            null -> "CHECKING"
                        },
                        valueColor = if (rootAvailable == true) p.accent else p.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryTile(
                        label = "OXYGENOS DOZE",
                        value = if (dozeExempt) "WHITELISTED" else "STANDARD",
                        valueColor = if (dozeExempt) p.accent else p.amber,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TelemetryTile(
                        label = "LSPOSED HOOK",
                        value = if (state.hookConfirmedAlive) "VERIFIED" else "STANDBY",
                        valueColor = if (state.hookConfirmedAlive) p.secondary else p.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryTile(
                        label = "STORAGE & CLIP",
                        value = if (storagePerm) "GRANTED" else "NEEDS GRANT",
                        valueColor = if (storagePerm) p.accent else p.amber,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (rootStatusMsg.isNotBlank()) {
                    Text(
                        text = rootStatusMsg,
                        fontFamily = BrokenPhoneThemes.MonoFamily,
                        fontSize = 11.sp,
                        color = p.secondary
                    )
                }

                AccentGradientButton(
                    text = "Apply 1-Tap KernelSU Optimizations",
                    leadingIcon = { c -> ShieldVectorIcon(c, 17) },
                    onClick = onApplyRoot
                )
            }
        }

        // 5. About Us Card (Creator + Version + GitHub Link + Rate/Star!)
        LiquidGlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionOverline("ABOUT BROKENPHONE", trailing = "v${BuildConfig.VERSION_NAME}", trailingColor = p.secondary)

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.accentSoft)
                            .border(1.dp, p.accentBorder, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        BrokenPhoneLogoMark(accent = p.accent, secondary = p.secondary, sizeDp = 26)
                    }
                    Column {
                        Text("BrokenPhone Ecosystem", fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = p.textPrimary)
                        Text("Created by Tanvir Ahamed Likhon", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = p.accent)
                        Text(
                            text = "Wireless Mic · Two-Way Clipboard · Clutter-Free Files",
                            fontSize = 11.sp,
                            color = p.textSecondary
                        )
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    GlassActionPill(
                        text = "GitHub Repo",
                        highlighted = true,
                        accentColor = p.secondary,
                        leadingIcon = { c -> CodeRepoVectorIcon(c, 15) },
                        onClick = { openExternalUrl(BrokenPhoneThemes.GITHUB_REPO_URL) },
                        modifier = Modifier.weight(1f)
                    )
                    GlassActionPill(
                        text = "Star / Rate",
                        highlighted = true,
                        accentColor = p.accent,
                        leadingIcon = { c -> StarVectorIcon(c, 15) },
                        onClick = {
                            ToastHelper.showNow(this@MainActivity, "Thank you for starring BrokenPhone ★")
                            openExternalUrl(BrokenPhoneThemes.GITHUB_REPO_URL)
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}
