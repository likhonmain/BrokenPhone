package com.likhon.brokenphone.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import android.util.Log
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.protocol.BmicPacket
import com.likhon.brokenphone.protocol.ProtocolConstants
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class TransportKind(val wireName: String, val label: String, val priority: Int) {
    NONE("NONE", "Offline", 0),
    BLUETOOTH("BT", "Bluetooth", 1),
    TAILSCALE("TAILSCALE", "Tailscale", 2),
    LAN("LAN", "Wi-Fi", 3),
    USB("USB", "USB", 4)
}

interface ActiveLink {
    val kind: TransportKind
    fun send(packet: BmicPacket): Boolean
    fun close()
}

/**
 * 4-Tier Zero-Conflict Multi-Transport Manager:
 * Priority: 1. USB (ADB reverse TCP) -> 2. LAN Wi-Fi UDP -> 3. Tailscale UDP -> 4. Bluetooth Classic RFCOMM.
 *
 * - Never touches Wi-Fi/hotspot settings.
 * - Works cleanly over Tailscale even with mobile data / 2nd Wi-Fi (with 3-try WireGuard warmup!).
 * - Works cleanly over LAN Wi-Fi even when Tailscale VPN is simultaneously enabled.
 * - Works completely offline over Bluetooth Classic RFCOMM (secure + insecure socket fallback).
 * - Forwards PC heartbeat capture/role flags on every 1s PING so the phone never gets stuck in Standby.
 */
