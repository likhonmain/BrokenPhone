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
import android.os.PersistableBundle
import android.util.Log
import androidx.core.content.FileProvider
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.protocol.BinaryChunkCodec
import com.likhon.brokenphone.protocol.BmicPacket
import com.likhon.brokenphone.protocol.ProtocolConstants
import com.likhon.brokenphone.transport.PeerMeshManager
import com.likhon.brokenphone.transport.TransportKind
import com.likhon.brokenphone.transport.TransportManager
import com.likhon.brokenphone.util.ToastHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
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
    val direction: String, // e.g. "This Device → Mesh", "OnePlus 15 → This Device"
    val preview: String,
    val fullText: String? = null,
    val cachedImagePath: String? = null,
    val byteSize: Int = 0,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * 5-Layer Loop-Proof Multi-Device Clipboard Engine for Android:
 * 1) Android ClipDescription PersistableBundle origin tag ("com.likhon.brokenphone.CLIP_ID") on every
 *    remote write -> kills OS write-echo triggers immediately regardless of callback latency!
 * 2) Origin reflection kill (originDeviceId == self -> immediate drop)
 * 3) Cycle kill (self in seenBy[] -> immediate drop)
 * 4) 10-minute / 512-entry seen clipId LRU ledger (absorbs UDP+TCP dual-lane & triangle mesh duplicates!)
 * 5) Canonical CRLF-normalized SHA-256 content ledger (15s remote / 2s local debounce)
 *
 * Directional permissions:
 * - prefs.sendClipboard gates local reads & outbound pushes
 * - prefs.recvClipboard gates applying incoming clips to Android's system clipboard
 * - Bounded mesh relay (hopCount < MaxRelayHops) bridges PC <-> Phone <-> Tab seamlessly with ZERO loops!
 */
