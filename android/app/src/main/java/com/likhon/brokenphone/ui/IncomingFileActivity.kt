package com.likhon.brokenphone.ui

import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import java.io.File

/**
 * Minimalist Liquid Glass 1-Tap Quick-Folder Popup for files arriving from Windows PC -> Android.
 * Never dumps files silently into Downloads! Always lets you confirm Default, pick a pinned
 * favorite folder, browse any folder, Share directly, Open Temp (or Install APK & Delete), or Discard.
 */
class IncomingFileActivity : ComponentActivity() {
    companion object {
        const val EXTRA_TRANSFER_ID = "com.likhon.brokenphone.TRANSFER_ID"
    }

    private var activeTransferId: String = ""

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        val svc = BrokenPhoneService.instance
        if (treeUri != null && svc != null && activeTransferId.isNotBlank()) {
            val (_, msg) = svc.fileTransferManager.saveToSafTreeUri(activeTransferId, treeUri)
            ToastHelper.showNow(this, msg)
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeTransferId = intent.getStringExtra(EXTRA_TRANSFER_ID) ?: ""
        val prefs = PrefsManager(this)
        val svc = BrokenPhoneService.instance
        val item = svc?.fileTransferManager?.getPendingById(activeTransferId)
            ?: BrokenPhoneService.pendingInbox.value.firstOrNull()

        if (item == null) {
            finish()
            return
        }
        activeTransferId = item.transferId

        setContent {
            val svcState by BrokenPhoneService.state.collectAsState()
            BrokenPhoneTheme(
                themeId = svcState.themeId.ifBlank { prefs.themeId },
                fontId = svcState.fontId.ifBlank { prefs.fontId },
                accentHex = svcState.accentHex.ifEmpty { prefs.accentHex }
            ) {
                IncomingSaveSheetUi(
                    item = item,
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
                        ToastHelper.showNow(this, "Installing ${item.fileName}...")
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
    val isApk = item.fileName.endsWith(".apk", ignoreCase = true)
    val previewBmp = remember(item.stagedPath) {
        if (item.mimeType.startsWith("image/", ignoreCase = true) && File(item.stagedPath).exists()) {
            try {
                val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                BitmapFactory.decodeFile(item.stagedPath, opts)?.asImageBitmap()
            } catch (_: Throwable) { null }
        } else null
    }

    val sheetShape = RoundedCornerShape(28.dp)
    val sheetBg = if (p.isLight) {
        Brush.verticalGradient(listOf(Color(0xFAFFFFFF), Color(0xF5EFF4F2)))
    } else {
        Brush.verticalGradient(listOf(Color(0xF50E1B22), Color(0xFA060D12)))
    }
    val rimBrush = Brush.linearGradient(
        if (p.isLight) listOf(Color(0x30101816), p.accentBorder, Color(0x18101816))
        else listOf(Color.White.copy(0.24f), p.accentBorder, Color.White.copy(0.06f))
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x78000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .clip(sheetShape)
                .background(sheetBg)
                .border(1.dp, rimBrush, sheetShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
                .padding(horizontal = 18.dp, vertical = 14.dp)
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(p.textMuted.copy(alpha = 0.45f))
            )

            Spacer(Modifier.height(14.dp))

            // File Header + Thumbnail + Close
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.glassSubTileBg)
                        .border(1.dp, p.glassSubTileBorder, RoundedCornerShape(14.dp)),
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
                        Text(
                            text = ext,
                            fontFamily = BrokenPhoneThemes.MonoFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = p.accent
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "RECEIVED FROM PC",
                        fontFamily = BrokenPhoneThemes.MonoFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = p.accent
                    )
                    Text(
                        text = item.fileName,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = p.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${formatIncomingFileSize(item.fileSize)} · Clean staging (Downloads untouched)",
                        fontSize = 11.sp,
                        color = p.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(p.glassSubTileBg)
                        .border(1.dp, p.glassSubTileBorder, CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    CloseVectorIcon(p.textSecondary, 14)
                }
            }

            Spacer(Modifier.height(16.dp))

            // Primary 1-Tap Confirm Default Folder
            AccentGradientButton(
                text = "Save to Default  ($defaultFolder)",
                leadingIcon = { c -> FolderSaveVectorIcon(c, 18) },
                onClick = { onSaveRelative(defaultFolder) }
            )

            if (isApk) {
                Spacer(Modifier.height(9.dp))
                GlassActionPill(
                    text = "Install APK & Auto-Delete Installer",
                    highlighted = true,
                    accentColor = p.accent,
                    leadingIcon = { c -> OpenExternalVectorIcon(c, 16) },
                    onClick = onInstallApk,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(Modifier.height(14.dp))
            SectionOverline("PINNED QUICK-SAVE FOLDERS")
            Spacer(Modifier.height(8.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                pinnedFolders.forEach { folder ->
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.glassSubTileBg)
                            .border(1.dp, p.glassSubTileBorder, RoundedCornerShape(12.dp))
                            .clickable { onSaveRelative(folder) }
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilesVectorIcon(p.secondary, 14)
                        Text(text = folder, fontSize = 12.sp, color = p.textPrimary)
                    }
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.accentSoft)
                        .border(1.dp, p.accentBorder, RoundedCornerShape(12.dp))
                        .clickable(onClick = onChooseAnyFolder)
                        .padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FolderPickVectorIcon(p.accent, 14)
                    Text(text = "Choose Folder…", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = p.accent)
                }
            }

            Spacer(Modifier.height(14.dp))
            GlassHairlineDivider()
            Spacer(Modifier.height(12.dp))

            // Zero-Save Actions Row: Share · Open Temp · Discard
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassActionPill(
                    text = "Share",
                    leadingIcon = { c -> SendUpVectorIcon(c, 14) },
                    onClick = onShareDirectly,
                    modifier = Modifier.weight(1f)
                )
                GlassActionPill(
                    text = "Open",
                    leadingIcon = { c -> OpenExternalVectorIcon(c, 14) },
                    onClick = onOpenTemp,
                    modifier = Modifier.weight(1f)
                )
                GlassActionPill(
                    text = "Discard",
                    highlighted = true,
                    accentColor = p.crimson,
                    leadingIcon = { c -> CloseVectorIcon(c, 13) },
                    onClick = onDiscard,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

private fun formatIncomingFileSize(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> String.format("%.1f KB", b / 1024.0)
    else -> String.format("%.2f MB", b / (1024.0 * 1024.0))
}
