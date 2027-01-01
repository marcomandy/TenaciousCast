package com.tenaciouscast.cast

import android.content.Context
import android.net.wifi.WifiManager
import com.tenaciouscast.core.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException

/** The discovery channels that do not use the Cast SDK. */
internal interface NetworkChannels {
    /** Own mDNS: asks the full network each 10 s for 1 minute. */
    fun browse(): Flow<CastIdentity>

    /** Direct mDNS query to one address. */
    suspend fun query(host: String): CastIdentity?

    /** Returns true if the address accepts a connection on port 8009. */
    suspend fun probe(host: String): Boolean

    /** Asks for the identity on port 8009. */
    suspend fun identity(host: String): CastIdentity?

    /** All addresses for the network scan. */
    fun neighbors(): List<String>
}

/** [localAddress] is the address of the phone on Wi-Fi or Ethernet. */
internal class AndroidNetworkChannels(
    private val context: Context,
    private val log: Log,
    private val localAddress: () -> Inet4Address?,
    private val hosts: () -> List<String>,
) : NetworkChannels {
    override fun neighbors() = hosts()

    override fun browse(): Flow<CastIdentity> = flow {
        val local = localAddress() ?: return@flow log.info("mDNS: the phone has no local address")
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        // Without this lock, Android drops multicast packets.
        val lock = wifi.createMulticastLock("TenaciousCast:mdns").apply { acquire() }
        try {
            MulticastSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(Mdns.PORT))
                val group = InetSocketAddress(InetAddress.getByName(Mdns.GROUP), Mdns.PORT)
                val network = NetworkInterface.getByInetAddress(local)
                socket.networkInterface = network
                socket.joinGroup(group, network)
                socket.soTimeout = 500
                val buffer = ByteArray(PACKET_BYTES)
                repeat(QUERIES) {
                    socket.send(DatagramPacket(Mdns.question, Mdns.question.size, group))
                    val end = System.nanoTime() + QUERY_NANOS
                    while (System.nanoTime() < end) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        try {
                            socket.receive(packet)
                        } catch (e: SocketTimeoutException) {
                            // The timeout lets the flow stop.
                            kotlinx.coroutines.yield()
                            continue
                        }
                        val host = packet.address.hostAddress ?: continue
                        Mdns.parse(buffer, packet.length, host).forEach { emit(it) }
                    }
                }
            }
        } catch (e: IOException) {
            log.error("The mDNS search failed", e)
        } finally {
            lock.release()
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun query(host: String): CastIdentity? = withContext(Dispatchers.IO) { directQuery(host, log) }

    override suspend fun probe(host: String): Boolean = withContext(Dispatchers.IO) {
        try {
            Socket().use { it.connect(InetSocketAddress(host, CAST_PORT), PROBE_MILLIS) }
            true
        } catch (e: IOException) {
            // Most addresses have no Cast device. A log entry for each one is not useful.
            false
        }
    }

    override suspend fun identity(host: String) = readIdentity(host, log)

    private companion object {
        const val QUERIES = 6
        const val QUERY_NANOS = 10_000_000_000
        const val PROBE_MILLIS = 1_000
    }
}

private const val PACKET_BYTES = 9_000

internal fun directQuery(host: String, log: Log, port: Int = Mdns.PORT, timeoutMillis: Int = 700): CastIdentity? = try {
    DatagramSocket().use { socket ->
        socket.soTimeout = timeoutMillis
        val address = InetSocketAddress(host, port)
        val packet = DatagramPacket(ByteArray(PACKET_BYTES), PACKET_BYTES)
        var found: CastIdentity? = null
        var attempt = 0
        while (found == null && attempt++ < 2) {
            socket.send(DatagramPacket(Mdns.question, Mdns.question.size, address))
            try {
                socket.receive(packet)
                found = Mdns.parse(packet.data, packet.length, host).firstOrNull()
            } catch (e: SocketTimeoutException) {
                // UDP can lose a packet. The loop tries one more time.
                continue
            }
        }
        found
    }
} catch (e: IOException) {
    log.error("The direct mDNS query failed", e)
    null
}
