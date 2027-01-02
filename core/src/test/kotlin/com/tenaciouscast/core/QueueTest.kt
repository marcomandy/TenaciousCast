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

/** The queue, the saved positions and the progress records. All videos have a duration of 600 s. */
@OptIn(ExperimentalCoroutinesApi::class)
class QueueTest {
    private class Preparer : MediaPreparer {
        var error: SourceException? = null
        val videos = mutableListOf<String>()

        /** Not null: the preparation is a conversion that ends with this signal. */
        var conversion: CompletableDeferred<Unit>? = null
        var report: (MediaProgress) -> Unit = {}
        val next = mutableListOf<String?>()
        var nextStatus: (NextPreparation) -> Unit = {}

        override suspend fun prepare(request: MediaRequest, onProgress: (MediaProgress) -> Unit): PreparedMedia {
            val video = request.video
            videos += video.title
            error?.let { throw it }
            report = onProgress
            conversion?.let {
                onProgress(MediaProgress(MediaAction.FULL, 0.1))
                it.await()
            }
            return PreparedMedia("http://host/v/token/0.mp4", "video/mp4", video.title, sizeBytes = 77)
        }

        override fun prepareNext(request: MediaRequest?, onStatus: (NextPreparation) -> Unit) {
            next += request?.video?.title
            nextStatus = onStatus
        }

        override suspend fun release() = Unit
    }

    private class History : PlaybackHistory {
        val saved = mutableMapOf<String, Long>()
        val records = mutableListOf<String>()

        override suspend fun resumeMs(video: VideoRef) = saved[video.title] ?: 0

        override fun record(video: VideoRef, positionMs: Long, durationMs: Long?, isFinished: Boolean, sizeBytes: Long) {
            records += "${video.title} $positionMs" + if (isFinished) " end" else ""
            assertEquals(77, sizeBytes)
        }
    }

    private val gateway = FakeCastGateway()
    private val preparer = Preparer()
    private val history = History()
    private val tv = CastTarget("a", "TV A")
    private val videos = listOf("e1", "e2", "e3").map { VideoRef("drive", "s/$it") }

    private fun test(block: suspend TestScope.(PlaybackController) -> Unit) = runTest {
        block(PlaybackController(backgroundScope, gateway, preparer, { testScheduler.currentTime }, ListLog(), history))
    }

    private val PlaybackController.now get() = state.value
    private val PlaybackController.title get() = now.intent!!.video.title

    private fun TestScope.emit(action: FakeCastGateway.() -> Unit) {
        gateway.action()
        runCurrent()
    }

    private fun TestScope.start(c: PlaybackController, positionMs: Long? = null) {
        c.send(PlaybackEvent.Start(videos[0], tv, positionMs))
        c.send(PlaybackEvent.Queue(videos[0], videos.drop(1)))
        runCurrent()
        emit { connected() }
        gateway.calls.clear()
    }

    /** The first status after a load has the start position. */
    private fun TestScope.play(c: PlaybackController, from: Long, to: Long) {
        emit { media(PlayerState.PLAYING, c.now.startMs) }
        emit { media(PlayerState.PLAYING, from) }
        emit { media(PlayerState.PLAYING, to) }
    }

    private fun TestScope.finish(c: PlaybackController) {
        play(c, 595_000, 599_000)
        emit { media(PlayerState.IDLE, 0, IdleReason.FINISHED) }
    }

    @Test
    fun `all videos play in order on the same connection`() = test { c ->
        start(c)
        finish(c)
        assertEquals("e2", c.title)
        finish(c)
        assertEquals("e3", c.title)
        finish(c)
        assertEquals(Phase.IDLE to EndCause.FINISHED, c.now.phase to c.now.end)
        assertEquals(listOf("load 0 true", "load 0 true", "disconnect true"), gateway.calls)
        assertEquals(listOf("e1", "e2", "e3"), history.records.filter { it.endsWith("end") }.map { it.take(2) })
    }

