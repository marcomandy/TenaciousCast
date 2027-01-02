package com.tenaciouscast.media

import com.tenaciouscast.core.DeviceProfile
import com.tenaciouscast.core.FakeAnalysisStore
import com.tenaciouscast.core.FakeDrives
import com.tenaciouscast.core.FakeNetworkSource
import com.tenaciouscast.core.FfprobeOutput
import com.tenaciouscast.core.ListLog
import com.tenaciouscast.core.MediaAction
import com.tenaciouscast.core.MediaInfo
import com.tenaciouscast.core.MediaProgress
import com.tenaciouscast.core.PlaybackTarget
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.VideoRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Uses the real FFmpeg program of the PC, with a drive in memory. */
class MediaFactoryTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val source = FakeNetworkSource()
    private val store = FakeAnalysisStore()
    private val ffmpeg = LocalFfmpeg()
    private val log = ListLog()
    private val target = PlaybackTarget(DeviceProfile.SAFE)
    private var mayWork = true
    private val cache by lazy { MediaCache(folder.root, log, reserveBytes = 0) }
    private val factory by lazy { MediaFactory(scope, FakeDrives(source), store, ffmpeg, cache, log, { mayWork }) }

    @After
    fun stop() = scope.cancel()

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    private fun put(name: String, vararg arguments: String, seconds: Int = 3) = VideoRef("d", "folder/$name").also {
        source.put(it.path, LocalFfmpeg.video(name, *arguments, seconds = seconds))
    }

    private suspend fun info(file: File): MediaInfo = FfprobeOutput.parse(ffmpeg.probe(FfprobeOutput.ARGUMENTS + file.path), log)!!

    private suspend fun expectFailure(block: suspend () -> Unit): SourceException {
        try {
            block()
        } catch (e: SourceException) {
            return e
        }
        fail("No error")
        throw AssertionError()
    }

    private val x264 = arrayOf("-c:v", "libx264", "-preset", "ultrafast")

    @Test
    fun `a conversion starts again if Android stops the FFmpeg process`() = test {
        val media = factory.plan(put("a.mkv", *x264, "-c:a", "ac3"), target)
        ffmpeg.processLosses = 2
        assertEquals(3_000.0, info(factory.convert(media, isUrgent = true) { }).durationMs!!.toDouble(), 200.0)
        val other = factory.plan(put("b.mkv", *x264, "-c:a", "ac3"), target)
        ffmpeg.processLosses = 10
        assertTrue(expectFailure { factory.convert(other, isUrgent = true) { } } is SourceException.ConversionFailed)
        assertEquals(3 + 3, ffmpeg.commands.size)
    }

    @Test
    fun `an audio conversion copies the video and goes to the cache`() = test {
        val video = put("a.mkv", *x264, "-c:a", "ac3")
        val media = factory.plan(video, target)
        assertEquals(MediaAction.AUDIO, media.plan.action)
        val progress = mutableListOf<MediaProgress>()
        val file = factory.convert(media, isUrgent = true) { progress += it }
        val info = info(file)
        assertEquals(listOf("mp4", "h264", "aac"), listOf(info.container, info.video!!.codec, info.audio.single().codec))
        assertEquals(3_000.0, info.durationMs!!.toDouble(), 200.0)
        assertEquals(MediaAction.AUDIO, progress.first().action)
        // The second time, nothing runs.
        assertEquals(file, factory.convert(factory.plan(video, target), isUrgent = true) { })
        assertEquals(1, ffmpeg.commands.size)
        assertEquals(0, source.openReaders.get())
    }

    @Test
    fun `a full conversion gives a video for the safe profile`() = test {
        val media = factory.plan(put("a.avi", "-c:v", "mpeg4", "-c:a", "libmp3lame"), target)
        assertEquals(MediaAction.FULL, media.plan.action)
        val info = info(factory.convert(media, isUrgent = true) { })
        assertEquals("h264" to "aac", info.video!!.codec to info.audio.single().codec)
    }

    @Test
    fun `the analysis runs one time for each file`() = test {
        val video = put("a.mp4", *x264, "-c:a", "aac")
        assertEquals(MediaAction.DIRECT, factory.plan(video, target).plan.action)
        factory.plan(video, target)
        assertEquals(1, ffmpeg.probes.get())
    }

    @Test
    fun `a refused action stays refused for this profile`() = test {
        val video = put("a.mp4", *x264, "-c:a", "aac")
        assertEquals(MediaAction.REMUX, factory.plan(video, target, MediaAction.REMUX).plan.action)
        assertEquals(MediaAction.REMUX, factory.plan(video, target).plan.action)
        assertEquals(MediaAction.DIRECT, factory.plan(video, PlaybackTarget(DeviceProfile.ULTRA)).plan.action)
    }

    @Test
    fun `a drive that stops gives a temporary error and no file`() = test {
        val media = factory.plan(put("a.mkv", *x264, "-c:a", "ac3", seconds = 20), target)
        source.onRead = { offset -> if (offset > 600_000) throw SourceException.Other("The disk is broken") }
        val error = expectFailure { factory.convert(media, isUrgent = true) { } }
        assertEquals("The disk is broken", error.message)
        assertNull(factory.cached(media))
        assertEquals(emptyList<String>(), folder.root.list()!!.toList())
    }

    @Test
    fun `a file that ends too early is not a success`() = test {
        val video = put("a.mkv", *x264, "-c:a", "ac3", seconds = 20)
        val media = factory.plan(video, target)
        source.put(video.path, LocalFfmpeg.video("a.mkv", *x264, "-c:a", "ac3", seconds = 10))
        assertTrue(expectFailure { factory.convert(media, isUrgent = true) { } } is SourceException.ConversionFailed)
        assertNull(factory.cached(media))
    }

    @Test
    fun `the software decoder replaces a hardware decoder that fails`() = test {
        val media = factory.plan(put("a.mkv", "-vf", "scale=1280:720", "-c:v", "libx265", "-preset", "ultrafast", "-c:a", "aac"), target)
        ffmpeg.failures = 1
        factory.convert(media, isUrgent = true) { }
        assertEquals(listOf(true, false), ffmpeg.commands.map { "hevc_mediacodec" in it })
    }

    @Test
    fun `the next video waits for the permission and becomes urgent`() = test {
        val media = factory.plan(put("a.mkv", *x264, "-c:a", "ac3"), target)
        mayWork = false
        val progress = mutableListOf<MediaProgress>()
        val next = launch(Dispatchers.Default) { factory.convert(media, isUrgent = false) { synchronized(progress) { progress += it } } }
        delay(500)
        assertTrue(synchronized(progress) { progress.last().isWaiting })
        assertEquals(0, ffmpeg.commands.size)
        // The previous video ended. Now the same conversion is for the current video.
        val current = async { factory.convert(media, isUrgent = true) { } }
        delay(100)
        next.cancelAndJoin()
        assertTrue(current.await().isFile)
        assertEquals(1, ffmpeg.commands.size)
    }

    @Test
    fun `the current video replaces the conversion of the next one`() = test {
        val first = factory.plan(put("a.mkv", *x264, "-c:a", "ac3"), target)
        val second = factory.plan(put("b.mkv", *x264, "-c:a", "ac3"), target)
        source.onRead = { delay(100) }
        mayWork = false
        val next = launch(Dispatchers.Default) { factory.convert(first, isUrgent = false) { } }
        delay(300)
        assertTrue(factory.convert(second, isUrgent = true) { }.isFile)
        next.join()
        assertNull(factory.cached(first))
    }

    @Test
    fun `a user stop ends the conversion`() = test {
        val media = factory.plan(put("a.mkv", *x264, "-c:a", "ac3", seconds = 20), target)
        source.onRead = { delay(2_000) }
        val job = launch(Dispatchers.Default) { factory.convert(media, isUrgent = true) { } }
        delay(500)
        job.cancelAndJoin()
        assertFalse(folder.root.list()!!.any())
        assertEquals(0, source.openReaders.get())
    }

    @Test
    fun `a file without space gives a clear error`() = test {
        val media = factory.plan(put("a.mkv", *x264, "-c:a", "ac3"), target)
        val small = MediaFactory(scope, FakeDrives(source), store, ffmpeg, MediaCache(folder.root, log, limitBytes = 10), log)
        assertTrue(expectFailure { small.convert(media, isUrgent = true) { } } is SourceException.NoSpace)
    }

    @Test
    fun `the log contains no token`() = test {
        factory.convert(factory.plan(put("a.mkv", *x264, "-c:a", "ac3"), target), isUrgent = true) { }
        assertFalse(log.lines.any { Regex("/v/[0-9a-f]{8}").containsMatchIn(it) })
    }
}