class ClipboardSyncManager(
    private val context: Context,
    private val prefs: PrefsManager,
    private val transport: TransportManager,
    private val peerMesh: PeerMeshManager
) {
    private data class ImageAssembly(
        val senderDeviceId: String,
        val senderLabel: String,
        val clipId: String,
        val sha256: String,
        val originDeviceId: String,
        val originDeviceName: String,
        val mimeType: String,
        val byteLength: Int,
        val isSensitive: Boolean,
        val hopCount: Int,
        val seenBy: List<String>,
        val chunks: Array<ByteArray?>,
        var receivedCount: Int = 0,
        val createdMs: Long = System.currentTimeMillis()
    )

    private data class PendingOutboundText(
        val text: String,
        val rawHash: String,
        val canonicalHash: String,
        val isSensitive: Boolean,
        val createdMs: Long = System.currentTimeMillis()
    )

    companion object {
        const val FILE_PROVIDER_AUTHORITY = "com.likhon.brokenphone.fileprovider"
        private const val EXTRA_BP_CLIP_ID = "com.likhon.brokenphone.CLIP_ID"
        private const val EXTRA_BP_ORIGIN_ID = "com.likhon.brokenphone.ORIGIN_ID"
        private const val MAX_CLIP_CACHE_FILES = 8
        private const val MAX_DEDUP_CLIP_IDS = 512
        private const val CLIP_ID_TTL_MS = 10 * 60 * 1000L
        private const val REMOTE_HASH_SUPPRESS_MS = 15_000L
        private const val LOCAL_HASH_SUPPRESS_MS = 2_000L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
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
    private val seenClipOrder = ArrayDeque<String>()
    private val seenClipIds = HashMap<String, Long>()
    private val recentRemoteHashes = HashMap<String, Long>()
    private val recentSentHashes = HashMap<String, Long>()

    @Volatile private var listening = false
    @Volatile private var suppressLocalUntilMs = 0L
    @Volatile private var pendingOutbound: PendingOutboundText? = null

    private val _history = MutableStateFlow<List<SyncedClipItem>>(emptyList())
    val history: StateFlow<List<SyncedClipItem>> = _history

    private val listener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!prefs.masterEnabled || !prefs.sendClipboard) return@OnPrimaryClipChangedListener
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
            suppressLocalUntilMs = System.currentTimeMillis() + 600L
            try {
                val clip = if (item.kind == "IMAGE" && !item.cachedImagePath.isNullOrBlank()) {
                    val f = File(item.cachedImagePath)
                    if (f.exists()) {
                        val uri = FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, f)
                        ClipData.newUri(context.contentResolver, "BrokenPhone Image", uri)
                    } else null
                } else if (!item.fullText.isNullOrEmpty()) {
                    ClipData.newPlainText("BrokenPhone", item.fullText)
                } else null

                if (clip != null) {
                    tagClipAsBrokenPhoneOrigin(clip, item.clipId, prefs.deviceId)
                    clipManager.setPrimaryClip(clip)
                }
            } catch (_: Throwable) {}
        }
    }

    /** Manually syncs the current Android clipboard (1-tap button for non-root devices). */
    fun pushCurrentClipboardNow() {
        textExecutor.execute { readAndPushLocalClipboard(force = true, allowRetry = false) }
    }

    private fun hasAnyClipboardTarget(): Boolean {
        if (transport.isConnected && transport.pcAcceptsClipboard) return true
        return peerMesh.getConnectedPeerInfos().any { it.recvClipboard }
    }

    /** Flushes a short-lived pending text clip if one was copied during a brief reconnect window. */
    fun flushPendingIfAny() {
        val pending = pendingOutbound ?: return
        if (System.currentTimeMillis() - pending.createdMs > 8_000L) {
            pendingOutbound = null
            return
        }
        if (!prefs.masterEnabled || !prefs.sendClipboard || !hasAnyClipboardTarget()) return
        textExecutor.execute {
            val cur = pendingOutbound ?: return@execute
            if (System.currentTimeMillis() - cur.createdMs > 8_000L) {
                pendingOutbound = null
                return@execute
            }
            if (dispatchLocalText(cur.text, cur.rawHash, cur.canonicalHash, cur.isSensitive)) {
                if (pendingOutbound === cur) pendingOutbound = null
            }
        }
    }

    private fun readAndPushLocalClipboard(force: Boolean = false, allowRetry: Boolean = false) {
        if (!prefs.masterEnabled || !prefs.sendClipboard) return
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
            // Layer 1: Exact Android ClipDescription origin tag — NEVER re-originate a clip written by BrokenPhone!
            if (!force && !desc?.extras?.getString(EXTRA_BP_CLIP_ID).isNullOrBlank()) {
                return
            }

            val isSensitive = isClipSensitive(desc)
            if (isSensitive && prefs.clipIgnoreSensitive) return

            val item = clip.getItemAt(0)

            // 1) Image URI (copied screenshot / photo)
            val uri = item.uri
            if (uri != null && prefs.clipSyncImages) {
                val mime = context.contentResolver.getType(uri)
                    ?: (0 until desc.mimeTypeCount).map { desc.getMimeType(it) }.firstOrNull { it.startsWith("image/") }
                    ?: ""
                if (mime.startsWith("image/")) {
                    if (hasAnyClipboardTarget()) {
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
            val rawHash = sha256Hex(bounded.toByteArray(Charsets.UTF_8))
            val canonicalHash = canonicalTextSha256(bounded)
            if (!force && (isSuppressedEcho(rawHash) || isSuppressedEcho(canonicalHash))) return

            if (!hasAnyClipboardTarget()) {
                pendingOutbound = PendingOutboundText(bounded, rawHash, canonicalHash, isSensitive)
                return
            }

            if (dispatchLocalText(bounded, rawHash, canonicalHash, isSensitive)) {
                pendingOutbound = null
            } else {
                pendingOutbound = PendingOutboundText(bounded, rawHash, canonicalHash, isSensitive)
            }
        } catch (t: Throwable) {
            Log.d("BrokenPhone", "Clipboard read skipped: ${t.message}")
        }
    }

    private fun dispatchLocalText(bounded: String, rawHash: String, canonicalHash: String, isSensitive: Boolean): Boolean {
        val selfId = prefs.deviceId
        val clipId = "${selfId.take(6)}_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val now = System.currentTimeMillis()
        synchronized(guardLock) {
            recordClipIdLocked(clipId, now)
            recentSentHashes[rawHash] = now
            recentSentHashes[canonicalHash] = now
        }

        val json = JSONObject()
            .put("clipId", clipId)
            .put("sha256", rawHash)
            .put("canonicalSha256", canonicalHash)
            .put("originDeviceId", selfId)
            .put("originDeviceName", prefs.deviceName)
            .put("text", bounded)
            .put("isSensitive", isSensitive)
            .put("timestampUtcMs", now)
            .put("hopCount", 0)
            .put("seenBy", JSONArray().put(selfId))

        var sentPc = false
        if (transport.isConnected && transport.pcAcceptsClipboard) {
            val pktPc = BmicPacket.createJson(ProtocolConstants.TYPE_CLIP_TEXT, json, transport.nextSequence())
            sentPc = transport.sendClipboardTextPacket(pktPc)
        }
        val pktMesh = BmicPacket.createJson(ProtocolConstants.TYPE_CLIP_TEXT, json, peerMesh.nextSequence())
        val sentMesh = peerMesh.broadcastClipboard(pktMesh, excludeDeviceId = null, seenBy = setOf(selfId), originDeviceId = selfId)

        if (sentPc || sentMesh) {
            val targetLabel = when {
                sentPc && sentMesh -> "All Devices"
                sentPc -> transport.pcName.ifBlank { "PC" }
                else -> "Devices"
            }
            val isLink = looksLikeUrl(bounded)
            pushHistory(
                SyncedClipItem(
                    clipId = clipId,
                    kind = if (isLink) "LINK" else "TEXT",
                    direction = "Sent → $targetLabel",
                    preview = makePreview(bounded),
                    fullText = bounded,
                    byteSize = bounded.toByteArray(Charsets.UTF_8).size
                )
            )
            ToastHelper.showSyncToast(
                context,
                prefs,
                if (isLink) "Link synced to $targetLabel ✓" else "Clipboard synced to $targetLabel ✓"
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

            val selfId = prefs.deviceId
            val clipId = "${selfId.take(6)}_${UUID.randomUUID().toString().replace("-", "").take(10)}"
            val now = System.currentTimeMillis()
            synchronized(guardLock) {
                recordClipIdLocked(clipId, now)
                recentSentHashes[hash] = now
            }

            val sentAny = broadcastImageBytes(
                clipId = clipId,
                hash = hash,
                originDeviceId = selfId,
                originDeviceName = prefs.deviceName,
                bytes = bytes,
                mime = finalMime,
                isSensitive = isSensitive,
                hopCount = 0,
                seenBy = listOf(selfId),
                excludeDeviceId = null,
                sendToPc = true
            )

            if (sentAny) {
                val cached = writeRollingClipCache(clipId, bytes, finalMime)
                pushHistory(
                    SyncedClipItem(
                        clipId = clipId,
                        kind = "IMAGE",
                        direction = "Sent → Devices",
                        preview = "Image (${formatBytes(bytes.size.toLong())})",
                        cachedImagePath = cached?.absolutePath,
                        byteSize = bytes.size
                    )
                )
                ToastHelper.showSyncToast(context, prefs, "Image synced ✓")
            }
        } catch (t: Throwable) {
            Log.d("BrokenPhone", "Clipboard image send failed: ${t.message}")
        }
    }

    private fun broadcastImageBytes(
        clipId: String,
        hash: String,
        originDeviceId: String,
        originDeviceName: String,
        bytes: ByteArray,
        mime: String,
        isSensitive: Boolean,
        hopCount: Int,
        seenBy: List<String>,
        excludeDeviceId: String?,
        sendToPc: Boolean
    ): Boolean {
        val isBt = transport.currentTransport == TransportKind.BLUETOOTH
        val chunkSize = if (isBt) 16 * 1024 else 48 * 1024
        val totalChunks = ((bytes.size + chunkSize - 1) / chunkSize).coerceAtLeast(1)
        val seenArr = JSONArray().apply { seenBy.forEach { put(it) } }
        val seenSet = seenBy.toSet()

        val meta = JSONObject()
            .put("clipId", clipId)
            .put("sha256", hash)
            .put("originDeviceId", originDeviceId)
            .put("originDeviceName", originDeviceName)
            .put("mimeType", mime)
            .put("byteLength", bytes.size)
            .put("totalChunks", totalChunks)
            .put("isSensitive", isSensitive)
            .put("timestampUtcMs", System.currentTimeMillis())
            .put("hopCount", hopCount)
            .put("seenBy", seenArr)

        var sentPc = false
        val pcId = transport.pcId
        val pcEligible = sendToPc && transport.isConnected && transport.pcAcceptsClipboard &&
            (pcId.isBlank() || (pcId != originDeviceId && !seenSet.contains(pcId)))
        if (pcEligible && transport.ensureDataLaneReady()) {
            if (transport.sendReliablePacket(BmicPacket.createJson(ProtocolConstants.TYPE_CLIP_IMAGE_META, meta, transport.nextSequence()))) {
                sentPc = true
                for (i in 0 until totalChunks) {
                    val off = i * chunkSize
                    val len = minOf(chunkSize, bytes.size - off)
                    val slice = bytes.copyOfRange(off, off + len)
                    val encoded = BinaryChunkCodec.encodeClipImageChunk(clipId, i, slice, len)
                    if (!transport.sendReliablePacket(BmicPacket(ProtocolConstants.TYPE_CLIP_IMAGE_CHUNK, seq = transport.nextSequence(), payload = encoded))) {
                        sentPc = false
                        break
                    }
                }
            }
        }

        var sentMesh = false
        val metaPkt = BmicPacket.createJson(ProtocolConstants.TYPE_CLIP_IMAGE_META, meta, peerMesh.nextSequence())
        if (peerMesh.broadcastClipboard(metaPkt, excludeDeviceId = excludeDeviceId, seenBy = seenSet, originDeviceId = originDeviceId)) {
            sentMesh = true
            for (i in 0 until totalChunks) {
                val off = i * chunkSize
                val len = minOf(chunkSize, bytes.size - off)
                val slice = bytes.copyOfRange(off, off + len)
                val encoded = BinaryChunkCodec.encodeClipImageChunk(clipId, i, slice, len)
                val chunkPkt = BmicPacket(ProtocolConstants.TYPE_CLIP_IMAGE_CHUNK, seq = peerMesh.nextSequence(), payload = encoded)
                if (!peerMesh.broadcastClipboard(chunkPkt, excludeDeviceId = excludeDeviceId, seenBy = seenSet, originDeviceId = originDeviceId)) {
                    break
                }
            }
        }

        return sentPc || sentMesh
    }

    /** Handles an incoming clipboard packet from either PC (senderDeviceId == "PC") or an Android mesh peer. */
    fun handleIncomingPacket(
        pkt: BmicPacket,
        senderDeviceId: String = "PC",
        senderLabel: String = "PC"
    ) {
        if (!prefs.masterEnabled) return
        if (!prefs.recvClipboard && !prefs.sendClipboard) return

        val selfId = prefs.deviceId
        val fromPc = senderDeviceId == "PC" || (transport.pcId.isNotBlank() && senderDeviceId == transport.pcId)

        when (pkt.type) {
            ProtocolConstants.TYPE_CLIP_TEXT -> {
                val j = pkt.payloadAsJson() ?: return
                val text = j.optString("text", "")
                if (text.isEmpty()) return
                if (j.optBoolean("isSensitive", false) && prefs.clipIgnoreSensitive) return

                val originId = j.optString("originDeviceId", "").trim()
                val seenBy = parseSeenBy(j.optJSONArray("seenBy"))

                // Layer 2 & 3: Origin Reflection & Cycle Kill
                if (originId == selfId || seenBy.contains(selfId)) return

                val rawHash = j.optString("sha256", "").ifBlank { sha256Hex(text.toByteArray(Charsets.UTF_8)) }
                val canonicalHash = j.optString("canonicalSha256", "").ifBlank { canonicalTextSha256(text) }
                val rawClipId = j.optString("clipId", "").trim()
                val clipId = rawClipId.ifBlank { UUID.randomUUID().toString().replace("-", "").take(12) }

                val now = System.currentTimeMillis()
                synchronized(guardLock) {
                    pruneExpiredClipIdsLocked(now)
                    pruneHashCachesLocked(now)

                    // Layer 4: 10-minute seen clipId ledger (immune to dual-lane & triangle latency loops!)
                    if (rawClipId.isNotBlank() && seenClipIds.containsKey(rawClipId)) return

                    // Layer 5: Canonical content dedup for legacy packets lacking clipId
                    if (rawClipId.isBlank()) {
                        val prev = recentRemoteHashes[canonicalHash]
                        if (prev != null && (now - prev) < 2500L) return
                    }

                    recordClipIdLocked(clipId, now)
                    recentRemoteHashes[rawHash] = now
                    recentRemoteHashes[canonicalHash] = now
                }

                val originName = j.optString("originDeviceName", "").ifBlank { senderLabel.ifBlank { "Device" } }

                // Local Apply ONLY if THIS device has Receive Clipboard ON
                if (prefs.recvClipboard) {
                    suppressLocalUntilMs = now + 180L
                    mainHandler.post {
                        try {
                            val clip = ClipData.newPlainText("BrokenPhone", text)
                            tagClipAsBrokenPhoneOrigin(clip, clipId, originId.ifBlank { senderDeviceId })
                            clipManager.setPrimaryClip(clip)
                        } catch (t: Throwable) {
                            Log.w("BrokenPhone", "Failed setting remote clipboard text: ${t.message}")
                        }
                    }

                    val isLink = looksLikeUrl(text)
                    pushHistory(
                        SyncedClipItem(
                            clipId = clipId,
                            kind = if (isLink) "LINK" else "TEXT",
                            direction = "$originName → Here",
                            preview = makePreview(text),
                            fullText = text,
                            byteSize = text.toByteArray(Charsets.UTF_8).size
                        )
                    )
                    ToastHelper.showSyncToast(
                        context,
                        prefs,
                        if (isLink) "Link synced from $originName ✓" else "Clipboard synced from $originName ✓"
                    )
                }

                // Bounded Mesh Relay (hopCount < MaxRelayHops) so Tab <-> Phone <-> PC bridges seamlessly!
                val hopCount = j.optInt("hopCount", 0)
                if (hopCount < ProtocolConstants.MAX_RELAY_HOPS) {
                    val nextSeen = linkedSetOf<String>()
                    nextSeen.addAll(seenBy)
                    if (originId.isNotBlank()) nextSeen.add(originId)
                    if (!fromPc && senderDeviceId.isNotBlank()) nextSeen.add(senderDeviceId)
                    if (fromPc && transport.pcId.isNotBlank()) nextSeen.add(transport.pcId)
                    nextSeen.add(selfId)

                    val relayJson = JSONObject()
                        .put("clipId", clipId)
                        .put("sha256", rawHash)
                        .put("canonicalSha256", canonicalHash)
                        .put("originDeviceId", originId.ifBlank { senderDeviceId })
                        .put("originDeviceName", originName)
                        .put("text", text)
                        .put("isSensitive", j.optBoolean("isSensitive", false))
                        .put("timestampUtcMs", j.optLong("timestampUtcMs", now))
                        .put("hopCount", hopCount + 1)
                        .put("seenBy", JSONArray().apply { nextSeen.forEach { put(it) } })

                    textExecutor.execute {
                        if (!fromPc && transport.isConnected && transport.pcAcceptsClipboard) {
                            val pcId = transport.pcId
                            if (pcId.isBlank() || (!nextSeen.contains(pcId) && pcId != originId)) {
                                transport.sendClipboardTextPacket(
                                    BmicPacket.createJson(ProtocolConstants.TYPE_CLIP_TEXT, relayJson, transport.nextSequence())
                                )
                            }
                        }
                        peerMesh.broadcastClipboard(
                            BmicPacket.createJson(ProtocolConstants.TYPE_CLIP_TEXT, relayJson, peerMesh.nextSequence()),
                            excludeDeviceId = if (fromPc) null else senderDeviceId,
                            seenBy = nextSeen,
                            originDeviceId = originId.ifBlank { senderDeviceId }
                        )
                    }
                }
            }

            ProtocolConstants.TYPE_CLIP_IMAGE_META -> {
                if (!prefs.clipSyncImages) return
                val j = pkt.payloadAsJson() ?: return
                val clipId = j.optString("clipId", "").trim()
                val totalChunks = j.optInt("totalChunks", 0)
                val byteLen = j.optInt("byteLength", 0)
                val maxBytes = prefs.clipMaxImageMb * 1024 * 1024
                if (clipId.isBlank() || totalChunks <= 0 || totalChunks > 4096 || byteLen <= 0 || byteLen > maxBytes) return
                if (j.optBoolean("isSensitive", false) && prefs.clipIgnoreSensitive) return

                val originId = j.optString("originDeviceId", "").trim()
                val seenBy = parseSeenBy(j.optJSONArray("seenBy"))
                if (originId == selfId || seenBy.contains(selfId)) return
                synchronized(guardLock) {
                    pruneExpiredClipIdsLocked(System.currentTimeMillis())
                    if (seenClipIds.containsKey(clipId)) return
                }

                pruneStaleAssemblies()
                inFlightImages[clipId] = ImageAssembly(
                    senderDeviceId = senderDeviceId,
                    senderLabel = senderLabel,
                    clipId = clipId,
                    sha256 = j.optString("sha256", ""),
                    originDeviceId = originId.ifBlank { senderDeviceId },
                    originDeviceName = j.optString("originDeviceName", "").ifBlank { senderLabel },
                    mimeType = j.optString("mimeType", "image/png"),
                    byteLength = byteLen,
                    isSensitive = j.optBoolean("isSensitive", false),
                    hopCount = j.optInt("hopCount", 0),
                    seenBy = seenBy,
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

                    val now = System.currentTimeMillis()
                    synchronized(guardLock) {
                        pruneExpiredClipIdsLocked(now)
                        if (seenClipIds.containsKey(done.clipId)) return
                        recordClipIdLocked(done.clipId, now)
                        recentRemoteHashes[actualHash] = now
                    }

                    if (prefs.recvClipboard) {
                        suppressLocalUntilMs = now + 260L
                        val cachedFile = writeRollingClipCache(done.clipId, fullBytes, done.mimeType)
                        if (cachedFile != null) {
                            mainHandler.post {
                                try {
                                    val uri = FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, cachedFile)
                                    val clip = ClipData.newUri(context.contentResolver, "BrokenPhone Image", uri)
                                    tagClipAsBrokenPhoneOrigin(clip, done.clipId, done.originDeviceId)
                                    clipManager.setPrimaryClip(clip)
                                } catch (t: Throwable) {
                                    Log.w("BrokenPhone", "Failed setting remote clipboard image: ${t.message}")
                                }
                            }
                            pushHistory(
                                SyncedClipItem(
                                    clipId = done.clipId,
                                    kind = "IMAGE",
                                    direction = "${done.originDeviceName} → Here",
                                    preview = "Image (${formatBytes(fullBytes.size.toLong())})",
                                    cachedImagePath = cachedFile.absolutePath,
                                    byteSize = fullBytes.size
                                )
                            )
                            ToastHelper.showSyncToast(context, prefs, "Image synced from ${done.originDeviceName} ✓")
                        }
                    }

                    if (done.hopCount < ProtocolConstants.MAX_RELAY_HOPS) {
                        val doneFromPc = done.senderDeviceId == "PC" ||
                            (transport.pcId.isNotBlank() && done.senderDeviceId == transport.pcId)
                        val nextSeen = linkedSetOf<String>()
                        nextSeen.addAll(done.seenBy)
                        if (done.originDeviceId.isNotBlank()) nextSeen.add(done.originDeviceId)
                        if (!doneFromPc && done.senderDeviceId.isNotBlank()) nextSeen.add(done.senderDeviceId)
                        if (doneFromPc && transport.pcId.isNotBlank()) nextSeen.add(transport.pcId)
                        nextSeen.add(selfId)

                        imageExecutor.execute {
                            broadcastImageBytes(
                                clipId = done.clipId,
                                hash = actualHash,
                                originDeviceId = done.originDeviceId,
                                originDeviceName = done.originDeviceName,
                                bytes = fullBytes,
                                mime = done.mimeType,
                                isSensitive = done.isSensitive,
                                hopCount = done.hopCount + 1,
                                seenBy = nextSeen.toList(),
                                excludeDeviceId = if (doneFromPc) null else done.senderDeviceId,
                                sendToPc = !doneFromPc
                            )
                        }
                    }
                }
            }
        }
    }

    private fun tagClipAsBrokenPhoneOrigin(clip: ClipData, clipId: String, originId: String) {
        try {
            val extras = clip.description.extras ?: PersistableBundle()
            extras.putString(EXTRA_BP_CLIP_ID, clipId)
            extras.putString(EXTRA_BP_ORIGIN_ID, originId)
            clip.description.extras = extras
        } catch (_: Throwable) {}
    }

    private fun parseSeenBy(arr: JSONArray?): List<String> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val v = arr.optString(i, "").trim()
            if (v.isNotBlank()) out.add(v)
        }
        return out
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
            val all = clipCacheDir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
            if (all.size > MAX_CLIP_CACHE_FILES) {
                all.drop(MAX_CLIP_CACHE_FILES).forEach { runCatching { it.delete() } }
            }
            file
        } catch (_: Throwable) {
            null
        }
    }

    private fun recordClipIdLocked(clipId: String, nowMs: Long) {
        if (clipId.isBlank()) return
        if (!seenClipIds.containsKey(clipId)) {
            seenClipOrder.addLast(clipId)
        }
        seenClipIds[clipId] = nowMs
        while (seenClipOrder.size > MAX_DEDUP_CLIP_IDS) {
            val oldest = seenClipOrder.removeFirst()
            seenClipIds.remove(oldest)
        }
    }

    private fun pruneExpiredClipIdsLocked(nowMs: Long) {
        while (seenClipOrder.isNotEmpty()) {
            val head = seenClipOrder.first()
            val ts = seenClipIds[head]
            if (ts != null && (nowMs - ts) <= CLIP_ID_TTL_MS) break
            seenClipOrder.removeFirst()
            seenClipIds.remove(head)
        }
    }

    private fun pruneHashCachesLocked(nowMs: Long) {
        if (recentRemoteHashes.size > 32) {
            recentRemoteHashes.entries.removeIf { (nowMs - it.value) > REMOTE_HASH_SUPPRESS_MS }
        }
        if (recentSentHashes.size > 32) {
            recentSentHashes.entries.removeIf { (nowMs - it.value) > LOCAL_HASH_SUPPRESS_MS }
        }
    }

    private fun isSuppressedEcho(sha256: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(guardLock) {
            pruneHashCachesLocked(now)
            val remTs = recentRemoteHashes[sha256]
            if (remTs != null && (now - remTs) < REMOTE_HASH_SUPPRESS_MS) return true
            val sentTs = recentSentHashes[sha256]
            if (sentTs != null && (now - sentTs) < LOCAL_HASH_SUPPRESS_MS) return true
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

    private fun canonicalTextSha256(text: String): String {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        return sha256Hex(normalized.toByteArray(Charsets.UTF_8))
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