class TransportManager(
    private val context: Context,
    private val prefs: PrefsManager,
    private val onPacketFromPc: (BmicPacket) -> Unit,
    private val onHeartbeatFlags: (roleActive: Boolean, pcWantCapture: Boolean) -> Unit,
    private val onConnectionChanged: (connected: Boolean, transport: TransportKind, pcName: String, rttMs: Double) -> Unit,
    private val onWakeSignal: () -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    private val sendLock = Any()
    private val dataSendLock = Any()
    private val fileSendLock = Any()
    private val wakeMonitor = Object()
    private val txSeq = AtomicInteger(0)

    @Volatile private var activeLink: ActiveLink? = null
    @Volatile private var dataLink: ActiveLink? = null
    @Volatile private var fileLink: ActiveLink? = null
    @Volatile private var activeHostIp: String = ""
    @Volatile private var readerThread: Thread? = null
    @Volatile private var dataReaderThread: Thread? = null
    @Volatile private var fileReaderThread: Thread? = null
    @Volatile private var managerThread: Thread? = null
    @Volatile private var tcpWakeServer: ServerSocket? = null
    @Volatile private var tcpWakeThread: Thread? = null
    @Volatile private var udpWakeSocket: DatagramSocket? = null
    @Volatile private var udpWakeThread: Thread? = null
    @Volatile private var lastRxMs: Long = 0L
    @Volatile private var lastPcPingMs: Long = 0L
    @Volatile private var lastBleSeenMs: Long = 0L
    @Volatile private var measuredRttMs: Double = 0.0
    @Volatile private var connectedPcName: String = ""
    @Volatile private var networkChangedFlag = AtomicBoolean(false)

    private var netCallback: ConnectivityManager.NetworkCallback? = null

    val isConnected: Boolean get() = activeLink != null && (SystemClock.elapsedRealtime() - lastRxMs) < 26_000L
    val currentTransport: TransportKind get() = if (isConnected) (activeLink?.kind ?: TransportKind.NONE) else TransportKind.NONE
    val hasReliableDataLane: Boolean get() = dataLink != null || (activeLink?.kind == TransportKind.USB || activeLink?.kind == TransportKind.BLUETOOTH)
    val hasBulkFileLane: Boolean get() = fileLink != null || hasReliableDataLane
    val rttMs: Double get() = measuredRttMs
    val pcName: String get() = connectedPcName

    fun notifyBleBeaconSeen(lanIp: String, udpPort: Int) {
        lastBleSeenMs = SystemClock.elapsedRealtime()
        if (lanIp.isNotBlank()) {
            prefs.pcLanIp = lanIp
            prefs.udpPort = udpPort
        }
        triggerImmediateReconnect()
    }

    @SuppressLint("MissingPermission")
    fun isPcBluetoothPaired(): Boolean = getPairedPcBluetoothLabel() != null

    @SuppressLint("MissingPermission")
    fun getPairedPcBluetoothLabel(): String? {
        return try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return null
            val bonded = bm.adapter?.bondedDevices ?: return null
            val savedMac = prefs.pcBtMac.uppercase()
            val savedName = prefs.pcName.trim()
            val exact = bonded.firstOrNull { dev ->
                savedMac.isNotBlank() && dev.address.equals(savedMac, ignoreCase = true)
            }
            if (exact != null) return exact.name?.ifBlank { exact.address } ?: savedName.ifBlank { exact.address }
            val byName = bonded.firstOrNull { dev ->
                savedName.isNotBlank() && dev.name?.equals(savedName, ignoreCase = true) == true
            }
            if (byName != null) return byName.name?.ifBlank { byName.address }
            val computer = bonded.firstOrNull { dev ->
                dev.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER
            }
            computer?.name?.ifBlank { computer.address }
        } catch (_: Throwable) {
            null
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        registerNetworkCallback()
        startWakeListeners()
        managerThread = Thread({ supervisorLoop() }, "BrokenPhone-TransportSup").apply {
            isDaemon = true
            start()
        }
    }

    fun stop(reason: String = "USER_OFF") {
        if (!running.compareAndSet(true, false)) return
        unregisterNetworkCallback()
        stopWakeListeners()
        sendPacket(
            BmicPacket.createJson(
                ProtocolConstants.TYPE_GOODBYE,
                JSONObject().put("reason", reason),
                nextSeq()
            )
        )
        closeActiveLink()
        synchronized(wakeMonitor) { wakeMonitor.notifyAll() }
        managerThread?.interrupt()
        managerThread = null
        onConnectionChanged(false, TransportKind.NONE, "", 0.0)
    }

    /**
     * Hardware Wake-on-Packet listeners (TCP + UDP port 48822).
     * Even when the phone is screen-off in Deep Doze with Wake Locks=0, an incoming TCP packet
     * triggers Qualcomm/MediaTek Wi-Fi hardware WoWLAN (IPV4_TCP_Packet wakeup host), waking the
     * SoC out of deep suspend-to-RAM in <100ms so BrokenPhone immediately reconnects and streams.
     */
    private fun startWakeListeners() {
        stopWakeListeners()
        tcpWakeThread = Thread({
            try {
                val srv = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(ProtocolConstants.DEFAULT_WAKE_PORT))
                }
                tcpWakeServer = srv
                while (running.get() && !srv.isClosed) {
                    val client = try { srv.accept() } catch (_: Throwable) { break }
                    try {
                        client.soTimeout = 400
                        val line = BufferedReader(InputStreamReader(client.getInputStream())).readLine()?.trim() ?: ""
                        handleWakePayload(line, client.inetAddress?.hostAddress)
                        try {
                            client.getOutputStream().write("OK\n".toByteArray(Charsets.UTF_8))
                            client.getOutputStream().flush()
                        } catch (_: Throwable) {}
                    } catch (_: Throwable) {
                    } finally {
                        try { client.close() } catch (_: Throwable) {}
                    }
                }
            } catch (t: Throwable) {
                Log.d("BrokenPhone", "TCP wake listener stopped: ${t.message}")
            }
        }, "BrokenPhone-TcpWake").apply {
            isDaemon = true
            start()
        }

        udpWakeThread = Thread({
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(ProtocolConstants.DEFAULT_WAKE_PORT))
                }
                udpWakeSocket = sock
                val buf = ByteArray(512)
                while (running.get() && !sock.isClosed) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(dp)
                        val line = String(dp.data, 0, dp.length, Charsets.UTF_8).trim()
                        handleWakePayload(line, dp.address?.hostAddress)
                    } catch (_: Throwable) {
                        if (sock.isClosed || !running.get()) break
                    }
                }
            } catch (t: Throwable) {
                Log.d("BrokenPhone", "UDP wake listener stopped: ${t.message}")
            }
        }, "BrokenPhone-UdpWake").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopWakeListeners() {
        try { tcpWakeServer?.close() } catch (_: Throwable) {}
        tcpWakeServer = null
        try { udpWakeSocket?.close() } catch (_: Throwable) {}
        udpWakeSocket = null
        tcpWakeThread?.interrupt()
        tcpWakeThread = null
        udpWakeThread?.interrupt()
        udpWakeThread = null
    }

    private fun handleWakePayload(raw: String, sourceIp: String?) {
        if (!raw.startsWith(ProtocolConstants.WAKE_MAGIC)) return
        // Immediately acquire short CPU wake burst before doing any handshake I/O!
        try { onWakeSignal() } catch (_: Throwable) {}

        // Format: BPHN_WAKE:<pcIp>:<udpPort>
        val parts = raw.split(':')
        val advertisedIp = parts.getOrNull(1)?.trim().orEmpty().ifBlank { sourceIp.orEmpty() }
        val advertisedPort = parts.getOrNull(2)?.trim()?.toIntOrNull()

        if (advertisedIp.isNotBlank() && advertisedIp != "127.0.0.1") {
            if (isTailscaleIpv4(advertisedIp)) {
                prefs.pcTailscaleIp = advertisedIp
            } else if (!advertisedIp.contains(':')) {
                prefs.pcLanIp = advertisedIp
            }
        }
        if (advertisedPort != null && advertisedPort in 1024..65535) {
            prefs.udpPort = advertisedPort
        }

        Log.i("BrokenPhone", "Hardware Wake-on-Packet received from $advertisedIp (activeLink=${activeLink?.kind})")
        val link = activeLink
        if (link != null) {
            // Re-send HELLO immediately on active link so PC refreshes peer + replies HELLO_ACK(captureActive)
            if (sendPacket(buildHello(link.kind))) {
                synchronized(wakeMonitor) { wakeMonitor.notifyAll() }
            } else {
                closeActiveLink()
                onConnectionChanged(false, TransportKind.NONE, "", 0.0)
                triggerImmediateReconnect()
            }
        } else {
            triggerImmediateReconnect()
        }
    }

    private fun isTailscaleIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        return a == 100 && b in 64..127
    }

    fun triggerImmediateReconnect() {
        networkChangedFlag.set(true)
        synchronized(wakeMonitor) { wakeMonitor.notifyAll() }
    }

    fun sendPacket(packet: BmicPacket): Boolean {
        val link = activeLink ?: return false
        synchronized(sendLock) {
            return link.send(packet)
        }
    }

    /** Sends a packet reliably over the companion TCP Data lane (or USB/BT stream). */
    fun sendReliablePacket(packet: BmicPacket): Boolean {
        val d = dataLink
        if (d != null) {
            synchronized(dataSendLock) {
                if (d.send(packet)) return true
            }
        }
        val primary = activeLink
        if (primary != null && (primary.kind == TransportKind.USB || primary.kind == TransportKind.BLUETOOTH)) {
            synchronized(sendLock) {
                return primary.send(packet)
            }
        }
        return false
    }

    /** Sends a file transfer packet over the dedicated parallel TCP File lane, falling back to Data/USB/BT stream. */
    fun sendFilePacket(packet: BmicPacket): Boolean {
        val f = fileLink
        if (f != null) {
            synchronized(fileSendLock) {
                if (f.send(packet)) return true
            }
        }
        return sendReliablePacket(packet)
    }

    fun nextSequence(): Int = nextSeq()

    private fun supervisorLoop() {
        var loopCount = 0
        while (running.get()) {
            try {
                val now = SystemClock.elapsedRealtime()
                val link = activeLink

                // Require two-way liveness: both general RX (<24s) AND PC-originated PING/CMD (<18s)
                // so a half-open zombie socket can NEVER stay stuck in Standby!
                val staleRx = link != null && (now - lastRxMs) > 24_000L
                val stalePcPing = link != null && lastPcPingMs > 0L && (now - lastPcPingMs) > 18_000L
                val tailscaleDisallowed = link?.kind == TransportKind.TAILSCALE && !prefs.remoteTailscaleMode
                if (staleRx || stalePcPing || tailscaleDisallowed) {
                    Log.w("BrokenPhone", "Link reset on ${link?.kind} (staleRx=$staleRx, stalePcPing=$stalePcPing, tsOff=$tailscaleDisallowed)")
                    closeActiveLink()
                    onConnectionChanged(false, TransportKind.NONE, "", 0.0)
                }

                val connected = activeLink != null
                val shouldProbeHigher = !connected || networkChangedFlag.getAndSet(false) || (loopCount % 8 == 0)

                if (shouldProbeHigher) {
                    attemptConnectOrUpgrade()
                }

                if (activeLink != null) {
                    val nowUs = SystemClock.elapsedRealtimeNanos() / 1000L
                    sendPacket(BmicPacket.createPing(nowUs, nextSeq()))
                    if (loopCount % 2 == 0) {
                        ensureCompanionLanes()
                    }
                }

                loopCount++
                val waitMs = if (activeLink != null) 1000L else 1100L
                synchronized(wakeMonitor) {
                    if (running.get() && !networkChangedFlag.get()) {
                        wakeMonitor.wait(waitMs)
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (_: Throwable) {
                try { Thread.sleep(1000L) } catch (_: InterruptedException) { break }
            }
        }
    }

    private fun attemptConnectOrUpgrade() {
        val currentPrio = activeLink?.kind?.priority ?: 0

        // 1. USB ADB reverse (127.0.0.1:tcpPort)
        if (currentPrio < TransportKind.USB.priority) {
            if (tryConnectTcp("127.0.0.1", prefs.tcpPort, TransportKind.USB)) return
        }

        // 2. Same LAN Wi-Fi UDP (checks allNetworks so LAN works even when Tailscale VPN is ON!)
        if (currentPrio < TransportKind.LAN.priority && hasWifiInterface()) {
            val savedLan = prefs.pcLanIp
            if (savedLan.isNotBlank() && tryConnectUdp(savedLan, prefs.udpPort, TransportKind.LAN, maxAttempts = 1)) return
            if (probeLanDiscoveryQuick()) {
                val discoveredLan = prefs.pcLanIp
                if (discoveredLan.isNotBlank() && tryConnectUdp(discoveredLan, prefs.udpPort, TransportKind.LAN, maxAttempts = 1)) return
            }
        }

        // 3. Tailscale UDP (works on mobile data, 2nd Wi-Fi, or outside whenever Tailscale IP is set & enabled)
        val tsIp = prefs.pcTailscaleIp
        if (currentPrio < TransportKind.TAILSCALE.priority && tsIp.isNotBlank() && prefs.remoteTailscaleMode) {
            // 3 attempts x 800ms lets Tailscale's WireGuard / DERP tunnel wake cleanly on mobile data
            if (tryConnectUdp(tsIp, prefs.udpPort, TransportKind.TAILSCALE, maxAttempts = 3)) return
        }

        // 4. Bluetooth Classic RFCOMM (offline fallback — requires pairing phone with PC once in BT Settings)
        if (currentPrio < TransportKind.BLUETOOTH.priority) {
            if (tryConnectBluetoothRfcomm()) return
        }
    }

    private fun probeLanDiscoveryQuick(): Boolean {
        return try {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = 450
                val req = ProtocolConstants.DISCOVERY_MAGIC.toByteArray(Charsets.UTF_8)

                val targets = linkedSetOf<InetAddress>()
                try {
                    val ifaces = NetworkInterface.getNetworkInterfaces()
                    while (ifaces != null && ifaces.hasMoreElements()) {
                        val ni = ifaces.nextElement()
                        if (!ni.isUp || ni.isLoopback) continue
                        for (ia in ni.interfaceAddresses) {
                            ia.broadcast?.let { targets.add(it) }
                        }
                    }
                } catch (_: Throwable) {}
                targets.add(InetAddress.getByName("255.255.255.255"))

                for (target in targets) {
                    try { sock.send(DatagramPacket(req, req.size, target, ProtocolConstants.DEFAULT_DISCOVERY_PORT)) }
                    catch (_: Throwable) {}
                }

                val buf = ByteArray(2048)
                val resp = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(resp)
                    return parseDiscoveryReply(resp)
                } catch (_: java.net.SocketTimeoutException) {
                    val prefix = getLocalWifiSubnetPrefix() ?: return false
                    sock.soTimeout = 350
                    for (host in 1..254) {
                        try {
                            val ip = InetAddress.getByName("$prefix.$host")
                            sock.send(DatagramPacket(req, req.size, ip, ProtocolConstants.DEFAULT_DISCOVERY_PORT))
                        } catch (_: Throwable) {}
                    }
                    sock.receive(resp)
                    return parseDiscoveryReply(resp)
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun parseDiscoveryReply(resp: DatagramPacket): Boolean {
        return try {
            val json = JSONObject(String(resp.data, 0, resp.length, Charsets.UTF_8))
            val lan = json.optString("lanIp", resp.address.hostAddress ?: "")
            val ts = json.optString("tailscaleIp", "")
            val bt = json.optString("btMac", "")
            val pcName = json.optString("pcName", "")
            val udpPort = json.optInt("udpPort", ProtocolConstants.DEFAULT_UDP_PORT)
            val tcpPort = json.optInt("tcpPort", ProtocolConstants.DEFAULT_TCP_PORT)
            val filePort = json.optInt("filePort", ProtocolConstants.DEFAULT_FILE_PORT)
            if (!json.optBoolean("masterEnabled", true)) return false
            if (lan.isNotBlank()) prefs.pcLanIp = lan
            if (ts.isNotBlank()) prefs.pcTailscaleIp = ts
            if (bt.isNotBlank()) prefs.pcBtMac = bt
            if (pcName.isNotBlank()) prefs.pcName = pcName
            prefs.udpPort = udpPort
            prefs.tcpPort = tcpPort
            prefs.filePort = filePort
            Log.i("BrokenPhone", "Discovered PC '$pcName' LAN=$lan TS=$ts BT=$bt filePort=$filePort")
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun getLocalWifiSubnetPrefix(): String? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                if (!ni.name.startsWith("wlan", ignoreCase = true)) continue
                for (ia in ni.interfaceAddresses) {
                    val addr = ia.address
                    if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) {
                        val b = addr.address
                        return "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}"
                    }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildHello(kind: TransportKind, channel: String = "PRIMARY"): BmicPacket {
        val json = JSONObject()
            .put("deviceId", prefs.deviceId)
            .put("deviceName", prefs.deviceName)
            .put("transport", kind.wireName)
            .put("channel", channel)
            .put("codec", prefs.codec)
            .put("sampleRate", ProtocolConstants.SAMPLE_RATE)
            .put("channels", ProtocolConstants.CHANNELS)
            .put("frameMs", ProtocolConstants.FRAME_MS)
            .put("appVersion", "2.0.0")
            .put("remoteMode", prefs.remoteTailscaleMode)
            .put("features", prefs.buildFeaturesJson())
            .put("appearance", prefs.buildAppearanceJson())
            .put("settings", prefs.buildSettingsJson())
        val flags = if (prefs.remoteTailscaleMode) ProtocolConstants.FLAG_REMOTE else ProtocolConstants.FLAG_NONE
        return BmicPacket.createJson(ProtocolConstants.TYPE_HELLO, json, nextSeq(), flags)
    }

    private fun tryConnectUdp(host: String, port: Int, kind: TransportKind, maxAttempts: Int): Boolean {
        val sock = try { DatagramSocket() } catch (_: Throwable) { return false }
        try {
            val addr = InetAddress.getByName(host)
            sock.soTimeout = if (kind == TransportKind.LAN) 450 else 800
            val rxBuf = ByteArray(4096)
            val rxPkt = DatagramPacket(rxBuf, rxBuf.size)

            var ack: BmicPacket? = null
            for (attempt in 1..maxAttempts) {
                if (!running.get()) break
                val helloBytes = buildHello(kind).serialize()
                sock.send(DatagramPacket(helloBytes, helloBytes.size, addr, port))
                try {
                    sock.receive(rxPkt)
                    val parsed = BmicPacket.parse(rxPkt.data, rxPkt.length)
                    if (parsed != null && parsed.type == ProtocolConstants.TYPE_HELLO_ACK) {
                        ack = parsed
                        break
                    }
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                }
            }

            if (ack == null) {
                sock.close()
                return false
            }

            sock.soTimeout = 1500
            val link = UdpLink(kind, sock, addr, port)
            activeHostIp = host
            promoteLink(link, ack) { startUdpReader(link, sock) }
            return true
        } catch (t: Throwable) {
            Log.d("BrokenPhone", "UDP $kind ($host:$port) failed: ${t.message}")
            try { sock.close() } catch (_: Throwable) {}
            return false
        }
    }

    private fun tryConnectTcp(host: String, port: Int, kind: TransportKind): Boolean {
        val sock = Socket()
        return try {
            sock.tcpNoDelay = true
            sock.connect(InetSocketAddress(host, port), 250)
            sock.soTimeout = 600
            val out = sock.getOutputStream()
            val inp = sock.getInputStream()
            out.write(buildHello(kind).serialize())
            out.flush()

            val ack = BmicPacket.readFromStream(inp)
            if (ack == null || ack.type != ProtocolConstants.TYPE_HELLO_ACK) {
                sock.close()
                return false
            }

            sock.soTimeout = 0
            val link = StreamLink(kind, out) { try { sock.close() } catch (_: Throwable) {} }
            activeHostIp = host
            promoteLink(link, ack) { startStreamReader(link, inp) }
            true
        } catch (_: Throwable) {
            try { sock.close() } catch (_: Throwable) {}
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryConnectBluetoothRfcomm(): Boolean {
        return try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return false
            val adapter = bm.adapter ?: return false
            if (!adapter.isEnabled) return false

            val savedMac = prefs.pcBtMac.uppercase()
            val savedName = prefs.pcName.trim()
            val bonded = adapter.bondedDevices ?: return false
            val candidates = bonded.filter { dev ->
                (savedMac.isNotBlank() && dev.address.equals(savedMac, ignoreCase = true)) ||
                    (savedName.isNotBlank() && dev.name?.equals(savedName, ignoreCase = true) == true) ||
                    dev.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER
            }.sortedByDescending {
                when {
                    savedMac.isNotBlank() && it.address.equals(savedMac, ignoreCase = true) -> 2
                    savedName.isNotBlank() && it.name?.equals(savedName, ignoreCase = true) == true -> 1
                    else -> 0
                }
            }

            for (dev in candidates) {
                // Try secure RFCOMM first, then insecure RFCOMM fallback
                val socketFactories: List<() -> BluetoothSocket> = listOf(
                    { dev.createRfcommSocketToServiceRecord(ProtocolConstants.RFCOMM_SERVICE_UUID) },
                    { dev.createInsecureRfcommSocketToServiceRecord(ProtocolConstants.RFCOMM_SERVICE_UUID) }
                )

                for (makeSocket in socketFactories) {
                    val btSocket: BluetoothSocket = try { makeSocket() } catch (_: Throwable) { continue }
                    try {
                        btSocket.connect()
                        val out = btSocket.outputStream
                        val inp = btSocket.inputStream
                        out.write(buildHello(TransportKind.BLUETOOTH).serialize())
                        out.flush()

                        val ack = BmicPacket.readFromStream(inp)
                        if (ack != null && ack.type == ProtocolConstants.TYPE_HELLO_ACK) {
                            prefs.pcBtMac = dev.address
                            val link = StreamLink(TransportKind.BLUETOOTH, out) { try { btSocket.close() } catch (_: Throwable) {} }
                            activeHostIp = ""
                            promoteLink(link, ack) { startStreamReader(link, inp) }
                            return true
                        } else {
                            btSocket.close()
                        }
                    } catch (t: Throwable) {
                        Log.d("BrokenPhone", "BT RFCOMM connect to ${dev.name} (${dev.address}) failed: ${t.message}")
                        try { btSocket.close() } catch (_: Throwable) {}
                    }
                }
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun promoteLink(newLink: ActiveLink, ack: BmicPacket, startReader: () -> Unit) {
        val old = activeLink
        activeLink = newLink
        closeCompanionLinks()
        val now = SystemClock.elapsedRealtime()
        lastRxMs = now
        lastPcPingMs = now
        measuredRttMs = 0.0
        if (old != null && old !== newLink) {
            try { old.close() } catch (_: Throwable) {}
        }

        ack.payloadAsJson()?.let { j ->
            connectedPcName = j.optString("pcName", prefs.pcName.ifBlank { "Windows PC" })
            val lan = j.optString("lanIp", "")
            val ts = j.optString("tailscaleIp", "")
            val bt = j.optString("btMac", "")
            val fPort = j.optInt("filePort", prefs.filePort)
            if (lan.isNotBlank()) prefs.pcLanIp = lan
            if (ts.isNotBlank()) prefs.pcTailscaleIp = ts
            if (bt.isNotBlank()) prefs.pcBtMac = bt
            if (fPort in 1024..65535) prefs.filePort = fPort
            if (connectedPcName.isNotBlank()) prefs.pcName = connectedPcName
        }

        Log.i("BrokenPhone", "Connected via ${newLink.kind} to $connectedPcName")
        startReader()
        onConnectionChanged(true, newLink.kind, connectedPcName, measuredRttMs)
        onPacketFromPc(ack)
        Thread({ ensureCompanionLanes() }, "BrokenPhone-CompInit").apply {
            isDaemon = true
            start()
        }
    }

    private fun ensureCompanionLanes() {
        val primary = activeLink ?: return
        if (primary.kind == TransportKind.BLUETOOTH) return // BT uses single RFCOMM stream
        val host = when (primary.kind) {
            TransportKind.USB -> "127.0.0.1"
            TransportKind.LAN -> activeHostIp.ifBlank { prefs.pcLanIp }
            TransportKind.TAILSCALE -> activeHostIp.ifBlank { prefs.pcTailscaleIp }
            else -> ""
        }
        if (host.isBlank()) return

        // For LAN / Tailscale (UDP primary), open persistent TCP Data lane on tcpPort (48821)
        if ((primary.kind == TransportKind.LAN || primary.kind == TransportKind.TAILSCALE) && dataLink == null) {
            connectCompanionTcp(host, prefs.tcpPort, primary.kind, "DATA")
        }
        // For USB / LAN / Tailscale, open dedicated parallel Bulk File TCP lane on filePort (48823)
        if (fileLink == null && prefs.filePort in 1024..65535) {
            connectCompanionTcp(host, prefs.filePort, primary.kind, "FILE")
        }
    }

    private fun connectCompanionTcp(host: String, port: Int, kind: TransportKind, channel: String) {
        val sock = Socket()
        try {
            sock.tcpNoDelay = true
            sock.sendBufferSize = 512 * 1024
            sock.receiveBufferSize = 512 * 1024
            sock.connect(InetSocketAddress(host, port), 800)
            sock.soTimeout = 1200
            val out = sock.getOutputStream()
            val inp = sock.getInputStream()
            out.write(buildHello(kind, channel).serialize())
            out.flush()
            val ack = BmicPacket.readFromStream(inp)
            if (ack == null || ack.type != ProtocolConstants.TYPE_HELLO_ACK) {
                sock.close()
                return
            }
            sock.soTimeout = 0
            val link = StreamLink(kind, out) { try { sock.close() } catch (_: Throwable) {} }
            if (channel == "DATA") {
                val prev = dataLink
                dataLink = link
                try { prev?.close() } catch (_: Throwable) {}
                startCompanionReader(link, inp, isFileLane = false)
            } else {
                val prev = fileLink
                fileLink = link
                try { prev?.close() } catch (_: Throwable) {}
                startCompanionReader(link, inp, isFileLane = true)
            }
            Log.i("BrokenPhone", "Companion $channel lane connected ($kind -> $host:$port)")
            onPacketFromPc(ack)
        } catch (_: Throwable) {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    private fun startCompanionReader(link: ActiveLink, input: InputStream, isFileLane: Boolean) {
        val name = if (isFileLane) "BrokenPhone-FileRx" else "BrokenPhone-DataRx"
        val t = Thread({
            while (running.get() && (if (isFileLane) fileLink === link else dataLink === link)) {
                val pkt = try { BmicPacket.readFromStream(input) } catch (_: Throwable) { null }
                if (pkt == null) break
                handleIncoming(pkt)
            }
            if (isFileLane && fileLink === link) {
                fileLink = null
                try { link.close() } catch (_: Throwable) {}
            } else if (!isFileLane && dataLink === link) {
                dataLink = null
                try { link.close() } catch (_: Throwable) {}
            }
        }, name).apply {
            isDaemon = true
            start()
        }
        if (isFileLane) fileReaderThread = t else dataReaderThread = t
    }

    private fun closeCompanionLinks() {
        val d = dataLink
        dataLink = null
        try { d?.close() } catch (_: Throwable) {}
        val f = fileLink
        fileLink = null
        try { f?.close() } catch (_: Throwable) {}
    }

    private fun startUdpReader(link: ActiveLink, sock: DatagramSocket) {
        readerThread = Thread({
            val buf = ByteArray(8192)
            while (running.get() && activeLink === link) {
                try {
                    val dp = DatagramPacket(buf, buf.size)
                    sock.receive(dp)
                    val pkt = BmicPacket.parse(dp.data, dp.length) ?: continue
                    handleIncoming(pkt)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Throwable) {
                    break
                }
            }
        }, "BrokenPhone-UdpRx").apply {
            isDaemon = true
            start()
        }
    }

    private fun startStreamReader(link: ActiveLink, input: InputStream) {
        readerThread = Thread({
            while (running.get() && activeLink === link) {
                val pkt = try { BmicPacket.readFromStream(input) } catch (_: Throwable) { null }
                if (pkt == null) break
                handleIncoming(pkt)
            }
            if (activeLink === link) {
                closeActiveLink()
                onConnectionChanged(false, TransportKind.NONE, "", 0.0)
            }
        }, "BrokenPhone-StreamRx").apply {
            isDaemon = true
            start()
        }
    }

    private fun handleIncoming(pkt: BmicPacket) {
        val now = SystemClock.elapsedRealtime()
        lastRxMs = now
        when (pkt.type) {
            ProtocolConstants.TYPE_PING -> {
                lastPcPingMs = now
                sendPacket(BmicPacket.createPong(pkt.payload, nextSeq()))
                // Self-healing: extract desired role/capture state embedded in PC's 1s heartbeat!
                val roleActive = (pkt.flags and ProtocolConstants.FLAG_ROLE_ACTIVE) != 0
                val wantCapture = (pkt.flags and ProtocolConstants.FLAG_PC_WANT_CAPTURE) != 0
                if ((pkt.flags and (ProtocolConstants.FLAG_ROLE_ACTIVE or ProtocolConstants.FLAG_PC_WANT_CAPTURE)) != 0 || pkt.flags == 0) {
                    onHeartbeatFlags(roleActive, wantCapture)
                }
            }
            ProtocolConstants.TYPE_PONG -> {
                if (pkt.payload.size >= 8) {
                    val sentUs = ByteBuffer.wrap(pkt.payload).order(ByteOrder.LITTLE_ENDIAN).long
                    val nowUs = SystemClock.elapsedRealtimeNanos() / 1000L
                    val rtt = (nowUs - sentUs) / 1000.0
                    if (rtt in 0.0..5000.0) {
                        measuredRttMs = if (measuredRttMs == 0.0) rtt else measuredRttMs * 0.7 + rtt * 0.3
                        onConnectionChanged(true, currentTransport, connectedPcName, measuredRttMs)
                    }
                }
            }
            ProtocolConstants.TYPE_GOODBYE -> {
                val reason = pkt.payloadAsJson()?.optString("reason", "") ?: ""
                Log.i("BrokenPhone", "Received GOODBYE from PC (reason='$reason'); reconnecting immediately")
                closeActiveLink()
                onConnectionChanged(false, TransportKind.NONE, "", 0.0)
                if (reason.equals("REHELLO_REQUIRED", ignoreCase = true) || reason.isBlank()) {
                    triggerImmediateReconnect()
                }
            }
            else -> {
                lastPcPingMs = now
                onPacketFromPc(pkt)
            }
        }
    }

    private fun closeActiveLink() {
        closeCompanionLinks()
        val link = activeLink
        activeLink = null
        try { link?.close() } catch (_: Throwable) {}
    }

    /** Checks wlan0 / allNetworks so LAN Wi-Fi is detected even when Tailscale VPN is active! */
    @Suppress("DEPRECATION")
    private fun hasWifiInterface(): Boolean {
        if (getLocalWifiSubnetPrefix() != null) return true
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun registerNetworkCallback() {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    networkChangedFlag.set(true)
                }
                override fun onLost(network: Network) {
                    networkChangedFlag.set(true)
                }
            }
            netCallback = cb
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb)
        } catch (_: Throwable) {}
    }

    private fun unregisterNetworkCallback() {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            netCallback?.let { cm.unregisterNetworkCallback(it) }
        } catch (_: Throwable) {}
        netCallback = null
    }

    private fun nextSeq(): Int = txSeq.getAndIncrement() and 0xFFFF

    private class UdpLink(
        override val kind: TransportKind,
        private val sock: DatagramSocket,
        private val addr: InetAddress,
        private val port: Int
    ) : ActiveLink {
        override fun send(packet: BmicPacket): Boolean = try {
            val data = packet.serialize()
            sock.send(DatagramPacket(data, data.size, addr, port))
            true
        } catch (_: Throwable) {
            false
        }

        override fun close() {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    private class StreamLink(
        override val kind: TransportKind,
        private val out: OutputStream,
        private val closer: () -> Unit
    ) : ActiveLink {
        override fun send(packet: BmicPacket): Boolean = try {
            out.write(packet.serialize())
            out.flush()
            true
        } catch (_: Throwable) {
            false
        }

        override fun close() = closer()
    }
}
