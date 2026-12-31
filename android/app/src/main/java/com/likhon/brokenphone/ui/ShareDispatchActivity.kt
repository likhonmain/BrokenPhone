package com.likhon.brokenphone.ui

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.protocol.ProtocolConstants
import com.likhon.brokenphone.service.BrokenPhoneService
import com.likhon.brokenphone.transport.MeshPeerInfo
import com.likhon.brokenphone.util.ToastHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Apple-HIG Variant B (Compact 1 + 2x2 Frosted Translucent Pastel Bento) Smart Share Sheet
 * shown when sharing file(s) from any Android app to BrokenPhone (Phone -> PC).
 * Uses real Android 12+ hardware behind-window blur + translucent frosted Liquid Glass layers
 * with luminous specular borders so the underlying app bleeds softly through the glass.
 */
class ShareDispatchActivity : ComponentActivity() {
    companion object {
        const val EXTRA_DIRECT_PC_ACTION = "com.likhon.brokenphone.DIRECT_PC_ACTION"
        const val EXTRA_URIS = "com.likhon.brokenphone.EXTRA_URIS"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Enable real hardware behind-window Gaussian blur on Android 12+ (API 31+)
        if (Build.VERSION.SDK_INT >= 31) {
            runCatching {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.attributes = window.attributes.apply {
                    blurBehindRadius = 40
                }
            }
        }

        val prefs = PrefsManager(this)
        val uris = extractUris(intent)
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
        val directAction = intent.getStringExtra(EXTRA_DIRECT_PC_ACTION)

        if (BrokenPhoneService.instance == null && prefs.masterEnabled) {
            ContextCompat.startForegroundService(
                this,
                Intent(this, BrokenPhoneService::class.java).setAction(BrokenPhoneService.ACTION_START_MASTER)
            )
        }

        val instantAction = directAction ?: prefs.defaultPhoneToPcMode.takeIf { it != "ASK" }
        if (uris.isNotEmpty() && !instantAction.isNullOrBlank()) {
            val persistence = if (instantAction == ProtocolConstants.ACTION_SAVE_DEFAULT || instantAction == ProtocolConstants.ACTION_SAVE_AS) {
                ProtocolConstants.PERSIST_PERMANENT
            } else {
                ProtocolConstants.PERSIST_TEMP
            }
            dispatchFiles(uris, instantAction, persistence)
            return
        }

        setContent {
            val svcState by BrokenPhoneService.state.collectAsState()
            val meshPeers by BrokenPhoneService.meshPeers.collectAsState()
            BrokenPhoneTheme(
                themeId = svcState.themeId.ifBlank { prefs.themeId },
                fontId = svcState.fontId.ifBlank { prefs.fontId },
                accentHex = svcState.accentHex.ifEmpty { prefs.accentHex }
            ) {
                ShareBentoSheetUi(
                    uris = uris,
                    sharedText = sharedText,
                    pcConnected = svcState.connected,
                    pcName = svcState.pcName.ifBlank { prefs.pcName.ifBlank { "Windows PC" } },
                    meshPeers = meshPeers.filter { it.recvFiles },
                    transportLabel = svcState.transport.label,
                    rttMs = svcState.rttMs,
                    onPickFileAction = { targetId, action, persistence ->
                        dispatchFiles(uris, action, persistence, targetId)
                    },
                    onSendTextToClipboard = { text ->
                        val svc = BrokenPhoneService.instance
                        if (svc != null && (svc.transportManager.isConnected || svc.peerMeshManager.getConnectedPeerInfos().isNotEmpty())) {
                            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("BrokenPhone", text))
                            svc.clipboardSyncManager.pushCurrentClipboardNow()
                        } else {
                            ToastHelper.showNow(this, "Connect a PC or paired device first")
                        }
                        finish()
                    },
                    onDismiss = { finish() }
                )
            }
        }
    }

    private fun dispatchFiles(
        uris: List<Uri>,
        action: String,
        persistence: String,
        targetDeviceId: String = "PC"
    ) {
        val appCtx = applicationContext
        Thread({
            var svc = BrokenPhoneService.instance
            var waitMs = 0
            while (svc == null && waitMs < 2500) {
                try { Thread.sleep(150L) } catch (_: InterruptedException) { break }
                waitMs += 150
                svc = BrokenPhoneService.instance
            }
            val ready = svc
            if (ready == null) {
                ToastHelper.showNow(appCtx, "Open BrokenPhone first", longDuration = true)
                return@Thread
            }
            ready.fileTransferManager.sendUrisToTarget(uris, targetDeviceId, action, persistence) { ok, msg ->
                if (!ok) {
                    ToastHelper.showNow(appCtx, msg, longDuration = true)
                }
            }
        }, "BrokenPhone-ShareDispatch").apply {
            isDaemon = true
            start()
        }
        finish()
    }

    @Suppress("DEPRECATION")
    private fun extractUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val list = mutableListOf<Uri>()
        intent.getParcelableArrayListExtra<Uri>(EXTRA_URIS)?.let { list.addAll(it) }
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val u = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (u != null) list.add(u)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val arr = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (arr != null) list.addAll(arr)
            }
        }
        return list.distinct()
    }
}

