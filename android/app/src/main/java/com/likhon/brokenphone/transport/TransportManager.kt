package com.likhon.brokenphone.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.likhon.brokenphone.BuildConfig
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.protocol.BmicPacket
import com.likhon.brokenphone.protocol.ProtocolConstants
import com.likhon.brokenphone.root.RootHelper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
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

enum class LanInterfaceType(val label: String) {
    WIFI("Wi-Fi"),
    HOTSPOT("Hotspot"),
    OTHER("LAN")
}

interface ActiveLink {
    val kind: TransportKind
    fun send(packet: BmicPacket): Boolean
    fun close()
}

/**
 * 4-Tier Zero-Conflict Multi-Transport Manager:
 * Priority: 1. USB (ADB reverse TCP) -> 2. LAN (Wi-Fi / Hotspot per user preference, socket-bound) ->
 *           3. Tailscale UDP -> 4. Bluetooth Classic RFCOMM (bounded timeout, non-blocking).
 *
 * Key reliability guarantees:
 * - Binds LAN UDP & companion TCP sockets explicitly to the Android Wi-Fi Network / local IPv4 interface
 *   so concurrent Wi-Fi + Mobile Hotspot + Mobile Data + Tailscale VPN never misroute or stall packets.
 * - Immediately tears down dead LAN sockets on Wi-Fi drop / IP change / send failure and reconnects in <200ms.
 * - Remembers recent PC LAN IPs across both Router Wi-Fi and Mobile Hotspot subnets for instant switching.
 * - Prefers the actual replying IPv4 source address on LAN discovery so stale PC IPs never hijack probing.
 * - Enforces a strict 2.5s watchdog around Bluetooth RFCOMM connect/handshake and runs companion lanes
 *   asynchronously so nothing can freeze the supervisor loop.
 */
