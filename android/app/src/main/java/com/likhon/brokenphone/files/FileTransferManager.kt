package com.likhon.brokenphone.files

import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.likhon.brokenphone.R
import com.likhon.brokenphone.clipboard.ClipboardSyncManager
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.protocol.BinaryChunkCodec
import com.likhon.brokenphone.protocol.BmicPacket
import com.likhon.brokenphone.protocol.ProtocolConstants
import com.likhon.brokenphone.root.RootHelper
import com.likhon.brokenphone.service.IncomingFileActionReceiver
import com.likhon.brokenphone.service.IncomingFileOverlay
import com.likhon.brokenphone.transport.PeerMeshManager
import com.likhon.brokenphone.transport.TransportKind
import com.likhon.brokenphone.transport.TransportManager
import com.likhon.brokenphone.ui.IncomingFileActivity
import com.likhon.brokenphone.util.ToastHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class PendingIncomingFile(
    val transferId: String,
    val batchId: String,
    val fileName: String,
    val mimeType: String,
    val fileSize: Long,
    val stagedPath: String,
    val receivedAtMs: Long = System.currentTimeMillis(),
    val senderDeviceId: String = "PC",
    val senderName: String = "PC"
)

data class ActiveTransferInfo(
    val transferId: String,
    val direction: String, // "Phone → PC" | "PC → Phone"
    val fileName: String,
    val totalBytes: Long,
    val transferredBytes: Long,
    val status: String
) {
    val progressFraction: Float
        get() = if (totalBytes <= 0L) 1f else (transferredBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

/**
 * Minimalist Anti-Clutter File Transfer Engine for Android:
 * - Phone -> PC: Streams 1 or many URIs over dedicated parallel TCP File lane (48823)
 *   carrying the user's chosen PC action (FLOATING_CARD | SAVE_DEFAULT | SAVE_AS | COPY_CLIPBOARD | OPEN_DIRECT)
 * - PC -> Phone: Receives immediately into private hidden staging (cacheDir/staged_incoming)
 *   so laptop gets instant "Delivered" even when phone is locked, and Downloads/ stays 0 files!
 *   Then opens 1-tap Quick-Folder popup (if unlocked) + notification with Default / Choose / Share / Discard!
 */
class FileTransferManager(
    private val context: Context,
    private val prefs: PrefsManager,
    private val transport: TransportManager,
    private val peerMesh: PeerMeshManager
) {
    private data class IncomingSession(
        val transferId: String,
        val batchId: String,
        val fileName: String,
        val mimeType: String,
        val fileSize: Long,
        val expectedSha256: String,
        val stagedFile: File,
        val raf: RandomAccessFile,
        val senderDeviceId: String = "PC",
        val senderName: String = "PC",
        var bytesWritten: Long = 0L,
        var lastActivityMs: Long = System.currentTimeMillis()
    )

    companion object {
        const val CHANNEL_INCOMING_FILES = "brokenphone_files_channel"
        private const val NOTIF_BASE_ID = 48900
    }

    private val sendExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "BrokenPhone-FileSend").apply { isDaemon = true }
    }
    private val stagingDir = File(context.cacheDir, "staged_incoming").apply { mkdirs() }
    private val manifestFile = File(stagingDir, "inbox.json")
    private val inFlight = ConcurrentHashMap<String, IncomingSession>()
    private val activeMap = ConcurrentHashMap<String, ActiveTransferInfo>()

    private val _pendingInbox = MutableStateFlow<List<PendingIncomingFile>>(emptyList())
    val pendingInbox: StateFlow<List<PendingIncomingFile>> = _pendingInbox

    private val _activeTransfers = MutableStateFlow<List<ActiveTransferInfo>>(emptyList())
    val activeTransfers: StateFlow<List<ActiveTransferInfo>> = _activeTransfers

    private val incomingOverlay = IncomingFileOverlay(
        context = context,
        prefs = prefs,
        onSaveRelative = { item, relFolder ->
            sendExecutor.execute {
                val (_, msg) = saveToRelativeFolder(item.transferId, relFolder)
                ToastHelper.showNow(context, msg)
            }
        },
        onChooseAnyFolder = { item ->
            launchIncomingActivity(item.transferId, autoPickFolder = true)
        },
        onShareDirectly = { item ->
            if (!shareDirectly(context, item.transferId)) {
                ToastHelper.showNow(context, "Could not open Share sheet")
            }
        },
        onOpenTemp = { item ->
            if (!openTemp(context, item.transferId)) {
                ToastHelper.showNow(context, "No app available to open ${item.fileName}")
            }
        },
        onInstallApk = { item ->
            ToastHelper.showNow(context, "Installing ${item.fileName}...")
            installApkAndDelete(context, item.transferId) { _, msg ->
                ToastHelper.showNow(context, msg, longDuration = true)
            }
        },
        onDiscard = { item ->
            sendExecutor.execute {
                discard(item.transferId)
                ToastHelper.showNow(context, "Discarded cleanly")
            }
        }
    )

    init {
        ensureNotificationChannel()
        loadPendingManifest()
        cleanupExpiredInbox()
    }

    fun dismissOverlay() {
        incomingOverlay.dismiss()
    }

    fun sendUrisToPc(
        uris: List<Uri>,
        action: String = ProtocolConstants.ACTION_FLOATING_CARD,
        persistence: String = ProtocolConstants.PERSIST_TEMP,
        onComplete: (ok: Boolean, message: String) -> Unit = { _, _ -> }
    ) = sendUrisToTarget(uris, targetDeviceId = "PC", action = action, persistence = persistence, onComplete = onComplete)

    /**
     * Sends 1 or more URIs to PC ("PC"), a specific connected Android mesh peer (deviceId), or "ALL".
     * Enforces local prefs.sendFiles AND remote peer's advertised recvFiles capability!
     */
    fun sendUrisToTarget(
        uris: List<Uri>,
        targetDeviceId: String = "PC",
        action: String = ProtocolConstants.ACTION_FLOATING_CARD,
        persistence: String = ProtocolConstants.PERSIST_TEMP,
        onComplete: (ok: Boolean, message: String) -> Unit = { _, _ -> }
    ) {
        if (!prefs.masterEnabled || !prefs.sendFiles) {
            onComplete(false, "Send Files is turned off on this device.")
            return
        }
        if (uris.isEmpty()) {
            onComplete(false, "No files selected.")
            return
        }

        val targetIds = mutableListOf<String>()
        when (targetDeviceId.uppercase()) {
            "ALL" -> {
                if (transport.isConnected && transport.pcAcceptsFiles) targetIds.add("PC")
                peerMesh.getConnectedPeerInfos().filter { it.recvFiles }.forEach { targetIds.add(it.deviceId) }
            }
            "PC" -> {
                if (!transport.isConnected) {
                    onComplete(false, "PC not connected.")
                    return
                }
                if (!transport.pcAcceptsFiles) {
                    onComplete(false, "Receive Files is turned off on PC.")
                    return
                }
                targetIds.add("PC")
            }
            else -> {
                val peer = peerMesh.getConnectedPeerInfos().firstOrNull { it.deviceId == targetDeviceId }
                if (peer == null) {
                    onComplete(false, "Selected device is not connected.")
                    return
                }
                if (!peer.recvFiles) {
                    onComplete(false, "Receive Files is turned off on ${peer.deviceName}.")
                    return
                }
                targetIds.add(peer.deviceId)
            }
        }

        if (targetIds.isEmpty()) {
            onComplete(false, "No connected device accepting files.")
            return
        }

        sendExecutor.execute {
            var anyOk = false
            var lastMsg = "Send failed"
            var okTargets = 0
            for (tid in targetIds) {
                val (ok, msg) = sendUrisToSingleTargetBlocking(uris, tid, action, persistence)
                if (ok) {
                    anyOk = true
                    okTargets++
                }
                lastMsg = msg
            }
            val finalMsg = if (targetIds.size > 1 && anyOk) {
                "Sent ${uris.size} file(s) to $okTargets/${targetIds.size} devices ✓"
            } else lastMsg
            if (anyOk && targetIds.size > 1) {
                ToastHelper.showSyncToast(context, prefs, finalMsg)
            }
            onComplete(anyOk, finalMsg)
        }
    }

    private fun sendUrisToSingleTargetBlocking(
        uris: List<Uri>,
        targetId: String,
        action: String,
        persistence: String
    ): Pair<Boolean, String> {
        val toPc = targetId == "PC"
        val targetLabel = if (toPc) transport.pcName.ifBlank { "PC" } else peerMesh.getPeerName(targetId)
        val batchId = UUID.randomUUID().toString().replace("-", "").take(12)
        val isBt = if (toPc) transport.currentTransport == TransportKind.BLUETOOTH else peerMesh.getPeerTransport(targetId) == "BT"
        val chunkSize = if (isBt) 16 * 1024 else 64 * 1024
        val effectiveAction = if (toPc) action else ProtocolConstants.ACTION_PHONE_ASK
        var sentCount = 0
        var lastSentName = ""

        fun sendPkt(pkt: BmicPacket): Boolean =
            if (toPc) transport.sendFilePacket(pkt) else peerMesh.sendToPeer(targetId, pkt)

        fun nextSeq(): Int =
            if (toPc) transport.nextSequence() else peerMesh.nextSequence()

        for ((idx, uri) in uris.withIndex()) {
            val meta = resolveUriMetadata(uri)
            val transferId = UUID.randomUUID().toString().replace("-", "").take(12)
            updateActive(
                ActiveTransferInfo(transferId, "Here → $targetLabel", meta.name, meta.size, 0L, "Sending")
            )

            try {
                val tempSend = File(context.cacheDir, "send_tmp_$transferId")
                var actualSize = 0L
                val digest = MessageDigest.getInstance("SHA-256")
                context.contentResolver.openInputStream(uri)?.use { inp ->
                    FileOutputStream(tempSend).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var n: Int
                        while (inp.read(buf).also { n = it } > 0) {
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            actualSize += n
                        }
                    }
                } ?: throw IllegalStateException("Cannot read selected file")

                val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
                val offer = JSONObject()
                    .put("transferId", transferId)
                    .put("batchId", batchId)
                    .put("batchIndex", idx)
                    .put("batchTotal", uris.size)
                    .put("fileName", meta.name)
                    .put("mimeType", meta.mime)
                    .put("fileSize", actualSize)
                    .put("sha256", shaHex)
                    .put("action", effectiveAction)
                    .put("persistence", persistence)
                    .put("originDeviceId", prefs.deviceId)
                    .put("originDeviceName", prefs.deviceName)
                    .put("targetDeviceId", targetId)

                if (!sendPkt(BmicPacket.createJson(ProtocolConstants.TYPE_FILE_OFFER, offer, nextSeq()))) {
                    tempSend.delete()
                    removeActive(transferId)
                    return false to "Failed sending ${meta.name} to $targetLabel (connection lost)"
                }

                val buf = ByteArray(chunkSize)
                var offset = 0L
                FileInputStream(tempSend).use { fis ->
                    var n: Int
                    while (fis.read(buf).also { n = it } > 0) {
                        val encoded = BinaryChunkCodec.encodeFileChunk(transferId, offset, buf, n)
                        val pkt = BmicPacket(
                            type = ProtocolConstants.TYPE_FILE_CHUNK,
                            seq = nextSeq(),
                            payload = encoded
                        )
                        if (!sendPkt(pkt)) {
                            sendAbortBestEffort(transferId, batchId, "Transfer interrupted", targetId)
                            tempSend.delete()
                            removeActive(transferId)
                            return false to "Interrupted sending ${meta.name} to $targetLabel"
                        }
                        offset += n
                        updateActive(ActiveTransferInfo(transferId, "Here → $targetLabel", meta.name, actualSize, offset, "Sending"))
                    }
                }
                tempSend.delete()

                val comp = JSONObject()
                    .put("transferId", transferId)
                    .put("batchId", batchId)
                    .put("sha256", shaHex)
                    .put("ok", true)
                if (!sendPkt(BmicPacket.createJson(ProtocolConstants.TYPE_FILE_COMPLETE, comp, nextSeq()))) {
                    removeActive(transferId)
                    return false to "Connection dropped while finalizing ${meta.name}"
                }
                updateActive(ActiveTransferInfo(transferId, "Here → $targetLabel", meta.name, actualSize, actualSize, "Delivered"))
                lastSentName = meta.name
                sentCount++
            } catch (t: Throwable) {
                Log.w("BrokenPhone", "Send URI failed: ${t.message}")
                sendAbortBestEffort(transferId, batchId, t.message ?: "Send failed", targetId)
                removeActive(transferId)
                return false to "Error sending ${meta.name}: ${t.message}"
            } finally {
                val tid = transferId
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ removeActive(tid) }, 3500L)
            }
        }

        val summary = if (sentCount == 1) {
            "Sent $lastSentName to $targetLabel ✓"
        } else {
            "Sent $sentCount files to $targetLabel ✓"
        }
        if (sentCount > 0) {
            ToastHelper.showSyncToast(context, prefs, summary)
        }
        return (sentCount > 0) to summary
    }

    fun handleIncomingPacket(
        pkt: BmicPacket,
        senderDeviceId: String = "PC",
        senderLabel: String = "PC"
    ) {
        if (!prefs.masterEnabled) return

        when (pkt.type) {
            ProtocolConstants.TYPE_FILE_OFFER -> {
                val j = pkt.payloadAsJson() ?: return
                val transferId = j.optString("transferId", "")
                val rawName = j.optString("fileName", "file")
                if (transferId.isBlank()) return
                if (!prefs.recvFiles) {
                    sendAck(transferId, "CANCELLED", "Receive Files is turned off on ${prefs.deviceName}", senderDeviceId)
                    return
                }
                val fromName = j.optString("originDeviceName", "").ifBlank { senderLabel.ifBlank { "Device" } }
                pruneStaleIncomingSessions()

                try {
                    val safeName = sanitizeFileName(rawName)
                    val dir = File(stagingDir, sanitizeFileName(transferId)).apply { mkdirs() }
                    val dest = File(dir, safeName)
                    val raf = RandomAccessFile(dest, "rw")
                    val sess = IncomingSession(
                        transferId = transferId,
                        batchId = j.optString("batchId", transferId),
                        fileName = safeName,
                        mimeType = j.optString("mimeType", "application/octet-stream"),
                        fileSize = j.optLong("fileSize", 0L),
                        expectedSha256 = j.optString("sha256", ""),
                        stagedFile = dest,
                        raf = raf,
                        senderDeviceId = senderDeviceId,
                        senderName = fromName
                    )
                    inFlight[transferId] = sess
                    updateActive(ActiveTransferInfo(transferId, "$fromName → Here", safeName, sess.fileSize, 0L, "Receiving"))
                } catch (t: Throwable) {
                    sendAck(transferId, "ERROR", t.message ?: "Offer failed", senderDeviceId)
                }
            }

            ProtocolConstants.TYPE_FILE_CHUNK -> {
                val decoded = BinaryChunkCodec.decodeFileChunk(pkt.payload) ?: return
                val sess = inFlight[decoded.transferId] ?: return
                try {
                    synchronized(sess) {
                        if (sess.raf.filePointer != decoded.offset) {
                            sess.raf.seek(decoded.offset)
                        }
                        sess.raf.write(decoded.data)
                        sess.bytesWritten += decoded.data.size
                        sess.lastActivityMs = System.currentTimeMillis()
                    }
                    updateActive(ActiveTransferInfo(sess.transferId, "${sess.senderName} → Here", sess.fileName, sess.fileSize, sess.bytesWritten, "Receiving"))
                } catch (t: Throwable) {
                    sendAck(sess.transferId, "ERROR", t.message ?: "Chunk write failed", sess.senderDeviceId)
                }
            }

            ProtocolConstants.TYPE_FILE_COMPLETE -> {
                val j = pkt.payloadAsJson() ?: return
                val transferId = j.optString("transferId", "")
                val sess = inFlight.remove(transferId) ?: return
                try {
                    synchronized(sess) { sess.raf.close() }
                    if (!j.optBoolean("ok", true)) {
                        sess.stagedFile.parentFile?.deleteRecursively()
                        removeActive(transferId)
                        return
                    }

                    val expectedSha = j.optString("sha256", "").ifBlank { sess.expectedSha256 }
                    if (expectedSha.isNotBlank()) {
                        val actualSha = computeFileSha256(sess.stagedFile)
                        if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                            sess.stagedFile.parentFile?.deleteRecursively()
                            removeActive(transferId)
                            sendAck(transferId, "ERROR", "Checksum mismatch", sess.senderDeviceId)
                            return
                        }
                    }

                    val pending = PendingIncomingFile(
                        transferId = sess.transferId,
                        batchId = sess.batchId,
                        fileName = sess.fileName,
                        mimeType = sess.mimeType,
                        fileSize = sess.stagedFile.length(),
                        stagedPath = sess.stagedFile.absolutePath,
                        receivedAtMs = System.currentTimeMillis(),
                        senderDeviceId = sess.senderDeviceId,
                        senderName = sess.senderName
                    )
                    addPendingItem(pending)
                    removeActive(transferId)
                    sendAck(transferId, "DELIVERED", "Ready in staging", sess.senderDeviceId)
                    ToastHelper.showSyncToast(context, prefs, "Received ${pending.fileName} from ${sess.senderName} ✓")
                    notifyAndPromptIncoming(pending)
                } catch (t: Throwable) {
                    runCatching { sess.raf.close() }
                    removeActive(transferId)
                    sendAck(transferId, "ERROR", t.message ?: "Finalize failed", sess.senderDeviceId)
                }
            }

            ProtocolConstants.TYPE_FILE_ACK -> {
                val j = pkt.payloadAsJson() ?: return
                val tid = j.optString("transferId", "")
                val status = j.optString("status", "Delivered")
                val cur = activeMap[tid] ?: return
                updateActive(cur.copy(status = status))
                if (status.equals("ERROR", ignoreCase = true) || status.equals("CANCELLED", ignoreCase = true)) {
                    val detail = j.optString("detail", "Transfer rejected on $senderLabel")
                    ToastHelper.showSyncToast(context, prefs, "$senderLabel: $detail", force = true)
                }
            }
        }
    }

    fun getPendingById(transferId: String): PendingIncomingFile? =
        _pendingInbox.value.firstOrNull { it.transferId == transferId }

    /**
     * Moves a staged file cleanly into /sdcard/<relativeFolder>/ (e.g., "Documents/BrokenPhone" or "Documents/Study").
     * Uses direct File API when MANAGE_EXTERNAL_STORAGE (root 1-tap or granted) is available;
     * falls back cleanly to MediaStore RELATIVE_PATH on non-root Android 10-16!
     */
    fun saveToRelativeFolder(transferId: String, relativeFolder: String): Pair<Boolean, String> {
        val item = getPendingById(transferId) ?: return false to "File no longer in inbox"
        val src = File(item.stagedPath)
        if (!src.exists()) {
            removePendingItem(transferId)
            return false to "Staged file missing"
        }

        val cleanRel = relativeFolder.trim().trimStart('/').trimEnd('/').ifBlank { "Documents/BrokenPhone" }

        // Path 1: Direct /sdcard/ atomic copy (instant, supports ANY custom folder!)
        val canDirect = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
        if (canDirect) {
            try {
                val targetDir = File(Environment.getExternalStorageDirectory(), cleanRel)
                targetDir.mkdirs()
                val dest = getUniqueFile(targetDir, item.fileName)
                src.copyTo(dest, overwrite = false)
                MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf(item.mimeType), null)
                removePendingAndDeleteStaged(transferId)
                cancelNotification(transferId)
                sendAck(transferId, "SAVED", "Saved to $cleanRel", item.senderDeviceId)
                return true to "Saved to $cleanRel/${dest.name}"
            } catch (t: Throwable) {
                Log.w("BrokenPhone", "Direct save failed, falling back to MediaStore: ${t.message}")
            }
        }

        // Path 2: Non-root Android 10-16 MediaStore RELATIVE_PATH fallback
        return try {
            val topBucket = when {
                cleanRel.startsWith("Pictures", ignoreCase = true) -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                cleanRel.startsWith("Movies", ignoreCase = true) -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Files.getContentUri("external")
            }
            val safeRel = if (cleanRel.startsWith("Documents", true) ||
                cleanRel.startsWith("Pictures", true) ||
                cleanRel.startsWith("Movies", true) ||
                cleanRel.startsWith("Music", true) ||
                cleanRel.startsWith("Download", true)
            ) cleanRel else "Documents/$cleanRel"

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, item.fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, item.mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$safeRel/")
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(topBucket, values)
                ?: return false to "Could not create file in $safeRel"
            context.contentResolver.openOutputStream(uri)?.use { out ->
                FileInputStream(src).use { it.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= 29) {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(uri, done, null, null)
            }
            removePendingAndDeleteStaged(transferId)
            cancelNotification(transferId)
            sendAck(transferId, "SAVED", "Saved to $safeRel", item.senderDeviceId)
            true to "Saved to $safeRel"
        } catch (t: Throwable) {
            false to "Save failed: ${t.message}"
        }
    }

    /** Saves into any folder picked via Android's ACTION_OPEN_DOCUMENT_TREE SAF picker. */
    fun saveToSafTreeUri(transferId: String, treeUri: Uri): Pair<Boolean, String> {
        val item = getPendingById(transferId) ?: return false to "File no longer in inbox"
        val src = File(item.stagedPath)
        if (!src.exists()) return false to "Staged file missing"

        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val createdUri = DocumentsContract.createDocument(context.contentResolver, parentUri, item.mimeType, item.fileName)
                ?: return false to "Could not create document in chosen folder"
            context.contentResolver.openOutputStream(createdUri)?.use { out ->
                FileInputStream(src).use { it.copyTo(out) }
            }
            removePendingAndDeleteStaged(transferId)
            cancelNotification(transferId)
            sendAck(transferId, "SAVED", "Saved to chosen folder", item.senderDeviceId)
            true to "Saved ${item.fileName} to chosen folder"
        } catch (t: Throwable) {
            false to "Folder save failed: ${t.message}"
        }
    }

    /** Opens Android Share Sheet directly via FileProvider so user forwards without permanently saving! */
    fun shareDirectly(callerContext: Context, transferId: String): Boolean {
        val item = getPendingById(transferId) ?: return false
        val src = File(item.stagedPath)
        if (!src.exists()) return false
        return try {
            val uri = FileProvider.getUriForFile(context, ClipboardSyncManager.FILE_PROVIDER_AUTHORITY, src)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = item.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = android.content.ClipData.newRawUri(item.fileName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, "Share ${item.fileName}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val launched = if (callerContext is Activity) {
                callerContext.startActivity(chooser)
                true
            } else {
                IncomingFileOverlay.launchActivityFromService(
                    callerContext,
                    chooser,
                    requestCode = 49100 + (transferId.hashCode() and 0x3FF)
                )
            }
            if (launched) {
                cancelNotification(transferId)
                incomingOverlay.dismissIfShowing(transferId)
            }
            launched
        } catch (_: Throwable) {
            false
        }
    }

    /** Opens file temporarily via FileProvider viewer (no permanent save!). */
    fun openTemp(callerContext: Context, transferId: String): Boolean {
        val item = getPendingById(transferId) ?: return false
        val src = File(item.stagedPath)
        if (!src.exists()) return false
        return try {
            val uri = FileProvider.getUriForFile(context, ClipboardSyncManager.FILE_PROVIDER_AUTHORITY, src)
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, item.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launched = if (callerContext is Activity) {
                callerContext.startActivity(viewIntent)
                true
            } else {
                IncomingFileOverlay.launchActivityFromService(
                    callerContext,
                    viewIntent,
                    requestCode = 49500 + (transferId.hashCode() and 0x3FF)
                )
            }
            if (launched) {
                cancelNotification(transferId)
                incomingOverlay.dismissIfShowing(transferId)
            }
            launched
        } catch (_: Throwable) {
            false
        }
    }

    /** Installs a staged APK via root (or system installer fallback) and wipes the APK file immediately after! */
    fun installApkAndDelete(callerContext: Context, transferId: String, onResult: (Boolean, String) -> Unit) {
        val item = getPendingById(transferId)
        if (item == null) {
            onResult(false, "APK not found")
            return
        }
        val src = File(item.stagedPath)
        if (!src.exists()) {
            onResult(false, "Staged APK missing")
            return
        }

        sendExecutor.execute {
            if (prefs.rootDetectedCached || RootHelper.isRootAvailable()) {
                val r = RootHelper.installApkWithRoot(src.absolutePath)
                if (r.ok && r.output.contains("Success", ignoreCase = true)) {
                    removePendingAndDeleteStaged(transferId)
                    cancelNotification(transferId)
                    onResult(true, "Installed ${item.fileName} & deleted APK cleanly!")
                    return@execute
                }
            }
            // Fallback to Android package installer UI
            val opened = openTemp(callerContext, transferId)
            onResult(opened, if (opened) "Opened Android installer" else "Could not launch APK installer")
        }
    }

    fun discard(transferId: String) {
        removePendingAndDeleteStaged(transferId)
        cancelNotification(transferId)
        incomingOverlay.dismissIfShowing(transferId)
    }

    fun cleanupExpiredInbox() {
        pruneStaleIncomingSessions()
        val maxAgeMs = prefs.inboxAutoCleanHours * 3600_000L
        val now = System.currentTimeMillis()
        val kept = mutableListOf<PendingIncomingFile>()
        for (item in _pendingInbox.value) {
            val f = File(item.stagedPath)
            if (!f.exists() || (now - item.receivedAtMs) > maxAgeMs) {
                runCatching { f.parentFile?.deleteRecursively() }
            } else {
                kept.add(item)
            }
        }
        if (kept.size != _pendingInbox.value.size) {
            _pendingInbox.value = kept
            savePendingManifest()
        }
    }

    private fun notifyAndPromptIncoming(item: PendingIncomingFile) {
        postIncomingNotification(item)

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val unlocked = (pm?.isInteractive == true) && (km?.isKeyguardLocked != true)

        if (unlocked && prefs.autoShowIncomingSaveSheet) {
            if (Settings.canDrawOverlays(context)) {
                // Draw directly via TYPE_APPLICATION_OVERLAY so it ALWAYS appears over ANY app
                // on Android 10-16 / OxygenOS 16 without hitting Background Activity Launch blocks!
                incomingOverlay.enqueueOrShow(item)
            } else {
                // Fallback when Display over other apps is not granted
                launchIncomingActivity(item.transferId, autoPickFolder = false)
            }
        }
    }

    private fun launchIncomingActivity(transferId: String, autoPickFolder: Boolean) {
        val i = Intent(context, IncomingFileActivity::class.java).apply {
            putExtra(IncomingFileActivity.EXTRA_TRANSFER_ID, transferId)
            putExtra(IncomingFileActivity.EXTRA_AUTO_PICK_FOLDER, autoPickFolder)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val ok = IncomingFileOverlay.launchActivityFromService(
            context,
            i,
            requestCode = 48950 + (transferId.hashCode() and 0x3FF)
        )
        if (!ok) {
            Log.d("BrokenPhone", "Popup deferred to notification for transfer=$transferId")
        }
    }

    private fun postIncomingNotification(item: PendingIncomingFile) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val reqBase = (item.transferId.hashCode() and 0x0FFF) * 10

        val openSheetIntent = Intent(context, IncomingFileActivity::class.java).apply {
            putExtra(IncomingFileActivity.EXTRA_TRANSFER_ID, item.transferId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val openSheetPi = PendingIntent.getActivity(
            context, reqBase, openSheetIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val defaultPi = PendingIntent.getBroadcast(
            context, reqBase + 1,
            Intent(context, IncomingFileActionReceiver::class.java).apply {
                action = IncomingFileActionReceiver.ACTION_SAVE_DEFAULT
                putExtra(IncomingFileActivity.EXTRA_TRANSFER_ID, item.transferId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val sharePi = PendingIntent.getBroadcast(
            context, reqBase + 2,
            Intent(context, IncomingFileActionReceiver::class.java).apply {
                action = IncomingFileActionReceiver.ACTION_SHARE
                putExtra(IncomingFileActivity.EXTRA_TRANSFER_ID, item.transferId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val discardPi = PendingIntent.getBroadcast(
            context, reqBase + 3,
            Intent(context, IncomingFileActionReceiver::class.java).apply {
                action = IncomingFileActionReceiver.ACTION_DISCARD
                putExtra(IncomingFileActivity.EXTRA_TRANSFER_ID, item.transferId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_INCOMING_FILES)
            .setSmallIcon(R.drawable.ic_stat_brokenphone)
            .setContentTitle("From ${item.senderName} · ${item.fileName}")
            .setContentText("${formatBytes(item.fileSize)} · Waiting cleanly (not in Downloads)")
            .setContentIntent(openSheetPi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(0, "Save Default", defaultPi)
            .addAction(0, "Choose Folder", openSheetPi)
            .addAction(0, "Share", sharePi)
            .addAction(0, "Discard", discardPi)
            .build()

        nm.notify(notifIdFor(item.transferId), notif)
    }

    private fun cancelNotification(transferId: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(notifIdFor(transferId))
    }

    private fun notifIdFor(transferId: String): Int = NOTIF_BASE_ID + (transferId.hashCode() and 0x3FFF)

    private fun ensureNotificationChannel() {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_INCOMING_FILES, "Incoming Files from PC", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Minimalist save & share prompts for files sent from your Windows PC"
        }
        nm.createNotificationChannel(ch)
    }

    private fun addPendingItem(item: PendingIncomingFile) {
        val cur = _pendingInbox.value.toMutableList()
        cur.removeAll { it.transferId == item.transferId }
        cur.add(0, item)
        _pendingInbox.value = cur
        savePendingManifest()
    }

    private fun removePendingItem(transferId: String) {
        _pendingInbox.value = _pendingInbox.value.filterNot { it.transferId == transferId }
        savePendingManifest()
    }

    private fun removePendingAndDeleteStaged(transferId: String) {
        val item = getPendingById(transferId)
        removePendingItem(transferId)
        incomingOverlay.dismissIfShowing(transferId)
        if (item != null) {
            runCatching { File(item.stagedPath).parentFile?.deleteRecursively() }
        }
    }

    private fun savePendingManifest() {
        try {
            val arr = JSONArray()
            for (p in _pendingInbox.value) {
                arr.put(
                    JSONObject()
                        .put("transferId", p.transferId)
                        .put("batchId", p.batchId)
                        .put("fileName", p.fileName)
                        .put("mimeType", p.mimeType)
                        .put("fileSize", p.fileSize)
                        .put("stagedPath", p.stagedPath)
                        .put("receivedAtMs", p.receivedAtMs)
                        .put("senderDeviceId", p.senderDeviceId)
                        .put("senderName", p.senderName)
                )
            }
            manifestFile.writeText(arr.toString())
        } catch (_: Throwable) {}
    }

    private fun loadPendingManifest() {
        try {
            if (!manifestFile.exists()) return
            val arr = JSONArray(manifestFile.readText())
            val list = mutableListOf<PendingIncomingFile>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val path = o.optString("stagedPath", "")
                if (path.isNotBlank() && File(path).exists()) {
                    list.add(
                        PendingIncomingFile(
                            transferId = o.optString("transferId"),
                            batchId = o.optString("batchId"),
                            fileName = o.optString("fileName"),
                            mimeType = o.optString("mimeType", "application/octet-stream"),
                            fileSize = o.optLong("fileSize", 0L),
                            stagedPath = path,
                            receivedAtMs = o.optLong("receivedAtMs", System.currentTimeMillis()),
                            senderDeviceId = o.optString("senderDeviceId", "PC").ifBlank { "PC" },
                            senderName = o.optString("senderName", "PC").ifBlank { "PC" }
                        )
                    )
                }
            }
            _pendingInbox.value = list
        } catch (_: Throwable) {}
    }

    private fun updateActive(info: ActiveTransferInfo) {
        activeMap[info.transferId] = info
        _activeTransfers.value = activeMap.values.toList()
    }

    private fun removeActive(transferId: String) {
        activeMap.remove(transferId)
        _activeTransfers.value = activeMap.values.toList()
    }

    private fun pruneStaleIncomingSessions() {
        val cutoff = System.currentTimeMillis() - 5 * 60_000L
        for ((tid, sess) in inFlight.entries.toList()) {
            if (sess.lastActivityMs < cutoff && inFlight.remove(tid, sess)) {
                runCatching { synchronized(sess) { sess.raf.close() } }
                runCatching { sess.stagedFile.parentFile?.deleteRecursively() }
                removeActive(tid)
            }
        }
    }

    private fun sendAbortBestEffort(transferId: String, batchId: String, reason: String, targetId: String = "PC") {
        try {
            val comp = JSONObject()
                .put("transferId", transferId)
                .put("batchId", batchId)
                .put("ok", false)
                .put("error", reason)
            if (targetId == "PC") {
                transport.sendFilePacket(BmicPacket.createJson(ProtocolConstants.TYPE_FILE_COMPLETE, comp, transport.nextSequence()))
            } else {
                peerMesh.sendToPeer(targetId, BmicPacket.createJson(ProtocolConstants.TYPE_FILE_COMPLETE, comp, peerMesh.nextSequence()))
            }
        } catch (_: Throwable) {}
    }

    private fun sendAck(transferId: String, status: String, detail: String, targetId: String = "PC") {
        val j = JSONObject()
            .put("transferId", transferId)
            .put("status", status)
            .put("detail", detail)
        if (targetId == "PC") {
            transport.sendFilePacket(BmicPacket.createJson(ProtocolConstants.TYPE_FILE_ACK, j, transport.nextSequence()))
        } else {
            peerMesh.sendToPeer(targetId, BmicPacket.createJson(ProtocolConstants.TYPE_FILE_ACK, j, peerMesh.nextSequence()))
        }
    }

    private data class UriMeta(val name: String, val mime: String, val size: Long)

    private fun resolveUriMetadata(uri: Uri): UriMeta {
        var name = "file"
        var size = 0L
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        } catch (_: Throwable) {}
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        return UriMeta(sanitizeFileName(name), mime, size)
    }

    private fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(64 * 1024)
            var n: Int
            while (fis.read(buf).also { n = it } > 0) md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').ifBlank { "file" }
        return base.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
    }

    private fun getUniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        for (i in 1..9999) {
            f = File(dir, "$stem ($i)$ext")
            if (!f.exists()) return f
        }
        return File(dir, "${stem}_${System.currentTimeMillis()}$ext")
    }

    private fun formatBytes(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> String.format("%.1f KB", b / 1024.0)
        else -> String.format("%.2f MB", b / (1024.0 * 1024.0))
    }
}
