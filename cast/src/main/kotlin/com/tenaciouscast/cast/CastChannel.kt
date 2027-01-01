package com.tenaciouscast.cast

import android.annotation.SuppressLint
import com.tenaciouscast.core.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

internal const val CAST_PORT = 8009
internal const val RECEIVER_ID = "receiver-0"

internal object Namespace {
    const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
    const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
    const val RECEIVER = "urn:x-cast:com.google.cast.receiver"
    const val DISCOVERY = "urn:x-cast:com.google.cast.receiver.discovery"
    const val MEDIA = "urn:x-cast:com.google.cast.media"
}

internal class Received(val source: String, val namespace: String, val body: JsonObject) {
    val type get() = body.text("type")
}

internal fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.int(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
internal fun JsonObject.double(key: String) = (get(key) as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject.boolean(key: String) = (get(key) as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.child(key: String) = get(key) as? JsonObject
internal fun JsonObject.children(key: String) =
    (get(key) as? JsonArray).orEmpty<JsonElement>().filterIsInstance<JsonObject>()

/** One TLS connection to a Chromecast. The functions block. Use them only on `Dispatchers.IO`. */
internal class CastChannel(private val host: String, private val port: Int) : Closeable {
    private val socket: SSLSocket
    private val input: DataInputStream
    private val output: DataOutputStream

    init {
        val address = InetAddress.getByName(host)
        if (!address.isSiteLocalAddress && !address.isLoopbackAddress) throw IOException("Only private addresses are permitted")
        socket = context.socketFactory.createSocket() as SSLSocket
        try {
            socket.connect(InetSocketAddress(address, port), CONNECT_MILLIS)
            socket.soTimeout = READ_MILLIS
            socket.startHandshake()
            input = DataInputStream(socket.inputStream.buffered())
            output = DataOutputStream(socket.outputStream.buffered())
        } catch (e: IOException) {
            socket.close()
            throw e
        }
    }

    fun timeout(millis: Int) {
        socket.soTimeout = millis
    }

    @Synchronized
    fun send(destination: String, namespace: String, body: JsonObject) {
        val bytes = CastMessage(SENDER_ID, destination, namespace, body.toString()).encode()
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }

    fun receive(): Received {
        val size = input.readInt()
        if (size !in 1..MAXIMUM_BYTES) throw IOException("The Cast message size $size is not valid")
        val message = CastMessage.decode(ByteArray(size).also(input::readFully))
        val body = try {
            Json.parseToJsonElement(message.payload) as? JsonObject
        } catch (e: SerializationException) {
            throw IOException("The Cast payload is not valid", e)
        }
        return Received(message.source, message.namespace, body ?: JsonObject(emptyMap()))
    }

    override fun close() = socket.close()

    companion object {
        private const val SENDER_ID = "sender-tenaciouscast"
        private const val CONNECT_MILLIS = 5_000

        /** The Chromecast replies to each ping. Thus silence means that the connection is lost. */
        const val READ_MILLIS = 15_000
        private const val MAXIMUM_BYTES = 1024 * 1024

        /** The certificate of a Chromecast is self-signed. Thus the system trust store cannot check it. */
        private val context: SSLContext by lazy {
            @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
            val trust = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) = Unit
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        }
    }
}

internal fun message(type: String, requestId: Int? = null, fill: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
    put("type", type)
    requestId?.let { put("requestId", it) }
    fill()
}

/** Asks a device for its identity. Returns null if it is not a Cast device. */
internal suspend fun readIdentity(host: String, log: Log, port: Int = CAST_PORT): CastIdentity? =
    withContext(Dispatchers.IO) {
        try {
            CastChannel(host, port).use { channel ->
                channel.timeout(4_000)
                channel.send(RECEIVER_ID, Namespace.CONNECTION, message("CONNECT"))
                channel.send(RECEIVER_ID, Namespace.DISCOVERY, message("GET_DEVICE_INFO", 1))
                repeat(10) {
                    val reply = channel.receive().takeIf { it.type == "DEVICE_INFO" } ?: return@repeat
                    val id = reply.body.text("deviceId") ?: return@use null
                    return@use CastIdentity(
                        castId = normalizeId(id),
                        name = reply.body.text("friendlyName") ?: host,
                        model = reply.body.text("deviceModel").orEmpty(),
                        hasVideo = hasVideo(reply.body.int("deviceCapabilities")),
                        host = host,
                    )
                }
                null
            }
        } catch (e: IOException) {
            log.error("The identity of a Cast device is not readable", e)
            null
        }
    }