    @Test
    fun `each video starts from its saved position`() = test { c ->
        history.saved += mapOf("e1" to 100_000L, "e2" to 200_000L)
        c.send(PlaybackEvent.Start(videos[0], tv))
        c.send(PlaybackEvent.Queue(videos[0], videos.drop(1)))
        runCurrent()
        emit { connected() }
        assertEquals("load 100000 true", gateway.calls.last())
        finish(c)
        assertEquals("load 200000 true", gateway.calls.last())
        // The user selected a position.
        c.send(PlaybackEvent.Start(videos[0], tv, 5_000))
        runCurrent()
        assertEquals("load 5000 true", gateway.calls.last())
    }

    @Test
    fun `playback stops at the end of the video if autoplay is off`() = test { c ->
        c.send(PlaybackEvent.Autoplay(false))
        start(c)
        finish(c)
        assertEquals(Phase.IDLE, c.now.phase)
        assertFalse(c.now.autoplay)
    }

    @Test
    fun `the next button saves the position and starts the next video`() = test { c ->
        c.send(PlaybackEvent.Autoplay(false))
        start(c)
        play(c, 50_000, 51_000)
        c.send(PlaybackEvent.Next)
        // The old player sends its end late.
        emit { media(PlayerState.IDLE, 0, IdleReason.INTERRUPTED) }
        assertEquals("e2", c.title)
        assertEquals("e1 51000", history.records.last())
        play(c, 0, 1_000)
        assertEquals(Phase.ACTIVE, c.now.phase)
        c.send(PlaybackEvent.Next)
        runCurrent()
        c.send(PlaybackEvent.Next)
        runCurrent()
        // There is no video after the last one.
        assertEquals("e3", c.title)
    }

    @Test
    fun `a late end of the old video does not skip a video`() = test { c ->
        start(c)
        preparer.error = SourceException.Unreachable("off")
        finish(c)
        assertEquals("e2" to Phase.RECOVERING, c.title to c.now.phase)
        emit { media(PlayerState.IDLE, 0, IdleReason.FINISHED) }
        emit { media(PlayerState.PAUSED, 599_000) }
        assertEquals("e2" to Phase.RECOVERING, c.title to c.now.phase)
        preparer.error = null
        history.saved["e2"] = 90_000
        advanceTimeBy(1_100)
        assertEquals("load 90000 true", gateway.calls.last())
        assertEquals(2, c.now.queue.size + 1)
    }

    @Test
    fun `a missing video stops the queue and does not skip it`() = test { c ->
        start(c)
        preparer.error = SourceException.NotFound("no")
        finish(c)
        advanceTimeBy(300_000)
        assertEquals("e2" to Phase.WAITING, c.title to c.now.phase)
        preparer.error = null
        c.send(PlaybackEvent.Next)
        runCurrent()
        assertEquals("e3", c.title)
    }

    @Test
    fun `a connection that ends between two videos opens again`() = test { c ->
        start(c)
        play(c, 595_000, 599_000)
        gateway.media(PlayerState.IDLE, 0, IdleReason.FINISHED)
        gateway.lost()
        runCurrent()
        advanceTimeBy(1_100)
        assertEquals("connect a JOIN_OR_OPEN", gateway.calls.last { it.startsWith("connect") })
        emit { connected(load = gateway.loadId) }
        assertEquals("load 0 true", gateway.calls.last())
        assertEquals("e2", c.title)
    }

    @Test
    fun `a different app between two videos stops the queue`() = test { c ->
        start(c)
        play(c, 595_000, 599_000)
        gateway.media(PlayerState.IDLE, 0, IdleReason.FINISHED)
        gateway.closed()
        runCurrent()
        assertEquals(Phase.IDLE to EndCause.STOPPED_ON_TV, c.now.phase to c.now.end)
    }

    @Test
    fun `a video that ended during an interruption starts the next one`() = test { c ->
        start(c)
        play(c, 580_000, 581_000)
        emit { lost() }
        preparer.error = SourceException.Unreachable("off")
        advanceTimeBy(25_000)
        preparer.error = null
        advanceTimeBy(10_100)
        emit { connected() }
        assertEquals("e2", c.title)
        assertEquals("load 0 true", gateway.calls.last())
    }

