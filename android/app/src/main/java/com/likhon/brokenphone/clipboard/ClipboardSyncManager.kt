package com.likhon.brokenphone.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.FileProvider
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.protocol.BinaryChunkCodec
import com.likhon.brokenphone.protocol.BmicPacket
import com.likhon.brokenphone.protocol.ProtocolConstants
import com.likhon.brokenphone.transport.TransportKind
import com.likhon.brokenphone.transport.TransportManager
import com.likhon.brokenphone.util.ToastHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class SyncedClipItem(
    val clipId: String,
    val kind: String, // TEXT | LINK | IMAGE
    val direction: String, // "Phone → PC" | "PC → Phone"
    val preview: String,
    val fullText: String? = null,
    val cachedImagePath: String? = null,
    val byteSize: Int = 0,
    val timestampMs: Long = System.currentTimeMillis()
)

class ClipboardSyncManager(
    private val context: Context,
    private val prefs: PrefsManager,
    private val transport: TransportManager
) {
    private data class ImageAssembly(
        val clipId: String,
        val sha256: String,
        val mimeType: String,
        val byteLength: Int,
        val chunks: Array<ByteArray?>,
        var receivedCount: Int = 0,
        val createdMs: Long = System.currentTimeMillis()
    )

    private data class PendingOutboundText(
        val text: String,
        val hash: String,
        val isSensitive: Boolean,
        val createdMs: Long = System.currentTimeMillis()
    )

    companion object {
        const val FILE_PROVIDER_AUTHORITY = "com.likhon.brokenphone.fileprovider"
        private const val MAX_CLIP_CACHE_FILES = 8
        private const val MAX_DEDUP_CLIP_IDS = 64
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    // Separate text and image executors so a large screenshot decode/upload NEVER stalls instant text sync!
    private val textExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "BrokenPhone-ClipTextIO").apply { isDaemon = true }
    }
    private val imageExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "BrokenPhone-ClipImgIO").apply { isDaemon = true }
    }
    private val clipManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val clipCacheDir = File(context.cacheDir, "clip_cache").apply { mkdirs() }
    private val inFlightImages = ConcurrentHashMap<String, ImageAssembly>()
    private val guardLock = Any()
    private val recentIncomingClipIds = ArrayDeque<String>()
    private val recentIncomingClipIdSet = HashSet<String>()

    @Volatile private var listening = false
    @Volatile private var suppressLocalUntilMs = 0L
    @Volatile private var lastRemoteHash = ""
    @Volatile private var lastRemoteHashMs = 0L
    @Volatile private var lastSentHash = ""
    @Volatile private var lastSentHashMs = 0L
    @Volatile private var pendingOutbound: PendingOutboundText? = null

    private val _history = MutableStateFlow<List<SyncedClipItem>>(emptyList())
    val history: StateFlow<List<SyncedClipItem>> = _history

    private val listener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!prefs.masterEnabled || !prefs.clipboardEnabled) return@OnPrimaryClipChangedListener
        val now = System.currentTimeMillis()
        if (now < suppressLocalUntilMs) return@OnPrimaryClipChangedListener
        textExecutor.execute { readAndPushLocalClipboard(force = false, allowRetry = true) }
    }

    fun start() {
        if (listening) return
        listening = true
        mainHandler.post {
            try {
                clipManager.addPrimaryClipChangedListener(listener)
            } catch (t: Throwable) {
                Log.w("BrokenPhone", "Failed to register clipboard listener: ${t.message}")
            }
        }
    }

    fun stop() {
        if (!listening) return
        listening = false
        mainHandler.post {
            try {
                clipManager.removePrimaryClipChangedListener(listener)
            } catch (_: Throwable) {}
        }
    }

    fun clearHistory() {
        _history.value = emptyList()
    }

    fun recopyHistoryItem(item: SyncedClipItem) {
        mainHandler.post {
            suppressLocalUntilMs = System.currentTimeMillis() + 1200L
            try {
                if (item.kind == "IMAGE" && !item.cachedImagePath.isNullOrBlank()) {
                    val f = File(item.cachedImagePath)
                    if (f.exists()) {
                        val uri = FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, f)
                        clipManager.setPrimaryClip(ClipData.newUri(context.contentResolver, "BrokenPhone Image", uri))
                    }
                } else if (!item.fullText.isNullOrEmpty()) {
                    clipManager.setPrimaryClip(ClipData.newPlainText("BrokenPhone", item.fullText))
                }
            } catch (_: Throwable) {}
        }
    }

    /** Manually syncs the current Android clipboard (useful on non-root devices as a 1-tap button). */
    fun pushCurrentClipboardNow() {
        textExecutor.execute { readAndPushLocalClipboard(force = true, allowRetry = false) }
    }

    /** Flushes a short-lived pending text clip if one was copied during a brief reconnect window. */
    fun flushPendingIfAny() {
        val pending = pendingOutbound ?: return
        if (System.currentTimeMillis() - pending.createdMs > 8_000L) {
            pendingOutbound = null
            return
        }
        if (!prefs.masterEnabled || !prefs.clipboardEnabled || !transport.isConnected) return
        textExecutor.execute {
            val cur = pendingOutbound ?: return@execute
            if (System.currentTimeMillis() - cur.createdMs > 8_000L) {
                pendingOutbound = null
                return@execute
            }
            if (dispatchLocalText(cur.text, cur.hash, cur.isSensitive)) {
                if (pendingOutbound === cur) pendingOutbound = null
            }
        }
    }

    private fun readAndPushLocalClipboard(force: Boolean = false, allowRetry: Boolean = false) {
        if (!prefs.masterEnabled || !prefs.clipboardEnabled) return
        try {
            val clip = clipManager.primaryClip
            if (clip == null || clip.itemCount <= 0) {
                if (allowRetry) {
                    mainHandler.postDelayed({
                        textExecutor.execute { readAndPushLocalClipboard(force = force, allowRetry = false) }
                    }, 120L)
                }
                return
            }

            val desc = clip.description
            val isSensitive = isClipSensitive(desc)
            if (isSensitive && prefs.clipIgnoreSensitive) return

            val item = clip.getItemAt(0)

            // 1) Check image URI first (e.g., copied screenshot or photo) — offload heavy image work to imageExecutor
            val uri = item.uri
            if (uri != null && prefs.clipSyncImages) {
                val mime = context.contentResolver.getType(uri)
                    ?: (0 until desc.mimeTypeCount).map { desc.getMimeType(it) }.firstOrNull { it.startsWith("image/") }
                    ?: ""
                if (mime.startsWith("image/")) {
                    if (transport.isConnected) {
                        imageExecutor.execute { sendImageUri(uri, mime, isSensitive, force) }
                    }
                    return
                }
            }

            // 2) Plain Text / URL
            val text = item.coerceToText(context)?.toString()
            if (text.isNullOrEmpty()) {
                if (allowRetry) {
                    mainHandler.postDelayed({
                        textExecutor.execute { readAndPushLocalClipboard(force = force, allowRetry = false) }
                    }, 120L)
                }
                return
            }
            val bounded = if (text.length > 512 * 1024) text.substring(0, 512 * 1024) else text
            val hash = sha256Hex(bounded.toByteArray(Charsets.UTF_8))
            if (!force && isSuppressedEcho(hash)) return

            if (!transport.isConnected) {
                pendingOutbound = PendingOutboundText(bounded, hash, isSensitive)
                return
            }

            if (dispatchLocalText(bounded, hash, isSensitive)) {
                pendingOutbound = null
            } else {
                pendingOutbound = PendingOutboundText(bounded, hash, isSensitive)
            }
        } catch (t: Throwable) {
            Log.d("BrokenPhone", "Clipboard read skipped: ${t.message}")
        }
    }

    private fun dispatchLocalText(bounded: String, hash: String, isSensitive: Boolean): Boolean {
        synchronized(guardLock) {
            lastSentHash = hash
            lastSentHashMs = System.currentTimeMillis()
        }

        val clipId = UUID.randomUUID().toString().replace("-", "").take(12)
        val json = JSONObject()
            .put("clipId", clipId)
            .put("sha256", hash)
            .put("originDeviceId", prefs.deviceId)
            .put("text", bounded)
            .put("isSensitive", isSensitive)
            .put("timestampUtcMs", System.currentTimeMillis())

        val pkt = BmicPacket.createJson(ProtocolConstants.TYPE_CLIP_TEXT, json, transport.nextSequence())
        if (transport.sendClipboardTextPacket(pkt)) {
            val isLink = looksLikeUrl(bounded)
            pushHistory(
                SyncedClipItem(
                    clipId = clipId,
                    kind = if (isLink) "LINK" else "TEXT",
                    direction = "Phone → PC",
                    preview = makePreview(bounded),
                    fullText = bounded,
                    byteSize = bounded.toByteArray(Charsets.UTF_8).size
                )
            )
            ToastHelper.showSyncToast(
                context,
                prefs,
                if (isLink) "Link synced to PC ✓" else "Clipboard synced to PC ✓"
            )
            return true
        }
        return false
    }

    private fun sendImageUri(uri: android.net.Uri, mime: String, isSensitive: Boolean, force: Boolean) {
        try {
            val maxBytes = prefs.clipMaxImageMb * 1024 * 1024
            var bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return
            if (bytes.isEmpty()) return

            var finalMime = mime
            val isBt = transport.currentTransport == TransportKind.BLUETOOTH
            if ((isBt && prefs.clipCompressOnBluetooth && bytes.size > 600 * 1024) || bytes.size > maxBytes) {
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, if (isBt) 78 else 88, out)
                bmp.recycle()
                bytes = out.toByteArray()
                finalMime = "image/jpeg"
            }
            if (bytes.size > maxBytes) return

            val hash = sha256Hex(bytes)
            if (!force && isSuppressedEcho(hash)) return

            synchronized(guardLock) {
                lastSentHash = hash
                lastSentHashMs = System.currentTimeMillis()
            }

            val chunkSize = if (isBt) 16 * 1024 else 48 * 1024
            val totalChunks = ((bytes.size + chunkSize - 1) / chunkSize).coerceAtLeast(1)
            val clipId = UUID.randomUUID().toString().replace("-", "").take(12)

            val meta = JSONObject()
                .put("clipId", clipId)
                .put("sha256", hash)
                .put("originDeviceId", prefs.deviceId)
                .put("mimeType", finalMime)
                .put("byteLength", bytes.size)
                .put("totalChunks", totalChunks)
                .put("isSensitive", isSensitive)
                .put("timestampUtcMs", System.currentTimeMillis())

            if (!transport.ensureDataLaneReady()) {
                return
            }

            if (!transport.sendReliablePacket(BmicPacket.createJson(ProtocolConstants.TYPE_CLIP_IMAGE_META, meta, transport.nextSequence()))) {
                return
            }

            for (i in 0 until totalChunks) {
                val off = i * chunkSize
                val len = minOf(chunkSize, bytes.size - off)
                val slice = bytes.copyOfRange(off, off + len)
                val encoded = BinaryChunkCodec.encodeClipImageChunk(clipId, i, slice, len)
                val chunkPkt = BmicPacket(
                    type = ProtocolConstants.TYPE_CLIP_IMAGE_CHUNK,
                    seq = transport.nextSequence(),
                    payload = encoded
                )
                if (!transport.sendReliablePacket(chunkPkt)) return
            }

            val cached = writeRollingClipCache(clipId, bytes, finalMime)
            pushHistory(
                SyncedClipItem(
                    clipId = clipId,
                    kind = "IMAGE",
                    direction = "Phone → PC",
                    preview = "Image (${formatBytes(bytes.size.toLong())})",
                    cachedImagePath = cached?.absolutePath,
                    byteSize = bytes.size
                )
            )
            ToastHelper.showSyncToast(context, prefs, "Image synced to PC ✓")
        } catch (t: Throwable) {
            Log.d("BrokenPhone", "Clipboard image send failed: ${t.message}")
        }
    }

    fun handleIncomingPacket(pkt: BmicPacket) {
        if (!prefs.masterEnabled || !prefs.clipboardEnabled) return

        when (pkt.type) {
            ProtocolConstants.TYPE_CLIP_TEXT -> {
                val j = pkt.payloadAsJson() ?: return
                val text = j.optString("text", "")
                if (text.isEmpty()) return
                if (j.optBoolean("isSensitive", false) && prefs.clipIgnoreSensitive) return

                val hash = j.optString("sha256", "").ifBlank { sha256Hex(text.toByteArray(Charsets.UTF_8)) }
                val rawClipId = j.optString("clipId", "")
                val clipId = rawClipId.ifBlank { UUID.randomUUID().toString().take(12) }

                val now = System.currentTimeMillis()
                synchronized(guardLock) {
                    // Idempotent dedup for dual-lane (UDP fast-path + TCP reliable) delivery from PC
                    if (rawClipId.isNotBlank() && recentIncomingClipIdSet.contains(rawClipId)) return
                    if (lastRemoteHash.equals(hash, ignoreCase = true) && (now - lastRemoteHashMs) < 2500L) {
                        if (rawClipId.isNotBlank()) rememberIncomingClipIdLocked(rawClipId)
                        return
                    }
                    if (rawClipId.isNotBlank()) rememberIncomingClipIdLocked(rawClipId)
                    lastRemoteHash = hash
                    lastRemoteHashMs = now
                }
                // Short 150ms binder-echo guard; exact SHA-256 isSuppressedEcho() handles 3s loop prevention
                // so copying DIFFERENT text on the phone 300ms after a PC copy syncs immediately!
                suppressLocalUntilMs = now + 150L

                mainHandler.post {
                    try {
                        clipManager.setPrimaryClip(ClipData.newPlainText("BrokenPhone", text))
                    } catch (t: Throwable) {
                        Log.w("BrokenPhone", "Failed setting remote clipboard text: ${t.message}")
                    }
                }

                val isLink = looksLikeUrl(text)
                pushHistory(
                    SyncedClipItem(
                        clipId = clipId,
                        kind = if (isLink) "LINK" else "TEXT",
                        direction = "PC → Phone",
                        preview = makePreview(text),
                        fullText = text,
                        byteSize = text.toByteArray(Charsets.UTF_8).size
                    )
                )
                ToastHelper.showSyncToast(
                    context,
                    prefs,
                    if (isLink) "Link synced from PC ✓" else "Clipboard synced from PC ✓"
                )
            }

            ProtocolConstants.TYPE_CLIP_IMAGE_META -> {
                if (!prefs.clipSyncImages) return
                val j = pkt.payloadAsJson() ?: return
                val clipId = j.optString("clipId", "")
                val totalChunks = j.optInt("totalChunks", 0)
                val byteLen = j.optInt("byteLength", 0)
                val maxBytes = prefs.clipMaxImageMb * 1024 * 1024
                if (clipId.isBlank() || totalChunks <= 0 || totalChunks > 4096 || byteLen <= 0 || byteLen > maxBytes) return
                if (j.optBoolean("isSensitive", false) && prefs.clipIgnoreSensitive) return

                pruneStaleAssemblies()
                inFlightImages[clipId] = ImageAssembly(
                    clipId = clipId,
                    sha256 = j.optString("sha256", ""),
                    mimeType = j.optString("mimeType", "image/png"),
                    byteLength = byteLen,
                    chunks = arrayOfNulls(totalChunks)
                )
            }

            ProtocolConstants.TYPE_CLIP_IMAGE_CHUNK -> {
                if (!prefs.clipSyncImages) return
                val decoded = BinaryChunkCodec.decodeClipImageChunk(pkt.payload) ?: return
                val asm = inFlightImages[decoded.clipId] ?: return
                if (decoded.chunkIndex < 0 || decoded.chunkIndex >= asm.chunks.size) return

                var complete = false
                synchronized(asm) {
                    if (asm.chunks[decoded.chunkIndex] == null) {
                        asm.chunks[decoded.chunkIndex] = decoded.data
                        asm.receivedCount++
                    }
                    complete = asm.receivedCount >= asm.chunks.size
                }

                if (complete) {
                    val done = inFlightImages.remove(decoded.clipId) ?: return
                    val out = ByteArrayOutputStream(done.byteLength)
                    for (c in done.chunks) {
                        if (c != null) out.write(c)
                    }
                    val fullBytes = out.toByteArray()
                    val actualHash = sha256Hex(fullBytes)
                    if (done.sha256.isNotBlank() && !done.sha256.equals(actualHash, ignoreCase = true)) return

                    synchronized(guardLock) {
                        lastRemoteHash = actualHash
                        lastRemoteHashMs = System.currentTimeMillis()
                    }
                    suppressLocalUntilMs = System.currentTimeMillis() + 250L

                    val cachedFile = writeRollingClipCache(done.clipId, fullBytes, done.mimeType) ?: return
                    mainHandler.post {
                        try {
                            val uri = FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, cachedFile)
                            clipManager.setPrimaryClip(ClipData.newUri(context.contentResolver, "BrokenPhone Image", uri))
                        } catch (t: Throwable) {
                            Log.w("BrokenPhone", "Failed setting remote clipboard image: ${t.message}")
                        }
                    }

                    pushHistory(
                        SyncedClipItem(
                            clipId = done.clipId,
                            kind = "IMAGE",
                            direction = "PC → Phone",
                            preview = "Image (${formatBytes(fullBytes.size.toLong())})",
                            cachedImagePath = cachedFile.absolutePath,
                            byteSize = fullBytes.size
                        )
                    )
                    ToastHelper.showSyncToast(context, prefs, "Image synced from PC ✓")
                }
            }
        }
    }

    private fun writeRollingClipCache(clipId: String, bytes: ByteArray, mime: String): File? {
        return try {
            clipCacheDir.mkdirs()
            val ext = when {
                mime.contains("jpeg", ignoreCase = true) || mime.contains("jpg", ignoreCase = true) -> "jpg"
                mime.contains("webp", ignoreCase = true) -> "webp"
                else -> "png"
            }
            val file = File(clipCacheDir, "clip_${clipId}.$ext")
            file.writeBytes(bytes)
            // Keep rolling cache tiny (max 8 images) — zero gallery/Downloads clutter!
            val all = clipCacheDir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
            if (all.size > MAX_CLIP_CACHE_FILES) {
                all.drop(MAX_CLIP_CACHE_FILES).forEach { runCatching { it.delete() } }
            }
            file
        } catch (_: Throwable) {
            null
        }
    }

    private fun rememberIncomingClipIdLocked(clipId: String) {
        if (recentIncomingClipIdSet.add(clipId)) {
            recentIncomingClipIds.addLast(clipId)
            while (recentIncomingClipIds.size > MAX_DEDUP_CLIP_IDS) {
                val oldest = recentIncomingClipIds.removeFirst()
                recentIncomingClipIdSet.remove(oldest)
            }
        }
    }

    private fun isSuppressedEcho(sha256: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(guardLock) {
            if (lastRemoteHash.equals(sha256, ignoreCase = true) && (now - lastRemoteHashMs) < 3000L) return true
            if (lastSentHash.equals(sha256, ignoreCase = true) && (now - lastSentHashMs) < 1200L) return true
            return false
        }
    }

    private fun isClipSensitive(desc: ClipDescription?): Boolean {
        if (desc == null) return false
        val extras = desc.extras ?: return false
        return if (Build.VERSION.SDK_INT >= 33) {
            extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false)
        } else {
            extras.getBoolean("android.content.extra.IS_SENSITIVE", false)
        }
    }

    private fun pushHistory(item: SyncedClipItem) {
        val cur = _history.value.toMutableList()
        cur.add(0, item)
        if (cur.size > 20) cur.subList(20, cur.size).clear()
        _history.value = cur
    }

    private fun pruneStaleAssemblies() {
        val cutoff = System.currentTimeMillis() - 45_000L
        inFlightImages.entries.removeIf { it.value.createdMs < cutoff }
    }

    private fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun looksLikeUrl(s: String): Boolean {
        val t = s.trim()
        return t.startsWith("http://", ignoreCase = true) ||
            t.startsWith("https://", ignoreCase = true) ||
            t.startsWith("www.", ignoreCase = true)
    }

    private fun makePreview(s: String): String {
        val clean = s.replace('\r', ' ').replace('\n', ' ').trim()
        return if (clean.length <= 80) clean else clean.take(77) + "..."
    }

    private fun formatBytes(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> String.format("%.1f KB", b / 1024.0)
        else -> String.format("%.2f MB", b / (1024.0 * 1024.0))
    }
}
