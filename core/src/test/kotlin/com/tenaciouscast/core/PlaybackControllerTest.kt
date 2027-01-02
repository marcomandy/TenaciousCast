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
        override var dataIdleMs: Long? = null

        /** With FULL, there is no next action after a failure. */
        var action = MediaAction.FULL
        val requests = mutableListOf<MediaRequest>()

        override suspend fun prepare(request: MediaRequest, onProgress: (MediaProgress) -> Unit): PreparedMedia {
            requests += request
            prepared++
            gate?.await()
            error?.let { throw it }
            return PreparedMedia("http://host/v/secret-token/0.mp4", "video/mp4", request.video.title, action = maxOf(action, request.minimum))
        }

        override suspend fun release() {
            released++
        }
    }

    private object NoHistory : PlaybackHistory {
        override suspend fun resumeMs(video: VideoRef) = 0L
        override fun record(video: VideoRef, positionMs: Long, durationMs: Long?, isFinished: Boolean, sizeBytes: Long) = Unit
    }

    private val gateway = FakeCastGateway()
    private val preparer = FakePreparer()
    private val log = ListLog()
    private val video = VideoRef("drive", "folder/video.mp4")
    private val tv = CastTarget("a", "TV A")

    private fun test(block: suspend TestScope.(PlaybackController) -> Unit) = runTest {
        block(PlaybackController(backgroundScope, gateway, preparer, { testScheduler.currentTime }, log, NoHistory))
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

    /** The position changed one time. The last position is [positionMs] + 1 s. */
    private fun TestScope.moving(controller: PlaybackController, positionMs: Long = 0) {
        playing(controller, positionMs)
        gateway.media(PlayerState.PLAYING, positionMs + 1_000)
        runCurrent()
    }

    @Test
    fun `a file that the player refuses gets the next action by cost`() = test { c ->
        preparer.action = MediaAction.DIRECT
        moving(c, 100_000)
        repeat(3) {
            emit { media(PlayerState.IDLE, 0, IdleReason.ERROR) }
            advanceTimeBy(11_000)
        }
        assertEquals(MediaAction.REMUX, preparer.requests.last().minimum)
        assertEquals(Phase.LOADING, c.now.phase)
        emit { media(PlayerState.PLAYING, 96_000) }
        emit { media(PlayerState.PLAYING, 97_000) }
        assertNull(c.now.problem)
        // A later recovery keeps the action.
        emit { lost() }
        advanceTimeBy(1_100)
        assertEquals(MediaAction.REMUX, preparer.requests.last().minimum)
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
        assertEquals(PauseCause.TV_OFF, c.now.pause)
        advanceTimeBy(1_100)
        assertEquals(listOf("disconnect false", "connect a JOIN"), gateway.calls)
        emit { noPlayer() }
        assertEquals(Phase.WAITING to Problem.TvOff, c.now.phase to c.now.problem)
        advanceTimeBy(20 * 60_000)
        assertEquals(2, gateway.calls.size)
        assertEquals(5_000, c.now.intent!!.positionMs)
    }

    @Test
    fun `a lost connection long after an external pause is not a TV problem`() = test { c ->
        playing(c)
        emit { media(PlayerState.PAUSED, 5_000) }
        advanceTimeBy(121_000)
        emit { lost() }
        assertEquals(Problem.ConnectionLost, c.now.problem)
        assertFalse(c.now.intent!!.play)
        advanceTimeBy(1_100)
        emit { noPlayer() }
        assertEquals(Problem.PlayerClosed, c.now.problem)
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
    fun `a failed connection has more attempts`() = test { c ->
        c.send(PlaybackEvent.Start(video, tv))
        runCurrent()
        emit { lost() }
        assertEquals(Phase.RECOVERING, c.now.phase)
        advanceTimeBy(1_001)
        // The app had no player on the TV. Thus it can replace a different app.
        assertEquals(listOf("connect a", "disconnect false", "connect a"), gateway.calls)
        emit { lost() }
        advanceTimeBy(1_900)
        assertEquals(2, gateway.calls.count { it == "connect a" })
        advanceTimeBy(200)
        assertEquals(3, gateway.calls.count { it == "connect a" })
        emit { connected() }
        emit { media(PlayerState.PLAYING) }
        emit { media(PlayerState.PLAYING, 1_000) }
        assertNull(c.now.recovery)
        assertNull(c.now.problem)
    }

    @Test
    fun `a session that ends immediately after the connection loads again`() = test { c ->
        c.send(PlaybackEvent.Start(video, tv, positionMs = 300_000))
        runCurrent()
        emit { connected() }
        // FASE0, point 6.
        emit { lost() }
        advanceTimeBy(1_001)
        emit { connected() }
        // There was no progress. Thus the start position is exact.
        assertEquals("load 300000 true", gateway.calls.last())
    }

    @Test
    fun `no reply to a connection or a load starts the recovery`() = test { c ->
        c.send(PlaybackEvent.Start(video, tv))
        advanceTimeBy(PlaybackMachine.CONNECT_LIMIT_MS + 1)
        assertEquals(Phase.RECOVERING to Problem.ConnectionFailed, c.now.phase to c.now.problem)
        advanceTimeBy(1_001)
        emit { connected() }
        advanceTimeBy(PlaybackMachine.LOAD_LIMIT_MS + 1)
        assertEquals(Phase.RECOVERING to Problem.PlaybackFailed, c.now.phase to c.now.problem)
    }

    @Test
    fun `a lost connection attaches to the video with no reload`() = test { c ->
        playing(c, 30_000)
        advanceTimeBy(10_000)
        emit { lost() }
        assertEquals(Problem.ConnectionLost, c.now.problem)
        advanceTimeBy(1_001)
        emit { connected(load = loadId) }
        assertEquals(Phase.ACTIVE, c.now.phase)
        emit { media(PlayerState.PLAYING, 41_500) }
        emit { media(PlayerState.PLAYING, 42_500) }
        assertNull(c.now.recovery)
        assertEquals(42_500, c.positionMs)
        assertEquals(listOf("disconnect false", "connect a JOIN_OR_OPEN"), gateway.calls)
    }

    @Test
    fun `a Chromecast with no video loads it again 5 s before the last position`() = test { c ->
        moving(c, 30_000)
        advanceTimeBy(10_000)
        emit { lost() }
        advanceTimeBy(1_001)
        emit { connected() }
        assertEquals("load 36000 true", gateway.calls.last())
        assertEquals(0, preparer.released)
    }

    @Test
    fun `a different app during an interruption stops the recovery`() = test { c ->
        moving(c)
        emit { lost() }
        advanceTimeBy(1_001)
        emit { closed() }
        assertEquals(EndCause.STOPPED_ON_TV, c.now.end)
        advanceTimeBy(600_000)
        assertEquals(listOf("disconnect false", "connect a JOIN_OR_OPEN", "disconnect false"), gateway.calls)
    }

    @Test
    fun `a video that ended during an interruption does not start again`() = test { c ->
        moving(c, 590_000)
        emit { lost() }
        advanceTimeBy(1_001)
        emit { lost() }
        advanceTimeBy(12_000)
        emit { connected() }
        assertEquals(EndCause.FINISHED, c.now.end)
        assertFalse(gateway.calls.any { it.startsWith("load") })
    }

    @Test
    fun `a pause on the TV during an interruption stays a pause`() = test { c ->
        moving(c)
        emit { lost() }
        advanceTimeBy(1_001)
        emit { connected(load = loadId) }
        emit { media(PlayerState.PAUSED, 20_000) }
        assertEquals(PauseCause.EXTERNAL, c.now.pause)
        assertNull(c.now.recovery)
        advanceTimeBy(60_000)
        assertFalse("play" in gateway.calls)
    }

    @Test
    fun `an external pause and a lost connection never start playback`() = test { c ->
        moving(c)
        emit { media(PlayerState.PAUSED, 20_000) }
        advanceTimeBy(130_000)
        emit { lost() }
        advanceTimeBy(1_001)
        emit { connected(load = loadId) }
        emit { media(PlayerState.PAUSED, 20_000) }
        assertEquals(Phase.ACTIVE to PauseCause.EXTERNAL, c.now.phase to c.now.pause)
        assertEquals(listOf("disconnect false", "connect a JOIN"), gateway.calls)
    }

    @Test
    fun `a pause and a play during the recovery reach the Chromecast`() {
        for ((wanted, command) in listOf(PlaybackEvent.Pause to "pause", PlaybackEvent.Play to "play")) test { c ->
            moving(c)
            if (wanted == PlaybackEvent.Play) {
                c.send(PlaybackEvent.Pause)
                emit { media(PlayerState.PAUSED, 20_000) }
            }
            emit { lost() }
            c.send(wanted)
            advanceTimeBy(1_001)
            emit { connected(load = loadId) }
            assertEquals(command, gateway.calls.last())
            emit { media(if (wanted == PlaybackEvent.Play) PlayerState.PAUSED else PlayerState.PLAYING, 20_000) }
            assertEquals(wanted == PlaybackEvent.Play, c.now.intent!!.play)
            assertEquals(if (wanted == PlaybackEvent.Play) null else PauseCause.USER, c.now.pause)
        }
    }

    @Test
    fun `a stop during the recovery stops all attempts`() = test { c ->
        moving(c)
        emit { lost() }
        c.send(PlaybackEvent.Stop)
        advanceTimeBy(600_000)
        assertEquals(EndCause.STOPPED_BY_USER, c.now.end)
        assertFalse(gateway.calls.any { it.startsWith("connect") })
    }

    @Test
    fun `a position that does not change for 20 s loads the video again`() = test { c ->
        moving(c, 30_000)
        repeat(2) {
            advanceTimeBy(9_000)
            emit { media(PlayerState.BUFFERING, 31_000) }
        }
        assertEquals(Phase.ACTIVE, c.now.phase)
        advanceTimeBy(2_100)
        assertEquals(Problem.Stalled, c.now.problem)
        advanceTimeBy(1_001)
        // The connection is good.
        assertEquals(listOf("load 26000 true"), gateway.calls)
    }

    @Test
    fun `no status from the Chromecast is a lost connection`() = test { c ->
        moving(c, 30_000)
        advanceTimeBy(20_001)
        assertEquals(Problem.ConnectionLost, c.now.problem)
        assertEquals(false, c.now.recovery!!.needsReload)
    }

    @Test
    fun `slow data is not a stall for 60 s`() = test { c ->
        preparer.dataIdleMs = 300
        moving(c, 30_000)
        emit { media(PlayerState.BUFFERING, 31_000) }
        repeat(5) {
            advanceTimeBy(10_000)
            emit { media(PlayerState.BUFFERING, 31_000) }
        }
        assertEquals(Phase.ACTIVE, c.now.phase)
        advanceTimeBy(11_000)
        assertEquals(Problem.Stalled, c.now.problem)
    }

    @Test
    fun `a paused video has no stall`() = test { c ->
        moving(c)
        c.send(PlaybackEvent.Pause)
        emit { media(PlayerState.PAUSED, 20_000) }
        advanceTimeBy(300_000)
        assertEquals(Phase.ACTIVE, c.now.phase)
    }

    @Test
    fun `a player that continues by itself stops the recovery`() = test { c ->
        moving(c, 30_000)
        preparer.error = SourceException.Unreachable("Drive off")
        emit { media(PlayerState.BUFFERING, 31_000) }
        advanceTimeBy(15_000)
        emit { media(PlayerState.BUFFERING, 31_000) }
        advanceTimeBy(30_000)
        assertTrue(c.now.recovery != null)
        emit { media(PlayerState.PLAYING, 32_000) }
        assertEquals(Phase.ACTIVE, c.now.phase)
        assertNull(c.now.recovery)
        assertFalse(gateway.calls.any { it.startsWith("load") })
    }

    @Test
    fun `a new phone address loads the video with the new URL`() = test { c ->
        c.send(PlaybackEvent.Network("host"))
        moving(c, 30_000)
        c.send(PlaybackEvent.Network("host"))
        assertEquals(Phase.ACTIVE, c.now.phase)
        c.send(PlaybackEvent.Network("other"))
        runCurrent()
        assertTrue(c.now.recovery!!.needsReload)
        emit { connected(load = loadId) }
        assertTrue(gateway.calls.last().startsWith("load 2"))
    }

    @Test
    fun `the network comes back and the next attempt starts immediately`() = test { c ->
        c.send(PlaybackEvent.Network("host"))
        moving(c)
        c.send(PlaybackEvent.Network(null))
        assertEquals(Phase.ACTIVE, c.now.phase)
        emit { lost() }
        preparer.error = SourceException.Unreachable("No network")
        advanceTimeBy(11 * 60_000)
        assertEquals(Phase.WAITING, c.now.phase)
        preparer.error = null
        c.send(PlaybackEvent.Network("host"))
        runCurrent()
        assertEquals("connect a JOIN_OR_OPEN", gateway.calls.last())
        emit { connected(load = loadId) }
        emit { media(PlayerState.PLAYING, 50_000) }
        emit { media(PlayerState.PLAYING, 51_000) }
        // The limit of the waiting state must not stop a video that plays.
        repeat(400) {
            advanceTimeBy(10_000)
            emit { media(PlayerState.PLAYING, 52_000 + it * 1_000L) }
        }
        assertEquals(Phase.ACTIVE, c.now.phase)
    }

    @Test
    fun `the recovery has attempts at least every 10 s, then waits`() = test { c ->
        moving(c)
        preparer.error = SourceException.Unreachable("Drive off")
        val before = preparer.prepared
        emit { lost() }
        advanceTimeBy(60_000)
        assertEquals(8, preparer.prepared - before)
        advanceTimeBy(10 * 60_000)
        assertEquals(Phase.WAITING, c.now.phase)
        assertTrue(c.now.recovery!!.isAutomatic)
        advanceTimeBy(PlaybackMachine.RELEASE_MS + 60_000)
        assertEquals(EndCause.TIMEOUT, c.now.end)
    }

    @Test
    fun `a file that fails three times at the same position stops the automatic attempts`() = test { c ->
        moving(c, 100_000)
        repeat(3) {
            assertEquals(Phase.ACTIVE, c.now.phase)
            emit { media(PlayerState.IDLE, 0, IdleReason.ERROR) }
            advanceTimeBy(6_000)
            if (it < 2) emit { media(PlayerState.PLAYING, c.now.intent!!.positionMs) }
            if (it < 2) emit { media(PlayerState.PLAYING, c.now.intent!!.positionMs + 1_000) }
        }
        assertEquals(Phase.WAITING to Problem.PlaybackFailed, c.now.phase to c.now.problem)
        val loads = gateway.calls.size
        advanceTimeBy(600_000)
        assertEquals(loads, gateway.calls.size)
        c.send(PlaybackEvent.Retry)
        runCurrent()
        assertEquals(loads + 1, gateway.calls.size)
    }

    @Test
    fun `each new load without progress keeps the same start position`() = test { c ->
        moving(c, 30_000)
        emit { media(PlayerState.IDLE, 31_000, IdleReason.ERROR) }
        repeat(2) {
            advanceTimeBy(5_100)
            // The player shows the start position, but it does not advance.
            emit { media(PlayerState.PLAYING, 26_000) }
            emit { media(PlayerState.BUFFERING, 26_000) }
            emit { lost() }
            advanceTimeBy(5_100)
            emit { connected() }
        }
        assertEquals(List(3) { "load 26000 true" }, gateway.calls.filter { it.startsWith("load") })
    }

    @Test
    fun `a slow network never stops the automatic attempts`() = test { c ->
        moving(c, 30_000)
        preparer.dataIdleMs = 15_000
        emit { media(PlayerState.BUFFERING, 31_000) }
        repeat(5) {
            advanceTimeBy(10_000)
            emit { media(PlayerState.BUFFERING, 31_000) }
            advanceTimeBy(10_100)
            assertEquals(Problem.Stalled, c.now.problem)
            assertTrue(c.now.recovery!!.isAutomatic)
            advanceTimeBy(10_100)
            emit { media(PlayerState.BUFFERING, 26_000) }
        }
        // The player does not accept the video in 45 s.
        repeat(4) { advanceTimeBy(60_000); emit { connected() } }
        assertTrue(c.now.recovery!!.isAutomatic)
    }

    @Test
    fun `a saved playback attaches after a process kill`() = test { c ->
        c.send(PlaybackEvent.Restore(SavedPlayback(PlaybackIntent(video, tv, 90_000, play = true), 7, null, 600_000)))
        runCurrent()
        assertEquals(listOf("connect a JOIN_OR_OPEN"), gateway.calls)
        gateway.restored(7)
        emit { connected(load = 7) }
        emit { media(PlayerState.PLAYING, 95_000) }
        emit { media(PlayerState.PLAYING, 96_000) }
        assertEquals(Phase.ACTIVE, c.now.phase)
        assertNull(c.now.recovery)
    }

    @Test
    fun `a saved pause stays a pause after a process kill`() = test { c ->
        val intent = PlaybackIntent(video, tv, 90_000, play = false)
        c.send(PlaybackEvent.Restore(SavedPlayback(intent, 7, PauseCause.EXTERNAL, 600_000)))
        runCurrent()
        emit { noPlayer() }
        assertEquals(Phase.WAITING, c.now.phase)
        advanceTimeBy(600_000)
        assertEquals(listOf("connect a JOIN"), gateway.calls)
        c.send(PlaybackEvent.Play)
        runCurrent()
        emit { connected() }
        assertEquals("load 85000 true", gateway.calls.last())
    }

    @Test
    fun `a retry after the TV closed a paused video starts the video`() = test { c ->
        playing(c, 90_000)
        emit { media(PlayerState.PAUSED, 90_000) }
        advanceTimeBy(121_000)
        emit { lost() }
        advanceTimeBy(1_100)
        emit { noPlayer() }
        assertEquals(Problem.PlayerClosed, c.now.problem)
        gateway.calls.clear()
        c.send(PlaybackEvent.Retry)
        runCurrent()
        assertEquals(listOf("connect a JOIN_OR_OPEN"), gateway.calls)
        assertTrue(c.now.intent!!.play)
    }

    @Test
    fun `after an unclear stop, the app attaches if the video still plays`() = test { c ->
        moving(c, 50_000)
        emit { unclear() }
        assertEquals(Phase.RECOVERING, c.now.phase)
        advanceTimeBy(1_100)
        assertEquals("connect a JOIN", gateway.calls.last())
        emit { connected(load = loadId) }
        emit { media(PlayerState.PLAYING, 52_000) }
        emit { media(PlayerState.PLAYING, 53_000) }
        assertEquals(Phase.ACTIVE, c.now.phase)
        assertFalse(gateway.calls.any { it.startsWith("load") })
    }

    @Test
    fun `an unclear stop is a user decision if the Chromecast has no player`() = test { c ->
        moving(c, 50_000)
        emit { unclear() }
        advanceTimeBy(1_100)
        emit { noPlayer() }
        assertEquals(Phase.IDLE to EndCause.STOPPED_ON_TV, c.now.phase to c.now.end)
    }

    @Test
    fun `an unclear stop is a failure if the Chromecast does not respond`() = test { c ->
        moving(c, 50_000)
        emit { unclear() }
        advanceTimeBy(1_100)
        emit { lost() }
        advanceTimeBy(2_100)
        assertEquals("connect a JOIN_OR_OPEN", gateway.calls.last())
        emit { connected() }
        assertEquals(Phase.LOADING, c.now.phase)
    }

    @Test
    fun `an unclear stop is a failure if the phone has no network`() = test { c ->
        moving(c, 50_000)
        preparer.error = SourceException.Unreachable("The phone has no local address")
        emit { unclear() }
        advanceTimeBy(1_100)
        preparer.error = null
        advanceTimeBy(2_100)
        assertEquals("connect a JOIN_OR_OPEN", gateway.calls.last())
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
        emit { media(PlayerState.IDLE, 600_000, idle = IdleReason.FINISHED) }
        emit { media(PlayerState.IDLE, 600_000, idle = IdleReason.FINISHED) }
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
    fun `an error of the player loads the video again`() = test { c ->
        moving(c, 7_000)
        emit { media(PlayerState.IDLE, 0, IdleReason.ERROR) }
        assertEquals(Problem.PlaybackFailed, c.now.problem)
        advanceTimeBy(1_001)
        assertEquals(listOf("load 3000 true"), gateway.calls)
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
        repeat(400) {
            emit { media(PlayerState.PLAYING, it * 10_000L % 600_000) }
            advanceTimeBy(10_000)
        }
        assertEquals(Phase.ACTIVE, c.now.phase)
    }

    @Test
    fun `a source error keeps the cause`() = test { c ->
        preparer.error = SourceException.NotFound("No file")
        c.send(PlaybackEvent.Start(video, tv))
        runCurrent()
        assertEquals(Problem.Source(preparer.error!!), c.now.problem)
        // A missing file is not a temporary failure.
        assertEquals(Phase.WAITING, c.now.phase)
        advanceTimeBy(300_000)
        assertEquals(1, preparer.prepared)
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
