package com.likhon.brokenphone.ui

import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.files.PendingIncomingFile
import com.likhon.brokenphone.service.BrokenPhoneService
import com.likhon.brokenphone.util.ToastHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Apple-HIG Frosted Liquid Glass 1-Tap Quick-Folder Popup Sheet for files arriving from
 * Windows PC -> Android. Uses real Android 12+ behind-window blur + translucent frosted
 * glass surface with luminous specular borders.
 */
class IncomingFileActivity : ComponentActivity() {
    companion object {
        const val EXTRA_TRANSFER_ID = "com.likhon.brokenphone.TRANSFER_ID"
        const val EXTRA_AUTO_PICK_FOLDER = "com.likhon.brokenphone.AUTO_PICK_FOLDER"
    }

    private var activeTransferId: String = ""
    private var autoPickOnly: Boolean = false

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        val svc = BrokenPhoneService.instance
        if (treeUri != null && svc != null && activeTransferId.isNotBlank()) {
            val (_, msg) = svc.fileTransferManager.saveToSafTreeUri(activeTransferId, treeUri)
            ToastHelper.showNow(this, msg)
            finish()
        } else if (autoPickOnly) {
            finish()
        }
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

        activeTransferId = intent.getStringExtra(EXTRA_TRANSFER_ID) ?: ""
        autoPickOnly = intent.getBooleanExtra(EXTRA_AUTO_PICK_FOLDER, false)

        val prefs = PrefsManager(this)
        val svc = BrokenPhoneService.instance
        val item = svc?.fileTransferManager?.getPendingById(activeTransferId)
            ?: BrokenPhoneService.pendingInbox.value.firstOrNull()

        if (item == null) {
            finish()
            return
        }
        activeTransferId = item.transferId

        if (autoPickOnly) {
            window.decorView.post {
                runCatching { folderPicker.launch(null) }.onFailure { finish() }
            }
            return
        }

