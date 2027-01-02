package com.tenaciouscast.app.playback

import com.tenaciouscast.app.drives.AesGcmCipher
import com.tenaciouscast.app.drives.DriveInput
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.app.drives.driveSettingsStore
import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.DeviceProfile
import com.tenaciouscast.core.FakeAnalysisStore
import com.tenaciouscast.core.FakeNetworkSource
import com.tenaciouscast.core.ListLog
import com.tenaciouscast.core.MediaAction
import com.tenaciouscast.core.MediaRequest
import com.tenaciouscast.core.NextPreparation
import com.tenaciouscast.core.PauseCause
import com.tenaciouscast.core.PlaybackTarget
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.VideoRef
import com.tenaciouscast.media.Ffmpeg
import com.tenaciouscast.media.MediaCache
import com.tenaciouscast.media.MediaFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

class RecoveryDataTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val log = ListLog()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmCipher { key }
    private val drive = FakeNetworkSource().apply { put("a.mp4", ByteArray(100) { it.toByte() }) }
    private val drives by lazy {
        DriveRepository(driveSettingsStore(log) { folder.root.resolve("drives.json") }, cipher, log) { drive }
    }
    private var address: Inet4Address? = InetAddress.getByName("127.0.0.1") as Inet4Address

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ffmpeg = FakeFfmpeg()
    private val cache by lazy { MediaCache(folder.newFolder("converted"), log, reserveBytes = 0) }
    private val target = CastTarget("c", "TV")

    private fun preparer() = MediaFactory(scope, drives, FakeAnalysisStore(), ffmpeg, cache, log).let { factory ->
        StreamPreparer(scope, drives, factory, { PlaybackTarget(DeviceProfile.SAFE) }, log, nextDelayMs = 0) { address }
    }

    private suspend fun StreamPreparer.prepare(video: VideoRef, minimum: MediaAction = MediaAction.DIRECT) =
        prepare(MediaRequest(video, target, minimum)) { }

    private suspend fun StreamPreparer.awaitNext(video: VideoRef) = withTimeout(10_000) {
        val result = CompletableDeferred<NextPreparation>()
        prepareNext(MediaRequest(video, target)) { if (it.progress == null) result.complete(it) }
        result.await()
    }

    /** The source is H.264 with AAC. A conversion writes [OUTPUT]. */
    private class FakeFfmpeg : Ffmpeg {
        val conversions = AtomicInteger()

        override suspend fun probe(arguments: List<String>) = """{"format":{"format_name":"mov,mp4,m4a","duration":"10.0"},"streams":[
            {"index":0,"codec_type":"video","codec_name":"h264","profile":"High","level":40,"width":1280,"height":720,
            "pix_fmt":"yuv420p","avg_frame_rate":"25/1","r_frame_rate":"25/1"},
            {"index":1,"codec_type":"audio","codec_name":"aac","channels":2,"sample_rate":"48000"}]}"""

        override suspend fun convert(arguments: List<String>, onTime: (Long) -> Unit) {
            conversions.incrementAndGet()
            File(arguments.last()).writeBytes(OUTPUT)
        }
    }

    @After
    fun stop() = scope.cancel()

    private suspend fun video(path: String = "a.mp4"): VideoRef {
        drives.testAndSave(DriveInput(null, "192.168.1.2", 445, "s", null))
        return VideoRef(drives.drives.first().first().id, path)
    }

    private val file get() = folder.root.resolve("playback.bin")
    private val store get() = PlaybackStore(file, cipher, log)
    private val session =
        SavedSession("d", "a.mp4", "c", "TV", 5_000, false, 7, PauseCause.EXTERNAL, 9_000, StreamKey(8899, "secret-token"), 1_000)

    @Test
    fun `the saved state is encrypted and comes back`() {
        store.save(session)
        assertFalse("secret-token" in file.readBytes().decodeToString())
        assertEquals(session, store.load(2_000))
        assertEquals(7, store.load(2_000)!!.playback().loadId)
        store.delete()
        assertNull(store.load(2_000))
        assertFalse("secret-token" in session.stream.toString())
    }

    @Test
    fun `the queue and the labels come back`() {
        val next = listOf(SavedVideo("b.mp4", "Show · S01E02"), SavedVideo("c.mp4", null))
        store.save(session.copy(label = "Show · S01E01", queue = next, autoplay = false, isLoaded = false))
        val saved = store.load(2_000)!!.playback()
        assertEquals("Show · S01E01", saved.intent.video.label)
        assertEquals(listOf(VideoRef("d", "b.mp4", "Show · S01E02"), VideoRef("d", "c.mp4")), saved.queue)
        assertFalse(saved.autoplay)
        assertFalse(saved.isLoaded)
    }

    @Test
    fun `an old or damaged state has no effect`() {
        store.save(session)
        assertNull(store.load(1_001 + PlaybackStore.MAXIMUM_AGE_MS))
        assertFalse(file.exists())
        file.writeText("damaged data that is long enough")
        assertNull(store.load(2_000))
        assertFalse(file.exists())
    }

    @Test
    fun `the URL stays the same during the recovery and after a process kill`() = runBlocking {
        val video = video()
        val first = preparer()
        val url = first.prepare(video).url
        assertEquals(url, first.prepare(video).url)
        val key = first.key
        first.release()
        val second = preparer().apply { restore(key) }
        assertEquals(url, second.prepare(video).url)
        assertArrayEquals(ByteArray(100) { it.toByte() }, URI(url).toURL().readBytes())
        assertTrue(second.dataIdleMs!! < 5_000)
        second.release()
        assertNotEquals(url, second.prepare(video).url)
        second.release()
    }

    @Test
    fun `a failed check keeps the server, and a changed file opens again`() = runBlocking {
        val video = video()
        val preparer = preparer()
        val url = preparer.prepare(video).url
        address = null
        assertTrue(runCatching { preparer.prepare(video) }.exceptionOrNull() is SourceException.Unreachable)
        assertEquals(100, URI(url).toURL().readBytes().size)
        address = InetAddress.getByName("127.0.0.1") as Inet4Address
        drive.put("a.mp4", ByteArray(50))
        assertEquals(url, preparer.prepare(video).url)
        assertEquals(50, URI(url).toURL().readBytes().size)
        preparer.release()
    }

    @Test
    fun `a converted video has a new token and does not need the drive again`() = runBlocking {
        val video = video()
        val preparer = preparer()
        val direct = preparer.prepare(video)
        assertEquals(MediaAction.DIRECT, direct.action)
        val converted = preparer.prepare(video, MediaAction.REMUX)
        assertEquals(MediaAction.REMUX, converted.action)
        assertEquals("video/mp4", converted.contentType)
        // The position file always contains the size of the source.
        assertEquals(100, converted.sizeBytes)
        assertArrayEquals(OUTPUT, URI(converted.url).toURL().readBytes())
        drive.remove("a.mp4")
        assertEquals(converted.url, preparer.prepare(video, MediaAction.REMUX).url)
        assertEquals(1, ffmpeg.conversions.get())
        preparer.release()
    }

    @Test
    fun `the next video is ready before the current one ends`() = runBlocking {
        val current = video()
        drive.put("b.mp4", ByteArray(70))
        val preparer = preparer()
        val url = preparer.prepare(current).url
        val next = current.copy(path = "b.mp4")
        assertNull(preparer.awaitNext(next).error)
        // The current video continues.
        assertEquals(100, URI(url).toURL().readBytes().size)
        assertNotEquals(url, preparer.prepare(next).url)
        assertTrue(preparer.awaitNext(current.copy(path = "missing.mp4")).error is SourceException.NotFound)
        preparer.release()
    }

    @Test
    fun `a video with a high bitrate plays from a copy on the phone`() = runBlocking {
        // 12 MB in 10 s.
        val bytes = ByteArray(12_000_000) { (it / 1000).toByte() }
        val video = video("big.mp4".also { drive.put(it, bytes) })
        val preparer = preparer()
        val url = preparer.prepare(video).url
        assertArrayEquals(bytes, URI(url).toURL().readBytes())
        withTimeout(10_000) { while (folder.root.resolve("converted").list()!!.none { it.endsWith(".mp4") }) delay(20) }
        preparer.release()
        // The second playback reads nothing from the drive.
        assertArrayEquals(bytes, URI(preparer.prepare(video).url).toURL().readBytes())
        assertEquals(0, preparer.bytesRead)
        preparer.release()
    }

    private companion object {
        val OUTPUT = ByteArray(40) { 7 }
    }
}
