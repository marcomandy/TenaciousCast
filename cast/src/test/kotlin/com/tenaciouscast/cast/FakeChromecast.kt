package com.tenaciouscast.cast

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** A TLS server that replies as a Chromecast. [onMessage] can replace the reply to a message type. */
internal class FakeChromecast : Closeable {
    private val server = context.serverSocketFactory.createServerSocket(0)
    private val sockets = CopyOnWriteArrayList<SSLSocket>()
    val port get() = server.localPort
    val received = CopyOnWriteArrayList<Pair<String, JsonObject>>()
    var silent = false
    var onMessage: FakeChromecast.(type: String, body: JsonObject) -> Boolean = { _, _ -> false }
    private var mediaInfo = "{}"
    var mediaSession = 0

    /** The app that is open now. Not null makes the device reply to status requests. */
    var openApp: String? = null
    var playerState: String? = null

    init {
        thread(isDaemon = true) {
            try {
                while (true) (server.accept() as SSLSocket).let { thread(isDaemon = true) { serve(it) } }
            } catch (e: IOException) {
                // The test closed the server.
            }
        }
    }

    fun types() = received.map { it.first }

    fun count(type: String) = types().count { it == type }

    private fun serve(socket: SSLSocket) {
        sockets += socket
        try {
            val input = DataInputStream(socket.inputStream)
            while (true) {
                val message = CastMessage.decode(ByteArray(input.readInt()).also(input::readFully))
                val body = Json.parseToJsonElement(message.payload).jsonObject
                val type = body.text("type").orEmpty()
                received += type to body
                if (!silent && !onMessage(type, body)) reply(type, body, message.namespace)
            }
        } catch (e: IOException) {
            sockets -= socket
        }
    }

    private fun reply(type: String, body: JsonObject, namespace: String) {
        val request = body.int("requestId") ?: 0
        when (type) {
            "PING" -> send(RECEIVER_ID, Namespace.HEARTBEAT, """{"type":"PONG"}""")
            "LAUNCH" -> receiverStatus(request = request)
            "GET_STATUS" -> if (openApp != null) {
                if (namespace == Namespace.RECEIVER) return receiverStatus(openApp, request = request)
                val state = playerState
                if (state != null) return mediaStatus(state, 40.0, withMedia = true, request = request)
                send("t-s1", Namespace.MEDIA, """{"type":"MEDIA_STATUS","requestId":$request,"status":[]}""")
            }
            "GET_DEVICE_INFO" -> send(
                RECEIVER_ID, Namespace.DISCOVERY,
                """{"type":"DEVICE_INFO","requestId":$request,"deviceId":"AB-12","friendlyName":"Téléviseur",""" +
                    """"deviceModel":"Chromecast","deviceCapabilities":200709}""",
            )
            "LOAD" -> {
                mediaSession++
                mediaInfo = body.child("media").toString().dropLast(1) + ""","duration":600.0}"""
                mediaStatus("PLAYING", body.double("currentTime")!!, withMedia = true, request = request)
            }
            "PAUSE" -> mediaStatus("PAUSED", 12.5)
            "PLAY" -> mediaStatus("PLAYING", 12.5)
            "SEEK" -> mediaStatus("PLAYING", body.double("currentTime")!!)
        }
    }

    fun receiverStatus(app: String? = DEFAULT_RECEIVER, session: String = "s1", extra: String = "", request: Int = 0) {
        val apps = app?.let {
            """{"appId":"$it","displayName":"App","sessionId":"$session",""" +
                """"isIdleScreen":${it == BACKDROP},"transportId":"t-$session"}"""
        }
        send(
            RECEIVER_ID, Namespace.RECEIVER,
            """{"type":"RECEIVER_STATUS","requestId":$request,"status":{"applications":[${apps.orEmpty()}]$extra}}""",
        )
    }

    fun mediaStatus(
        state: String,
        seconds: Double,
        idle: String? = null,
        withMedia: Boolean = false,
        request: Int = 0,
        session: Int = mediaSession,
        media: String = mediaInfo,
    ) {
        val reason = idle?.let { ""","idleReason":"$it"""" }.orEmpty()
        val info = if (withMedia) ""","media":$media""" else ""
        send(
            "t-s1", Namespace.MEDIA,
            """{"type":"MEDIA_STATUS","requestId":$request,"status":[{"mediaSessionId":$session,""" +
                """"playerState":"$state","currentTime":$seconds$reason$info}]}""",
        )
    }

    fun send(source: String, namespace: String, payload: String) {
        val bytes = CastMessage(source, "*", namespace, payload).encode()
        for (socket in sockets) synchronized(socket) {
            DataOutputStream(socket.outputStream).run {
                writeInt(bytes.size)
                write(bytes)
                flush()
            }
        }
    }

    fun dropConnections() = sockets.forEach { it.close() }

    override fun close() {
        server.close()
        dropConnections()
    }

    companion object {
        const val BACKDROP = "E8C28D3C"

        /** `keytool` of the JDK makes a self-signed certificate. */
        private val context: SSLContext by lazy {
            val file = File.createTempFile("chromecast", ".p12").apply { delete() }
            val secret = "test-password"
            val process = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "a", "-keyalg", "RSA",
                "-dname", "CN=test", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", secret,
            ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
            val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, secret.toCharArray()) } }
            file.delete()
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            keys.init(store, secret.toCharArray())
            SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        }
    }
}
