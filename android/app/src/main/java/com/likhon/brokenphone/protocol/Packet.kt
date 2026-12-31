package com.likhon.brokenphone.protocol

import org.json.JSONObject
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

object ProtocolConstants {
    const val MAGIC0: Byte = 0x42 // 'B'
    const val MAGIC1: Byte = 0x50 // 'P'
    const val VERSION: Byte = 1
    const val HEADER_SIZE = 16
    const val MAX_PAYLOAD_SIZE = 4 * 1024 * 1024 // 4 MB frame limit for TCP reliable streams

    const val DEFAULT_DISCOVERY_PORT = 48819
    const val DEFAULT_UDP_PORT = 48820
    const val DEFAULT_TCP_PORT = 48821
    const val DEFAULT_WAKE_PORT = 48822
    const val DEFAULT_FILE_PORT = 48823
    const val DEFAULT_MESH_TCP_PORT = 48824
    const val DEFAULT_MESH_DISCOVERY_PORT = 48825
    const val HOTSPOT_IPC_PORT = 48898
    const val YIELD_IPC_PORT = 48899

    const val SAMPLE_RATE = 48000
    const val CHANNELS = 1
    const val FRAME_MS = 20
    const val FRAME_SAMPLES = SAMPLE_RATE * FRAME_MS / 1000 // 960

    const val BLE_COMPANY_ID = 0xFFFF
    const val DISCOVERY_MAGIC = "BPHN_DISCOVER_V1"
    const val MESH_DISCOVERY_MAGIC = "BPHN_MESH_V1"
    const val WAKE_MAGIC = "BPHN_WAKE"
    val RFCOMM_SERVICE_UUID: UUID = UUID.fromString("7b425048-4e00-4e45-5400-42524f4b454e")
    val MESH_RFCOMM_SERVICE_UUID: UUID = UUID.fromString("7b425048-4e00-4d45-5348-42524f4b454e")

    const val TYPE_HELLO: Byte = 1
    const val TYPE_HELLO_ACK: Byte = 2
    const val TYPE_AUDIO_OPUS: Byte = 3
    const val TYPE_AUDIO_PCM: Byte = 4
    const val TYPE_CMD_CAPTURE: Byte = 5
    const val TYPE_STATUS: Byte = 6
    const val TYPE_PING: Byte = 7
    const val TYPE_PONG: Byte = 8
    const val TYPE_GOODBYE: Byte = 9

    // BrokenPhone Ecosystem Extensions (v1)
    const val TYPE_FEATURE_SYNC: Byte = 10
    const val TYPE_APPEARANCE_SYNC: Byte = 11
    const val TYPE_CLIP_TEXT: Byte = 12
    const val TYPE_CLIP_IMAGE_META: Byte = 13
    const val TYPE_CLIP_IMAGE_CHUNK: Byte = 14
    const val TYPE_FILE_OFFER: Byte = 15
    const val TYPE_FILE_CHUNK: Byte = 16
    const val TYPE_FILE_COMPLETE: Byte = 17
    const val TYPE_FILE_ACK: Byte = 18
    const val TYPE_SETTINGS_SYNC: Byte = 19

    // BrokenPhone v3.0 Multi-Device Mesh, Directional Caps & Instant Hotspot
    const val TYPE_PEER_CAPS: Byte = 20
    const val TYPE_HOTSPOT_STATUS: Byte = 21
    const val TYPE_HOTSPOT_CMD: Byte = 22
    const val TYPE_MESH_DIRECTORY: Byte = 23

    const val MAX_RELAY_HOPS = 2

    const val FLAG_NONE = 0
    const val FLAG_FEC = 0x0001
    const val FLAG_MUTED = 0x0002
    const val FLAG_YIELDED = 0x0004
    const val FLAG_REMOTE = 0x0008
    const val FLAG_PC_WANT_CAPTURE = 0x0010
    const val FLAG_ROLE_ACTIVE = 0x0020
    const val FLAG_HAS_DATA_LANE = 0x0040
    const val FLAG_HAS_FILE_LANE = 0x0080
    const val FLAG_LANES_REPORTED = 0x0100

    // File Transfer Action Constants
    const val ACTION_FLOATING_CARD = "FLOATING_CARD"
    const val ACTION_SAVE_DEFAULT = "SAVE_DEFAULT"
    const val ACTION_SAVE_AS = "SAVE_AS"
    const val ACTION_COPY_CLIPBOARD = "COPY_CLIPBOARD"
    const val ACTION_OPEN_DIRECT = "OPEN_DIRECT"
    const val ACTION_PHONE_ASK = "PHONE_ASK"

    const val PERSIST_TEMP = "TEMP"
    const val PERSIST_PERMANENT = "PERMANENT"
}

object BinaryChunkCodec {
    fun encodeClipImageChunk(clipId: String, chunkIndex: Int, chunkBytes: ByteArray, length: Int = chunkBytes.size): ByteArray {
        val idBytes = clipId.toByteArray(Charsets.UTF_8)
        val bb = ByteBuffer.allocate(4 + idBytes.size + 4 + length).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(idBytes.size)
        bb.put(idBytes)
        bb.putInt(chunkIndex)
        bb.put(chunkBytes, 0, length)
        return bb.array()
    }

    data class DecodedClipChunk(val clipId: String, val chunkIndex: Int, val data: ByteArray)

    fun decodeClipImageChunk(payload: ByteArray): DecodedClipChunk? {
        if (payload.size < 8) return null
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val idLen = bb.int
        if (idLen <= 0 || idLen > 128 || payload.size < 8 + idLen) return null
        val idBytes = ByteArray(idLen)
        bb.get(idBytes)
        val chunkIdx = bb.int
        val dataLen = payload.size - (8 + idLen)
        val data = ByteArray(dataLen)
        if (dataLen > 0) bb.get(data)
        return DecodedClipChunk(String(idBytes, Charsets.UTF_8), chunkIdx, data)
    }

