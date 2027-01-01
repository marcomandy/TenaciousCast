package com.tenaciouscast.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerTest {
    private class FakePreparer : MediaPreparer {
        var error: SourceException? = null
        var gate: CompletableDeferred<Unit>? = null
        var prepared = 0
        var released = 0

        override suspend fun prepare(video: VideoRef): PreparedMedia {
            prepared++
            gate?.await()
            error?.let { throw it }
            return PreparedMedia("http://host/v/secret-token/0.mp4", "video/mp4", video.title)
        }

        override suspend fun release() {
            released++
        }
    }

    private val gateway = FakeCastGateway()
    private val preparer = FakePreparer()
    private val log = ListLog()
    private val video = VideoRef("drive", "folder/video.mp4")
    private val tv = CastTarget("a", "TV A")

    private fun test(block: suspend TestScope.(PlaybackController) -> Unit) = runTest {
        block(PlaybackController(backgroundScope, gateway, preparer, { testScheduler.currentTime }, log))
    }

    private fun TestScope.playing(controller: PlaybackController, positionMs: Long = 0) {
        controller.send(PlaybackEvent.Start(video, tv))
        runCurrent()
        gateway.connected()
        // The next status needs the ID of the load.
        runCurrent()
        gateway.media(PlayerState.BUFFERING)
        gateway.media(PlayerState.PLAYING, positionMs)
        runCurrent()
        assertEquals(Phase.ACTIVE, controller.state.value.phase)
        gateway.calls.clear()
    }

    private val PlaybackController.now get() = state.value

    private fun TestScope.emit(action: FakeCastGateway.() -> Unit) {
        gateway.action()
        runCurrent()
    }

    @Test
    fun `a video goes through all phases to the end`() = test { c ->
        c.send(PlaybackEvent.Start(video, tv))
        assertEquals(Phase.PREPARING, c.now.phase)
        runCurrent()
        assertEquals(Phase.CONNECTING, c.now.phase)
        emit { connected() }
        assertEquals(Phase.LOADING, c.now.phase)
        emit { media(PlayerState.PLAYING) }
        assertEquals(Phase.ACTIVE, c.now.phase)
        emit { media(PlayerState.IDLE, 600_000, IdleReason.FINISHED) }
        assertEquals(Phase.IDLE, c.now.phase)
        assertEquals(EndCause.FINISHED, c.now.end)
        assertEquals(1, preparer.released)
        assertEquals(listOf("connect a", "load 0 true", "disconnect true"), gateway.calls)
    }

    @Test
    fun `the position advances only during playback`() = test { c ->
        playing(c, 10_000)
        advanceTimeBy(5_000)
        assertEquals(15_000, c.positionMs)
        emit { media(PlayerState.BUFFERING, 15_000) }
        advanceTimeBy(5_000)
        assertEquals(15_000, c.positionMs)
    }

    @Test
    fun `a pause from the app stays a user pause`() = test { c ->
        playing(c, 10_000)
        c.send(PlaybackEvent.Pause)
        // This status is older than the command.
        emit { media(PlayerState.PLAYING, 10_100) }
        assertEquals(PauseCause.USER, c.now.pause)
        emit { media(PlayerState.PAUSED, 10_200) }
        assertEquals(PauseCause.USER, c.now.pause)
        c.send(PlaybackEvent.Play)
        emit { media(PlayerState.PAUSED, 10_200) }
        assertNull(c.now.pause)
        emit { media(PlayerState.PLAYING, 10_200) }
        assertNull(c.now.pause)
        assertEquals(listOf("pause", "play"), gateway.calls)
    }

    @Test
    fun `an external pause changes the intent and does not start playback again`() = test { c ->
        playing(c)
        emit { media(PlayerState.PAUSED, 5_000) }
        assertEquals(PauseCause.EXTERNAL, c.now.pause)
        assertFalse(c.now.intent!!.play)
        advanceTimeBy(60_000)
        assertEquals(emptyList<String>(), gateway.calls)
        emit { media(PlayerState.PLAYING, 5_000) }
        assertNull(c.now.pause)
        assertTrue(c.now.intent!!.play)
    }

    @Test
    fun `a lost connection soon after an external pause means that the TV is off`() = test { c ->
        playing(c)
        emit { media(PlayerState.PAUSED, 5_000) }
        advanceTimeBy(44_000)
        emit { lost() }
        assertEquals(Phase.INTERRUPTED, c.now.phase)
        assertEquals(Problem.TvOff, c.now.problem)
        assertEquals(5_000, c.now.intent!!.positionMs)
        advanceTimeBy(120_000)
        assertEquals(listOf("disconnect false"), gateway.calls)
    }

    @Test
    fun `a lost connection long after an external pause is not a TV problem`() = test { c ->
        playing(c)
        emit { media(PlayerState.PAUSED, 5_000) }
        advanceTimeBy(121_000)
        emit { lost() }
        assertEquals(Problem.ConnectionLost, c.now.problem)
        assertFalse(c.now.intent!!.play)
    }

    @Test
    fun `only a change of the TV state classifies a pause`() = test { c ->
        playing(c)
        // In phase 0, the value was always true.
        emit { tv(standby = true) }
        emit { media(PlayerState.PAUSED) }
        emit { tv(standby = true) }
        assertEquals(PauseCause.EXTERNAL, c.now.pause)
        emit { tv(standby = false) }
        emit { tv(standby = null) }
        assertEquals(PauseCause.EXTERNAL, c.now.pause)
        emit { tv(standby = true) }
        assertEquals(PauseCause.TV_OFF, c.now.pause)
    }

    @Test
    fun `a change of the active input classifies a pause`() = test { c ->
        playing(c)
        emit { tv(null, activeInput = true) }
        emit { media(PlayerState.PAUSED) }
        emit { tv(null, activeInput = false) }
        assertEquals(PauseCause.TV_OFF, c.now.pause)
    }

    @Test
    fun `a TV that goes off does not change a user pause`() = test { c ->
        playing(c)
        emit { tv(false) }
        c.send(PlaybackEvent.Pause)
        emit { media(PlayerState.PAUSED) }
        emit { tv(true) }
        assertEquals(PauseCause.USER, c.now.pause)
    }

    @Test
    fun `the connection has two more attempts`() = test { c ->
        c.send(PlaybackEvent.Start(video, tv))
        runCurrent()
        emit { connected() }
        // FASE0, point 6: the session ends immediately after the connection.
        emit { lost() }
        assertEquals(Phase.CONNECTING, c.now.phase)
        advanceTimeBy(1_001)
        assertEquals(2, gateway.calls.count { it == "connect a" })
        emit { lost() }
        advanceTimeBy(1_900)
        assertEquals(2, gateway.calls.count { it == "connect a" })
        advanceTimeBy(200)
        assertEquals(3, gateway.calls.count { it == "connect a" })
        emit { lost() }
        assertEquals(Problem.ConnectionFailed, c.now.problem)
    }

    @Test
    fun `a successful load resets the attempts`() = test { c ->
        c.send(PlaybackEvent.Start(video, tv))
        runCurrent()
        emit { lost() }
        advanceTimeBy(1_001)
        emit { connected() }
        emit { media(PlayerState.PLAYING) }
        assertEquals(0, c.now.failedAttempts)
    }

    @Test
    fun `no reply to a connection or a load gives a problem`() = test { c ->
        c.send(PlaybackEvent.Start(video, tv))
        advanceTimeBy(3 * PlaybackMachine.CONNECT_LIMIT_MS + 3_100)
        assertEquals(Problem.ConnectionFailed, c.now.problem)
        c.send(PlaybackEvent.Retry)
        runCurrent()
        emit { connected() }
        advanceTimeBy(PlaybackMachine.LOAD_LIMIT_MS + 1)
        assertEquals(Problem.PlaybackFailed, c.now.problem)
    }

    @Test
    fun `a lost connection keeps the video and a retry loads it at the same position`() = test { c ->
        playing(c, 30_000)
        advanceTimeBy(10_000)
        emit { lost() }
        assertEquals(Problem.ConnectionLost, c.now.problem)
        assertEquals(0, preparer.released)
        c.send(PlaybackEvent.Retry)
        runCurrent()
        emit { connected() }
        assertEquals("load 40000 true", gateway.calls.last())
    }

    @Test
    fun `old, duplicate and foreign events have no effect`() = test { c ->
        playing(c)
        val before = c.now
        emit { lost(connectionId - 1) }
        emit { media(PlayerState.IDLE, idle = IdleReason.INTERRUPTED, load = loadId - 1) }
        emit { media(PlayerState.IDLE, idle = IdleReason.ERROR, load = null) }
        emit { connected() }
        assertEquals(before, c.now)
        emit { media(PlayerState.IDLE, idle = IdleReason.FINISHED) }
        emit { media(PlayerState.IDLE, idle = IdleReason.FINISHED) }
        emit { media(PlayerState.PLAYING) }
        emit { lost() }
        assertEquals(EndCause.FINISHED, c.now.end)
        assertEquals(1, preparer.released)
    }

    @Test
    fun `user decisions on the TV stop playback and do not take control back`() {
        val decisions: List<FakeCastGateway.() -> Unit> = listOf(
            { media(PlayerState.IDLE, idle = IdleReason.CANCELED) },
            { media(PlayerState.IDLE, idle = IdleReason.INTERRUPTED) },
            { closed() },
        )
        for (decision in decisions) test { c ->
            playing(c)
            emit(decision)
            assertEquals(Phase.IDLE, c.now.phase)
            assertEquals(EndCause.STOPPED_ON_TV, c.now.end)
            advanceTimeBy(600_000)
            assertEquals(listOf("disconnect false"), gateway.calls)
        }
    }

    @Test
    fun `an error of the player is an interruption`() = test { c ->
        playing(c, 7_000)
        emit { media(PlayerState.IDLE, 0, IdleReason.ERROR) }
        assertEquals(Problem.PlaybackFailed, c.now.problem)
        assertEquals(7_000, c.now.intent!!.positionMs)
    }

    @Test
    fun `a new video on the same device uses the same connection`() = test { c ->
        playing(c)
        val old = gateway.loadId
        c.send(PlaybackEvent.Start(VideoRef("drive", "other.mp4"), tv))
        runCurrent()
        assertEquals(listOf("load 0 true"), gateway.calls)
        emit { media(PlayerState.IDLE, idle = IdleReason.INTERRUPTED, load = old) }
        emit { media(PlayerState.PLAYING) }
        assertEquals(Phase.ACTIVE, c.now.phase)
        assertEquals("other.mp4", c.now.intent!!.video.title)
    }

    @Test
    fun `a new video on a different device closes the old player`() = test { c ->
        playing(c)
        c.send(PlaybackEvent.Start(video, CastTarget("b", "TV B")))
        runCurrent()
        assertEquals(listOf("disconnect true", "connect b"), gateway.calls)
    }

    @Test
    fun `a pause during the load applies after the load`() = test { c ->
        c.send(PlaybackEvent.Start(video, tv))
        runCurrent()
        emit { connected() }
        c.send(PlaybackEvent.Pause)
        emit { media(PlayerState.PLAYING) }
        assertEquals("pause", gateway.calls.last())
        emit { media(PlayerState.PAUSED) }
        assertEquals(PauseCause.USER, c.now.pause)
    }

    @Test
    fun `a pause during the preparation loads a paused video`() = test { c ->
        c.send(PlaybackEvent.Start(video, tv))
        c.send(PlaybackEvent.Pause)
        runCurrent()
        emit { connected() }
        assertEquals("load 0 false", gateway.calls.last())
        emit { media(PlayerState.PAUSED) }
        assertEquals(PauseCause.USER, c.now.pause)
        c.send(PlaybackEvent.Play)
        assertEquals("play", gateway.calls.last())
    }

    @Test
    fun `fast seeks add up, and an old status does not change the position`() = test { c ->
        playing(c, 100_000)
        repeat(3) { c.send(PlaybackEvent.SeekBy(10_000)) }
        emit { media(PlayerState.PLAYING, 100_200) }
        assertEquals(130_000, c.positionMs)
        emit { media(PlayerState.PLAYING, 130_500) }
        assertEquals(130_500, c.positionMs)
        c.send(PlaybackEvent.SeekTo(-5))
        c.send(PlaybackEvent.SeekTo(9_999_999))
        assertEquals(listOf("seek 110000", "seek 120000", "seek 130000", "seek 0", "seek 600000"), gateway.calls)
    }

    @Test
    fun `the first status of a load does not change the start position`() = test { c ->
        c.send(PlaybackEvent.Start(video, tv, positionMs = 300_000))
        runCurrent()
        emit { connected() }
        emit { media(PlayerState.BUFFERING, 0) }
        emit { lost() }
        assertEquals(300_000, c.now.intent!!.positionMs)
    }

    @Test
    fun `a long pause releases all resources`() = test { c ->
        playing(c)
        c.send(PlaybackEvent.Pause)
        advanceTimeBy(PlaybackMachine.RELEASE_MS + 1)
        assertEquals(EndCause.TIMEOUT, c.now.end)
        assertEquals(1, preparer.released)
    }

    @Test
    fun `playback after a pause stops the release timer`() = test { c ->
        playing(c)
        c.send(PlaybackEvent.Pause)
        advanceTimeBy(1_000)
        c.send(PlaybackEvent.Play)
        emit { media(PlayerState.PLAYING) }
        advanceTimeBy(PlaybackMachine.RELEASE_MS * 2)
        assertEquals(Phase.ACTIVE, c.now.phase)
    }

    @Test
    fun `a source error keeps the cause`() = test { c ->
        preparer.error = SourceException.NotFound("No file")
        c.send(PlaybackEvent.Start(video, tv))
        runCurrent()
        assertEquals(Problem.Source(preparer.error!!), c.now.problem)
        assertFalse(gateway.calls.any { it.startsWith("connect") })
    }

    @Test
    fun `a stop during the preparation has no late result`() = test { c ->
        preparer.gate = CompletableDeferred()
        c.send(PlaybackEvent.Start(video, tv))
        runCurrent()
        c.send(PlaybackEvent.Stop)
        preparer.gate!!.complete(Unit)
        runCurrent()
        assertEquals(EndCause.STOPPED_BY_USER, c.now.end)
        assertEquals(1, preparer.released)
        assertFalse(gateway.calls.any { it.startsWith("connect") })
    }

    @Test
    fun `the log never contains the token`() = test { c ->
        playing(c)
        emit { lost() }
        assertTrue(log.lines.isNotEmpty())
        assertFalse(log.lines.any { "secret-token" in it })
    }
}
