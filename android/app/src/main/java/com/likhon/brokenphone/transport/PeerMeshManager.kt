package com.likhon.brokenphone.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock
import android.util.Log
import com.likhon.brokenphone.data.PairedMeshPeer
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.hotspot.HotspotStatusInfo
import com.likhon.brokenphone.protocol.BmicPacket
import com.likhon.brokenphone.protocol.ProtocolConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class MeshPeerInfo(
    val deviceId: String,
    val deviceName: String,
    val deviceType: String = "PHONE", // PHONE | TABLET | PC
    val transport: String = "LAN", // LAN | TAILSCALE | BT
    val sendMic: Boolean = true,
    val sendClipboard: Boolean = true,
    val recvClipboard: Boolean = true,
    val sendFiles: Boolean = true,
    val recvFiles: Boolean = true,
    val shareHotspot: Boolean = false,
    val recvHotspot: Boolean = false,
    val hotspotActive: Boolean = false,
    val batteryPct: Int = -1,
    val btMac: String = "",
    val connected: Boolean = true
)

/**
 * Symmetric Multi-Device Android Peer-to-Peer Mesh Engine (Phone <-> Tab <-> Phone2 <-> PC Hotspot):
 * 1) Runs a TCP Mesh Listener (:48824) + UDP LAN/Hotspot Peer Discovery (:48825)
 * 2) Runs a Passive Bluetooth Classic RFCOMM Server (MESH_RFCOMM_SERVICE_UUID) — zero idle polling,
 *    hardware wakes sleeping OnePlus 15 from Deep Doze when Galaxy Tab or Windows PC dials!
 * 3) Auto-connects to all paired Android peers (LAN/Hotspot TCP -> Tailscale TCP -> BT RFCOMM)
 * 4) Supports instant on-demand Bluetooth RFCOMM Hotspot wake/trigger even when peers are offline/idle!
 */