        setContent {
            val svcState by BrokenPhoneService.state.collectAsState()
            BrokenPhoneTheme(
                themeId = svcState.themeId.ifBlank { prefs.themeId },
                fontId = svcState.fontId.ifBlank { prefs.fontId },
                accentHex = svcState.accentHex.ifEmpty { prefs.accentHex }
            ) {
                IncomingSaveSheetUi(
                    item = item,
                    pcName = svcState.pcName.ifBlank { prefs.pcName.ifBlank { "PC" } },
                    defaultFolder = prefs.defaultPhoneSaveFolder,
                    pinnedFolders = prefs.pinnedPhoneFolders,
                    onSaveRelative = { rel ->
                        val (_, msg) = BrokenPhoneService.instance?.fileTransferManager
                            ?.saveToRelativeFolder(item.transferId, rel) ?: (false to "Service not running")
                        ToastHelper.showNow(this, msg)
                        finish()
                    },
                    onChooseAnyFolder = { folderPicker.launch(null) },
                    onShareDirectly = {
                        BrokenPhoneService.instance?.fileTransferManager?.shareDirectly(this, item.transferId)
                        finish()
                    },
                    onOpenTemp = {
                        BrokenPhoneService.instance?.fileTransferManager?.openTemp(this, item.transferId)
                        finish()
                    },
                    onInstallApk = {
                        ToastHelper.showNow(this, "Installing ${item.fileName}…")
                        BrokenPhoneService.instance?.fileTransferManager?.installApkAndDelete(this, item.transferId) { _, msg ->
                            ToastHelper.showNow(applicationContext, msg, longDuration = true)
                        }
                        finish()
                    },
                    onDiscard = {
                        BrokenPhoneService.instance?.fileTransferManager?.discard(item.transferId)
                        ToastHelper.showNow(this, "Discarded cleanly")
                        finish()
                    },
                    onDismiss = { finish() }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IncomingSaveSheetUi(
    item: PendingIncomingFile,
    pcName: String,
    defaultFolder: String,
    pinnedFolders: List<String>,
    onSaveRelative: (String) -> Unit,
    onChooseAnyFolder: () -> Unit,
    onShareDirectly: () -> Unit,
    onOpenTemp: () -> Unit,
    onInstallApk: () -> Unit,
    onDiscard: () -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalBpPalette.current
    val scope = rememberCoroutineScope()
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }

    fun dismissSmooth(after: () -> Unit = onDismiss) {
        scope.launch {
            visible = false
            delay(170)
            after()
        }
    }

    val isApk = item.fileName.endsWith(".apk", ignoreCase = true)
    val isPdf = item.fileName.endsWith(".pdf", ignoreCase = true)
    val previewBmp = remember(item.stagedPath) {
        if (item.mimeType.startsWith("image/", ignoreCase = true) && File(item.stagedPath).exists()) {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(item.stagedPath, bounds)
                var sample = 1
                val targetPx = 160
                if (bounds.outWidth > targetPx || bounds.outHeight > targetPx) {
                    val halfW = bounds.outWidth / 2
                    val halfH = bounds.outHeight / 2
                    while ((halfW / sample) >= targetPx && (halfH / sample) >= targetPx) {
                        sample *= 2
                    }
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) }
                BitmapFactory.decodeFile(item.stagedPath, opts)?.asImageBitmap()
            } catch (_: Throwable) { null }
        } else null
    }

    val sheetShape = RoundedCornerShape(30.dp)
    val sheetGlassBrush = if (p.isLight) {
        Brush.linearGradient(
            colors = listOf(Color(0xDEF8FBFF), Color(0xC8EAF2FC), Color(0xD8F4F8FE)),
            start = Offset(0f, 0f),
            end = Offset(900f, 1200f)
        )
    } else {
        Brush.linearGradient(
            colors = listOf(Color(0xD6262933), Color(0xC4171922), Color(0xD61C1E28)),
            start = Offset(0f, 0f),
            end = Offset(900f, 1200f)
        )
    }
    val sheetRimBrush = if (p.isLight) {
        Brush.verticalGradient(listOf(Color(0xEBFFFFFF), Color(0x58FFFFFF)))
    } else {
        Brush.verticalGradient(listOf(Color(0x4AFFFFFF), Color(0x16FFFFFF)))
    }
    val glassChipBg = if (p.isLight) Color(0xB3FFFFFF) else Color(0x782C2E38)
    val glassChipRim = if (p.isLight) Color(0xE0FFFFFF) else Color(0x30FFFFFF)

    Box(modifier = Modifier.fillMaxSize()) {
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
                    .shadow(elevation = 24.dp, shape = sheetShape, ambientColor = Color(0x38000000), spotColor = Color(0x30000000))
                    .clip(sheetShape)
                    .background(sheetGlassBrush)
                    .border(1.2.dp, sheetRimBrush, sheetShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
                    .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(38.dp)
                        .height(4.5.dp)
                        .clip(CircleShape)
                        .background(p.textMuted.copy(alpha = 0.42f))
                )

                Spacer(Modifier.height(14.dp))

                // Frosted Glass File Preview Header + Close
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(glassChipBg)
                        .border(1.dp, glassChipRim, RoundedCornerShape(18.dp))
                        .padding(start = 11.dp, end = 6.dp, top = 10.dp, bottom = 10.dp)
                ) {
                    val thumbBg = when {
                        isApk -> p.pastelGreenBg
                        isPdf -> p.redSoft
                        else -> p.pastelBlueBg
                    }
                    val thumbFg = when {
                        isApk -> p.greenText
                        isPdf -> p.redText
                        else -> p.accentText
                    }
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(thumbBg)
                            .border(0.9.dp, glassChipRim, RoundedCornerShape(13.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (previewBmp != null) {
                            Image(
                                bitmap = previewBmp,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            val ext = item.fileName.substringAfterLast('.', "FILE").uppercase().take(4)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                if (isApk) ApkVectorIcon(thumbFg, 17) else DocVectorIcon(thumbFg, 17)
                                Text(
                                    text = ext,
                                    fontFamily = BrokenPhoneThemes.MonoFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 9.5.sp,
                                    color = thumbFg
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(11.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Received from $pcName",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = p.accentText
                        )
                        Text(
                            text = item.fileName,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = p.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 1.dp)
                        )
                        Text(
                            text = "${formatIncomingFileSize(item.fileSize)} · Downloads untouched",
                            fontSize = 11.5.sp,
                            color = p.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 1.dp)
                        )
                    }

                    AppleCloseCircleButton(onClick = { dismissSmooth() })
                }

                Spacer(Modifier.height(14.dp))

                // Single Prominent Primary Action
                AppleProminentButton(
                    text = "Save to $defaultFolder",
                    leadingIcon = { c -> FolderSaveVectorIcon(c, 18) },
                    onClick = { onSaveRelative(defaultFolder) },
                    modifier = Modifier.fillMaxWidth()
                )

                if (isApk) {
                    Spacer(Modifier.height(9.dp))
                    val apkShape = RoundedCornerShape(15.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 46.dp)
                            .clip(apkShape)
                            .background(p.pastelGreenBg.copy(alpha = 0.84f))
                            .border(1.dp, Brush.verticalGradient(listOf(glassChipRim, p.pastelGreenBorder)), apkShape)
                            .applePressClickable(onClick = onInstallApk)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ApkVectorIcon(p.greenText, 17)
                        Spacer(Modifier.width(7.dp))
                        Text("Install APK & Auto-Delete", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = p.greenText)
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    text = "QUICK-SAVE FOLDERS",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.35.sp,
                    color = p.textSecondary
                )
                Spacer(Modifier.height(8.dp))

                val chipColors = listOf(p.tealText, p.indigoText, p.greenText, p.amberText)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pinnedFolders.forEachIndexed { idx, folder ->
                        val shortLabel = folder.substringAfterLast('/').ifBlank { folder }
                        Row(
                            modifier = Modifier
                                .heightIn(min = 38.dp)
                                .clip(CircleShape)
                                .background(glassChipBg)
                                .border(1.dp, glassChipRim, CircleShape)
                                .applePressClickable { onSaveRelative(folder) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilesVectorIcon(chipColors[idx % chipColors.size], 15)
                            Text(text = shortLabel, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = p.textPrimary)
                        }
                    }

                    Row(
                        modifier = Modifier
                            .heightIn(min = 38.dp)
                            .clip(CircleShape)
                            .background(p.pastelBlueBg.copy(alpha = 0.80f))
                            .border(1.dp, Brush.verticalGradient(listOf(glassChipRim, p.pastelBlueBorder)), CircleShape)
                            .applePressClickable(onClick = onChooseAnyFolder)
                            .padding(horizontal = 13.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FolderPickVectorIcon(p.accentText, 15)
                        Text(text = "Choose Folder…", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = p.accentText)
                    }
                }

                Spacer(Modifier.height(14.dp))
                InsetHairline(startIndent = 0.dp)
                Spacer(Modifier.height(12.dp))

                // Zero-Save Frosted Action Row: Share · Open · Discard
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FrostedSheetActionBtn(
                        text = "Share",
                        bg = glassChipBg,
                        rim = glassChipRim,
                        fg = p.textPrimary,
                        icon = { c -> SendUpVectorIcon(c, 15) },
                        onClick = onShareDirectly,
                        modifier = Modifier.weight(1f)
                    )
                    FrostedSheetActionBtn(
                        text = "Open",
                        bg = glassChipBg,
                        rim = glassChipRim,
                        fg = p.textPrimary,
                        icon = { c -> OpenExternalVectorIcon(c, 15) },
                        onClick = onOpenTemp,
                        modifier = Modifier.weight(1f)
                    )
                    FrostedSheetActionBtn(
                        text = "Discard",
                        bg = p.redSoft.copy(alpha = if (p.isLight) 0.20f else 0.28f),
                        rim = p.red.copy(alpha = 0.30f),
                        fg = p.redText,
                        icon = { c -> TrashVectorIcon(c, 15) },
                        onClick = onDiscard,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun FrostedSheetActionBtn(
    text: String,
    bg: Color,
    rim: Color,
    fg: Color,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, rim, shape)
            .applePressClickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon(fg)
        Spacer(Modifier.width(6.dp))
        Text(text = text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1)
    }
}

private fun formatIncomingFileSize(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> String.format("%.1f KB", b / 1024.0)
    else -> String.format("%.2f MB", b / (1024.0 * 1024.0))
}