    fun encodeFileChunk(transferId: String, offset: Long, chunkBytes: ByteArray, length: Int = chunkBytes.size): ByteArray {
        val idBytes = transferId.toByteArray(Charsets.UTF_8)
        val bb = ByteBuffer.allocate(4 + idBytes.size + 8 + length).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(idBytes.size)
        bb.put(idBytes)
        bb.putLong(offset)
        bb.put(chunkBytes, 0, length)
        return bb.array()
    }

    data class DecodedFileChunk(val transferId: String, val offset: Long, val data: ByteArray)

    fun decodeFileChunk(payload: ByteArray): DecodedFileChunk? {
        if (payload.size < 12) return null
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val idLen = bb.int
        if (idLen <= 0 || idLen > 128 || payload.size < 12 + idLen) return null
        val idBytes = ByteArray(idLen)
        bb.get(idBytes)
        val offset = bb.long
        val dataLen = payload.size - (12 + idLen)
        val data = ByteArray(dataLen)
        if (dataLen > 0) bb.get(data)
        return DecodedFileChunk(String(idBytes, Charsets.UTF_8), offset, data)
    }
}

data class BmicPacket(
    val type: Byte,
    val flags: Int = 0,
    val seq: Int = 0,
    val timestampMs: Long = android.os.SystemClock.elapsedRealtime(),
    val payload: ByteArray = ByteArray(0)
) {
    fun serialize(): ByteArray {
        val len = payload.size
        require(len <= ProtocolConstants.MAX_PAYLOAD_SIZE) { "Payload exceeds max frame size" }
        val buf = ByteBuffer.allocate(ProtocolConstants.HEADER_SIZE + len).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(ProtocolConstants.MAGIC0)
        buf.put(ProtocolConstants.MAGIC1)
        buf.put(ProtocolConstants.VERSION)
        buf.put(type)
        buf.putShort((flags and 0xFFFF).toShort())
        buf.putShort((seq and 0xFFFF).toShort())
        buf.putInt((timestampMs and 0xFFFFFFFFL).toInt())
        buf.putInt(len)
        if (len > 0) buf.put(payload)
        return buf.array()
    }

    fun payloadAsJson(): JSONObject? = try {
        if (payload.isEmpty()) null else JSONObject(String(payload, Charsets.UTF_8))
    } catch (_: Throwable) {
        null
    }

    companion object {
        fun parse(data: ByteArray, length: Int = data.size): BmicPacket? {
            if (length < ProtocolConstants.HEADER_SIZE) return null
            if (data[0] != ProtocolConstants.MAGIC0 || data[1] != ProtocolConstants.MAGIC1) return null
            if (data[2] != ProtocolConstants.VERSION) return null

            val bb = ByteBuffer.wrap(data, 0, length).order(ByteOrder.LITTLE_ENDIAN)
            bb.position(3)
            val type = bb.get()
            val flags = bb.short.toInt() and 0xFFFF
            val seq = bb.short.toInt() and 0xFFFF
            val ts = bb.int.toLong() and 0xFFFFFFFFL
            val payLen = bb.int
            if (payLen < 0 || payLen > ProtocolConstants.MAX_PAYLOAD_SIZE) return null
            if (length < ProtocolConstants.HEADER_SIZE + payLen) return null

            val pay = if (payLen == 0) ByteArray(0) else data.copyOfRange(ProtocolConstants.HEADER_SIZE, ProtocolConstants.HEADER_SIZE + payLen)
            return BmicPacket(type, flags, seq, ts, pay)
        }

        fun readFromStream(input: InputStream): BmicPacket? {
            val header = ByteArray(ProtocolConstants.HEADER_SIZE)
            if (!readExact(input, header)) return null
            if (header[0] != ProtocolConstants.MAGIC0 || header[1] != ProtocolConstants.MAGIC1 || header[2] != ProtocolConstants.VERSION) {
                return null
            }
            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            bb.position(3)
            val type = bb.get()
            val flags = bb.short.toInt() and 0xFFFF
            val seq = bb.short.toInt() and 0xFFFF
            val ts = bb.int.toLong() and 0xFFFFFFFFL
            val payLen = bb.int
            if (payLen < 0 || payLen > ProtocolConstants.MAX_PAYLOAD_SIZE) return null

            val payload = if (payLen == 0) ByteArray(0) else ByteArray(payLen)
            if (payLen > 0 && !readExact(input, payload)) return null
            return BmicPacket(type, flags, seq, ts, payload)
        }

        private fun readExact(input: InputStream, buf: ByteArray): Boolean {
            var offset = 0
            while (offset < buf.size) {
                val n = input.read(buf, offset, buf.size - offset)
                if (n <= 0) return false
                offset += n
            }
            return true
        }

        fun createJson(type: Byte, json: JSONObject, seq: Int = 0, flags: Int = 0): BmicPacket =
            BmicPacket(type, flags, seq, android.os.SystemClock.elapsedRealtime(), json.toString().toByteArray(Charsets.UTF_8))

        fun createPing(highResUs: Long, seq: Int = 0): BmicPacket {
            val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(highResUs).array()
            return BmicPacket(ProtocolConstants.TYPE_PING, 0, seq, android.os.SystemClock.elapsedRealtime(), b)
        }

        fun createPong(pingPayload: ByteArray, seq: Int = 0): BmicPacket =
            BmicPacket(ProtocolConstants.TYPE_PONG, 0, seq, android.os.SystemClock.elapsedRealtime(), pingPayload)
    }
}
