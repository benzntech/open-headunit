package com.andrerinas.openheadunit.connection.carplaynative.wireless

import com.andrerinas.openheadunit.utils.AppLog
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Kotlin mDNS / Bonjour responder for Wireless CarPlay (`_airplay._tcp.local`, UDP 5353, 224.0.0.251).
 *
 * Advertises the head unit's AirPlay receiver (PTR + SRV + TXT + A) over the active Wi-Fi/AP IPv4 interface,
 * answers incoming mDNS queries, and parses `_carplay-ctrl._tcp.local` announcements sent by the iPhone.
 */
class CarPlayMdnsResponder(
    private val config: Config,
    private val bindAddress: Inet4Address,
    private val onPhoneService: (PhoneService) -> Unit = {},
) : Closeable {

    data class Config(
        val displayName: String,
        val deviceIdMac: String,
        val model: String,
        val pairingId: String,
        val publicKeyHex: String,
        val airPlayPort: Int = 7000,
        val sourceVersion: String = "320.17",
        val features: String = "0x4c140380,0x61",
        val flags: String = "0x4",
    )

    data class PhoneService(
        val instanceName: String,
        val hostName: String,
        val port: Int,
        val address: InetAddress,
    )

    val serviceType: String = SERVICE_TYPE
    val instanceName: String
    val hostName: String

    private val running = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val socketLock = Any()
    @Volatile private var activeSocket: MdnsSocket? = null
    private var thread: Thread? = null
    private var degraded = false
    private var needsBurst = false
    private var nextRebindMs = 0L

    internal interface MdnsSocket : Closeable {
        val interfaceName: String?
        val interfaceIndex: Int
        fun send(bytes: ByteArray)
        /** Returns bytes received, or -1 on timeout. */
        fun receive(buf: ByteArray): Int
    }

    internal data class ResolvedInterface(
        val name: String,
        val index: Int,
        val native: NetworkInterface? = null,
    )

    internal var resolveInterface: () -> ResolvedInterface? = ::resolveBindInterface
    internal var openSocket: (ResolvedInterface) -> MdnsSocket = ::openMulticastSocket
    internal var clock: () -> Long = System::currentTimeMillis

    private var seenInstance: String? = null
    private var seenHost: String? = null
    private var seenPort: Int = 0
    private var seenAddress: InetAddress? = null
    @Volatile var discoveredPhone: PhoneService? = null
        private set

    init {
        val cleanName = config.displayName.replace('.', ' ').trim().take(60).ifEmpty { "CarPlay" }
        instanceName = "$cleanName.$SERVICE_TYPE"
        val cleanMac = config.deviceIdMac.replace(":", "").replace("-", "").uppercase(Locale.ROOT)
        hostName = "OHU-$cleanMac.local"
    }

    @Throws(IOException::class)
    fun start() {
        check(!closed.get() && running.compareAndSet(false, true)) { "CarPlayMdnsResponder is single use" }
        val iface = resolveInterface()
        if (iface != null) {
            try {
                val sock = openSocket(iface)
                synchronized(socketLock) {
                    if (closed.get()) {
                        runCatching { sock.close() }
                        return
                    }
                    activeSocket = sock
                }
                AppLog.i("CarPlayWireless: mDNS bound to ${iface.name} (index=${iface.index}, addr=${bindAddress.hostAddress})")
            } catch (e: Exception) {
                degraded = true
                nextRebindMs = clock() + REBIND_RETRY_MS
                AppLog.w("CarPlayWireless: mDNS initial bind to ${iface.name} (index=${iface.index}) failed (${e.message}); waiting to rebind")
            }
        } else {
            degraded = true
            nextRebindMs = clock() + REBIND_RETRY_MS
            AppLog.w("CarPlayWireless: mDNS interface for ${bindAddress.hostAddress} unavailable at start; waiting to bind")
        }
        thread = Thread({ runLoop() }, "carplay-mdns").apply { isDaemon = true; start() }
    }

    /** Resets cached phone discovery state (e.g. after a session ends so reconnects can rediscover). */
    fun resetDiscovery() {
        discoveredPhone = null
        seenInstance = null
        seenHost = null
        seenPort = 0
        seenAddress = null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        running.set(false)
        val sock = synchronized(socketLock) {
            activeSocket.also { activeSocket = null }
        }
        val t = thread
        t?.interrupt()
        if (sock != null) {
            runCatching { sock.send(buildAnnouncement(ttlSeconds = 0)) }
            runCatching { sock.close() }
        }
        t?.let { if (it !== Thread.currentThread()) runCatching { it.join(1000) } }
        thread = null
    }

    private fun runLoop() {
        val announce = buildAnnouncement(ttlSeconds = DEFAULT_TTL)
        val phoneQuery = buildPtrQuery("_carplay-ctrl._tcp.local")
        var lastAnnounceMs = 0L
        var lastQueryMs = 0L
        var lastIfaceCheckMs = clock()
        var initialBurst = if (activeSocket != null) 2 else 0
        if (activeSocket != null) {
            val now = clock()
            sendPacket(announce)
            sendPacket(phoneQuery)
            lastAnnounceMs = now
            lastQueryMs = now
        }
        val buf = ByteArray(4096)
        while (running.get()) {
            var now = clock()
            var sock = activeSocket
            if (sock == null) {
                if (now >= nextRebindMs) {
                    val reopened = tryRebind(resolveInterface(), reason = null)
                    if (reopened != null) {
                        sock = reopened
                        initialBurst = 2
                        sendPacket(announce)
                        sendPacket(phoneQuery)
                        now = clock()
                        lastAnnounceMs = now
                        lastQueryMs = now
                        lastIfaceCheckMs = now
                    } else {
                        nextRebindMs = now + REBIND_RETRY_MS
                    }
                }
                if (activeSocket == null) {
                    val sleepMs = (nextRebindMs - clock()).coerceIn(50L, RECV_TIMEOUT_MS.toLong())
                    try {
                        Thread.sleep(sleepMs)
                    } catch (_: InterruptedException) {
                        if (!running.get()) break
                    }
                    continue
                }
                sock = activeSocket ?: continue
            }

            if (now - lastIfaceCheckMs >= IFACE_CHECK_INTERVAL_MS) {
                lastIfaceCheckMs = now
                val current = resolveInterface()
                if (current == null || current.index != sock.interfaceIndex) {
                    val reason = if (current == null) {
                        "interface ${sock.interfaceName ?: "?"}#${sock.interfaceIndex} disappeared"
                    } else {
                        "interface changed from ${sock.interfaceName ?: "?"}#${sock.interfaceIndex} to ${current.name}#${current.index}"
                    }
                    val reopened = tryRebind(current, reason = reason)
                    if (reopened == null) continue
                    sock = reopened
                    initialBurst = 2
                    lastAnnounceMs = 0L
                    lastQueryMs = 0L
                }
            }

            if (needsBurst) {
                needsBurst = false
                initialBurst = 2
                lastQueryMs = 0L
            }

            val interval = if (initialBurst > 0) 1000L else ANNOUNCE_INTERVAL_MS
            if (now - lastAnnounceMs >= interval) {
                sendPacket(announce)
                lastAnnounceMs = now
                if (initialBurst > 0) initialBurst--
            }
            if (discoveredPhone == null && now - lastQueryMs >= 3_000L) {
                sendPacket(phoneQuery)
                lastQueryMs = now
            }

            sock = activeSocket ?: continue
            val len = try {
                sock.receive(buf)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: InterruptedException) {
                if (!running.get()) break
                continue
            } catch (e: IOException) {
                if (!running.get()) break
                parkSocket(sock, "receive failed (${e.message})")
                continue
            }
            if (len < 12) continue
            val data = buf.copyOf(len)
            val querySock = activeSocket
            if (querySock == null) {
                handleDatagram(data)
            } else if (matchesOrParsesResponse(data)) {
                sendPacket(announce)
            }
        }
    }

    /** Exposed internally for JVM unit testing without opening a multicast socket. */
    internal fun handleDatagram(data: ByteArray, sock: MulticastSocket? = null, cachedAnnouncement: ByteArray? = null): Boolean {
        val matched = matchesOrParsesResponse(data)
        if (matched && sock != null) {
            val payload = cachedAnnouncement ?: buildAnnouncement(ttlSeconds = DEFAULT_TTL)
            try {
                sock.send(DatagramPacket(payload, payload.size, InetSocketAddress(MDNS_GROUP, MDNS_PORT)))
            } catch (e: Exception) {
                if (running.get()) AppLog.w("CarPlayWireless: mDNS send failed (${e.message})")
            }
        }
        return matched
    }

    private fun matchesOrParsesResponse(data: ByteArray): Boolean {
        if (data.size < 12) return false
        val flags = readU16(data, 2)
        val isResponse = (flags and 0x8000) != 0
        if (isResponse) {
            parsePhoneRecords(data)
            return false
        }
        return matchesOurQuery(data)
    }

    /** Builds the mDNS response packet advertising PTR + SRV + TXT + A for this AirPlay receiver. */
    internal fun buildAnnouncement(ttlSeconds: Int = DEFAULT_TTL): ByteArray {
        val out = ByteArrayOutputStream(512)
        // Header: ID=0, Flags=0x8400 (QR=1, AA=1), QDCOUNT=0, ANCOUNT=1, NSCOUNT=0, ARCOUNT=3
        writeU16(out, 0)
        writeU16(out, 0x8400)
        writeU16(out, 0)
        writeU16(out, 1)
        writeU16(out, 0)
        writeU16(out, 3)

        // Answer 1: PTR _airplay._tcp.local -> <instance>._airplay._tcp.local
        val instanceWire = encodeName(instanceName)
        writeRecord(out, SERVICE_TYPE, TYPE_PTR, cacheFlush = false, ttlSeconds = ttlSeconds, rdata = instanceWire)

        // Additional 1: SRV <instance> -> port + <hostName>
        val srvData = ByteArrayOutputStream().apply {
            writeU16(this, 0) // priority
            writeU16(this, 0) // weight
            writeU16(this, config.airPlayPort)
            write(encodeName(hostName))
        }.toByteArray()
        writeRecord(out, instanceName, TYPE_SRV, cacheFlush = true, ttlSeconds = ttlSeconds, rdata = srvData)

        // Additional 2: TXT <instance>
        val txtEntries = buildList {
            add("deviceid=${config.deviceIdMac}")
            add("features=${config.features}")
            add("model=${config.model}")
            add("protovers=1.0")
            add("flags=${config.flags}")
            add("pi=${config.pairingId}")
            add("srcvers=${config.sourceVersion}")
            if (config.publicKeyHex.isNotEmpty()) add("pk=${config.publicKeyHex}")
        }
        val txtData = ByteArrayOutputStream().apply {
            for (entry in txtEntries) {
                val bytes = entry.toByteArray(Charsets.UTF_8)
                val len = bytes.size.coerceAtMost(255)
                write(len)
                write(bytes, 0, len)
            }
        }.toByteArray()
        writeRecord(out, instanceName, TYPE_TXT, cacheFlush = true, ttlSeconds = ttlSeconds, rdata = txtData)

        // Additional 3: A <hostName> -> bindAddress
        writeRecord(out, hostName, TYPE_A, cacheFlush = true, ttlSeconds = ttlSeconds, rdata = bindAddress.address)

        return out.toByteArray()
    }

    internal fun matchesOurQuery(data: ByteArray): Boolean {
        val qdCount = readU16(data, 4)
        var pos = 12
        repeat(qdCount) {
            if (pos >= data.size) return false
            val (name, nextPos) = decodeName(data, pos)
            if (nextPos < 0 || nextPos + 4 > data.size) return false
            pos = nextPos + 4
            if (name.equals(SERVICE_TYPE, ignoreCase = true) ||
                name.equals(instanceName, ignoreCase = true) ||
                name.equals(hostName, ignoreCase = true) ||
                name.equals(DNS_SD_SERVICES, ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }

    internal fun parsePhoneRecords(data: ByteArray) {
        val qdCount = readU16(data, 4)
        val anCount = readU16(data, 6)
        val nsCount = readU16(data, 8)
        val arCount = readU16(data, 10)
        var pos = 12
        repeat(qdCount) {
            if (pos >= data.size) return
            val (_, next) = decodeName(data, pos)
            if (next < 0 || next + 4 > data.size) return
            pos = next + 4
        }
        val totalRr = anCount + nsCount + arCount
        val aRecords = HashMap<String, InetAddress>()
        repeat(totalRr) {
            if (pos >= data.size) return
            val (rrName, afterName) = decodeName(data, pos)
            if (afterName < 0 || afterName + 10 > data.size) return
            val rrType = readU16(data, afterName)
            val rdLen = readU16(data, afterName + 8)
            val rdataStart = afterName + 10
            if (rdataStart + rdLen > data.size) return
            if (rrType == TYPE_SRV && rdLen >= 6 && rrName.endsWith(CARPLAY_CTRL_SUFFIX, ignoreCase = true)) {
                val port = readU16(data, rdataStart + 4)
                val (targetHost, _) = decodeName(data, rdataStart + 6)
                seenInstance = rrName
                seenHost = targetHost
                seenPort = port
            } else if (rrType == TYPE_A && rdLen == 4) {
                aRecords[rrName.lowercase(Locale.ROOT)] = InetAddress.getByAddress(data.copyOfRange(rdataStart, rdataStart + 4))
            }
            pos = rdataStart + rdLen
        }
        val host = seenHost ?: return
        aRecords[host.lowercase(Locale.ROOT)]?.let { seenAddress = it }
        val addr = seenAddress ?: return
        if (discoveredPhone == null && seenPort > 0) {
            val found = PhoneService(seenInstance ?: "", host, seenPort, addr)
            discoveredPhone = found
            AppLog.i("CarPlayWireless: mDNS discovered ${found.instanceName} at ${addr.hostAddress}:${found.port}")
            onPhoneService(found)
        }
    }

    private fun buildPtrQuery(service: String): ByteArray {
        val out = ByteArrayOutputStream(64)
        writeU16(out, 0)
        writeU16(out, 0) // standard query
        writeU16(out, 1) // QDCOUNT = 1
        writeU16(out, 0)
        writeU16(out, 0)
        writeU16(out, 0)
        out.write(encodeName(service))
        writeU16(out, TYPE_PTR)
        writeU16(out, CLASS_IN)
        return out.toByteArray()
    }

    private fun sendPacket(bytes: ByteArray) {
        val sock = activeSocket ?: return
        try {
            sock.send(bytes)
        } catch (e: Exception) {
            if (!running.get()) return
            val reason = "send failed on ${sock.interfaceName ?: "?"}#${sock.interfaceIndex} (${e.message})"
            val reopened = tryRebind(resolveInterface(), reason = reason)
            if (reopened == null) return
            try {
                reopened.send(bytes)
                needsBurst = true
            } catch (retryErr: Exception) {
                if (!running.get()) return
                parkSocket(reopened, "send failed after rebind on ${reopened.interfaceName ?: "?"}#${reopened.interfaceIndex} (${retryErr.message})")
            }
        }
    }

    private fun tryRebind(iface: ResolvedInterface?, reason: String?): MdnsSocket? {
        val old = synchronized(socketLock) {
            activeSocket.also { activeSocket = null }
        }
        if (old != null) runCatching { old.close() }
        if (!running.get()) return null
        if (iface == null) {
            if (!degraded) {
                degraded = true
                val detail = if (reason != null) "$reason; " else ""
                AppLog.w("CarPlayWireless: mDNS ${detail}interface for ${bindAddress.hostAddress} unavailable; waiting to rebind")
            }
            nextRebindMs = clock() + REBIND_RETRY_MS
            return null
        }
        val sock = try {
            openSocket(iface)
        } catch (e: Exception) {
            if (!degraded) {
                degraded = true
                AppLog.w("CarPlayWireless: mDNS rebind to ${iface.name} (index=${iface.index}) failed (${e.message}); retrying")
            }
            nextRebindMs = clock() + REBIND_RETRY_MS
            return null
        }
        val installed = synchronized(socketLock) {
            if (closed.get() || !running.get()) {
                runCatching { sock.close() }
                false
            } else {
                activeSocket = sock
                true
            }
        }
        if (!installed) return null
        degraded = false
        nextRebindMs = 0L
        val detail = if (reason != null) " ($reason)" else ""
        AppLog.i("CarPlayWireless: mDNS rebound to ${iface.name} (index=${iface.index}, addr=${bindAddress.hostAddress})$detail")
        return sock
    }

    private fun parkSocket(sock: MdnsSocket, reason: String) {
        val removed = synchronized(socketLock) {
            if (activeSocket === sock) {
                activeSocket = null
                true
            } else {
                false
            }
        }
        if (removed) runCatching { sock.close() }
        if (!degraded) {
            degraded = true
            AppLog.w("CarPlayWireless: mDNS $reason; waiting to rebind")
        }
        nextRebindMs = clock() + REBIND_RETRY_MS
    }

    private fun resolveBindInterface(): ResolvedInterface? {
        val iface = runCatching { NetworkInterface.getByInetAddress(bindAddress) }.getOrNull() ?: return null
        val isUp = runCatching { iface.isUp }.getOrDefault(false)
        if (!isUp) return null
        return ResolvedInterface(iface.name, iface.index, iface)
    }

    private fun openMulticastSocket(iface: ResolvedInterface): MdnsSocket {
        val native = iface.native ?: NetworkInterface.getByInetAddress(bindAddress)
            ?: throw IOException("No such device (${iface.name})")
        val sock = MulticastSocket(null)
        try {
            sock.reuseAddress = true
            sock.bind(InetSocketAddress(MDNS_PORT))
            sock.soTimeout = RECV_TIMEOUT_MS
            sock.timeToLive = 255
            sock.networkInterface = native
            try {
                sock.joinGroup(InetSocketAddress(MDNS_GROUP, MDNS_PORT), native)
            } catch (e: Exception) {
                AppLog.w("CarPlayWireless: mDNS joinGroup failed on ${iface.name} (index=${iface.index}): ${e.message}")
            }
        } catch (e: Exception) {
            runCatching { sock.close() }
            throw e
        }
        return object : MdnsSocket {
            override val interfaceName: String = iface.name
            override val interfaceIndex: Int = iface.index
            private val packet = DatagramPacket(ByteArray(0), 0)

            override fun send(bytes: ByteArray) {
                sock.send(DatagramPacket(bytes, bytes.size, InetSocketAddress(MDNS_GROUP, MDNS_PORT)))
            }

            override fun receive(buf: ByteArray): Int {
                packet.setData(buf, 0, buf.size)
                sock.receive(packet)
                return packet.length
            }

            override fun close() {
                sock.close()
            }
        }
    }

    companion object {
        const val SERVICE_TYPE = "_airplay._tcp.local"
        private const val DNS_SD_SERVICES = "_services._dns-sd._udp.local"
        private const val CARPLAY_CTRL_SUFFIX = "._carplay-ctrl._tcp.local"
        private const val MDNS_PORT = 5353
        private const val DEFAULT_TTL = 120
        private const val RECV_TIMEOUT_MS = 500
        private const val ANNOUNCE_INTERVAL_MS = 10_000L
        private const val IFACE_CHECK_INTERVAL_MS = 2_000L
        private const val REBIND_RETRY_MS = 1_500L

        private const val TYPE_A = 1
        private const val TYPE_PTR = 12
        private const val TYPE_TXT = 16
        private const val TYPE_SRV = 33
        private const val CLASS_IN = 1
        private const val CLASS_CACHE_FLUSH = 0x8001

        private val MDNS_GROUP: InetAddress = InetAddress.getByName("224.0.0.251")

        internal fun encodeName(name: String): ByteArray {
            val out = ByteArrayOutputStream()
            for (label in name.split('.')) {
                if (label.isEmpty()) continue
                val bytes = label.toByteArray(Charsets.UTF_8)
                val len = bytes.size.coerceAtMost(63)
                out.write(len)
                out.write(bytes, 0, len)
            }
            out.write(0)
            return out.toByteArray()
        }

        internal fun decodeName(data: ByteArray, start: Int): Pair<String, Int> {
            val sb = StringBuilder()
            var pos = start
            var resumePos = -1
            var jumps = 0
            while (pos < data.size && jumps < 16) {
                val len = data[pos].toInt() and 0xff
                if (len == 0) {
                    if (resumePos < 0) resumePos = pos + 1
                    break
                }
                if ((len and 0xc0) == 0xc0) {
                    if (pos + 1 >= data.size) return "" to -1
                    if (resumePos < 0) resumePos = pos + 2
                    pos = ((len and 0x3f) shl 8) or (data[pos + 1].toInt() and 0xff)
                    jumps++
                } else {
                    if (pos + 1 + len > data.size) return "" to -1
                    if (sb.isNotEmpty()) sb.append('.')
                    sb.append(String(data, pos + 1, len, Charsets.UTF_8))
                    pos += 1 + len
                }
            }
            return sb.toString() to resumePos
        }

        private fun writeRecord(
            out: ByteArrayOutputStream,
            name: String,
            type: Int,
            cacheFlush: Boolean,
            ttlSeconds: Int,
            rdata: ByteArray,
        ) {
            out.write(encodeName(name))
            writeU16(out, type)
            writeU16(out, if (cacheFlush) CLASS_CACHE_FLUSH else CLASS_IN)
            writeU32(out, ttlSeconds)
            writeU16(out, rdata.size)
            out.write(rdata)
        }

        private fun writeU16(out: ByteArrayOutputStream, v: Int) {
            out.write((v ushr 8) and 0xff)
            out.write(v and 0xff)
        }

        private fun writeU32(out: ByteArrayOutputStream, v: Int) {
            out.write((v ushr 24) and 0xff)
            out.write((v ushr 16) and 0xff)
            out.write((v ushr 8) and 0xff)
            out.write(v and 0xff)
        }

        private fun readU16(data: ByteArray, off: Int): Int =
            ((data[off].toInt() and 0xff) shl 8) or (data[off + 1].toInt() and 0xff)
    }
}