    @Test
    fun `an end long before the duration is a failure`() = test { c ->
        start(c)
        play(c, 100_000, 101_000)
        emit { media(PlayerState.IDLE, 0, IdleReason.FINISHED) }
        assertEquals("e1" to Problem.PlaybackFailed, c.title to c.now.problem)
        assertTrue(history.records.none { it.endsWith("end") })
        advanceTimeBy(1_100)
        assertEquals("load 96000 true", gateway.calls.last())
    }

    @Test
    fun `a saved position after the end of a new file starts from the beginning`() = test { c ->
        start(c, 700_000)
        emit { media(PlayerState.BUFFERING, 600_000) }
        emit { media(PlayerState.IDLE, 0, IdleReason.FINISHED) }
        assertEquals("e1", c.title)
        assertEquals("load 0 true", gateway.calls.last())
    }

    @Test
    fun `the queue continues after a process kill`() = test { c ->
        val intent = PlaybackIntent(videos[0], tv, 590_000, play = true)
        c.send(PlaybackEvent.Restore(SavedPlayback(intent, 7, null, 600_000, videos.drop(1), autoplay = true)))
        runCurrent()
        gateway.restored(7)
        emit { connected(load = 7) }
        finish(c)
        assertEquals("e2", c.title)
    }

    @Test
    fun `a process kill between two videos loads the new video from its saved position`() = test { c ->
        history.saved["e2"] = 40_000
        val intent = PlaybackIntent(videos[1], tv, 0, play = true)
        val saved = SavedPlayback(intent, 7, null, null, videos.drop(2), autoplay = true, isLoaded = false)
        c.send(PlaybackEvent.Restore(saved))
        runCurrent()
        gateway.restored(7)
        // The player still has the old video.
        emit { connected(load = 7) }
        assertEquals("load 40000 true", gateway.calls.last())
        assertEquals("e2", c.title)
    }

    @Test
    fun `playback writes the position each 30 s and after each user action`() = test { c ->
        start(c)
        var position = 0L
        repeat(10) {
            emit { media(PlayerState.PLAYING, position) }
            advanceTimeBy(10_000)
            position += 10_000
        }
        assertEquals(listOf("e1 30000", "e1 60000", "e1 90000"), history.records)
        c.send(PlaybackEvent.Pause)
        emit { media(PlayerState.PAUSED, 100_000) }
        assertEquals("e1 100000", history.records.last())
        c.send(PlaybackEvent.SeekTo(300_000))
        assertEquals("e1 300000", history.records.last())
        emit { media(PlayerState.PAUSED, 300_000) }
        c.send(PlaybackEvent.Play)
        emit { media(PlayerState.PAUSED, 300_000) }
        emit { media(PlayerState.PLAYING, 305_000) }
        emit { media(PlayerState.PAUSED, 306_000) }
        assertEquals("e1 306000", history.records.last())
        c.send(PlaybackEvent.Stop)
        assertEquals("e1 306000", history.records.last())
        assertNull(c.now.pause)
    }

    @Test
    fun `a start with no progress does not change the saved position`() = test { c ->
        start(c, 200_000)
        emit { media(PlayerState.BUFFERING, 200_000) }
        c.send(PlaybackEvent.Stop)
        start(c, 0)
        // The user opened the wrong video for some seconds.
        play(c, 0, 12_000)
        c.send(PlaybackEvent.Stop)
        assertEquals(emptyList<String>(), history.records)
    }

    @Test
    fun `a position after an interruption is not lost`() = test { c ->
        start(c)
        play(c, 99_000, 100_000)
        emit { lost() }
        assertEquals("e1 100000", history.records.last())
        history.records.clear()
        // A play during the pause after the timeout has a saved position.
        preparer.error = SourceException.Unreachable("off")
        advanceTimeBy(45 * 60_000)
        assertEquals(Phase.IDLE, c.now.phase)
        assertEquals("e1 100000", history.records.last())
    }

