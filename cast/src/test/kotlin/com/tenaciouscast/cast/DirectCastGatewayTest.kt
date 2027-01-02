package com.tenaciouscast.cast

import com.tenaciouscast.core.CastEvent
import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.ConnectMode
import com.tenaciouscast.core.DisconnectReason
import com.tenaciouscast.core.IdleReason
import com.tenaciouscast.core.ListLog
import com.tenaciouscast.core.PlayerState
import com.tenaciouscast.core.PreparedMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectCastGatewayTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tv = FakeChromecast()
    private val log = ListLog()
    private val gateway = DirectCastGateway(scope, log, "me", tv.port, pingMillis = 100) { "127.0.0.1" }
    private val events: ReceiveChannel<CastEvent> = gateway.events.produceIn(scope)
    private val target = CastTarget("ab12", "TV")
    private val media = PreparedMedia("http://192.0.2.1/v/secret-token/0.mp4", "video/mp4", "Title")

    @After
    fun close() {
        scope.cancel()
        tv.close()
    }

    private suspend fun next() = withTimeout(5_000) { events.receive() }

    private suspend fun nextMedia(): CastEvent.Media {
        while (true) (next() as? CastEvent.Media)?.let { return it }
    }

    private suspend fun noEvent() = assertNull(withTimeoutOrNull(300) { events.receive() })

    private suspend fun playing() {
        gateway.connect(1, target)
        nextConnected()
        gateway.load(7, media, 5_000, autoplay = true)
        assertEquals(CastEvent.Media(1, 7, PlayerState.PLAYING, null, 5_000, 600_000), nextMedia())
    }

    private suspend fun nextConnected() {
        while (next() !is CastEvent.Connected) Unit
    }

    private suspend fun waitFor(condition: () -> Boolean) = withTimeout(5_000) {
        while (!condition()) kotlinx.coroutines.delay(10)
    }

    @Test
    fun `a message stays the same after encode and decode`() {
        val message = CastMessage("a", "b", "c", "è".repeat(300))
        assertEquals(message, CastMessage.decode(message.encode()))
    }

    @Test
    fun `load, pause, seek and end`() = runBlocking {
        playing()
        gateway.pause()
        assertEquals(PlayerState.PAUSED, nextMedia().player)
        gateway.play()
        assertEquals(PlayerState.PLAYING, nextMedia().player)
        gateway.seek(90_500)
        assertEquals(90_500, nextMedia().positionMs)
        tv.mediaStatus("IDLE", 0.0, "FINISHED")
        val end = nextMedia()
        assertEquals(IdleReason.FINISHED to 7, end.idleReason to end.loadId)
    }

    @Test
    fun `a video of a different sender has no load ID`() = runBlocking {
        playing()
        tv.mediaStatus("IDLE", 0.0, "INTERRUPTED")
        assertEquals(7, nextMedia().loadId)
        val foreign = """{"contentId":"x","customData":{"loadId":7,"sender":"other-phone"}}"""
        tv.mediaStatus("PLAYING", 1.0, withMedia = true, session = 50, media = foreign)
        assertNull(nextMedia().loadId)
    }

    @Test
    fun `a different app closes the connection`() = runBlocking {
        playing()
        tv.receiverStatus("OTHER", "s2")
        assertEquals(DisconnectReason.CLOSED, (next() as CastEvent.Disconnected).reason)
        noEvent()
    }

    @Test
    fun `a dropped connection is lost`() = runBlocking {
        playing()
        tv.dropConnections()
        assertEquals(DisconnectReason.LOST, (next() as CastEvent.Disconnected).reason)
        noEvent()
    }

    @Test
    fun `the gateway keeps the connection alive and asks for the position`() = runBlocking {
        playing()
        waitFor { tv.count("PING") >= 4 && tv.count("GET_STATUS") >= 2 }
    }

    @Test
    fun `a stop closes the player and gives no event`() = runBlocking {
        playing()
        gateway.disconnect(stopReceiver = true)
        waitFor { tv.count("STOP") == 1 && "CLOSE" in tv.types() }
        noEvent()
    }

    @Test
    fun `a disconnection without stop keeps the player open`() = runBlocking {
        playing()
        gateway.disconnect(stopReceiver = false)
        waitFor { "CLOSE" in tv.types() }
        assertEquals(0, tv.count("STOP"))
    }

    @Test
    fun `a failed load gives its ID`() = runBlocking {
        tv.onMessage = { type, body ->
            if (type == "LOAD") {
                send("t-s1", Namespace.MEDIA, """{"type":"LOAD_FAILED","requestId":${body.int("requestId")}}""")
            }
            type == "LOAD"
        }
        gateway.connect(1, target)
        nextConnected()
        gateway.load(3, media, 0, autoplay = true)
        assertEquals(3, (next() as CastEvent.LoadFailed).loadId)
    }

    @Test
    fun `a launch error and an unknown address are lost connections`() = runBlocking {
        tv.onMessage = { type, _ ->
            if (type == "LAUNCH") send(RECEIVER_ID, Namespace.RECEIVER, """{"type":"LAUNCH_ERROR","reason":"X"}""")
            type == "LAUNCH"
        }
        gateway.connect(1, target)
        assertEquals(1, (next() as CastEvent.Disconnected).connectionId)
        val other = DirectCastGateway(scope, log, "me", tv.port) { null }
        val otherEvents = other.events.produceIn(scope)
        other.connect(9, target)
        assertTrue(withTimeout(5_000) { otherEvents.receive() } is CastEvent.Disconnected)
    }

    @Test
    fun `the TV state comes only after a change`() = runBlocking {
        playing()
        tv.receiverStatus(extra = ""","isStandBy":false,"isActiveInput":true""")
        assertEquals(CastEvent.TvState(1, standby = false, activeInput = true), next())
        tv.receiverStatus(extra = ""","isStandBy":false,"isActiveInput":true""")
        tv.receiverStatus(extra = ""","isStandBy":true,"isActiveInput":false""")
        assertEquals(CastEvent.TvState(1, standby = true, activeInput = false), next())
    }

    @Test
    fun `a new connection makes the old one silent`() = runBlocking {
        playing()
        gateway.connect(2, target)
        assertEquals(CastEvent.Connected(2), next())
    }

    /** A new process connects to the player of the old process. */
    private suspend fun join(mode: ConnectMode): CastEvent {
        gateway.connect(2, target, mode)
        return next()
    }

    private suspend fun openPlayer(state: String?) {
        playing()
        gateway.disconnect(stopReceiver = false)
        tv.openApp = DEFAULT_RECEIVER
        tv.playerState = state
        tv.received.clear()
    }

    @Test
    fun `a join finds our video and controls it`() = runBlocking {
        openPlayer("PLAYING")
        assertEquals(CastEvent.Connected(2, 7), join(ConnectMode.JOIN))
        assertEquals(CastEvent.Media(2, 7, PlayerState.PLAYING, null, 40_000, 600_000), next())
        gateway.pause()
        waitFor { tv.count("PAUSE") == 1 }
        assertEquals(0, tv.count("LAUNCH") + tv.count("LOAD"))
    }

    @Test
    fun `a join does not touch a different app or a different sender`() = runBlocking {
        openPlayer("PLAYING")
        tv.openApp = "OTHER"
        assertEquals(DisconnectReason.CLOSED, (join(ConnectMode.JOIN_OR_OPEN) as CastEvent.Disconnected).reason)
        tv.openApp = DEFAULT_RECEIVER
        val other = DirectCastGateway(scope, log, "other-phone", tv.port) { "127.0.0.1" }
        val otherEvents = other.events.produceIn(scope)
        other.connect(3, target, ConnectMode.JOIN_OR_OPEN)
        val event = withTimeout(5_000) { otherEvents.receive() }
        assertEquals(DisconnectReason.CLOSED, (event as CastEvent.Disconnected).reason)
        assertEquals(0, tv.count("LAUNCH") + tv.count("LOAD") + tv.count("STOP"))
    }

    @Test
    fun `a join opens the player on an idle TV only if this is permitted`() = runBlocking {
        tv.openApp = FakeChromecast.BACKDROP
        assertEquals(DisconnectReason.NO_PLAYER, (join(ConnectMode.JOIN) as CastEvent.Disconnected).reason)
        assertEquals(0, tv.count("LAUNCH"))
        assertEquals(CastEvent.Connected(2), join(ConnectMode.JOIN_OR_OPEN))
        assertEquals(1, tv.count("LAUNCH"))
    }

    @Test
    fun `an open player with no video or with an error accepts a load`() = runBlocking {
        for (state in listOf(null, "IDLE")) {
            openPlayer(state)
            tv.onMessage = { type, body ->
                val isJoin = type == "GET_STATUS" && state != null && body.int("requestId") == 2
                if (isJoin) mediaStatus("IDLE", 0.0, "ERROR", withMedia = true, request = 2)
                isJoin
            }
            assertEquals(CastEvent.Connected(2), join(ConnectMode.JOIN_OR_OPEN))
            gateway.load(8, media, 0, autoplay = true)
            assertEquals(8, nextMedia().loadId)
            tv.onMessage = { _, _ -> false }
            tv.openApp = null
        }
    }

    @Test
    fun `a Chromecast that does not open the player is a lost connection`() = runBlocking {
        tv.onMessage = { type, _ -> type == "LAUNCH" }
        val quick = DirectCastGateway(scope, log, "me", tv.port, pingMillis = 50, openMillis = 300) { "127.0.0.1" }
        val quickEvents = quick.events.produceIn(scope)
        quick.connect(1, target)
        val event = withTimeout(5_000) { quickEvents.receive() }
        assertEquals(DisconnectReason.LOST, (event as CastEvent.Disconnected).reason)
    }

    @Test
    fun `the identity of a device`() = runBlocking {
        assertEquals(
            CastIdentity("ab12", "Téléviseur", "Chromecast", hasVideo = true, host = "127.0.0.1"),
            readIdentity("127.0.0.1", log, tv.port),
        )
        assertFalse(hasVideo(198660))
    }

    @Test
    fun `the log never contains the token`() = runBlocking {
        playing()
        tv.dropConnections()
        next()
        assertFalse(log.lines.any { "secret-token" in it })
    }
}
