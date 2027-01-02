package com.tenaciouscast.app.playback

import com.tenaciouscast.app.drives.AesGcmCipher
import com.tenaciouscast.app.drives.DriveInput
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.app.drives.driveSettingsStore
import com.tenaciouscast.core.FakeNetworkSource
import com.tenaciouscast.core.ListLog
import com.tenaciouscast.core.PauseCause
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.VideoRef
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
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

    private fun preparer() = StreamPreparer(drives, log) { address }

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
}