class PeerMeshManager(
    private val context: Context,
    private val prefs: PrefsManager,
    private val onPacketFromPeer: (peerDeviceId: String, peerName: String, pkt: BmicPacket) -> Unit,
    private val onHotspotCmdReceived: (peerDeviceId: String, action: String, autoOffMinutes: Int) -> HotspotStatusInfo,
    private val onLocalHotspotActiveProvider: () -> Boolean = { false }
) {
    private class PeerSession(
        val deviceId: String,
        @Volatile var deviceName: String,
        @Volatile var deviceType: String,
        val transport: String, // LAN | TAILSCALE | BT
        val output: OutputStream,
        val closeFn: () -> Unit,
        @Volatile var sendMic: Boolean = true,
        @Volatile var sendClipboard: Boolean = true,
        @Volatile var recvClipboard: Boolean = true,
        @Volatile var sendFiles: Boolean = true,
        @Volatile var recvFiles: Boolean = true,
        @Volatile var shareHotspot: Boolean = false,
        @Volatile var recvHotspot: Boolean = false,
        @Volatile var hotspotActive: Boolean = false,
        @Volatile var batteryPct: Int = -1,
        @Volatile var btMac: String = "",
        @Volatile var lastRxMs: Long = SystemClock.elapsedRealtime()
    ) {
        val sendLock = Any()
        @Volatile var closed = false

        fun send(pkt: BmicPacket): Boolean {
            if (closed) return false
            return synchronized(sendLock) {
                if (closed) return@synchronized false
                try {
                    output.write(pkt.serialize())
                    output.flush()
                    true
                } catch (_: Throwable) {
                    close()
                    false
                }
            }
        }

        fun close() {
            if (closed) return
            closed = true
            try { closeFn() } catch (_: Throwable) {}
        }

        fun toInfo(): MeshPeerInfo = MeshPeerInfo(
            deviceId = deviceId,
            deviceName = deviceName,
            deviceType = deviceType,
            transport = transport,
            sendMic = sendMic,
            sendClipboard = sendClipboard,
            recvClipboard = recvClipboard,
            sendFiles = sendFiles,
            recvFiles = recvFiles,
            shareHotspot = shareHotspot,
            recvHotspot = recvHotspot,
            hotspotActive = hotspotActive,
            batteryPct = batteryPct,
            btMac = btMac,
            connected = !closed
        )
    }

    private class PendingHotspotWaiter {
        val latch = CountDownLatch(1)
        val result = AtomicReference<HotspotStatusInfo?>(null)
    }

    private val running = AtomicBoolean(false)
    private val txSeq = AtomicInteger(0)
    private val sessions = ConcurrentHashMap<String, PeerSession>()
    private val pendingHotspotWaiters = ConcurrentHashMap<String, PendingHotspotWaiter>()
    private val lastBtDialMs = ConcurrentHashMap<String, Long>()
    private val wakeMonitor = Object()

    @Volatile private var tcpServer: ServerSocket? = null
    @Volatile private var udpDiscoverySocket: DatagramSocket? = null
    @Volatile private var btServerSocket: BluetoothServerSocket? = null
    @Volatile private var tcpServerThread: Thread? = null
    @Volatile private var udpDiscoveryThread: Thread? = null
    @Volatile private var btServerThread: Thread? = null
    @Volatile private var supervisorThread: Thread? = null

    private val _connectedPeers = MutableStateFlow<List<MeshPeerInfo>>(emptyList())
    val connectedPeers: StateFlow<List<MeshPeerInfo>> = _connectedPeers

    fun start() {
        if (!running.compareAndSet(false, true)) return
        startTcpServer()
        startUdpDiscoveryServer()
        startBtRfcommServer()
        supervisorThread = Thread({ supervisorLoop() }, "BrokenPhone-MeshSup").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try { tcpServer?.close() } catch (_: Throwable) {}
        tcpServer = null
        try { udpDiscoverySocket?.close() } catch (_: Throwable) {}
        udpDiscoverySocket = null
        try { btServerSocket?.close() } catch (_: Throwable) {}
        btServerSocket = null

        val goodbye = BmicPacket.createJson(ProtocolConstants.TYPE_GOODBYE, JSONObject().put("reason", "MESH_OFF"), nextSeq())
        for (sess in sessions.values.toList()) {
            sess.send(goodbye)
            sess.close()
        }
        sessions.clear()
        publishPeerSnapshot()

        synchronized(wakeMonitor) { wakeMonitor.notifyAll() }
        tcpServerThread?.interrupt()
        udpDiscoveryThread?.interrupt()
        btServerThread?.interrupt()
        supervisorThread?.interrupt()
    }

    fun triggerReconnectNow() {
        synchronized(wakeMonitor) { wakeMonitor.notifyAll() }
    }

    fun getConnectedPeerInfos(): List<MeshPeerInfo> = _connectedPeers.value

    fun getPeerName(deviceId: String): String =
        sessions[deviceId]?.deviceName
            ?: prefs.pairedMeshPeers.firstOrNull { it.deviceId == deviceId }?.deviceName
            ?: "Device"

    fun isPeerConnected(deviceId: String): Boolean = sessions[deviceId]?.let { !it.closed } == true

    fun getPeerTransport(deviceId: String): String = sessions[deviceId]?.transport ?: "NONE"

    fun nextSequence(): Int = nextSeq()

    fun sendToPeer(deviceId: String, pkt: BmicPacket): Boolean {
        val s = sessions[deviceId] ?: return false
        val ok = s.send(pkt)
        if (!ok) removeSession(deviceId, s)
        return ok
    }

    fun broadcastClipboard(
        pkt: BmicPacket,
        excludeDeviceId: String? = null,
        seenBy: Set<String>? = null,
        originDeviceId: String? = null
    ): Boolean {
        var anySent = false
        for (s in sessions.values.toList()) {
            if (s.closed || !s.recvClipboard) continue
            if (!excludeDeviceId.isNullOrBlank() && s.deviceId == excludeDeviceId) continue
            if (!originDeviceId.isNullOrBlank() && s.deviceId == originDeviceId) continue
            if (seenBy != null && seenBy.contains(s.deviceId)) continue
            if (s.send(pkt)) {
                anySent = true
            } else {
                removeSession(s.deviceId, s)
            }
        }
        return anySent
    }

    fun broadcastCapabilities() {
        val pkt = BmicPacket.createJson(
            ProtocolConstants.TYPE_PEER_CAPS,
            prefs.buildCapabilitiesJson(hotspotActive = onLocalHotspotActiveProvider()),
            nextSeq()
        )
        for (s in sessions.values.toList()) {
            if (!s.send(pkt)) removeSession(s.deviceId, s)
        }
    }

    fun broadcastHotspotStatus(status: HotspotStatusInfo) {
        val pkt = BmicPacket.createJson(ProtocolConstants.TYPE_HOTSPOT_STATUS, status.toJson(), nextSeq())
        for (s in sessions.values.toList()) {
            if (!s.send(pkt)) removeSession(s.deviceId, s)
        }
    }

    /**
     * On-demand Instant Hotspot command to a paired host (e.g. Tab -> OnePlus 15):
     * 1) If already connected via PeerMeshManager (LAN/Tailscale/BT), sends immediately over live link.
     * 2) Otherwise dials the host's passive Bluetooth Classic RFCOMM server directly (wakes sleeping phone!),
     *    sends HELLO + HOTSPOT_CMD, reads HOTSPOT_STATUS synchronously, and returns it!
     */
    @SuppressLint("MissingPermission")
    fun sendHotspotCommandAndAwait(
        preferredHostId: String?,
        action: String,
        autoOffMinutes: Int
    ): Pair<Boolean, HotspotStatusInfo> {
        val peers = prefs.pairedMeshPeers
        val targetPeer = when {
            !preferredHostId.isNullOrBlank() -> peers.firstOrNull { it.deviceId == preferredHostId }
            prefs.preferredHotspotHostId.isNotBlank() -> peers.firstOrNull { it.deviceId == prefs.preferredHotspotHostId }
            else -> peers.firstOrNull { it.shareHotspot } ?: peers.firstOrNull()
        }

        val cmdJson = JSONObject()
            .put("action", action.trim().uppercase())
            .put("requesterDeviceId", prefs.deviceId)
            .put("requesterName", prefs.deviceName)
            .put("autoOffMinutes", autoOffMinutes)
        val cmdPkt = BmicPacket.createJson(ProtocolConstants.TYPE_HOTSPOT_CMD, cmdJson, nextSeq())

        // Path 1: Already connected in mesh — send and wait synchronously up to 7.5s for real HOTSPOT_STATUS reply!
        val existingId = targetPeer?.deviceId
            ?: sessions.values.firstOrNull { it.shareHotspot }?.deviceId
            ?: sessions.keys.firstOrNull()
        if (!existingId.isNullOrBlank() && isPeerConnected(existingId)) {
            val waiter = PendingHotspotWaiter()
            pendingHotspotWaiters[existingId] = waiter
            try {
                if (sendToPeer(existingId, cmdPkt)) {
                    if (waiter.latch.await(7_500L, TimeUnit.MILLISECONDS)) {
                        val realStatus = waiter.result.get()
                        if (realStatus != null) {
                            return true to realStatus
                        }
                    }
                }
            } catch (_: InterruptedException) {
            } finally {
                pendingHotspotWaiters.remove(existingId, waiter)
            }
        }

        // Path 2: Offline Bluetooth Classic RFCOMM direct wake dial (works in class with ZERO Wi-Fi!)
        val btMac = targetPeer?.btMac?.ifBlank { prefs.preferredHotspotBtMac } ?: prefs.preferredHotspotBtMac
        val hostNameHint = targetPeer?.deviceName?.ifBlank { prefs.preferredHotspotHostName } ?: prefs.preferredHotspotHostName
        return dialHotspotOverBluetooth(btMac, hostNameHint, cmdPkt)
    }

    @SuppressLint("MissingPermission")
    private fun dialHotspotOverBluetooth(
        btMac: String,
        hostNameHint: String,
        cmdPkt: BmicPacket
    ): Pair<Boolean, HotspotStatusInfo> {
        return try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                ?: return false to HotspotStatusInfo(false, false, detail = "Bluetooth unavailable")
            val adapter = bm.adapter
                ?: return false to HotspotStatusInfo(false, false, detail = "Bluetooth adapter unavailable")
            if (!adapter.isEnabled) {
                return false to HotspotStatusInfo(false, false, detail = "Turn on Bluetooth to wake your phone's hotspot")
            }

            val bonded = adapter.bondedDevices ?: emptySet()
            val candidates = bonded.filter { dev ->
                (btMac.isNotBlank() && dev.address.equals(btMac, ignoreCase = true)) ||
                    (hostNameHint.isNotBlank() && dev.name?.equals(hostNameHint, ignoreCase = true) == true)
            }.ifEmpty {
                // If user paired in Android BT Settings without specifying MAC yet, try paired phones
                bonded.filter { dev ->
                    dev.bluetoothClass?.majorDeviceClass == android.bluetooth.BluetoothClass.Device.Major.PHONE
                }
            }

            if (candidates.isEmpty()) {
                return false to HotspotStatusInfo(
                    false,
                    false,
                    detail = "Pair your OnePlus phone in Bluetooth Settings and add it under Paired Devices first."
                )
            }

            var lastErr = "Could not connect to phone over Bluetooth"
            for (dev in candidates) {
                val factories = listOf(
                    { dev.createRfcommSocketToServiceRecord(ProtocolConstants.MESH_RFCOMM_SERVICE_UUID) },
                    { dev.createInsecureRfcommSocketToServiceRecord(ProtocolConstants.MESH_RFCOMM_SERVICE_UUID) }
                )
                for (makeSock in factories) {
                    val sock: BluetoothSocket = try { makeSock() } catch (_: Throwable) { continue }
                    try {
                        sock.connect()
                        val out = sock.outputStream
                        val inp = sock.inputStream
                        out.write(buildMeshHello("BT").serialize())
                        out.write(cmdPkt.serialize())
                        out.flush()

                        // Read frames until HOTSPOT_STATUS arrives
                        var reply: HotspotStatusInfo? = null
                        val deadline = SystemClock.elapsedRealtime() + 10_000L
                        while (SystemClock.elapsedRealtime() < deadline) {
                            val rx = BmicPacket.readFromStream(inp) ?: break
                            if (rx.type == ProtocolConstants.TYPE_HOTSPOT_STATUS) {
                                rx.payloadAsJson()?.let { reply = HotspotStatusInfo.fromJson(it) }
                                break
                            }
                        }
                        try { sock.close() } catch (_: Throwable) {}
                        if (reply != null) {
                            // Remember host BT MAC cleanly for instant future wakes
                            if (reply!!.hostDeviceId.isNotBlank()) {
                                prefs.upsertMeshPeer(
                                    PairedMeshPeer(
                                        deviceId = reply!!.hostDeviceId,
                                        deviceName = reply!!.hostDeviceName.ifBlank { dev.name ?: "Phone" },
                                        deviceType = "PHONE",
                                        btMac = dev.address.uppercase(),
                                        shareHotspot = true
                                    )
                                )
                                prefs.preferredHotspotHostId = reply!!.hostDeviceId
                                prefs.preferredHotspotHostName = reply!!.hostDeviceName.ifBlank { dev.name ?: "Phone" }
                                prefs.preferredHotspotBtMac = dev.address.uppercase()
                            }
                            return true to reply!!
                        }
                    } catch (t: Throwable) {
                        lastErr = t.message ?: lastErr
                        try { sock.close() } catch (_: Throwable) {}
                    }
                }
            }
            false to HotspotStatusInfo(false, false, detail = "Could not reach phone via Bluetooth: $lastErr")
        } catch (t: Throwable) {
            false to HotspotStatusInfo(false, false, detail = "Bluetooth Hotspot error: ${t.message}")
        }
    }

    // =========================================================================
    //  INBOUND LISTENERS (TCP :48824 + UDP DISCOVERY :48825 + PASSIVE BT RFCOMM)
    // =========================================================================
    private fun startTcpServer() {
        tcpServerThread = Thread({
            try {
                val srv = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(ProtocolConstants.DEFAULT_MESH_TCP_PORT))
                }
                tcpServer = srv
                while (running.get() && !srv.isClosed) {
                    val client = try { srv.accept() } catch (_: Throwable) { break }
                    Thread({ handleInboundTcpSocket(client) }, "BrokenPhone-MeshTcpIn").apply {
                        isDaemon = true
                        start()
                    }
                }
            } catch (t: Throwable) {
                Log.d("BrokenPhone", "Mesh TCP server stopped: ${t.message}")
            }
        }, "BrokenPhone-MeshTcpSrv").apply {
            isDaemon = true
            start()
        }
    }

    private fun handleInboundTcpSocket(sock: Socket) {
        try {
            sock.tcpNoDelay = true
            sock.keepAlive = true
            sock.soTimeout = 4000
            val inp = sock.getInputStream()
            val out = sock.getOutputStream()
            val helloPkt = BmicPacket.readFromStream(inp)
            if (helloPkt == null || helloPkt.type != ProtocolConstants.TYPE_HELLO) {
                sock.close()
                return
            }
            val j = helloPkt.payloadAsJson() ?: run { sock.close(); return }
            val remoteId = j.optString("deviceId", "").trim()
            if (remoteId.isBlank() || remoteId == prefs.deviceId) {
                sock.close()
                return
            }
            val remoteIp = sock.inetAddress?.hostAddress.orEmpty()
            val transport = if (isTailscaleIp(remoteIp)) "TAILSCALE" else "LAN"
            sock.soTimeout = 0

            // Send immediate HELLO_ACK with our directional capabilities
            out.write(buildMeshHelloAck().serialize())
            out.flush()

            val session = registerPeerSession(remoteId, j, transport, remoteIp, "", out) {
                try { sock.close() } catch (_: Throwable) {}
            }
            readPeerLoop(session, inp)
        } catch (_: Throwable) {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBtRfcommServer() {
        btServerThread = Thread({
            while (running.get()) {
                var srv: BluetoothServerSocket? = null
                try {
                    val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                    val adapter: BluetoothAdapter? = bm?.adapter
                    if (adapter == null || !adapter.isEnabled) {
                        Thread.sleep(4000L)
                        continue
                    }
                    srv = try {
                        adapter.listenUsingRfcommWithServiceRecord("BrokenPhone Mesh", ProtocolConstants.MESH_RFCOMM_SERVICE_UUID)
                    } catch (_: Throwable) {
                        adapter.listenUsingInsecureRfcommWithServiceRecord("BrokenPhone Mesh", ProtocolConstants.MESH_RFCOMM_SERVICE_UUID)
                    }
                    btServerSocket = srv
                    Log.i("BrokenPhone", "Passive Bluetooth RFCOMM Mesh Server listening (zero idle drain)")

                    while (running.get()) {
                        val client = try { srv.accept() } catch (_: Throwable) { break }
                        Thread({ handleInboundBtSocket(client) }, "BrokenPhone-MeshBtIn").apply {
                            isDaemon = true
                            start()
                        }
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (t: Throwable) {
                    Log.d("BrokenPhone", "BT RFCOMM Mesh server retry: ${t.message}")
                    try { Thread.sleep(3000L) } catch (_: InterruptedException) { break }
                } finally {
                    try { srv?.close() } catch (_: Throwable) {}
                    if (btServerSocket === srv) btServerSocket = null
                }
            }
        }, "BrokenPhone-MeshBtSrv").apply {
            isDaemon = true
            start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleInboundBtSocket(sock: BluetoothSocket) {
        try {
            val inp = sock.inputStream
            val out = sock.outputStream
            val remoteMac = try { sock.remoteDevice?.address?.uppercase().orEmpty() } catch (_: Throwable) { "" }
            val helloPkt = BmicPacket.readFromStream(inp)
            if (helloPkt == null || helloPkt.type != ProtocolConstants.TYPE_HELLO) {
                sock.close()
                return
            }
            val j = helloPkt.payloadAsJson() ?: run { sock.close(); return }
            val remoteId = j.optString("deviceId", "").trim()
            if (remoteId.isBlank() || remoteId == prefs.deviceId) {
                sock.close()
                return
            }

            out.write(buildMeshHelloAck().serialize())
            out.flush()

            // If this is a quick PC Hotspot BT dial, handle HOTSPOT_CMD directly without polluting Android peer list
            val remoteType = j.optString("deviceType", "PHONE").uppercase()
            if (remoteType == "PC") {
                while (running.get()) {
                    val pkt = BmicPacket.readFromStream(inp) ?: break
                    if (pkt.type == ProtocolConstants.TYPE_HOTSPOT_CMD) {
                        val cj = pkt.payloadAsJson()
                        val action = cj?.optString("action", "STATUS") ?: "STATUS"
                        val autoOff = cj?.optInt("autoOffMinutes", prefs.hotspotAutoOffMinutes) ?: prefs.hotspotAutoOffMinutes
                        val st = onHotspotCmdReceived(remoteId, action, autoOff)
                        out.write(BmicPacket.createJson(ProtocolConstants.TYPE_HOTSPOT_STATUS, st.toJson(), nextSeq()).serialize())
                        out.flush()
                    } else if (pkt.type == ProtocolConstants.TYPE_GOODBYE) {
                        break
                    }
                }
                try { sock.close() } catch (_: Throwable) {}
                return
            }

            val session = registerPeerSession(remoteId, j, "BT", "", remoteMac, out) {
                try { sock.close() } catch (_: Throwable) {}
            }
            readPeerLoop(session, inp)
        } catch (_: Throwable) {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    private fun startUdpDiscoveryServer() {
        udpDiscoveryThread = Thread({
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(ProtocolConstants.DEFAULT_MESH_DISCOVERY_PORT))
                }
                udpDiscoverySocket = sock
                val buf = ByteArray(2048)
                while (running.get() && !sock.isClosed) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(dp)
                        val msg = String(dp.data, 0, dp.length, Charsets.UTF_8).trim()
                        val srcIp = dp.address?.hostAddress?.trim().orEmpty()
                        if (msg == ProtocolConstants.MESH_DISCOVERY_MAGIC) {
                            val reply = JSONObject()
                                .put("kind", "ANDROID_PEER")
                                .put("deviceId", prefs.deviceId)
                                .put("deviceName", prefs.deviceName)
                                .put("deviceType", prefs.deviceType)
                                .put("lanIp", getPrimaryLanIp())
                                .put("tailscaleIp", getTailscaleIp())
                                .put("meshPort", ProtocolConstants.DEFAULT_MESH_TCP_PORT)
                                .put("shareHotspot", prefs.shareHotspot)
                                .toString()
                                .toByteArray(Charsets.UTF_8)
                            sock.send(DatagramPacket(reply, reply.size, dp.address, dp.port))
                        } else if (msg.startsWith("{")) {
                            val j = JSONObject(msg)
                            val peerId = j.optString("deviceId", "").trim()
                            if (peerId.isNotBlank() && peerId != prefs.deviceId && isValidLanIp(srcIp)) {
                                // Only update IPs of already-paired peers!
                                val existing = prefs.pairedMeshPeers.firstOrNull { it.deviceId == peerId }
                                if (existing != null && existing.lanIp != srcIp) {
                                    prefs.upsertMeshPeer(existing.copy(lanIp = srcIp, shareHotspot = j.optBoolean("shareHotspot", existing.shareHotspot)))
                                    triggerReconnectNow()
                                }
                            }
                        }
                    } catch (_: Throwable) {
                        if (!running.get() || sock.isClosed) break
                    }
                }
            } catch (t: Throwable) {
                Log.d("BrokenPhone", "Mesh UDP discovery stopped: ${t.message}")
            }
        }, "BrokenPhone-MeshDisc").apply {
            isDaemon = true
            start()
        }
    }

    private fun broadcastLanDiscoveryProbe() {
        val sock = udpDiscoverySocket ?: return
        try {
            val req = ProtocolConstants.MESH_DISCOVERY_MAGIC.toByteArray(Charsets.UTF_8)
            sock.send(DatagramPacket(req, req.size, InetAddress.getByName("255.255.255.255"), ProtocolConstants.DEFAULT_MESH_DISCOVERY_PORT))
        } catch (_: Throwable) {}
    }

    // =========================================================================
    //  OUTBOUND SUPERVISOR (Connects all paired Android peers cleanly)
    // =========================================================================
    private fun supervisorLoop() {
        var tick = 0
        while (running.get()) {
            try {
                val now = SystemClock.elapsedRealtime()
                val paired = prefs.pairedMeshPeers

                // Ping connected sessions & prune stale (>25s)
                for (s in sessions.values.toList()) {
                    if (s.closed || (now - s.lastRxMs) > 25_000L) {
                        removeSession(s.deviceId, s)
                    } else if (tick % 3 == 0) {
                        if (!s.send(BmicPacket.createPing(SystemClock.elapsedRealtimeNanos() / 1000L, nextSeq()))) {
                            removeSession(s.deviceId, s)
                        }
                    }
                }

                if (paired.isNotEmpty() && tick % 4 == 0) {
                    broadcastLanDiscoveryProbe()
                }

                for (peer in paired) {
                    if (!running.get()) break
                    val cur = sessions[peer.deviceId]
                    val curPrio = transportPrio(cur?.transport)

                    // Deterministic tie-breaker for LAN/Tailscale to avoid simultaneous dual sockets
                    val iAmDialer = prefs.deviceId < peer.deviceId
                    val allowFallbackDial = (tick % 5 == 0)

                    // 1. LAN / Hotspot TCP (:48824)
                    if (curPrio < 3 && isValidLanIp(peer.lanIp) && (iAmDialer || allowFallbackDial)) {
                        if (tryDialTcpPeer(peer, peer.lanIp, "LAN")) continue
                    }

                    // 2. Tailscale TCP (:48824)
                    if (curPrio < 2 && prefs.remoteTailscaleMode && isTailscaleIp(peer.tailscaleIp) && (iAmDialer || allowFallbackDial)) {
                        if (tryDialTcpPeer(peer, peer.tailscaleIp, "TAILSCALE")) continue
                    }

                    // 3. Bluetooth Classic RFCOMM fallback (only when completely disconnected, cooldowned 14s)
                    if (cur == null && peer.btMac.isNotBlank() && (iAmDialer || allowFallbackDial)) {
                        val lastTry = lastBtDialMs[peer.deviceId] ?: 0L
                        if (now - lastTry >= 14_000L) {
                            lastBtDialMs[peer.deviceId] = now
                            tryDialBtPeer(peer)
                        }
                    }
                }

                tick++
                synchronized(wakeMonitor) {
                    if (running.get()) wakeMonitor.wait(2500L)
                }
            } catch (_: InterruptedException) {
                break
            } catch (_: Throwable) {
                try { Thread.sleep(1500L) } catch (_: InterruptedException) { break }
            }
        }
    }

    private fun tryDialTcpPeer(peer: PairedMeshPeer, ip: String, transport: String): Boolean {
        val sock = Socket()
        return try {
            sock.tcpNoDelay = true
            sock.keepAlive = true
            sock.connect(InetSocketAddress(ip, peer.meshPort), 550)
            sock.soTimeout = 1500
            val out = sock.getOutputStream()
            val inp = sock.getInputStream()
            out.write(buildMeshHello(transport).serialize())
            out.flush()

            val ack = BmicPacket.readFromStream(inp)
            if (ack == null || ack.type != ProtocolConstants.TYPE_HELLO_ACK) {
                sock.close()
                return false
            }
            val j = ack.payloadAsJson() ?: run { sock.close(); return false }
            val remoteId = j.optString("deviceId", peer.deviceId).ifBlank { peer.deviceId }
            sock.soTimeout = 0

            val session = registerPeerSession(remoteId, j, transport, ip, peer.btMac, out) {
                try { sock.close() } catch (_: Throwable) {}
            }
            Thread({ readPeerLoop(session, inp) }, "BrokenPhone-MeshTcpRx").apply {
                isDaemon = true
                start()
            }
            true
        } catch (_: Throwable) {
            try { sock.close() } catch (_: Throwable) {}
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryDialBtPeer(peer: PairedMeshPeer): Boolean {
        return try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return false
            val adapter = bm.adapter ?: return false
            if (!adapter.isEnabled) return false
            val dev = adapter.bondedDevices?.firstOrNull { it.address.equals(peer.btMac, ignoreCase = true) } ?: return false
            val sock = try {
                dev.createRfcommSocketToServiceRecord(ProtocolConstants.MESH_RFCOMM_SERVICE_UUID)
            } catch (_: Throwable) {
                dev.createInsecureRfcommSocketToServiceRecord(ProtocolConstants.MESH_RFCOMM_SERVICE_UUID)
            }
            try {
                sock.connect()
                val out = sock.outputStream
                val inp = sock.inputStream
                out.write(buildMeshHello("BT").serialize())
                out.flush()
                val ack = BmicPacket.readFromStream(inp)
                if (ack == null || ack.type != ProtocolConstants.TYPE_HELLO_ACK) {
                    sock.close()
                    return false
                }
                val j = ack.payloadAsJson() ?: run { sock.close(); return false }
                val remoteId = j.optString("deviceId", peer.deviceId).ifBlank { peer.deviceId }
                val session = registerPeerSession(remoteId, j, "BT", "", peer.btMac, out) {
                    try { sock.close() } catch (_: Throwable) {}
                }
                Thread({ readPeerLoop(session, inp) }, "BrokenPhone-MeshBtRx").apply {
                    isDaemon = true
                    start()
                }
                true
            } catch (_: Throwable) {
                try { sock.close() } catch (_: Throwable) {}
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun registerPeerSession(
        remoteId: String,
        handshakeJson: JSONObject,
        transport: String,
        remoteIp: String,
        remoteBtMac: String,
        out: OutputStream,
        closeFn: () -> Unit
    ): PeerSession {
        val caps = handshakeJson.optJSONObject("capabilities")
        val name = caps?.optString("deviceName", "")?.ifBlank { null }
            ?: handshakeJson.optString("deviceName", "").ifBlank { null }
            ?: getPeerName(remoteId)
        val devType = caps?.optString("deviceType", "")?.ifBlank { null }
            ?: handshakeJson.optString("deviceType", "PHONE").ifBlank { "PHONE" }
        val btMac = caps?.optString("btMac", "")?.ifBlank { remoteBtMac } ?: remoteBtMac

        val session = PeerSession(
            deviceId = remoteId,
            deviceName = name,
            deviceType = devType.uppercase(),
            transport = transport,
            output = out,
            closeFn = closeFn,
            sendMic = caps?.optBoolean("sendMic", true) ?: true,
            sendClipboard = caps?.optBoolean("sendClipboard", true) ?: true,
            recvClipboard = caps?.optBoolean("recvClipboard", true) ?: true,
            sendFiles = caps?.optBoolean("sendFiles", true) ?: true,
            recvFiles = caps?.optBoolean("recvFiles", true) ?: true,
            shareHotspot = caps?.optBoolean("shareHotspot", false) ?: false,
            recvHotspot = caps?.optBoolean("recvHotspot", false) ?: false,
            hotspotActive = caps?.optBoolean("hotspotActive", false) ?: false,
            batteryPct = handshakeJson.optInt("batteryPct", -1),
            btMac = btMac.uppercase()
        )

        val prev = sessions.put(remoteId, session)
        if (prev != null && prev !== session) {
            prev.close()
        }

        // Persist updated IP / BT MAC / hotspot capability cleanly into paired peers list
        val lanIp = if (transport == "LAN" && isValidLanIp(remoteIp)) remoteIp else ""
        val tsIp = if (transport == "TAILSCALE" && isTailscaleIp(remoteIp)) remoteIp else ""
        prefs.upsertMeshPeer(
            PairedMeshPeer(
                deviceId = remoteId,
                deviceName = name,
                deviceType = devType.uppercase(),
                lanIp = lanIp,
                tailscaleIp = tsIp,
                btMac = btMac.uppercase(),
                meshPort = ProtocolConstants.DEFAULT_MESH_TCP_PORT,
                shareHotspot = session.shareHotspot
            )
        )
        publishPeerSnapshot()
        Log.i("BrokenPhone", "Mesh peer connected: $name ($remoteId) via $transport")
        return session
    }

    private fun readPeerLoop(session: PeerSession, input: InputStream) {
        try {
            while (running.get() && !session.closed) {
                val pkt = BmicPacket.readFromStream(input) ?: break
                session.lastRxMs = SystemClock.elapsedRealtime()
                when (pkt.type) {
                    ProtocolConstants.TYPE_PING -> {
                        session.send(BmicPacket.createPong(pkt.payload, nextSeq()))
                    }
                    ProtocolConstants.TYPE_PONG -> { /* liveness updated */ }
                    ProtocolConstants.TYPE_GOODBYE -> break
                    ProtocolConstants.TYPE_PEER_CAPS -> {
                        pkt.payloadAsJson()?.let { c ->
                            session.sendMic = c.optBoolean("sendMic", session.sendMic)
                            session.sendClipboard = c.optBoolean("sendClipboard", session.sendClipboard)
                            session.recvClipboard = c.optBoolean("recvClipboard", session.recvClipboard)
                            session.sendFiles = c.optBoolean("sendFiles", session.sendFiles)
                            session.recvFiles = c.optBoolean("recvFiles", session.recvFiles)
                            session.shareHotspot = c.optBoolean("shareHotspot", session.shareHotspot)
                            session.recvHotspot = c.optBoolean("recvHotspot", session.recvHotspot)
                            session.hotspotActive = c.optBoolean("hotspotActive", session.hotspotActive)
                            val n = c.optString("deviceName", "")
                            if (n.isNotBlank()) session.deviceName = n
                            publishPeerSnapshot()
                        }
                    }
                    ProtocolConstants.TYPE_HOTSPOT_CMD -> {
                        val cj = pkt.payloadAsJson()
                        val action = cj?.optString("action", "STATUS") ?: "STATUS"
                        val autoOff = cj?.optInt("autoOffMinutes", prefs.hotspotAutoOffMinutes) ?: prefs.hotspotAutoOffMinutes
                        Thread({
                            val st = onHotspotCmdReceived(session.deviceId, action, autoOff)
                            session.send(BmicPacket.createJson(ProtocolConstants.TYPE_HOTSPOT_STATUS, st.toJson(), nextSeq()))
                        }, "BrokenPhone-MeshHsCmd").apply {
                            isDaemon = true
                            start()
                        }
                    }
                    ProtocolConstants.TYPE_HOTSPOT_STATUS -> {
                        var parsed: HotspotStatusInfo? = null
                        pkt.payloadAsJson()?.let { hs ->
                            parsed = HotspotStatusInfo.fromJson(hs)
                            session.hotspotActive = hs.optBoolean("active", session.hotspotActive)
                            val bat = hs.optInt("batteryPct", -1)
                            if (bat in 0..100) session.batteryPct = bat
                            publishPeerSnapshot()
                        }
                        val waiter = pendingHotspotWaiters.remove(session.deviceId)
                        if (waiter != null && parsed != null) {
                            waiter.result.set(parsed)
                            waiter.latch.countDown()
                        } else {
                            onPacketFromPeer(session.deviceId, session.deviceName, pkt)
                        }
                    }
                    else -> {
                        onPacketFromPeer(session.deviceId, session.deviceName, pkt)
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            removeSession(session.deviceId, session)
        }
    }

    private fun removeSession(deviceId: String, session: PeerSession) {
        session.close()
        sessions.remove(deviceId, session)
        publishPeerSnapshot()
    }

    private fun publishPeerSnapshot() {
        _connectedPeers.value = sessions.values.filterNot { it.closed }.map { it.toInfo() }.sortedBy { it.deviceName }
    }

    private fun buildMeshHello(transport: String): BmicPacket {
        val bat = try {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        } catch (_: Throwable) { -1 }

        val json = JSONObject()
            .put("deviceId", prefs.deviceId)
            .put("deviceName", prefs.deviceName)
            .put("deviceType", prefs.deviceType)
            .put("transport", transport)
            .put("channel", "MESH")
            .put("appVersion", "3.0.0")
            .put("batteryPct", bat)
            .put("capabilities", prefs.buildCapabilitiesJson(hotspotActive = onLocalHotspotActiveProvider()))
        return BmicPacket.createJson(ProtocolConstants.TYPE_HELLO, json, nextSeq())
    }

    private fun buildMeshHelloAck(): BmicPacket {
        val bat = try {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        } catch (_: Throwable) { -1 }

        val json = JSONObject()
            .put("accepted", true)
            .put("deviceId", prefs.deviceId)
            .put("deviceName", prefs.deviceName)
            .put("deviceType", prefs.deviceType)
            .put("batteryPct", bat)
            .put("capabilities", prefs.buildCapabilitiesJson(hotspotActive = onLocalHotspotActiveProvider()))
        return BmicPacket.createJson(ProtocolConstants.TYPE_HELLO_ACK, json, nextSeq())
    }

    private fun transportPrio(t: String?): Int = when (t) {
        "LAN" -> 3
        "TAILSCALE" -> 2
        "BT" -> 1
        else -> 0
    }

    private fun nextSeq(): Int = txSeq.incrementAndGet() and 0xFFFF

    companion object {
        fun getPrimaryLanIp(): String {
            return try {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return ""
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val a = addrs.nextElement()
                        if (a is Inet4Address && !a.isLoopbackAddress) {
                            val ip = a.hostAddress ?: continue
                            if (isValidLanIp(ip)) return ip
                        }
                    }
                }
                ""
            } catch (_: Throwable) { "" }
        }

        fun getTailscaleIp(): String {
            return try {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return ""
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val a = addrs.nextElement()
                        if (a is Inet4Address && !a.isLoopbackAddress) {
                            val ip = a.hostAddress ?: continue
                            if (isTailscaleIp(ip)) return ip
                        }
                    }
                }
                ""
            } catch (_: Throwable) { "" }
        }

        fun isValidLanIp(ip: String): Boolean {
            val s = ip.trim()
            if (s.isBlank() || s == "127.0.0.1" || s.contains(':')) return false
            val p = s.split('.')
            if (p.size != 4) return false
            val a = p[0].toIntOrNull() ?: return false
            val b = p[1].toIntOrNull() ?: return false
            if (a == 127 || (a == 169 && b == 254) || (a == 100 && b in 64..127)) return false
            return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
        }

        fun isTailscaleIp(ip: String): Boolean {
            val p = ip.trim().split('.')
            if (p.size != 4) return false
            val a = p[0].toIntOrNull() ?: return false
            val b = p[1].toIntOrNull() ?: return false
            return a == 100 && b in 64..127
        }
    }
}