private data class ShareBatchPreview(
    val title: String,
    val totalBytes: Long,
    val imageThumb: ImageBitmap?,
    val hasDoc: Boolean
)

private fun querySharePreview(context: Context, uris: List<Uri>): ShareBatchPreview {
    if (uris.isEmpty()) return ShareBatchPreview("", 0L, null, false)
    val cr = context.contentResolver
    val names = mutableListOf<String>()
    var total = 0L
    var thumb: ImageBitmap? = null
    var hasDoc = false

    uris.forEach { uri ->
        var displayName: String? = null
        var size = 0L
        try {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) displayName = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (_: Throwable) {}
        if (displayName.isNullOrBlank()) {
            displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "File"
        }
        names.add(displayName!!)
        if (size > 0) total += size

        val mime = try { cr.getType(uri) } catch (_: Throwable) { null }.orEmpty()
        val isImg = mime.startsWith("image/", ignoreCase = true) ||
            displayName!!.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp", "heic")
        if (isImg && thumb == null) {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                val targetPx = 128
                if (bounds.outWidth > targetPx || bounds.outHeight > targetPx) {
                    val halfW = bounds.outWidth / 2
                    val halfH = bounds.outHeight / 2
                    while ((halfW / sample) >= targetPx && (halfH / sample) >= targetPx) {
                        sample *= 2
                    }
                }
                cr.openInputStream(uri)?.use { ins ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) }
                    thumb = BitmapFactory.decodeStream(ins, null, opts)?.asImageBitmap()
                }
            } catch (_: Throwable) {}
        } else if (!isImg) {
            hasDoc = true
        }
    }

    val title = when (names.size) {
        1 -> names[0]
        2 -> "${names[0]} & ${names[1]}"
        else -> "${names[0]} + ${names.size - 1} more"
    }
    return ShareBatchPreview(title, total, thumb, hasDoc || thumb == null)
}

