package com.tenaciouscast.testlab

import android.annotation.SuppressLint
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Phase 0 experiment: connects to a Chromecast by IP address, without the Cast SDK. */
class DirectCast(private val host: String) {
    private lateinit var socket: SSLSocket
    private lateinit var input: DataInputStream
    private var requestId = 0

    init {
        require(InetAddress.getByName(host).isSiteLocalAddress) { "Only private addresses are permitted" }
    }

    fun run(url: String?) {
        queryMdns()
        val begin = System.nanoTime()
        connect()
        Log.i(TAG, "CAST connected by IP in ${(System.nanoTime() - begin) / 1_000_000} ms")
        send("receiver-0", CONNECTION, JSONObject().put("type", "CONNECT"))
        send("receiver-0", RECEIVER, request("LAUNCH").put("appId", "CC1AD845"))
        val application = waitFor("RECEIVER_STATUS") {
            it.getJSONObject("status").optJSONArray("applications")?.optJSONObject(0)
                ?.takeIf { app -> app.optString("appId") == "CC1AD845" }
        }
        val transport = application.getString("transportId")
        val session = application.getString("sessionId")
        Log.i(TAG, "CAST launched ${application.optString("displayName")}")
        send(transport, CONNECTION, JSONObject().put("type", "CONNECT"))
        if (url != null) {
            val media = JSONObject().put("contentId", url).put("contentType", "video/mp4").put("streamType", "BUFFERED")
            send(transport, MEDIA, request("LOAD").put("media", media).put("autoplay", true).put("sessionId", session))
            waitFor("MEDIA_STATUS") { it.firstStatus()?.takeIf { s -> s.optString("playerState") == "PLAYING" } }
            Log.i(TAG, "CAST PLAYING after ${(System.nanoTime() - begin) / 1_000_000} ms")
            Thread.sleep(8000)
            send(transport, MEDIA, request("GET_STATUS"))
            val position = waitFor("MEDIA_STATUS") { it.firstStatus()?.optDouble("currentTime")?.takeIf { t -> t > 5 } }
            Log.i(TAG, "CAST position=$position")
        }
        send("receiver-0", RECEIVER, request("STOP").put("sessionId", session))
        Thread.sleep(500)
        socket.close()
    }

    private fun JSONObject.firstStatus() = optJSONArray("status")?.optJSONObject(0)

    private fun request(type: String) = JSONObject().put("type", type).put("requestId", ++requestId)

    /** The certificate of a Chromecast is self-signed. Thus the system trust store cannot check it. */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun connect() {
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) = Unit
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        socket = tls.socketFactory.createSocket() as SSLSocket
        socket.connect(InetSocketAddress(host, 8009), 5000)
        socket.soTimeout = 15_000
        socket.startHandshake()
        input = DataInputStream(socket.inputStream)
    }

    private fun <T : Any> waitFor(type: String, select: (JSONObject) -> T?): T {
        val deadline = System.nanoTime() + 30_000_000_000
        while (System.nanoTime() < deadline) {
            val (source, namespace, payload) = receive()
            val message = JSONObject(payload)
            when (message.optString("type")) {
                "PING" -> send(source, namespace, JSONObject().put("type", "PONG"))
                "LAUNCH_ERROR", "LOAD_FAILED", "INVALID_REQUEST" -> error("Chromecast reply: $payload")
                type -> select(message)?.let { return it }
            }
        }
        error("No $type message in 30 s")
    }

    /** Writes a CastMessage protobuf: version, source, destination, namespace, type and text. */
    private fun send(destination: String, namespace: String, payload: JSONObject) {
        val body = ByteArrayOutputStream()
        fun text(field: Int, value: String) {
            val bytes = value.toByteArray()
            body.write(field shl 3 or 2)
            var size = bytes.size
            while (size > 127) {
                body.write(size and 127 or 128)
                size = size ushr 7
            }
            body.write(size)
            body.write(bytes)
        }
        body.write(byteArrayOf(8, 0))
        text(2, "sender-0")
        text(3, destination)
        text(4, namespace)
        body.write(byteArrayOf(40, 0))
        text(6, payload.toString())
        val size = body.size()
        val header = byteArrayOf((size shr 24).toByte(), (size shr 16).toByte(), (size shr 8).toByte(), size.toByte())
        socket.outputStream.write(header + body.toByteArray())
        socket.outputStream.flush()
    }

    private fun receive(): Triple<String, String, String> {
        val size = input.readInt()
        require(size in 1..65_536) { "Message size $size is not valid" }
        val data = ByteArray(size).also(input::readFully)
        var index = 0
        fun number(): Int {
            var value = 0
            var shift = 0
            while (true) {
                val next = data[index++].toInt()
                value = value or (next and 127 shl shift)
                if (next and 128 == 0) return value
                shift += 7
            }
        }
        val fields = mutableMapOf<Int, String>()
        while (index < size) {
            val key = number()
            val value = number()
            if (key and 7 == 2) {
                fields[key shr 3] = String(data, index, value)
                index += value
            }
        }
        return Triple(fields[2].orEmpty(), fields[4].orEmpty(), fields[6] ?: "{}")
    }

    /** Sends an mDNS question directly to the device. A device that supports this replies to our port. */
    private fun queryMdns() {
        val question = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            for (label in listOf("_googlecast", "_tcp", "local")) {
                write(label.length)
                write(label.toByteArray())
            }
            write(byteArrayOf(0, 0, 12, 0, 1))
        }.toByteArray()
        DatagramSocket().use { udp ->
            udp.soTimeout = 2000
            repeat(3) { attempt ->
                udp.send(DatagramPacket(question, question.size, InetAddress.getByName(host), 5353))
                try {
                    val reply = DatagramPacket(ByteArray(4096), 4096)
                    udp.receive(reply)
                    val text = String(reply.data, 0, reply.length, Charsets.ISO_8859_1)
                    Log.i(TAG, "MDNS direct reply: ${reply.length} bytes, googlecast=${"_googlecast" in text}, " +
                        "model=${Regex("md=([ -~]+?)(?=[^ -~]|$)").find(text)?.groupValues?.get(1)}, attempt=${attempt + 1}")
                    return
                } catch (e: SocketTimeoutException) {
                    Log.i(TAG, "MDNS no direct reply, attempt=${attempt + 1}: ${e.message}")
                }
            }
        }
    }

    private companion object {
        const val TAG = SpikeActivity.TAG
        const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        const val RECEIVER = "urn:x-cast:com.google.cast.receiver"
        const val MEDIA = "urn:x-cast:com.google.cast.media"
    }
}