    @Test
    fun `a queue for a different video has no effect`() = test { c ->
        start(c)
        c.send(PlaybackEvent.Queue(videos[2], emptyList()))
        assertEquals(2, c.now.queue.size)
    }

    private fun TestScope.convertSecond(c: PlaybackController): CompletableDeferred<Unit> {
        start(c)
        val conversion = CompletableDeferred<Unit>()
        preparer.conversion = conversion
        finish(c)
        assertEquals(Phase.PREPARING to 0.1, c.now.phase to c.now.preparation!!.fraction)
        gateway.calls.clear()
        return conversion
    }

    /** The Chromecast closes an idle player after approximately 5 minutes. */
    @Test
    fun `the queue continues after a conversion that is longer than the player stays open`() = test { c ->
        val conversion = convertSecond(c)
        emit { closed() }
        assertEquals(Phase.PREPARING, c.now.phase)
        advanceTimeBy(20 * 60_000)
        conversion.complete(Unit)
        runCurrent()
        assertEquals(listOf("connect a JOIN_OR_OPEN"), gateway.calls)
        emit { connected() }
        assertEquals("load 0 true", gateway.calls.last())
        assertNull(c.now.preparation)
    }

    @Test
    fun `a next video that is ready after 30 minutes waits for the user`() = test { c ->
        val conversion = convertSecond(c)
        advanceTimeBy(31 * 60_000)
        conversion.complete(Unit)
        runCurrent()
        assertEquals(Phase.WAITING to Problem.ReadyLate, c.now.phase to c.now.problem)
        assertEquals(listOf("disconnect false"), gateway.calls)
        advanceTimeBy(5 * 60_000)
        assertEquals(1, gateway.calls.size)
        c.send(PlaybackEvent.Play)
        runCurrent()
        emit { connected() }
        assertEquals(listOf("connect a JOIN_OR_OPEN", "load 0 true"), gateway.calls.drop(1))
        assertEquals("e2", c.title)
    }

    @Test
    fun `a video that the user selected always starts after its conversion`() = test { c ->
        val conversion = CompletableDeferred<Unit>()
        preparer.conversion = conversion
        c.send(PlaybackEvent.Start(videos[0], tv))
        runCurrent()
        advanceTimeBy(90 * 60_000)
        preparer.report(MediaProgress(MediaAction.FULL, 0.9, 60_000))
        assertEquals(60_000L, c.now.preparation!!.remainingMs)
        conversion.complete(Unit)
        runCurrent()
        assertEquals(listOf("connect a"), gateway.calls)
    }

    @Test
    fun `the next video gets its preparation during playback`() = test { c ->
        start(c)
        assertEquals(emptyList<String?>(), preparer.next)
        play(c, 1_000, 2_000)
        emit { media(PlayerState.PLAYING, 3_000) }
        assertEquals(listOf<String?>("e2"), preparer.next)
        preparer.nextStatus(NextPreparation(MediaProgress(MediaAction.AUDIO, 0.5)))
        assertEquals(0.5, c.now.nextPreparation!!.progress!!.fraction!!, 0.0)
        c.send(PlaybackEvent.Autoplay(false))
        emit { media(PlayerState.PLAYING, 4_000) }
        assertEquals(listOf("e2", null), preparer.next)
        assertNull(c.now.nextPreparation)
        c.send(PlaybackEvent.Autoplay(true))
        finish(c)
        val old = preparer.nextStatus
        play(c, 1_000, 2_000)
        assertEquals(listOf("e2", null, "e2", "e3"), preparer.next)
        // A late status of the previous request.
        old(NextPreparation(MediaProgress(MediaAction.AUDIO, 0.9)))
        assertNull(c.now.nextPreparation)
    }

    @Test
    fun `a user stop ends a conversion`() = test { c ->
        val conversion = convertSecond(c)
        c.send(PlaybackEvent.Stop)
        conversion.complete(Unit)
        runCurrent()
        assertEquals(Phase.IDLE, c.now.phase)
        assertEquals(listOf("disconnect true"), gateway.calls)
    }
}