@Composable
private fun ShareBentoSheetUi(
    uris: List<Uri>,
    sharedText: String?,
    pcConnected: Boolean,
    pcName: String,
    meshPeers: List<MeshPeerInfo>,
    transportLabel: String,
    rttMs: Double,
    onPickFileAction: (targetId: String, action: String, persistence: String) -> Unit,
    onSendTextToClipboard: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalBpPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var visible by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ShareBatchPreview?>(null) }
    var selectedTargetId by remember(pcConnected, meshPeers) {
        mutableStateOf(
            when {
                pcConnected -> "PC"
                meshPeers.isNotEmpty() -> meshPeers.first().deviceId
                else -> "PC"
            }
        )
    }
    val selectedTargetName = when (selectedTargetId) {
        "PC" -> pcName
        "ALL" -> "All Connected Devices"
        else -> meshPeers.firstOrNull { it.deviceId == selectedTargetId }?.deviceName ?: "Device"
    }
    val targetReady = when (selectedTargetId) {
        "PC" -> pcConnected
        "ALL" -> pcConnected || meshPeers.isNotEmpty()
        else -> meshPeers.any { it.deviceId == selectedTargetId }
    }

    LaunchedEffect(Unit) { visible = true }
    LaunchedEffect(uris) {
        if (uris.isNotEmpty()) {
            preview = withContext(Dispatchers.IO) { querySharePreview(context, uris) }
        }
    }

    fun dismissSmooth(after: () -> Unit = onDismiss) {
        scope.launch {
            visible = false
            delay(170)
            after()
        }
    }

    val sheetShape = RoundedCornerShape(30.dp)
    val sheetGlassBrush = if (p.isLight) {
        Brush.linearGradient(
            colors = listOf(
                Color(0xDEF8FBFF),
                Color(0xC8EAF2FC),
                Color(0xD8F4F8FE)
            ),
            start = Offset(0f, 0f),
            end = Offset(900f, 1200f)
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color(0xD6262933),
                Color(0xC4171922),
                Color(0xD61C1E28)
            ),
            start = Offset(0f, 0f),
            end = Offset(900f, 1200f)
        )
    }
    val sheetRimBrush = if (p.isLight) {
        Brush.verticalGradient(listOf(Color(0xEBFFFFFF), Color(0x58FFFFFF)))
    } else {
        Brush.verticalGradient(listOf(Color(0x4AFFFFFF), Color(0x16FFFFFF)))
    }
    val previewGlassFill = if (p.isLight) Color(0xADFFFFFF) else Color(0x782A2C36)
    val previewGlassRim = if (p.isLight) Color(0xE0FFFFFF) else Color(0x2DFFFFFF)

    Box(modifier = Modifier.fillMaxSize()) {
        // Soft airy scrim so blurred app behind glows gently through the frosted glass
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(160))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (p.isLight) Color(0x3D0A0F1A) else Color(0x5E05070B))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { dismissSmooth() }
            )
        }

        // Animated Frosted Translucent Bento Bottom Sheet (Variant B: Compact 1 + 2x2 Grid)
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(
                initialOffsetY = { it / 2 },
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f)
            ) + fadeIn(tween(190)),
            exit = slideOutVertically(
                targetOffsetY = { it / 2 },
                animationSpec = tween(160)
            ) + fadeOut(tween(150))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 12.dp)
                    .shadow(
                        elevation = 24.dp,
                        shape = sheetShape,
                        ambientColor = Color(0x38000000),
                        spotColor = Color(0x30000000)
                    )
                    .clip(sheetShape)
                    .background(sheetGlassBrush)
                    .border(1.2.dp, sheetRimBrush, sheetShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
                    .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp)
            ) {
                // Grabber Pill
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(38.dp)
                        .height(4.5.dp)
                        .clip(CircleShape)
                        .background(p.textMuted.copy(alpha = 0.42f))
                )

                Spacer(Modifier.height(14.dp))

                // Header Row: Blue Upload Orb + Title/Live Status + 44dp Close
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .shadow(6.dp, CircleShape, ambientColor = Color(0x44007AFF), spotColor = Color(0x44007AFF))
                            .clip(CircleShape)
                            .background(Brush.verticalGradient(listOf(Color(0xFF2892FF), Color(0xFF006AE6)))),
                        contentAlignment = Alignment.Center
                    ) {
                        SendUpVectorIcon(Color.White, 19)
                    }

                    Spacer(Modifier.width(11.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (uris.isNotEmpty()) {
                                if (uris.size == 1) "Send 1 file to $selectedTargetName" else "Send ${uris.size} files to $selectedTargetName"
                            } else "Send to $selectedTargetName",
                            fontSize = 16.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = p.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (targetReady) p.green else p.red)
                            )
                            val sizeLabel = preview?.totalBytes?.takeIf { it > 0 }?.let { " · ${formatShareSize(it)}" } ?: ""
                            val rttLabel = if (selectedTargetId == "PC" && rttMs > 0.1) " · ${"%.1f".format(rttMs)} ms" else ""
                            Text(
                                text = if (targetReady) {
                                    if (selectedTargetId == "PC") "$transportLabel$rttLabel$sizeLabel"
                                    else "Direct Mesh$sizeLabel"
                                } else "No device connected — open BrokenPhone first",
                                fontSize = 12.sp,
                                color = if (targetReady) p.textSecondary else p.redText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    AppleCloseCircleButton(onClick = { dismissSmooth() })
                }

                // Multi-Device Target Picker Chip Row (shown whenever Android Mesh peers are online!)
                if (uris.isNotEmpty() && meshPeers.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        val targets = buildList {
                            if (pcConnected) add("PC" to pcName)
                            meshPeers.forEach { add(it.deviceId to it.deviceName) }
                            if ((if (pcConnected) 1 else 0) + meshPeers.size > 1) add("ALL" to "All Devices")
                        }
                        targets.forEach { (id, label) ->
                            val sel = selectedTargetId == id
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                color = if (sel) Color.White else p.textPrimary,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (sel) p.accent else previewGlassFill)
                                    .border(0.8.dp, if (sel) p.accent else previewGlassRim, CircleShape)
                                    .clickable { selectedTargetId = id }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (uris.isNotEmpty()) {
                    // Frosted Translucent File Preview Strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(previewGlassFill)
                            .border(1.dp, previewGlassRim, RoundedCornerShape(16.dp))
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        val thumb = preview?.imageThumb
                        if (thumb != null) {
                            Image(
                                bitmap = thumb,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                        }
                        if (preview?.hasDoc != false) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (p.isLight) Color(0xCCFFFFFF) else p.well)
                                    .border(0.7.dp, previewGlassRim, RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                DocVectorIcon(p.accentText, 16)
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = preview?.title?.ifBlank { "${uris.size} file(s)" } ?: "${uris.size} file(s)",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = p.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val bytesStr = preview?.totalBytes?.takeIf { it > 0 }?.let { formatShareSize(it) } ?: "Ready to send"
                            Text(
                                text = "${uris.size} ${if (uris.size == 1) "file" else "files"} · $bytesStr",
                                fontSize = 11.5.sp,
                                color = p.textSecondary,
                                maxLines = 1
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    if (selectedTargetId != "PC") {
                        // Direct Android-to-Android or Multi-Device Mesh send button
                        AppleProminentButton(
                            text = "Send to $selectedTargetName",
                            leadingIcon = { c -> SendUpVectorIcon(c, 16) },
                            enabled = targetReady,
                            onClick = {
                                onPickFileAction(selectedTargetId, ProtocolConstants.ACTION_PHONE_ASK, ProtocolConstants.PERSIST_TEMP)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                    // TOP FULL-WIDTH FROSTED GLASS CARD (Variant B): Floating Card on PC
                    val blueGlassBg = Brush.verticalGradient(
                        listOf(
                            p.pastelBlueBg.copy(alpha = if (p.isLight) 0.72f else 0.76f),
                            p.pastelBlueBg.copy(alpha = if (p.isLight) 0.88f else 0.86f)
                        )
                    )
                    val blueGlassRim = Brush.verticalGradient(
                        listOf(
                            if (p.isLight) Color(0xE8FFFFFF) else Color(0x3CFFFFFF),
                            p.pastelBlueBorder
                        )
                    )
                    val heroCardShape = RoundedCornerShape(18.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .let {
                                if (p.isLight) it.shadow(4.dp, heroCardShape, ambientColor = Color(0x18007AFF), spotColor = Color(0x14000000))
                                else it
                            }
                            .clip(heroCardShape)
                            .background(blueGlassBg)
                            .border(1.dp, blueGlassRim, heroCardShape)
                            .applePressClickable(enabled = pcConnected) {
                                onPickFileAction("PC", ProtocolConstants.ACTION_FLOATING_CARD, ProtocolConstants.PERSIST_TEMP)
                            }
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        BlueSquircle(sizeDp = 38.dp, cornerDp = 11.dp) { c -> FloatingCardVectorIcon(c, 19) }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Floating Card on PC",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = p.textPrimary,
                                maxLines = 1
                            )
                            Text(
                                text = "Drag into any app · Ctrl+Alt+V",
                                fontSize = 12.sp,
                                color = p.pastelBlueSub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 1.5.dp)
                            )
                        }
                        ChevronRightIcon(p.accentText, 16)
                    }

                    Spacer(Modifier.height(9.dp))

                    // SYMMETRICAL 2x2 FROSTED TRANSLUCENT PASTEL BENTO GRID (Variant B)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        FrostedBentoTileCard(
                            title = "Save to Default",
                            subtitle = "Documents\\BrokenPhone",
                            bgColor = p.pastelGreenBg,
                            borderColor = p.pastelGreenBorder,
                            subColor = p.pastelGreenSub,
                            enabled = pcConnected,
                            icon = { GreenSquircle(sizeDp = 34.dp, cornerDp = 10.dp) { c -> FolderSaveVectorIcon(c, 17) } },
                            onClick = { onPickFileAction("PC", ProtocolConstants.ACTION_SAVE_DEFAULT, ProtocolConstants.PERSIST_PERMANENT) },
                            modifier = Modifier.weight(1f)
                        )
                        FrostedBentoTileCard(
                            title = "Choose Location",
                            subtitle = "Windows Save As",
                            bgColor = p.pastelTealBg,
                            borderColor = p.pastelTealBorder,
                            subColor = p.pastelTealSub,
                            enabled = pcConnected,
                            icon = { TealSquircle(sizeDp = 34.dp, cornerDp = 10.dp) { c -> FolderPickVectorIcon(c, 17) } },
                            onClick = { onPickFileAction("PC", ProtocolConstants.ACTION_SAVE_AS, ProtocolConstants.PERSIST_PERMANENT) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(Modifier.height(9.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        FrostedBentoTileCard(
                            title = "PC Clipboard",
                            subtitle = "Paste with Ctrl+V",
                            bgColor = p.pastelIndigoBg,
                            borderColor = p.pastelIndigoBorder,
                            subColor = p.pastelIndigoSub,
                            enabled = pcConnected,
                            icon = { IndigoSquircle(sizeDp = 34.dp, cornerDp = 10.dp) { c -> CopyVectorIcon(c, 16) } },
                            onClick = { onPickFileAction("PC", ProtocolConstants.ACTION_COPY_CLIPBOARD, ProtocolConstants.PERSIST_TEMP) },
                            modifier = Modifier.weight(1f)
                        )
                        FrostedBentoTileCard(
                            title = "Open on PC",
                            subtitle = "Default PC viewer",
                            bgColor = p.pastelCoralBg,
                            borderColor = p.pastelCoralBorder,
                            subColor = p.pastelCoralSub,
                            enabled = pcConnected,
                            icon = { CoralSquircle(sizeDp = 34.dp, cornerDp = 10.dp) { c -> OpenExternalVectorIcon(c, 16) } },
                            onClick = { onPickFileAction("PC", ProtocolConstants.ACTION_OPEN_DIRECT, ProtocolConstants.PERSIST_TEMP) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    }
                } else if (!sharedText.isNullOrBlank()) {
                    val indigoBg = Brush.verticalGradient(
                        listOf(
                            p.pastelIndigoBg.copy(alpha = if (p.isLight) 0.72f else 0.76f),
                            p.pastelIndigoBg.copy(alpha = if (p.isLight) 0.88f else 0.86f)
                        )
                    )
                    val indigoRim = Brush.verticalGradient(
                        listOf(if (p.isLight) Color(0xE8FFFFFF) else Color(0x36FFFFFF), p.pastelIndigoBorder)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(indigoBg)
                            .border(1.dp, indigoRim, RoundedCornerShape(18.dp))
                            .applePressClickable(enabled = pcConnected) { onSendTextToClipboard(sharedText) }
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        IndigoSquircle(sizeDp = 38.dp, cornerDp = 11.dp) { c -> ClipboardVectorIcon(c, 18) }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Send Link / Text to PC Clipboard",
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = p.textPrimary
                            )
                            Text(
                                text = sharedText.take(90),
                                fontSize = 12.sp,
                                color = p.pastelIndigoSub,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        ChevronRightIcon(p.indigoText, 16)
                    }
                } else {
                    Text(
                        text = "No shareable content detected.",
                        color = p.textSecondary,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun FrostedBentoTileCard(
    title: String,
    subtitle: String,
    bgColor: Color,
    borderColor: Color,
    subColor: Color,
    enabled: Boolean,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalBpPalette.current
    val tileShape = RoundedCornerShape(18.dp)
    val glassFill = Brush.verticalGradient(
        listOf(
            bgColor.copy(alpha = if (p.isLight) 0.72f else 0.76f),
            bgColor.copy(alpha = if (p.isLight) 0.88f else 0.88f)
        )
    )
    val glassRim = Brush.verticalGradient(
        listOf(
            if (p.isLight) Color(0xE6FFFFFF) else Color(0x34FFFFFF),
            borderColor
        )
    )
    Column(
        modifier = modifier
            .let {
                if (p.isLight) it.shadow(3.5.dp, tileShape, ambientColor = Color(0x16000000), spotColor = Color(0x12000000))
                else it
            }
            .clip(tileShape)
            .background(glassFill)
            .border(1.dp, glassRim, tileShape)
            .applePressClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        icon()
        Column {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = p.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = subColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.5.dp)
            )
        }
    }
}

private fun formatShareSize(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> String.format("%.1f KB", b / 1024.0)
    else -> String.format("%.1f MB", b / (1024.0 * 1024.0))
}
