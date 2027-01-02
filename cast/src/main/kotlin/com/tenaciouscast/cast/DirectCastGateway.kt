package com.tenaciouscast.cast

import com.tenaciouscast.core.CastEvent
import com.tenaciouscast.core.CastGateway
import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.ConnectMode
import com.tenaciouscast.core.DisconnectReason
import com.tenaciouscast.core.IdleReason
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.PlayerState
import com.tenaciouscast.core.PreparedMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException

internal const val DEFAULT_RECEIVER = "CC1AD845"

/** Controls a Chromecast by its IP address, with the Cast v2 protocol. It does not use the Cast SDK. */
internal class DirectCastGateway(
    private val scope: CoroutineScope,
    private val log: Log,
    /** Marks the videos of this app. A different phone can use the same load ID. */
    private val senderMark: String,
    private val port: Int = CAST_PORT,
    private val pingMillis: Long = 5_000,
    private val openMillis: Long = 20_000,
    private val host: suspend (castId: String) -> String?,
) : CastGateway {
    private val channel = Channel<CastEvent>(Channel.UNLIMITED)
    override val events = channel.receiveAsFlow()
    private var session: Session? = null

    override fun connect(connectionId: Int, target: CastTarget, mode: ConnectMode) {
        val previous = session?.also { it.finish(stopReceiver = false) }
        session = Session(connectionId, target, mode, previous?.job)
    }

    override fun disconnect(stopReceiver: Boolean) {
        // Keep the reference. The next connection waits for the end of this one.
        session?.finish(stopReceiver)
    }

    override fun load(loadId: Int, media: PreparedMedia, startMs: Long, autoplay: Boolean) {
        session?.load(loadId, media, startMs, autoplay)
    }

    override fun play() {
        session?.command("PLAY")
    }

    override fun pause() {
        session?.command("PAUSE")
    }

    override fun seek(positionMs: Long) {
        session?.command("SEEK", positionMs / 1000.0)
    }

    private class Outgoing(val destination: String, val namespace: String, val body: JsonObject)

    private inner class Session(
        private val id: Int,
        private val target: CastTarget,
        private val mode: ConnectMode,
        previous: Job?,
    ) {
        private var isConnected = false

        /** The number of the request that asks an open player for its video. */
        private var joinRequest: Int? = null
        private var isLaunched = false
        private var lastPlayer: PlayerState? = null

        private val outgoing = Channel<Outgoing>(Channel.UNLIMITED)
        private val lock = Any()

        @Volatile
        private var isFinished = false
        private var requestId = 0
        private var transport: String? = null
        private var receiverSession: String? = null
        private var isClosedByReceiver = false
        private var currentLoad = 0
        private val loadRequests = mutableMapOf<Int, Int>()
        private val loads = mutableMapOf<Int, Int>()
        private var mediaSession: Int? = null
        private var tv: Pair<Boolean?, Boolean?> = null to null

        val job = scope.launch(Dispatchers.IO) {
            withTimeoutOrNull(FINISH_MILLIS) { previous?.join() }
            try {
                run()
            } catch (e: IOException) {
                log.error("The direct Cast connection ended", e)
                end(DisconnectReason.LOST, e.toString())
            }
        }

        private suspend fun run() {
            val address = host(target.castId) ?: throw IOException("The IP address of the Chromecast is not known")
            if (isFinished) return
            val begin = System.nanoTime()
            CastChannel(address, port).use { cast ->
                log.info("Direct Cast connection open after ${(System.nanoTime() - begin) / 1_000_000} ms")
                coroutineScope {
                    val writer = launch { write(cast) }
                    val timer = launch { poll() }
                    val limit = launch {
                        delay(openMillis)
                        if (!isConnected) end(DisconnectReason.LOST, "The Chromecast did not open the player")
                    }
                    try {
                        send(RECEIVER_ID, Namespace.CONNECTION, message("CONNECT"))
                        if (mode == ConnectMode.NEW) launchPlayer() else request(RECEIVER_ID, Namespace.RECEIVER, "GET_STATUS")
                        while (!isFinished) handle(cast.receive())
                    } catch (e: IOException) {
                        // After "finish", the writer closes the socket.
                        if (!isFinished) throw e
                    } finally {
                        timer.cancel()
                        limit.cancel()
                        if (isFinished) withTimeoutOrNull(FINISH_MILLIS) { writer.join() }
                        writer.cancel()
                    }
                }
            }
        }

        private fun launchPlayer() {
            isLaunched = true
            request(RECEIVER_ID, Namespace.RECEIVER, "LAUNCH") { put("appId", DEFAULT_RECEIVER) }
        }

        private fun connected(loadId: Int?) {
            isConnected = true
            emit(CastEvent.Connected(id, loadId))
        }

        private suspend fun write(cast: CastChannel) {
            try {
                for (next in outgoing) cast.send(next.destination, next.namespace, next.body)
            } catch (e: IOException) {
                if (!isFinished) log.error("The direct Cast connection cannot send", e)
            }
            // This also stops the read that is in progress.
            cast.close()
        }

        private suspend fun poll() = coroutineScope {
            var count = 0
            while (isActive) {
                delay(pingMillis)
                send(RECEIVER_ID, Namespace.HEARTBEAT, message("PING"))
                // The Chromecast sends a status only after a change. The position needs regular updates.
                if (++count % 2 == 0) transport?.let { request(it, Namespace.MEDIA, "GET_STATUS") }
            }
        }

        private fun send(destination: String, namespace: String, body: JsonObject) {
            outgoing.trySend(Outgoing(destination, namespace, body))
        }

        private fun request(
            destination: String,
            namespace: String,
            type: String,
            fill: JsonObjectBuilder.() -> Unit = {},
        ): Int = synchronized(lock) {
            val number = ++requestId
            send(destination, namespace, message(type, number, fill))
            number
        }

        fun finish(stopReceiver: Boolean): Unit = synchronized(lock) {
            if (isFinished) return
            isFinished = true
            val session = receiverSession
            if (stopReceiver && session != null) {
                request(RECEIVER_ID, Namespace.RECEIVER, "STOP") { put("sessionId", session) }
            }
            transport?.let { send(it, Namespace.CONNECTION, message("CLOSE")) }
            send(RECEIVER_ID, Namespace.CONNECTION, message("CLOSE"))
            outgoing.close()
        }

        /** Gives the event one time only. Then the session gives no more events. */
        private fun end(reason: DisconnectReason, detail: String): Unit = synchronized(lock) {
            if (isFinished) return
            emit(CastEvent.Disconnected(id, reason, detail))
            finish(stopReceiver = false)
        }

        private fun emit(event: CastEvent): Unit = synchronized(lock) {
            if (!isFinished) channel.trySend(event)
        }

        fun load(loadId: Int, media: PreparedMedia, startMs: Long, autoplay: Boolean): Unit = synchronized(lock) {
            val destination = transport ?: return
            currentLoad = loadId
            mediaSession = null
            val number = request(destination, Namespace.MEDIA, "LOAD") {
                put("sessionId", receiverSession)
                put("autoplay", autoplay)
                put("currentTime", startMs / 1000.0)
                putJsonObject("media") {
                    put("contentId", media.url)
                    put("contentType", media.contentType)
                    put("streamType", "BUFFERED")
                    putJsonObject("metadata") {
                        put("metadataType", 1)
                        put("title", media.title)
                    }
                    putJsonObject("customData") {
                        put("loadId", loadId)
                        put("sender", senderMark)
                    }
                }
            }
            loadRequests[number] = loadId
        }

        fun command(type: String, seconds: Double? = null): Unit = synchronized(lock) {
            val destination = transport
            val current = mediaSession
            if (destination == null || current == null) {
                log.info("The Cast command $type has no active video")
                return
            }
            request(destination, Namespace.MEDIA, type) {
                put("mediaSessionId", current)
                seconds?.let { put("currentTime", it) }
            }
        }

        private fun handle(received: Received) {
            when (received.type) {
                "PING" -> send(received.source, received.namespace, message("PONG"))
                "RECEIVER_STATUS" -> received.body.child("status")?.let(::receiver)
                "MEDIA_STATUS" -> if (received.source == transport) {
                    val request = received.body.int("requestId")
                    val all = received.body.children("status")
                    if (isConnected || join(all, request)) all.forEach { media(it, request) }
                }
                "LAUNCH_ERROR" -> end(DisconnectReason.LOST, "Launch error: ${received.body.text("reason")}")
                "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST", "INVALID_PLAYER_STATE" -> failed(received)
                "CLOSE" -> if (received.source == transport) {
                    // The next receiver status tells if the player still exists.
                    isClosedByReceiver = true
                    request(RECEIVER_ID, Namespace.RECEIVER, "GET_STATUS")
                }
            }
        }

        private fun failed(received: Received): Unit = synchronized(lock) {
            val loadId = loadRequests.remove(received.body.int("requestId"))
            log.info("Cast reply: ${received.type} load=$loadId reason=${received.body.text("reason")}")
            // A new load cancels the old one. This is not an error.
            if (loadId != null && received.type != "LOAD_CANCELLED") {
                emit(CastEvent.LoadFailed(id, loadId, received.type.orEmpty()))
            }
        }

        private fun receiver(status: JsonObject) {
            val now = status.boolean("isStandBy") to status.boolean("isActiveInput")
            val apps = status.children("applications")
            if (transport == null) {
                if (!isLaunched && !canOpen(apps)) return
                val app = apps.firstOrNull { it.text("appId") == DEFAULT_RECEIVER } ?: return
                val destination = app.text("transportId") ?: return
                synchronized(lock) {
                    transport = destination
                    receiverSession = app.text("sessionId")
                }
                send(destination, Namespace.CONNECTION, message("CONNECT"))
                if (isLaunched) connected(loadId = null)
                else joinRequest = request(destination, Namespace.MEDIA, "GET_STATUS")
            } else if (apps.none { it.text("sessionId") == receiverSession }) {
                return end(DisconnectReason.CLOSED, "Active app: ${apps.firstOrNull()?.text("displayName")}")
            } else if (isClosedByReceiver) {
                return end(DisconnectReason.LOST, "The player closed the connection")
            }
            if (now != tv) {
                tv = now
                emit(CastEvent.TvState(id, now.first, now.second))
            }
        }

        /** Returns true if our player can be open. */
        private fun canOpen(apps: List<JsonObject>): Boolean {
            if (apps.any { it.text("appId") == DEFAULT_RECEIVER }) return true
            when {
                apps.any { it.boolean("isIdleScreen") != true } ->
                    end(DisconnectReason.CLOSED, "Active app: ${apps.first().text("displayName")}")
                mode == ConnectMode.JOIN -> end(DisconnectReason.NO_PLAYER, "The TV is idle")
                else -> launchPlayer()
            }
            return false
        }

        /** Looks for our video in a player that is already open. Returns true if the player has it. */
        private fun join(all: List<JsonObject>, replyTo: Int?): Boolean {
            if (replyTo != joinRequest) return false
            // A player with an error cannot continue.
            val videos = all.filter { it.child("media") != null && it.text("idleReason") != "ERROR" }
            val ours = videos.firstNotNullOfOrNull { loadIdOf(it) }
            when {
                ours != null -> {
                    currentLoad = ours
                    connected(ours)
                }
                videos.any { it.text("playerState") != "IDLE" } ->
                    end(DisconnectReason.CLOSED, "The player has a video of a different sender")
                mode == ConnectMode.JOIN -> end(DisconnectReason.NO_PLAYER, "The player has no video")
                else -> connected(loadId = null)
            }
            return ours != null
        }

        private fun loadIdOf(status: JsonObject) =
            status.child("media")?.child("customData")?.takeIf { it.text("sender") == senderMark }?.int("loadId")

        private fun media(status: JsonObject, replyTo: Int?): Unit = synchronized(lock) {
            val number = status.int("mediaSessionId") ?: return
            val info = status.child("media")
            // Only the first status of a video contains its data.
            loadIdOf(status)?.let { loads[number] = it }
            loadRequests.remove(replyTo)?.let { loads[number] = it }
            val loadId = loads[number]
            if (loadId == currentLoad) mediaSession = number
            val extended = status.child("extendedStatus")?.text("playerState")
            val player = when (val state = status.text("playerState")) {
                "PLAYING" -> PlayerState.PLAYING
                "PAUSED" -> PlayerState.PAUSED
                "BUFFERING" -> PlayerState.BUFFERING
                "LOADING" -> PlayerState.LOADING
                "IDLE" -> if (extended == "LOADING") PlayerState.LOADING else PlayerState.IDLE
                else -> return log.info("The player state $state is not known")
            }
            if (player != lastPlayer) {
                lastPlayer = player
                // A request ID that is not 0 means that a Cast sender caused this change. See tools/testlab/cast-record.py.
                log.info("Cast status: player=$player requestId=$replyTo load=$loadId")
            }
            val idle = when (status.text("idleReason")) {
                "FINISHED" -> IdleReason.FINISHED
                "CANCELLED" -> IdleReason.CANCELED
                "INTERRUPTED" -> IdleReason.INTERRUPTED
                "ERROR" -> IdleReason.ERROR
                else -> null
            }
            emit(
                CastEvent.Media(
                    id, loadId, player, idle.takeIf { player == PlayerState.IDLE },
                    ((status.double("currentTime") ?: 0.0) * 1000).toLong(),
                    info?.double("duration")?.let { (it * 1000).toLong() },
                ),
            )
        }
    }

    private companion object {
        const val FINISH_MILLIS = 3_000L
    }
}
