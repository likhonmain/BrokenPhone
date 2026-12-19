package com.likhon.brokenphone.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.protocol.ProtocolConstants
import com.likhon.brokenphone.service.BrokenPhoneService
import com.likhon.brokenphone.util.ToastHelper

/**
 * Liquid Glass Smart Share Sheet shown when sharing file(s) from any Android app to BrokenPhone.
 * Offers all 5 icon-guided Smart Choices for Phone -> PC:
 * 1) Floating Card on PC (Temporary · Drag anywhere + Ctrl+Alt+V Smart Paste)
 * 2) Save to PC Default Folder (Permanent)
 * 3) Choose Save Location on PC (Permanent · Pops Save As dialog on PC)
 * 4) Copy File to PC Clipboard (Ctrl+V in Explorer or any app)
 * 5) Open Directly on PC
 */
class ShareDispatchActivity : ComponentActivity() {
    companion object {
        const val EXTRA_DIRECT_PC_ACTION = "com.likhon.brokenphone.DIRECT_PC_ACTION"
        const val EXTRA_URIS = "com.likhon.brokenphone.EXTRA_URIS"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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
            BrokenPhoneTheme(
                themeId = svcState.themeId.ifBlank { prefs.themeId },
                fontId = svcState.fontId.ifBlank { prefs.fontId },
                accentHex = svcState.accentHex.ifEmpty { prefs.accentHex }
            ) {
                ShareBottomSheetUi(
                    uris = uris,
                    sharedText = sharedText,
                    pcConnected = svcState.connected,
                    pcName = svcState.pcName.ifBlank { prefs.pcName.ifBlank { "Windows PC" } },
                    transportLabel = svcState.transport.label,
                    onPickFileAction = { action, persistence ->
                        dispatchFiles(uris, action, persistence)
                    },
                    onSendTextToClipboard = { text ->
                        val svc = BrokenPhoneService.instance
                        if (svc != null && svc.transportManager.isConnected) {
                            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("BrokenPhone", text))
                            svc.clipboardSyncManager.pushCurrentClipboardNow()
                        } else {
                            ToastHelper.showNow(this, "Connect to PC first")
                        }
                        finish()
                    },
                    onDismiss = { finish() }
                )
            }
        }
    }

    private fun dispatchFiles(uris: List<Uri>, action: String, persistence: String) {
        val appCtx = applicationContext
        Thread({
            var svc = BrokenPhoneService.instance
            var waitMs = 0
            while ((svc == null || !svc.transportManager.isConnected) && waitMs < 3000) {
                try { Thread.sleep(150L) } catch (_: InterruptedException) { break }
                waitMs += 150
                svc = BrokenPhoneService.instance
            }
            val ready = svc
            if (ready == null || !ready.transportManager.isConnected) {
                ToastHelper.showNow(appCtx, "PC not connected — open BrokenPhone first", longDuration = true)
                return@Thread
            }
            ready.fileTransferManager.sendUrisToPc(uris, action, persistence) { ok, msg ->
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

@Composable
private fun ShareBottomSheetUi(
    uris: List<Uri>,
    sharedText: String?,
    pcConnected: Boolean,
    pcName: String,
    transportLabel: String,
    onPickFileAction: (action: String, persistence: String) -> Unit,
    onSendTextToClipboard: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalBpPalette.current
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
            // Sleek Drag Handle Pill
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(p.textMuted.copy(alpha = 0.45f))
            )

            Spacer(Modifier.height(14.dp))

            // Clean Non-Overlapping Header Row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(p.accentSoft)
                        .border(1.dp, p.accentBorder, RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    BrokenPhoneLogoMark(accent = p.accent, secondary = p.secondary, sizeDp = 22)
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (uris.isNotEmpty()) {
                            if (uris.size == 1) "Send 1 file to $pcName" else "Send ${uris.size} files to $pcName"
                        } else "Send to $pcName",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = p.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (pcConnected) p.accent else p.crimson)
                        )
                        Text(
                            text = if (pcConnected) "Connected via $transportLabel · Pick PC action"
                            else "PC offline — connect BrokenPhone first",
                            fontSize = 11.5.sp,
                            color = if (pcConnected) p.textSecondary else p.crimson,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.width(8.dp))

                // Crisp circular dismiss button (never collides with subtitle!)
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

            if (uris.isNotEmpty()) {
                ShareChoiceRow(
                    title = "Floating Card on PC",
                    subtitle = "Drag straight into any app + Ctrl+Alt+V Smart Paste",
                    badge = "TEMP",
                    highlighted = true,
                    enabled = pcConnected,
                    icon = { c -> FloatingCardVectorIcon(c, 19) },
                    onClick = { onPickFileAction(ProtocolConstants.ACTION_FLOATING_CARD, ProtocolConstants.PERSIST_TEMP) }
                )
                Spacer(Modifier.height(9.dp))
                ShareChoiceRow(
                    title = "Save to PC Default Folder",
                    subtitle = "Saves straight into your configured PC folder",
                    badge = "KEEP",
                    highlighted = false,
                    enabled = pcConnected,
                    icon = { c -> FolderSaveVectorIcon(c, 19) },
                    onClick = { onPickFileAction(ProtocolConstants.ACTION_SAVE_DEFAULT, ProtocolConstants.PERSIST_PERMANENT) }
                )
                Spacer(Modifier.height(9.dp))
                ShareChoiceRow(
                    title = "Choose Save Location on PC",
                    subtitle = "Opens Windows Save As dialog to pick any folder",
                    badge = "PICK",
                    highlighted = false,
                    enabled = pcConnected,
                    icon = { c -> FolderPickVectorIcon(c, 19) },
                    onClick = { onPickFileAction(ProtocolConstants.ACTION_SAVE_AS, ProtocolConstants.PERSIST_PERMANENT) }
                )
                Spacer(Modifier.height(9.dp))
                ShareChoiceRow(
                    title = "Copy to PC Clipboard",
                    subtitle = "Press Ctrl+V in File Explorer, WhatsApp or any app",
                    badge = "COPY",
                    highlighted = false,
                    enabled = pcConnected,
                    icon = { c -> CopyVectorIcon(c, 18) },
                    onClick = { onPickFileAction(ProtocolConstants.ACTION_COPY_CLIPBOARD, ProtocolConstants.PERSIST_TEMP) }
                )
                Spacer(Modifier.height(9.dp))
                ShareChoiceRow(
                    title = "Open Directly on PC",
                    subtitle = "Opens immediately in your laptop's default viewer",
                    badge = "OPEN",
                    highlighted = false,
                    enabled = pcConnected,
                    icon = { c -> OpenExternalVectorIcon(c, 18) },
                    onClick = { onPickFileAction(ProtocolConstants.ACTION_OPEN_DIRECT, ProtocolConstants.PERSIST_TEMP) }
                )
            } else if (!sharedText.isNullOrBlank()) {
                ShareChoiceRow(
                    title = "Send Link / Text to PC Clipboard",
                    subtitle = sharedText.take(90),
                    badge = "CLIP",
                    highlighted = true,
                    enabled = pcConnected,
                    icon = { c -> ClipboardVectorIcon(c, 19) },
                    onClick = { onSendTextToClipboard(sharedText) }
                )
            } else {
                Text("No shareable content detected.", color = p.textSecondary, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ShareChoiceRow(
    title: String,
    subtitle: String,
    badge: String,
    highlighted: Boolean,
    enabled: Boolean,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit
) {
    val p = LocalBpPalette.current
    val shape = RoundedCornerShape(16.dp)
    val bg = if (highlighted) p.accentSoft else p.glassSubTileBg
    val bdr = if (highlighted) p.accentBorder else p.glassSubTileBorder
    val iconColor = if (!enabled) p.textMuted else if (highlighted) p.accent else p.secondary

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(1.dp, bdr, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (highlighted) p.accent.copy(alpha = 0.16f) else p.secondarySoft)
                .border(1.dp, if (highlighted) p.accentBorder else p.secondaryBorder.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            icon(iconColor)
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) p.textPrimary else p.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = p.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.width(10.dp))

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(if (highlighted) p.accent else p.surfaceRaised)
                .border(1.dp, if (highlighted) Color.Transparent else p.glassSubTileBorder, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = badge,
                fontFamily = BrokenPhoneThemes.MonoFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (highlighted) p.accentFg else p.textSecondary
            )
        }
    }
}