class TransportManager(
    private val context: Context,
    private val prefs: PrefsManager,
    private val onPacketFromPc: (BmicPacket) -> Unit,
    private val onHeartbeatFlags: (roleActive: Boolean, pcWantCapture: Boolean) -> Unit,
    private val onConnectionChanged: (connected: Boolean, transport: TransportKind, pcName: String, rttMs: Double) -> Unit,
    private val onWakeSignal: () -> Unit = {},
    private val onReliableLaneReady: () -> Unit = {}
) {
    private data class LanInterfaceCandidate(
        val name: String,
        val type: LanInterfaceType,
        val localAddr: Inet4Address,
        val prefixLen: Int,
        val broadcastAddr: InetAddress?,
        val network: Network?
    )

    private val running = AtomicBoolean(false)
    private val sessionEpoch = AtomicInteger(0)
    private val sendLock = Any()
    private val dataSendLock = Any()
    private val fileSendLock = Any()
    private val wakeMonitor = Object()
    private val txSeq = AtomicInteger(0)
    private val companionInFlight = AtomicBoolean(false)
    private val forceLanReprobeFlag = AtomicBoolean(false)

    @Volatile private var activeLink: ActiveLink? = null
    @Volatile private var activeLanType: LanInterfaceType? = null
    @Volatile private var activeLocalAddr: Inet4Address? = null
    @Volatile private var activeBoundNetwork: Network? = null
    @Volatile private var dataLink: ActiveLink? = null
    @Volatile private var fileLink: ActiveLink? = null
    @Volatile private var dataLinkConnectedMs: Long = 0L
    @Volatile private var fileLinkConnectedMs: Long = 0L
    @Volatile private var activeHostIp: String = ""
    @Volatile private var readerThread: Thread? = null
    @Volatile private var dataReaderThread: Thread? = null
    @Volatile private var fileReaderThread: Thread? = null
    @Volatile private var managerThread: Thread? = null
    @Volatile private var tcpWakeServer: ServerSocket? = null
    @Volatile private var tcpWakeThread: Thread? = null
    @Volatile private var udpWakeSocket: DatagramSocket? = null
    @Volatile private var udpWakeThread: Thread? = null
    @Volatile private var pendingBtSocket: BluetoothSocket? = null
    @Volatile private var lastRxMs: Long = 0L
    @Volatile private var lastPcPingMs: Long = 0L
    @Volatile private var lastBleSeenMs: Long = 0L
    @Volatile private var lastBtProbeMs: Long = 0L
    @Volatile private var consecutiveSendFailures: Int = 0
    @Volatile private var measuredRttMs: Double = 0.0
    @Volatile private var connectedPcName: String = ""
    @Volatile private var connectedPcId: String = ""
    @Volatile private var pcRecvClipboardFlag: Boolean = true
    @Volatile private var pcRecvFilesFlag: Boolean = true
    @Volatile private var pcRecvMicFlag: Boolean = true
    @Volatile private var localHotspotActiveProvider: () -> Boolean = { false }
    private val networkChangedFlag = AtomicBoolean(false)
    private val lastArpSeedByTarget = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var rootArpDisabledUntilMs: Long = 0L

    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var apReceiver: BroadcastReceiver? = null

    val isConnected: Boolean get() = activeLink != null && (SystemClock.elapsedRealtime() - lastRxMs) < 22_000L
    val currentTransport: TransportKind get() = if (isConnected) (activeLink?.kind ?: TransportKind.NONE) else TransportKind.NONE
    val currentLanType: LanInterfaceType? get() = if (isConnected && activeLink?.kind == TransportKind.LAN) activeLanType else null
    val currentTransportLabel: String
        get() = when {
            !isConnected -> TransportKind.NONE.label
            activeLink?.kind == TransportKind.LAN -> activeLanType?.label ?: TransportKind.LAN.label
            else -> activeLink?.kind?.label ?: TransportKind.NONE.label
        }
    val hasReliableDataLane: Boolean get() = dataLink != null || (activeLink?.kind == TransportKind.USB || activeLink?.kind == TransportKind.BLUETOOTH)
    val hasBulkFileLane: Boolean get() = fileLink != null || hasReliableDataLane
    val rttMs: Double get() = measuredRttMs
    val pcName: String get() = if (isConnected) connectedPcName else ""
    val pcId: String get() = if (isConnected) connectedPcId else ""
    val pcAcceptsClipboard: Boolean get() = pcRecvClipboardFlag
    val pcAcceptsFiles: Boolean get() = pcRecvFilesFlag
    val pcAcceptsMic: Boolean get() = pcRecvMicFlag

    fun setLocalHotspotActiveProvider(provider: () -> Boolean) {
        localHotspotActiveProvider = provider
    }

    fun updatePcCapabilitiesFromJson(caps: JSONObject?) {
        if (caps == null) return
        pcRecvClipboardFlag = caps.optBoolean("recvClipboard", pcRecvClipboardFlag)
        pcRecvFilesFlag = caps.optBoolean("recvFiles", pcRecvFilesFlag)
        pcRecvMicFlag = caps.optBoolean("recvMic", pcRecvMicFlag)
        val pid = caps.optString("deviceId", "").trim()
        if (pid.isNotBlank()) connectedPcId = pid
    }

    fun sendLocalCapabilitiesNow() {
        if (!isConnected) return
        val pkt = BmicPacket.createJson(
            ProtocolConstants.TYPE_PEER_CAPS,
            prefs.buildCapabilitiesJson(hotspotActive = localHotspotActiveProvider()),
            nextSeq()
        )
        if (!sendReliablePacket(pkt)) sendPacket(pkt)
    }

    fun notifyBleBeaconSeen(lanIp: String, udpPort: Int) {
        lastBleSeenMs = SystemClock.elapsedRealtime()
        if (lanIp.isNotBlank()) {
            prefs.rememberPcLanIp(lanIp)
            if (prefs.pcLanIp.isBlank() || !isConnected) {
                prefs.pcLanIp = lanIp
            }
            if (udpPort in 1024..65535) {
                prefs.udpPort = udpPort
            }
        }
        val cur = activeLink?.kind
        if (!isConnected || (cur != TransportKind.USB && cur != TransportKind.LAN)) {
            triggerImmediateReconnect()
        }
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
        val epoch = sessionEpoch.incrementAndGet()
        lastBtProbeMs = 0L
        consecutiveSendFailures = 0
        networkChangedFlag.set(true)
        registerNetworkCallback()
        registerHotspotReceiver()
        startWakeListeners()
        managerThread = Thread({ supervisorLoop(epoch) }, "BrokenPhone-TransportSup").apply {
            isDaemon = true
            start()
        }
    }

    fun stop(reason: String = "USER_OFF") {
        if (!running.compareAndSet(true, false)) return
        sessionEpoch.incrementAndGet()
        unregisterNetworkCallback()
        unregisterHotspotReceiver()
        stopWakeListeners()
        abortPendingBtConnect()

        // Send GOODBYE off-thread so calling stop() on Android's Main Thread never blocks or throws NetworkOnMainThreadException
        val linkToClose = detachActiveLink()
        if (linkToClose != null) {
            val goodbyePkt = BmicPacket.createJson(
                ProtocolConstants.TYPE_GOODBYE,
                JSONObject().put("reason", reason),
                nextSeq()
            )
            Thread({
                try {
                    synchronized(sendLock) { linkToClose.send(goodbyePkt) }
                } catch (_: Throwable) {
                } finally {
                    try { linkToClose.close() } catch (_: Throwable) {}
                }
            }, "BrokenPhone-GoodbyeTx").apply {
                isDaemon = true
                start()
            }
        }

        synchronized(wakeMonitor) { wakeMonitor.notifyAll() }
        managerThread?.interrupt()
        managerThread = null
        onConnectionChanged(false, TransportKind.NONE, "", 0.0)
    }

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
        try { onWakeSignal() } catch (_: Throwable) {}

        // Format: BPHN_WAKE:<pcIp>:<udpPort>[:<pcLanMacWithHyphens>]
        val parts = raw.split(':')
        val cleanSource = sourceIp?.trim().orEmpty()
        val advertisedIp = parts.getOrNull(1)?.trim().orEmpty()
        val resolvedIp = when {
            isValidLanIpv4(cleanSource) -> cleanSource
            isTailscaleIpv4(cleanSource) -> cleanSource
            else -> advertisedIp
        }
        val advertisedPort = parts.getOrNull(2)?.trim()?.toIntOrNull()
        val wakeMac = prefs.normalizeLanMac(parts.getOrNull(3).orEmpty())

        if (resolvedIp.isNotBlank() && resolvedIp != "127.0.0.1") {
            if (isTailscaleIpv4(resolvedIp)) {
                prefs.pcTailscaleIp = resolvedIp
            } else if (isValidLanIpv4(resolvedIp)) {
                prefs.rememberPcLanIp(resolvedIp)
                if (wakeMac.isNotBlank()) {
                    prefs.rememberPcLanMac(resolvedIp, wakeMac)
                }
                if (!isConnected || prefs.pcLanIp.isBlank()) {
                    prefs.pcLanIp = resolvedIp
                }
            }
        }
        if (advertisedPort != null && advertisedPort in 1024..65535) {
            prefs.udpPort = advertisedPort
        }

        val macToSeed = if (isValidLanIpv4(resolvedIp)) {
            wakeMac.ifBlank { prefs.getPcLanMacForIp(resolvedIp) }
        } else {
            ""
        }

        Log.i("BrokenPhone", "Hardware Wake-on-Packet received from $resolvedIp (mac=$macToSeed, activeLink=${activeLink?.kind})")
        val link = activeLink
        if (link != null) {
            if (sendPacket(buildHello(link.kind))) {
                synchronized(wakeMonitor) { wakeMonitor.notifyAll() }
            } else {
                if (isValidLanIpv4(resolvedIp) && macToSeed.isNotBlank()) {
                    maybeSeedArpForPc(resolvedIp, macToSeed, reason = "WAKE_RECOVERY")
                }
                invalidateActiveLink("WAKE_SEND_FAIL")
                triggerImmediateReconnect(forceReprobeLan = true)
            }
        } else {
            // If PC -> Phone unicast wake arrived while phone is still disconnected, the PC's Wi-Fi NIC
            // (e.g. MediaTek MT7921) may be dropping incoming broadcast ARP requests (ReceivedBroadcastPackets=0).
            // Seeding the PC's MAC via root immediately unsticks ARP and restores bidirectional LAN + ADB in <50ms!
            if (isValidLanIpv4(resolvedIp) && macToSeed.isNotBlank()) {
                maybeSeedArpForPc(resolvedIp, macToSeed, reason = "WAKE")
            }
            triggerImmediateReconnect(forceReprobeLan = true)
        }
    }

    private fun resolveLinuxIfaceForIp(pcIp: String, preferredIface: String? = null): String {
        val pref = preferredIface?.trim().orEmpty()
        if (pref.isNotBlank() && !pref.equals("wifi", ignoreCase = true)) {
            return pref
        }
        val match = discoverLanInterfaces().firstOrNull { cand ->
            !cand.name.equals("wifi", ignoreCase = true) && sameSubnet(pcIp, cand.localAddr, cand.prefixLen)
        }
        return match?.name ?: "wlan0"
    }

    private fun maybeSeedArpForPc(
        pcIp: String,
        pcMac: String,
        reason: String,
        preferredIface: String? = null
    ): Boolean {
        if (!isValidLanIpv4(pcIp)) return false
        val cleanMac = prefs.normalizeLanMac(pcMac)
        if (cleanMac.isBlank()) return false

        val now = SystemClock.elapsedRealtime()
        if (now < rootArpDisabledUntilMs) return false

        val iface = resolveLinuxIfaceForIp(pcIp, preferredIface)
        val key = "$pcIp@$iface"
        val lastMs = lastArpSeedByTarget[key] ?: 0L
        if (now - lastMs < 4_000L) return false
        lastArpSeedByTarget[key] = now

        val res = RootHelper.seedArpNeighbor(pcIp, cleanMac, iface)
        if (res.ok) {
            prefs.rootDetectedCached = true
            Log.i("BrokenPhone", "ARP self-heal ($reason): seeded $pcIp -> $cleanMac on $iface")
            return true
        }

        // Non-rooted devices: back off for 5 minutes so we never spawn su repeatedly
        if (!RootHelper.isRootAvailable()) {
            rootArpDisabledUntilMs = now + 300_000L
        } else {
            Log.d("BrokenPhone", "ARP self-heal ($reason) skipped/failed on $iface: ${res.output}")
        }
        return false
    }

    private fun isTailscaleIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        return a == 100 && b in 64..127
    }

    private fun isValidLanIpv4(ip: String): Boolean {
        if (ip.isBlank() || ip == "127.0.0.1" || ip == "0.0.0.0" || ip.contains(':')) return false
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        val c = parts[2].toIntOrNull() ?: return false
        val d = parts[3].toIntOrNull() ?: return false
        if (a !in 1..254 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
        if (a == 127) return false
        if (a == 169 && b == 254) return false
        if (a == 100 && b in 64..127) return false
        return true
    }

    private fun isPrivateLanIpv4(addr: Inet4Address): Boolean {
        val b = addr.address
        val a = b[0].toInt() and 0xFF
        val c = b[1].toInt() and 0xFF
        return a == 10 || (a == 172 && c in 16..31) || (a == 192 && c == 168)
    }

    fun triggerImmediateReconnect(forceReprobeLan: Boolean = false) {
        if (forceReprobeLan) {
            forceLanReprobeFlag.set(true)
        }
        networkChangedFlag.set(true)
        abortPendingBtConnect()
        synchronized(wakeMonitor) { wakeMonitor.notifyAll() }
    }

    fun sendPacket(packet: BmicPacket): Boolean {
        val link = activeLink ?: return false
        synchronized(sendLock) {
            return link.send(packet)
        }
    }

    /**
     * Instant dual-lane clipboard text delivery:
     * - For small clips (payload <= 1150B) over UDP LAN/Tailscale, fires immediately on the warm UDP primary
     *   socket (~3-10ms, zero TCP RTO stall) AND also sends on TCP Data lane when available (PC deduplicates by clipId/SHA-256).
     * - Automatically invalidates dead TCP Data sockets on send failure and reconnects immediately.
     * - For large clips (>1150B) when TCP Data lane is momentarily down, synchronously establishes DATA lane once before sending.
     */
    fun sendClipboardTextPacket(packet: BmicPacket): Boolean {
        val primary = activeLink ?: return false
        if (primary.kind == TransportKind.USB || primary.kind == TransportKind.BLUETOOTH) {
            synchronized(sendLock) {
                return primary.send(packet)
            }
        }

        var sentUdp = false
        if (packet.payload.size <= 1150) {
            synchronized(sendLock) {
                sentUdp = primary.send(packet)
            }
        }

        val sentTcp = sendOnDataLaneOrReset(packet)
        if (sentTcp || sentUdp) {
            if (!sentTcp) scheduleCompanionLanes(sessionEpoch.get())
            return true
        }

        // Large text clip (>1150B) while DATA lane is momentarily absent: establish DATA lane immediately and retry once
        val epoch = sessionEpoch.get()
        if (running.get() && activeLink === primary) {
            ensureCompanionLanes(epoch)
            return sendOnDataLaneOrReset(packet)
        }
        return false
    }

    private fun sendOnDataLaneOrReset(packet: BmicPacket): Boolean {
        val d = dataLink ?: return false
        val ok = synchronized(dataSendLock) { d.send(packet) }
        if (ok) return true
        if (dataLink === d) {
            dataLink = null
            dataLinkConnectedMs = 0L
            try { d.close() } catch (_: Throwable) {}
            scheduleCompanionLanes(sessionEpoch.get())
        }
        return false
    }

    /** Ensures the TCP DATA companion lane is connected before a multi-chunk clipboard image upload. */
    fun ensureDataLaneReady(): Boolean {
        if (hasReliableDataLane) return true
        val primary = activeLink ?: return false
        if (primary.kind == TransportKind.USB || primary.kind == TransportKind.BLUETOOTH) return true
        val epoch = sessionEpoch.get()
        if (!running.get()) return false
        ensureCompanionLanes(epoch)
        return hasReliableDataLane
    }

    /** Sends a packet reliably over the companion TCP Data lane (or USB/BT stream). */
    fun sendReliablePacket(packet: BmicPacket): Boolean {
        if (sendOnDataLaneOrReset(packet)) return true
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
            val ok = synchronized(fileSendLock) { f.send(packet) }
            if (ok) return true
            if (fileLink === f) {
                fileLink = null
                fileLinkConnectedMs = 0L
                try { f.close() } catch (_: Throwable) {}
                scheduleCompanionLanes(sessionEpoch.get())
            }
        }
        return sendReliablePacket(packet)
    }

    fun nextSequence(): Int = nextSeq()

    private fun effectivePriority(kind: TransportKind?, lanType: LanInterfaceType?): Int {
        if (kind == null || kind == TransportKind.NONE) return 0
        return when (kind) {
            TransportKind.USB -> 50
            TransportKind.LAN -> {
                val mode = prefs.lanInterfaceMode
                when (mode) {
                    "HOTSPOT_FIRST" -> if (lanType == LanInterfaceType.HOTSPOT) 40 else 30
                    "WIFI_ONLY" -> if (lanType == LanInterfaceType.HOTSPOT) 0 else 40
                    else -> if (lanType == LanInterfaceType.HOTSPOT) 30 else 40 // WIFI_FIRST
                }
            }
            TransportKind.TAILSCALE -> 20
            TransportKind.BLUETOOTH -> 10
            TransportKind.NONE -> 0
        }
    }

    private fun supervisorLoop(epoch: Int) {
        var loopCount = 0
        while (running.get() && sessionEpoch.get() == epoch) {
            try {
                val now = SystemClock.elapsedRealtime()
                val link = activeLink

                val netChanged = networkChangedFlag.getAndSet(false)
                val forceReprobe = forceLanReprobeFlag.getAndSet(false)

                // Check immediate validity of active LAN link on network/preference changes
                if (link != null && link.kind == TransportKind.LAN) {
                    val hotspotDisallowed = activeLanType == LanInterfaceType.HOTSPOT && prefs.lanInterfaceMode == "WIFI_ONLY"
                    val localAddrGone = activeLocalAddr?.let { !isLocalIpv4StillUp(it) } == true
                    val deadAfterNetChange = (netChanged || forceReprobe) && (now - lastRxMs) > 3_000L
                    if (hotspotDisallowed || localAddrGone || deadAfterNetChange) {
                        Log.i(
                            "BrokenPhone",
                            "Resetting LAN link immediately (hotspotDisallowed=$hotspotDisallowed, localAddrGone=$localAddrGone, deadAfterNetChange=$deadAfterNetChange)"
                        )
                        invalidateActiveLink("LAN_TOPOLOGY_CHANGE")
                    }
                }

                // Require two-way liveness so a half-open zombie socket never stays stuck in Standby
                val curLink = activeLink
                val staleRx = curLink != null && (now - lastRxMs) > 20_000L
                val stalePcPing = curLink != null && lastPcPingMs > 0L && (now - lastPcPingMs) > 15_000L
                val tailscaleDisallowed = curLink?.kind == TransportKind.TAILSCALE && !prefs.remoteTailscaleMode
                if (staleRx || stalePcPing || tailscaleDisallowed) {
                    Log.w("BrokenPhone", "Link reset on ${curLink?.kind} (staleRx=$staleRx, stalePcPing=$stalePcPing, tsOff=$tailscaleDisallowed)")
                    invalidateActiveLink("STALE_OR_DISALLOWED")
                }

                val connected = activeLink != null
                val shouldProbeHigher = !connected || netChanged || forceReprobe || (loopCount % 6 == 0)

                if (shouldProbeHigher && running.get() && sessionEpoch.get() == epoch) {
                    attemptConnectOrUpgrade(epoch, allowSameTierReprobe = forceReprobe || (netChanged && (now - lastRxMs) > 2_500L))
                }

                if (activeLink != null && running.get() && sessionEpoch.get() == epoch) {
                    val nowUs = SystemClock.elapsedRealtimeNanos() / 1000L
                    val sentOk = sendPacket(BmicPacket.createPing(nowUs, nextSeq()))
                    if (!sentOk) {
                        consecutiveSendFailures++
                        val maxFail = if (activeLink is StreamLink) 1 else 2
                        if (consecutiveSendFailures >= maxFail) {
                            Log.w("BrokenPhone", "Consecutive PING send failures ($consecutiveSendFailures) on ${activeLink?.kind}; resetting link")
                            invalidateActiveLink("PING_SEND_FAIL")
                            networkChangedFlag.set(true)
                        }
                    } else {
                        consecutiveSendFailures = 0
                        if (loopCount % 2 == 0) {
                            scheduleCompanionLanes(epoch)
                        }
                    }
                }

                loopCount++
                val waitMs = if (activeLink != null) 1000L else 700L
                synchronized(wakeMonitor) {
                    if (running.get() && sessionEpoch.get() == epoch && !networkChangedFlag.get() && !forceLanReprobeFlag.get()) {
                        wakeMonitor.wait(waitMs)
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (_: Throwable) {
                try { Thread.sleep(600L) } catch (_: InterruptedException) { break }
            }
        }
    }

    private fun attemptConnectOrUpgrade(epoch: Int, allowSameTierReprobe: Boolean = false) {
        if (!running.get() || sessionEpoch.get() != epoch) return
        val currentPrio = effectivePriority(activeLink?.kind, activeLanType)

        // 1. USB ADB reverse (127.0.0.1:tcpPort)
        if (currentPrio < effectivePriority(TransportKind.USB, null)) {
            if (tryConnectTcp("127.0.0.1", prefs.tcpPort, TransportKind.USB, epoch)) return
        }

        // 2. LAN interfaces (Wi-Fi Station + Mobile Hotspot/Tether, ordered by prefs.lanInterfaceMode)
        val lanCandidates = discoverLanInterfaces()
        for (iface in lanCandidates) {
            if (!running.get() || sessionEpoch.get() != epoch) return
            val candPrio = effectivePriority(TransportKind.LAN, iface.type)
            val shouldTry = if (allowSameTierReprobe) candPrio >= currentPrio else candPrio > currentPrio
            if (!shouldTry || candPrio <= 0) continue

            if (tryConnectLanOnInterface(iface, epoch)) return
        }

        // 2b. Fallback for routed/cross-subnet LAN (or Android Emulator 10.0.2.2) when saved pcLanIp didn't match local /24
        val primaryIface = lanCandidates.firstOrNull()
        val savedLan = prefs.pcLanIp
        if (primaryIface != null && isValidLanIpv4(savedLan)) {
            val candPrio = effectivePriority(TransportKind.LAN, primaryIface.type)
            val shouldTry = if (allowSameTierReprobe) candPrio >= currentPrio else candPrio > currentPrio
            if (shouldTry && candPrio > 0 && !sameSubnet(savedLan, primaryIface.localAddr, primaryIface.prefixLen)) {
                if (tryConnectUdp(savedLan, prefs.udpPort, TransportKind.LAN, maxAttempts = 1, iface = primaryIface, epoch = epoch, timeoutMs = 350)) {
                    return
                }
            }
        }

        // 3. Tailscale UDP (only probe when a Tailscale/VPN interface is actually up so we never waste 2.4s offline!)
        val tsIp = prefs.pcTailscaleIp
        val hasTsIface = hasTailscaleOrVpnInterface()
        if (currentPrio < effectivePriority(TransportKind.TAILSCALE, null) && tsIp.isNotBlank() && prefs.remoteTailscaleMode && hasTsIface) {
            val attempts = if (lanCandidates.isEmpty()) 3 else 2
            val timeout = if (lanCandidates.isEmpty()) 750 else 500
            if (tryConnectUdp(tsIp, prefs.udpPort, TransportKind.TAILSCALE, maxAttempts = attempts, iface = null, epoch = epoch, timeoutMs = timeout)) {
                return
            }
        }

        // 4. Bluetooth Classic RFCOMM (cooldowned & bounded by a 2.5s watchdog so it NEVER freezes Wi-Fi probing!)
        if (currentPrio < effectivePriority(TransportKind.BLUETOOTH, null)) {
            val now = SystemClock.elapsedRealtime()
            val btCooldownMs = if (lanCandidates.isNotEmpty() || (prefs.remoteTailscaleMode && hasTsIface)) 10_000L else 3_000L
            if (now - lastBtProbeMs >= btCooldownMs) {
                lastBtProbeMs = now
                if (tryConnectBluetoothRfcomm(epoch)) return
            }
        }
    }

    private fun tryConnectLanOnInterface(iface: LanInterfaceCandidate, epoch: Int): Boolean {
        // Phase A: Instant connect (<15ms) to any remembered PC LAN IP on this exact interface's subnet!
        val candidates = linkedSetOf<String>()
        if (isValidLanIpv4(prefs.pcLanIp) && sameSubnet(prefs.pcLanIp, iface.localAddr, iface.prefixLen)) {
            candidates.add(prefs.pcLanIp)
        }
        for (recent in prefs.recentPcLanIps) {
            if (isValidLanIpv4(recent) && sameSubnet(recent, iface.localAddr, iface.prefixLen)) {
                candidates.add(recent)
            }
        }

        for (host in candidates) {
            if (!running.get() || sessionEpoch.get() != epoch) return false
            if (tryConnectUdp(host, prefs.udpPort, TransportKind.LAN, maxAttempts = 1, iface = iface, epoch = epoch, timeoutMs = 350)) {
                return true
            }
            // If direct LAN HELLO failed (e.g. PC Wi-Fi NIC dropped our broadcast ARP request),
            // seed the remembered PC MAC via root and immediately retry once before falling back to /24 discovery!
            val savedMac = prefs.getPcLanMacForIp(host)
            if (savedMac.isNotBlank() &&
                running.get() &&
                sessionEpoch.get() == epoch &&
                maybeSeedArpForPc(host, savedMac, reason = "LAN_PROBE_FAIL", preferredIface = iface.name)
            ) {
                if (tryConnectUdp(host, prefs.udpPort, TransportKind.LAN, maxAttempts = 1, iface = iface, epoch = epoch, timeoutMs = 400)) {
                    return true
                }
            }
        }

        // Phase B: Bound UDP broadcast + paced /24 discovery on this specific interface
        val discoveredIp = probeLanDiscoveryOnInterface(iface, epoch)
        if (!discoveredIp.isNullOrBlank() && running.get() && sessionEpoch.get() == epoch) {
            if (tryConnectUdp(discoveredIp, prefs.udpPort, TransportKind.LAN, maxAttempts = 2, iface = iface, epoch = epoch, timeoutMs = 350)) {
                return true
            }
        }
        return false
    }

    private fun createBoundDatagramSocket(iface: LanInterfaceCandidate?, forceUnbound: Boolean = false): DatagramSocket? {
        if (forceUnbound || iface == null) {
            return try {
                DatagramSocket().apply { reuseAddress = true }
            } catch (_: Throwable) {
                null
            }
        }
        return try {
            if (iface.network != null) {
                // Official Android Network-scoped binding: sets netd fwmark so packets strictly use Wi-Fi's routing table
                // even when Mobile Hotspot, Mobile Data, and Tailscale VPN are simultaneously active!
                val sock = DatagramSocket().apply { reuseAddress = true }
                try {
                    iface.network.bindSocket(sock)
                } catch (_: Throwable) {
                    try { sock.close() } catch (_: Throwable) {}
                    return DatagramSocket(null).apply {
                        reuseAddress = true
                        bind(InetSocketAddress(iface.localAddr, 0))
                    }
                }
                sock
            } else {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(iface.localAddr, 0))
                }
            }
        } catch (_: Throwable) {
            try {
                DatagramSocket().apply { reuseAddress = true }
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun probeLanDiscoveryOnInterface(iface: LanInterfaceCandidate, epoch: Int, forceUnbound: Boolean = false): String? {
        val sock = createBoundDatagramSocket(iface, forceUnbound = forceUnbound) ?: return null
        var anySendSucceeded = false
        return try {
            sock.use { s ->
                s.broadcast = true
                val req = ProtocolConstants.DISCOVERY_MAGIC.toByteArray(Charsets.UTF_8)
                val targets = linkedSetOf<InetAddress>()
                iface.broadcastAddr?.let { targets.add(it) }
                try { targets.add(InetAddress.getByName("255.255.255.255")) } catch (_: Throwable) {}

                val buf = ByteArray(2048)
                val resp = DatagramPacket(buf, buf.size)

                // Send 2 quick broadcast bursts (at t=0ms and t=100ms) and drain all replies up to 420ms
                for (burst in 0..1) {
                    if (!running.get() || sessionEpoch.get() != epoch) return null
                    for (target in targets) {
                        try {
                            s.send(DatagramPacket(req, req.size, target, ProtocolConstants.DEFAULT_DISCOVERY_PORT))
                            anySendSucceeded = true
                        } catch (_: Throwable) {}
                    }
                    if (!anySendSucceeded && burst == 0 && !forceUnbound && iface.network == null) {
                        return probeLanDiscoveryOnInterface(iface, epoch, forceUnbound = true)
                    }
                    val burstDeadline = SystemClock.elapsedRealtime() + if (burst == 0) 140L else 280L
                    while (running.get() && sessionEpoch.get() == epoch) {
                        val rem = (burstDeadline - SystemClock.elapsedRealtime()).toInt()
                        if (rem <= 0) break
                        s.soTimeout = rem.coerceIn(20, 280)
                        try {
                            s.receive(resp)
                            val found = parseDiscoveryReply(resp)
                            if (found != null) return found
                        } catch (_: java.net.SocketTimeoutException) {
                            break
                        }
                    }
                }

                // Fallback: Paced /24 unicast sweep in 32-host batches (avoids Linux kernel ARP gc_thresh1 overflow!)
                if (iface.prefixLen in 24..30) {
                    val b = iface.localAddr.address
                    val myHost = b[3].toInt() and 0xFF
                    var host = 1
                    while (host <= 254 && running.get() && sessionEpoch.get() == epoch) {
                        val batchEnd = minOf(host + 31, 254)
                        for (h in host..batchEnd) {
                            if (h == myHost) continue
                            try {
                                val targetIp = InetAddress.getByAddress(byteArrayOf(b[0], b[1], b[2], h.toByte()))
                                s.send(DatagramPacket(req, req.size, targetIp, ProtocolConstants.DEFAULT_DISCOVERY_PORT))
                            } catch (_: Throwable) {}
                        }
                        // Drain any immediate replies between batches (stops early the millisecond PC answers!)
                        val batchDeadline = SystemClock.elapsedRealtime() + 20L
                        while (running.get() && sessionEpoch.get() == epoch) {
                            val rem = (batchDeadline - SystemClock.elapsedRealtime()).toInt()
                            if (rem <= 0) break
                            s.soTimeout = rem.coerceAtLeast(5)
                            try {
                                s.receive(resp)
                                val found = parseDiscoveryReply(resp)
                                if (found != null) return found
                            } catch (_: java.net.SocketTimeoutException) {
                                break
                            }
                        }
                        host = batchEnd + 1
                    }

                    // Final drain window for late ARP replies (e.g. host .223)
                    val finalDeadline = SystemClock.elapsedRealtime() + 280L
                    while (running.get() && sessionEpoch.get() == epoch) {
                        val rem = (finalDeadline - SystemClock.elapsedRealtime()).toInt()
                        if (rem <= 0) break
                        s.soTimeout = rem.coerceIn(15, 280)
                        try {
                            s.receive(resp)
                            val found = parseDiscoveryReply(resp)
                            if (found != null) return found
                        } catch (_: java.net.SocketTimeoutException) {
                            break
                        }
                    }
                }
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseDiscoveryReply(resp: DatagramPacket): String? {
        return try {
            val json = JSONObject(String(resp.data, 0, resp.length, Charsets.UTF_8))
            if (!json.optBoolean("masterEnabled", true)) return null
            val sourceIp = resp.address?.hostAddress?.trim().orEmpty()
            val jsonLan = json.optString("lanIp", "").trim()
            // CRITICAL: Prefer the actual IPv4 address that just answered on this exact interface!
            val lan = when {
                isValidLanIpv4(sourceIp) -> sourceIp
                isValidLanIpv4(jsonLan) -> jsonLan
                else -> return null
            }
            val ts = json.optString("tailscaleIp", "").trim()
            val bt = json.optString("btMac", "").trim()
            val lanMac = prefs.normalizeLanMac(json.optString("lanMac", ""))
            val pcName = json.optString("pcName", "").trim()
            val udpPort = json.optInt("udpPort", ProtocolConstants.DEFAULT_UDP_PORT)
            val tcpPort = json.optInt("tcpPort", ProtocolConstants.DEFAULT_TCP_PORT)
            val filePort = json.optInt("filePort", ProtocolConstants.DEFAULT_FILE_PORT)

            prefs.pcLanIp = lan
            if (lanMac.isNotBlank()) prefs.rememberPcLanMac(lan, lanMac)
            if (isValidLanIpv4(jsonLan) && jsonLan != lan) prefs.rememberPcLanIp(jsonLan)
            if (ts.isNotBlank()) prefs.pcTailscaleIp = ts
            if (bt.isNotBlank()) prefs.pcBtMac = bt
            if (pcName.isNotBlank()) prefs.pcName = pcName
            if (udpPort in 1024..65535) prefs.udpPort = udpPort
            if (tcpPort in 1024..65535) prefs.tcpPort = tcpPort
            if (filePort in 1024..65535) prefs.filePort = filePort

            Log.i("BrokenPhone", "Discovered PC '$pcName' via $lan (jsonLan=$jsonLan, TS=$ts, BT=$bt)")
            lan
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun discoverLanInterfaces(): List<LanInterfaceCandidate> {
        val wifiByIp = linkedMapOf<String, Pair<Network, Int>>()
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    continue
                }
                val lp: LinkProperties = cm.getLinkProperties(net) ?: continue
                for (la in lp.linkAddresses) {
                    val addr = la.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ipStr = addr.hostAddress ?: continue
                        if (!isTailscaleIpv4(ipStr) && !ipStr.startsWith("169.254.")) {
                            wifiByIp[ipStr] = net to la.prefixLength
                        }
                    }
                }
            }
        } catch (_: Throwable) {}

        val candidates = mutableListOf<LanInterfaceCandidate>()
        val seenIps = hashSetOf<String>()

        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name.lowercase()
                if (isExcludedInterfaceName(name)) continue

                for (ia in ni.interfaceAddresses) {
                    val addr = ia.address
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val ipStr = addr.hostAddress ?: continue
                    if (ipStr.startsWith("169.254.") || isTailscaleIpv4(ipStr)) continue
                    if (!seenIps.add(ipStr)) continue

                    val wifiEntry = wifiByIp[ipStr]
                    val prefixLen = wifiEntry?.second
                        ?: ia.networkPrefixLength.toInt().takeIf { it in 8..30 }
                        ?: 24
                    val bcast = ia.broadcast ?: computeBroadcast(addr, prefixLen)

                    val type = when {
                        wifiEntry != null -> LanInterfaceType.WIFI
                        name.startsWith("eth") -> LanInterfaceType.OTHER
                        isHotspotOrTetherInterfaceName(name) && isPrivateLanIpv4(addr) -> LanInterfaceType.HOTSPOT
                        else -> continue
                    }

                    candidates.add(
                        LanInterfaceCandidate(
                            name = ni.name,
                            type = type,
                            localAddr = addr,
                            prefixLen = prefixLen,
                            broadcastAddr = bcast,
                            network = wifiEntry?.first
                        )
                    )
                }
            }
        } catch (_: Throwable) {}

        // Ensure ConnectivityManager TRANSPORT_WIFI addresses are included even if NetworkInterface omitted them
        for ((ipStr, pair) in wifiByIp) {
            if (!seenIps.add(ipStr)) continue
            try {
                val addr = InetAddress.getByName(ipStr) as? Inet4Address ?: continue
                val prefixLen = pair.second.takeIf { it in 8..30 } ?: 24
                candidates.add(
                    LanInterfaceCandidate(
                        name = "wifi",
                        type = LanInterfaceType.WIFI,
                        localAddr = addr,
                        prefixLen = prefixLen,
                        broadcastAddr = computeBroadcast(addr, prefixLen),
                        network = pair.first
                    )
                )
            } catch (_: Throwable) {}
        }

        val mode = prefs.lanInterfaceMode
        val filtered = if (mode == "WIFI_ONLY") {
            candidates.filter { it.type != LanInterfaceType.HOTSPOT }
        } else {
            candidates
        }

        return filtered.sortedBy { c ->
            when (mode) {
                "HOTSPOT_FIRST" -> when (c.type) {
                    LanInterfaceType.HOTSPOT -> 0
                    LanInterfaceType.WIFI -> 1
                    LanInterfaceType.OTHER -> 2
                }
                else -> when (c.type) { // WIFI_FIRST / WIFI_ONLY
                    LanInterfaceType.WIFI -> 0
                    LanInterfaceType.OTHER -> 1
                    LanInterfaceType.HOTSPOT -> 2
                }
            }
        }
    }

    private fun isExcludedInterfaceName(lowerName: String): Boolean {
        return lowerName.startsWith("rmnet")
            || lowerName.startsWith("v4-rmnet")
            || lowerName.startsWith("ccmni")
            || lowerName.startsWith("pdp")
            || lowerName.startsWith("wwan")
            || lowerName.startsWith("tun")
            || lowerName.startsWith("tap")
            || lowerName.startsWith("ppp")
            || lowerName.startsWith("wg")
            || lowerName.startsWith("tailscale")
            || lowerName.startsWith("clat")
            || lowerName.startsWith("dummy")
            || lowerName.startsWith("sit")
            || lowerName.startsWith("ip6tnl")
            || lowerName.startsWith("epdg")
            || lowerName == "lo"
    }

    private fun isHotspotOrTetherInterfaceName(lowerName: String): Boolean {
        return lowerName.startsWith("wlan")
            || lowerName.startsWith("swlan")
            || lowerName.startsWith("ap")
            || lowerName.startsWith("softap")
            || lowerName.startsWith("rndis")
            || lowerName.startsWith("usb")
            || lowerName.startsWith("tether")
            || lowerName.startsWith("ncm")
    }

    private fun computeBroadcast(addr: Inet4Address, prefixLen: Int): InetAddress? {
        return try {
            val bits = ipv4ToInt(addr.address)
            val p = prefixLen.coerceIn(8, 30)
            val mask = -1 shl (32 - p)
            val bcast = bits or mask.inv()
            InetAddress.getByAddress(
                byteArrayOf(
                    ((bcast ushr 24) and 0xFF).toByte(),
                    ((bcast ushr 16) and 0xFF).toByte(),
                    ((bcast ushr 8) and 0xFF).toByte(),
                    (bcast and 0xFF).toByte()
                )
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun sameSubnet(ipStr: String, localAddr: Inet4Address, prefixLen: Int): Boolean {
        val parts = ipStr.trim().split('.')
        if (parts.size != 4) return false
        val targetBytes = ByteArray(4)
        for (i in 0..3) {
            val v = parts[i].toIntOrNull() ?: return false
            if (v !in 0..255) return false
            targetBytes[i] = v.toByte()
        }
        val p = prefixLen.coerceIn(8, 30)
        val mask = -1 shl (32 - p)
        return (ipv4ToInt(targetBytes) and mask) == (ipv4ToInt(localAddr.address) and mask)
    }

    private fun ipv4ToInt(b: ByteArray): Int =
        ((b[0].toInt() and 0xFF) shl 24) or
            ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or
            (b[3].toInt() and 0xFF)

    private fun isLocalIpv4StillUp(target: Inet4Address): Boolean {
        return try {
            val targetHost = target.hostAddress ?: return false
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) {
                    val a = ia.address
                    if (a is Inet4Address && a.hostAddress == targetHost) return true
                }
            }
            false
        } catch (_: Throwable) {
            true
        }
    }

    @Suppress("DEPRECATION")
    private fun hasTailscaleOrVpnInterface(): Boolean {
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) {
                    val a = ia.address
                    if (a is Inet4Address && isTailscaleIpv4(a.hostAddress.orEmpty())) return true
                }
            }
        } catch (_: Throwable) {}

        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: Throwable) {
            false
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
            .put("deviceType", prefs.deviceType)
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("remoteMode", prefs.remoteTailscaleMode)
            .put("features", prefs.buildFeaturesJson())
            .put("appearance", prefs.buildAppearanceJson())
            .put("settings", prefs.buildSettingsJson())
            .put("capabilities", prefs.buildCapabilitiesJson(hotspotActive = localHotspotActiveProvider()))
        val flags = if (prefs.remoteTailscaleMode) ProtocolConstants.FLAG_REMOTE else ProtocolConstants.FLAG_NONE
        return BmicPacket.createJson(ProtocolConstants.TYPE_HELLO, json, nextSeq(), flags)
    }

    private fun tryConnectUdp(
        host: String,
        port: Int,
        kind: TransportKind,
        maxAttempts: Int,
        iface: LanInterfaceCandidate?,
        epoch: Int,
        timeoutMs: Int,
        allowUnboundFallback: Boolean = true
    ): Boolean {
        val sock = createBoundDatagramSocket(iface, forceUnbound = !allowUnboundFallback) ?: return false
        var sendIoError = false
        try {
            val addr = InetAddress.getByName(host)
            sock.soTimeout = timeoutMs
            val rxBuf = ByteArray(4096)
            val rxPkt = DatagramPacket(rxBuf, rxBuf.size)

            var ack: BmicPacket? = null
            for (attempt in 1..maxAttempts) {
                if (!running.get() || sessionEpoch.get() != epoch) break
                val helloBytes = buildHello(kind).serialize()
                try {
                    sock.send(DatagramPacket(helloBytes, helloBytes.size, addr, port))
                } catch (ioe: java.io.IOException) {
                    sendIoError = true
                    throw ioe
                }
                val attemptDeadline = SystemClock.elapsedRealtime() + timeoutMs
                while (running.get() && sessionEpoch.get() == epoch) {
                    val rem = (attemptDeadline - SystemClock.elapsedRealtime()).toInt()
                    if (rem <= 0) break
                    sock.soTimeout = rem.coerceAtLeast(20)
                    try {
                        sock.receive(rxPkt)
                        val parsed = BmicPacket.parse(rxPkt.data, rxPkt.length) ?: continue
                        if (parsed.type == ProtocolConstants.TYPE_HELLO_ACK) {
                            ack = parsed
                            break
                        } else if (parsed.type == ProtocolConstants.TYPE_GOODBYE) {
                            sock.close()
                            return false
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        break
                    }
                }
                if (ack != null) break
            }

            if (ack == null || !running.get() || sessionEpoch.get() != epoch) {
                sock.close()
                return false
            }

            sock.soTimeout = 1500
            val link = UdpLink(kind, sock, addr, port)
            activeHostIp = host
            if (kind == TransportKind.LAN) {
                prefs.pcLanIp = host
            }
            promoteLink(
                newLink = link,
                ack = ack,
                lanType = iface?.type,
                localAddr = iface?.localAddr,
                boundNetwork = iface?.network,
                epoch = epoch
            ) { startUdpReader(link, sock, epoch) }
            return true
        } catch (t: Throwable) {
            Log.d("BrokenPhone", "UDP $kind ($host:$port via ${iface?.name ?: "default"}) failed: ${t.message}")
            try { sock.close() } catch (_: Throwable) {}
            // On SoftAP hotspot or route-bringup interfaces where Android netd rejects local-IP bind with ENETUNREACH/EPERM,
            // fall back cleanly once to an unbound DatagramSocket!
            if (sendIoError && iface != null && allowUnboundFallback && running.get() && sessionEpoch.get() == epoch) {
                return tryConnectUdp(host, port, kind, maxAttempts = 1, iface = iface, epoch = epoch, timeoutMs = timeoutMs, allowUnboundFallback = false)
            }
            return false
        }
    }

    private fun tryConnectTcp(host: String, port: Int, kind: TransportKind, epoch: Int): Boolean {
        val sock = Socket()
        return try {
            sock.tcpNoDelay = true
            sock.keepAlive = true
            sock.connect(InetSocketAddress(host, port), 220)
            sock.soTimeout = 600
            val out = sock.getOutputStream()
            val inp = sock.getInputStream()
            out.write(buildHello(kind).serialize())
            out.flush()

            val ack = BmicPacket.readFromStream(inp)
            if (ack == null || ack.type != ProtocolConstants.TYPE_HELLO_ACK || !running.get() || sessionEpoch.get() != epoch) {
                sock.close()
                return false
            }

            sock.soTimeout = 0
            val link = StreamLink(kind, out) { try { sock.close() } catch (_: Throwable) {} }
            activeHostIp = host
            promoteLink(
                newLink = link,
                ack = ack,
                lanType = null,
                localAddr = null,
                boundNetwork = null,
                epoch = epoch
            ) { startStreamReader(link, inp, epoch) }
            true
        } catch (_: Throwable) {
            try { sock.close() } catch (_: Throwable) {}
            false
        }
    }

    private fun abortPendingBtConnect() {
        val sock = pendingBtSocket
        pendingBtSocket = null
        if (sock != null) {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryConnectBluetoothRfcomm(epoch: Int): Boolean {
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
            }.take(2)

            for (dev in candidates) {
                if (!running.get() || sessionEpoch.get() != epoch || networkChangedFlag.get()) return false
                val socketFactories: List<() -> BluetoothSocket> = listOf(
                    { dev.createRfcommSocketToServiceRecord(ProtocolConstants.RFCOMM_SERVICE_UUID) },
                    { dev.createInsecureRfcommSocketToServiceRecord(ProtocolConstants.RFCOMM_SERVICE_UUID) }
                )

                for (makeSocket in socketFactories) {
                    if (!running.get() || sessionEpoch.get() != epoch || networkChangedFlag.get()) return false
                    val btSocket: BluetoothSocket = try { makeSocket() } catch (_: Throwable) { continue }
                    pendingBtSocket = btSocket
                    val finished = AtomicBoolean(false)

                    // Hard 2.5s watchdog around BOTH btSocket.connect() and HELLO_ACK read so BT can NEVER freeze Wi-Fi!
                    val watchdog = Thread({
                        try {
                            val deadline = SystemClock.elapsedRealtime() + 2_500L
                            while (!finished.get() && running.get() && sessionEpoch.get() == epoch && !networkChangedFlag.get()) {
                                if (SystemClock.elapsedRealtime() >= deadline) {
                                    try { btSocket.close() } catch (_: Throwable) {}
                                    break
                                }
                                Thread.sleep(100L)
                            }
                            if (!finished.get() && (!running.get() || sessionEpoch.get() != epoch || networkChangedFlag.get())) {
                                try { btSocket.close() } catch (_: Throwable) {}
                            }
                        } catch (_: Throwable) {}
                    }, "BrokenPhone-BtWatchdog").apply {
                        isDaemon = true
                        start()
                    }

                    try {
                        btSocket.connect()
                        val out = btSocket.outputStream
                        val inp = btSocket.inputStream
                        out.write(buildHello(TransportKind.BLUETOOTH).serialize())
                        out.flush()

                        val ack = BmicPacket.readFromStream(inp)
                        finished.set(true)
                        if (pendingBtSocket === btSocket) pendingBtSocket = null

                        if (ack != null && ack.type == ProtocolConstants.TYPE_HELLO_ACK && running.get() && sessionEpoch.get() == epoch) {
                            prefs.pcBtMac = dev.address
                            val link = StreamLink(TransportKind.BLUETOOTH, out) { try { btSocket.close() } catch (_: Throwable) {} }
                            activeHostIp = ""
                            promoteLink(
                                newLink = link,
                                ack = ack,
                                lanType = null,
                                localAddr = null,
                                boundNetwork = null,
                                epoch = epoch
                            ) { startStreamReader(link, inp, epoch) }
                            return true
                        } else {
                            try { btSocket.close() } catch (_: Throwable) {}
                            if (ack?.type == ProtocolConstants.TYPE_GOODBYE) return false
                        }
                    } catch (t: Throwable) {
                        finished.set(true)
                        if (pendingBtSocket === btSocket) pendingBtSocket = null
                        Log.d("BrokenPhone", "BT RFCOMM connect to ${dev.name} (${dev.address}) failed/timed out: ${t.message}")
                        try { btSocket.close() } catch (_: Throwable) {}
                    } finally {
                        watchdog.interrupt()
                    }
                }
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun promoteLink(
        newLink: ActiveLink,
        ack: BmicPacket,
        lanType: LanInterfaceType?,
        localAddr: Inet4Address?,
        boundNetwork: Network?,
        epoch: Int,
        startReader: () -> Unit
    ) {
        if (!running.get() || sessionEpoch.get() != epoch) {
            try { newLink.close() } catch (_: Throwable) {}
            return
        }

        val old = activeLink
        activeLink = newLink
        activeLanType = lanType
        activeLocalAddr = localAddr
        activeBoundNetwork = boundNetwork
        consecutiveSendFailures = 0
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
            val pid = j.optString("pcId", "").trim()
            if (pid.isNotBlank()) connectedPcId = pid
            updatePcCapabilitiesFromJson(j.optJSONObject("capabilities"))
            val lan = j.optString("lanIp", "").trim()
            val lanMac = prefs.normalizeLanMac(j.optString("lanMac", ""))
            val ts = j.optString("tailscaleIp", "").trim()
            val bt = j.optString("btMac", "").trim()
            val fPort = j.optInt("filePort", prefs.filePort)
            if (isValidLanIpv4(lan)) {
                prefs.rememberPcLanIp(lan)
                if (lanMac.isNotBlank()) prefs.rememberPcLanMac(lan, lanMac)
                if (newLink.kind != TransportKind.LAN) {
                    prefs.pcLanIp = lan
                }
            }
            if (newLink.kind == TransportKind.LAN && isValidLanIpv4(activeHostIp) && lanMac.isNotBlank()) {
                prefs.rememberPcLanMac(activeHostIp, lanMac)
            }
            if (ts.isNotBlank()) prefs.pcTailscaleIp = ts
            if (bt.isNotBlank()) prefs.pcBtMac = bt
            if (fPort in 1024..65535) prefs.filePort = fPort
            if (connectedPcName.isNotBlank()) prefs.pcName = connectedPcName
        }

        Log.i("BrokenPhone", "Connected via ${newLink.kind} (${lanType?.label ?: newLink.kind.label}) to $connectedPcName [$activeHostIp]")
        startReader()
        // CRITICAL: Process HELLO_ACK (role / captureActive / synced settings) BEFORE firing onConnectionChanged
        // so BrokenPhoneService already knows assignedRole="ACTIVE" when building UI state & notification!
        onPacketFromPc(ack)
        onConnectionChanged(true, newLink.kind, connectedPcName, measuredRttMs)
        scheduleCompanionLanes(epoch)
        try { onReliableLaneReady() } catch (_: Throwable) {}
    }

    private fun scheduleCompanionLanes(epoch: Int) {
        val primary = activeLink ?: return
        if (primary.kind == TransportKind.BLUETOOTH) return
        val needData = (primary.kind == TransportKind.LAN || primary.kind == TransportKind.TAILSCALE) && dataLink == null
        val needFile = fileLink == null && prefs.filePort in 1024..65535
        if (!needData && !needFile) return
        if (!companionInFlight.compareAndSet(false, true)) return

        Thread({
            try {
                if (running.get() && sessionEpoch.get() == epoch) {
                    ensureCompanionLanes(epoch)
                }
            } finally {
                companionInFlight.set(false)
            }
        }, "BrokenPhone-CompInit").apply {
            isDaemon = true
            start()
        }
    }

    private fun ensureCompanionLanes(epoch: Int) {
        val primary = activeLink ?: return
        if (primary.kind == TransportKind.BLUETOOTH) return
        val host = when (primary.kind) {
            TransportKind.USB -> "127.0.0.1"
            TransportKind.LAN -> activeHostIp.ifBlank { prefs.pcLanIp }
            TransportKind.TAILSCALE -> activeHostIp.ifBlank { prefs.pcTailscaleIp }
            else -> ""
        }
        if (host.isBlank()) return

        val boundNet = if (primary.kind == TransportKind.LAN) activeBoundNetwork else null
        val localAddr = if (primary.kind == TransportKind.LAN) activeLocalAddr else null

        if ((primary.kind == TransportKind.LAN || primary.kind == TransportKind.TAILSCALE) && dataLink == null) {
            connectCompanionTcp(host, prefs.tcpPort, primary.kind, "DATA", boundNet, localAddr, epoch)
        }
        if (fileLink == null && prefs.filePort in 1024..65535) {
            connectCompanionTcp(host, prefs.filePort, primary.kind, "FILE", boundNet, localAddr, epoch)
        }
    }

    private fun connectCompanionTcp(
        host: String,
        port: Int,
        kind: TransportKind,
        channel: String,
        boundNet: Network?,
        localAddr: Inet4Address?,
        epoch: Int,
        allowUnboundFallback: Boolean = true
    ) {
        val sock = try {
            if (allowUnboundFallback) boundNet?.socketFactory?.createSocket() ?: Socket() else Socket()
        } catch (_: Throwable) {
            Socket()
        }
        try {
            sock.tcpNoDelay = true
            sock.keepAlive = true
            sock.sendBufferSize = 512 * 1024
            sock.receiveBufferSize = 512 * 1024
            if (allowUnboundFallback && boundNet == null && localAddr != null) {
                try { sock.bind(InetSocketAddress(localAddr, 0)) } catch (_: Throwable) {}
            }
            sock.connect(InetSocketAddress(host, port), 800)
            sock.soTimeout = 1200
            val out = sock.getOutputStream()
            val inp = sock.getInputStream()
            out.write(buildHello(kind, channel).serialize())
            out.flush()
            val ack = BmicPacket.readFromStream(inp)
            if (ack == null || ack.type != ProtocolConstants.TYPE_HELLO_ACK || !running.get() || sessionEpoch.get() != epoch) {
                sock.close()
                return
            }
            sock.soTimeout = 0
            val link = StreamLink(kind, out) { try { sock.close() } catch (_: Throwable) {} }
            if (channel == "DATA") {
                val prev = dataLink
                dataLink = link
                dataLinkConnectedMs = SystemClock.elapsedRealtime()
                try { prev?.close() } catch (_: Throwable) {}
                startCompanionReader(link, inp, isFileLane = false, epoch = epoch)
                try { onReliableLaneReady() } catch (_: Throwable) {}
            } else {
                val prev = fileLink
                fileLink = link
                fileLinkConnectedMs = SystemClock.elapsedRealtime()
                try { prev?.close() } catch (_: Throwable) {}
                startCompanionReader(link, inp, isFileLane = true, epoch = epoch)
            }
            Log.i("BrokenPhone", "Companion $channel lane connected ($kind -> $host:$port)")
            onPacketFromPc(ack)
        } catch (_: Throwable) {
            try { sock.close() } catch (_: Throwable) {}
            if (allowUnboundFallback && (boundNet != null || localAddr != null) && running.get() && sessionEpoch.get() == epoch) {
                connectCompanionTcp(host, port, kind, channel, null, null, epoch, allowUnboundFallback = false)
            }
        }
    }

    private fun startCompanionReader(link: ActiveLink, input: InputStream, isFileLane: Boolean, epoch: Int) {
        val name = if (isFileLane) "BrokenPhone-FileRx" else "BrokenPhone-DataRx"
        val t = Thread({
            while (running.get() && sessionEpoch.get() == epoch && (if (isFileLane) fileLink === link else dataLink === link)) {
                val pkt = try { BmicPacket.readFromStream(input) } catch (_: Throwable) { null }
                if (pkt == null) break
                handleIncoming(pkt, epoch)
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
        dataLinkConnectedMs = 0L
        try { d?.close() } catch (_: Throwable) {}
        val f = fileLink
        fileLink = null
        fileLinkConnectedMs = 0L
        try { f?.close() } catch (_: Throwable) {}
    }

    private fun startUdpReader(link: ActiveLink, sock: DatagramSocket, epoch: Int) {
        readerThread = Thread({
            val buf = ByteArray(8192)
            while (running.get() && sessionEpoch.get() == epoch && activeLink === link) {
                try {
                    val dp = DatagramPacket(buf, buf.size)
                    sock.receive(dp)
                    val pkt = BmicPacket.parse(dp.data, dp.length) ?: continue
                    handleIncoming(pkt, epoch)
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

    private fun startStreamReader(link: ActiveLink, input: InputStream, epoch: Int) {
        readerThread = Thread({
            while (running.get() && sessionEpoch.get() == epoch && activeLink === link) {
                val pkt = try { BmicPacket.readFromStream(input) } catch (_: Throwable) { null }
                if (pkt == null) break
                handleIncoming(pkt, epoch)
            }
            if (activeLink === link && sessionEpoch.get() == epoch) {
                invalidateActiveLink("STREAM_EOF")
                if (running.get()) triggerImmediateReconnect()
            }
        }, "BrokenPhone-StreamRx").apply {
            isDaemon = true
            start()
        }
    }

    private fun handleIncoming(pkt: BmicPacket, epoch: Int) {
        if (sessionEpoch.get() != epoch) return
        val now = SystemClock.elapsedRealtime()
        lastRxMs = now
        consecutiveSendFailures = 0
        when (pkt.type) {
            ProtocolConstants.TYPE_PING -> {
                lastPcPingMs = now
                sendPacket(BmicPacket.createPong(pkt.payload, nextSeq()))
                val roleActive = (pkt.flags and ProtocolConstants.FLAG_ROLE_ACTIVE) != 0
                val wantCapture = (pkt.flags and ProtocolConstants.FLAG_PC_WANT_CAPTURE) != 0
                onHeartbeatFlags(roleActive, wantCapture)

                // Self-heal half-open zombie DATA/FILE TCP lanes immediately when PC reports they are absent!
                val primary = activeLink
                if ((pkt.flags and ProtocolConstants.FLAG_LANES_REPORTED) != 0 &&
                    primary != null &&
                    (primary.kind == TransportKind.LAN || primary.kind == TransportKind.TAILSCALE)
                ) {
                    val pcHasData = (pkt.flags and ProtocolConstants.FLAG_HAS_DATA_LANE) != 0
                    val pcHasFile = (pkt.flags and ProtocolConstants.FLAG_HAS_FILE_LANE) != 0
                    var needReconnect = false

                    if (!pcHasData) {
                        val d = dataLink
                        if (d != null && (now - dataLinkConnectedMs) > 2_500L) {
                            Log.i("BrokenPhone", "Self-healing zombie DATA lane (PC reported HasDataLane=0)")
                            dataLink = null
                            dataLinkConnectedMs = 0L
                            try { d.close() } catch (_: Throwable) {}
                            needReconnect = true
                        } else if (d == null) {
                            needReconnect = true
                        }
                    }

                    if (!pcHasFile && prefs.filePort in 1024..65535) {
                        val f = fileLink
                        if (f != null && (now - fileLinkConnectedMs) > 2_500L) {
                            Log.i("BrokenPhone", "Self-healing zombie FILE lane (PC reported HasFileLane=0)")
                            fileLink = null
                            fileLinkConnectedMs = 0L
                            try { f.close() } catch (_: Throwable) {}
                            needReconnect = true
                        } else if (f == null) {
                            needReconnect = true
                        }
                    }

                    if (needReconnect) {
                        scheduleCompanionLanes(epoch)
                    }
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
                Log.i("BrokenPhone", "Received GOODBYE from PC (reason='$reason')")
                invalidateActiveLink("PC_GOODBYE:$reason")
                if (reason.equals("REHELLO_REQUIRED", ignoreCase = true) || reason.isBlank()) {
                    triggerImmediateReconnect(forceReprobeLan = true)
                }
            }
            else -> {
                lastPcPingMs = now
                onPacketFromPc(pkt)
            }
        }
    }

    private fun detachActiveLink(): ActiveLink? {
        closeCompanionLinks()
        val link = activeLink
        activeLink = null
        activeLanType = null
        activeLocalAddr = null
        activeBoundNetwork = null
        connectedPcName = ""
        measuredRttMs = 0.0
        return link
    }

    private fun closeActiveLink() {
        val link = detachActiveLink()
        try { link?.close() } catch (_: Throwable) {}
    }

    private fun invalidateActiveLink(reason: String) {
        val hadLink = activeLink != null
        closeActiveLink()
        if (hadLink) {
            Log.i("BrokenPhone", "Disconnected ($reason)")
            onConnectionChanged(false, TransportKind.NONE, "", 0.0)
        }
    }

    private fun onNetworkTopologyChanged(lostNetwork: Network? = null) {
        networkChangedFlag.set(true)
        abortPendingBtConnect()

        val curLink = activeLink
        if (curLink != null && curLink.kind == TransportKind.LAN) {
            val lostActiveWifi = lostNetwork != null && activeBoundNetwork != null && lostNetwork == activeBoundNetwork
            val localIpGone = activeLocalAddr?.let { !isLocalIpv4StillUp(it) } == true
            if (lostActiveWifi || localIpGone) {
                invalidateActiveLink("NETWORK_LOST")
            }
        }
        synchronized(wakeMonitor) { wakeMonitor.notifyAll() }
    }

    private fun registerNetworkCallback() {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    onNetworkTopologyChanged()
                }
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    onNetworkTopologyChanged()
                }
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    ) {
                        onNetworkTopologyChanged()
                    }
                }
                override fun onLost(network: Network) {
                    onNetworkTopologyChanged(lostNetwork = network)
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

    private fun registerHotspotReceiver() {
        try {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    onNetworkTopologyChanged()
                }
            }
            val filter = IntentFilter().apply {
                addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
                addAction("android.net.conn.TETHER_STATE_CHANGED")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, filter)
            }
            apReceiver = receiver
        } catch (_: Throwable) {}
    }

    private fun unregisterHotspotReceiver() {
        try {
            apReceiver?.let { context.unregisterReceiver(it) }
        } catch (_: Throwable) {}
        apReceiver = null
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
