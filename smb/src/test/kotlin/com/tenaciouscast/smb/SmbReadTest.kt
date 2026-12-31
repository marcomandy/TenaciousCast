package com.tenaciouscast.smb

import com.tenaciouscast.core.RemoteMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.random.Random

/** Compares SMB1 reads with the local file. The file is larger than 4 GB. */
abstract class SmbReadBase {
    protected val local = File(Lab.folder, "videos/long.mp4")

    @Before
    fun start() {
        Lab.require()
        assertTrue(local.length() > 4L * 1024 * 1024 * 1024)
    }

    protected fun withMedia(config: SmbConfig = Lab.config(), block: suspend (RemoteMedia) -> Unit) = runBlocking {
        val source = SmbNetworkSource(config, Lab.log)
        val media = RemoteMedia.open(source, "long.mp4", Lab.log)
        try {
            assertEquals(local.length(), media.size)
            block(media)
        } finally {
            media.close()
            source.close()
        }
    }

    /** Compares all bytes from [start] to [end]. Calls [progress] after each block. */
    protected suspend fun RemoteMedia.compare(start: Long, end: Long, progress: suspend (Long) -> Unit = {}) {
        RandomAccessFile(local, "r").use { file ->
            file.seek(start)
            var done = 0L
            stream(start, end) { bytes ->
                val expected = ByteArray(bytes.size)
                file.readFully(expected)
                assertArrayEquals("position=${start + done}", expected, bytes)
                done += bytes.size
                progress(done)
            }
            assertEquals(end - start + 1, done)
        }
    }
}

/** The classes run in parallel. */
class SmbReadTest : SmbReadBase() {
    @Test
    fun readsRandomParts() = withMedia { media ->
        val random = Random(2)
        val starts = List(20) { random.nextLong(media.size) } + listOf(0L, (1L shl 32) - 1000, media.size - 1)
        for (start in starts) media.compare(start, minOf(start + random.nextInt(3_000_000), media.size - 1))
    }

    @Test
    fun readsAFileAbove4GbToTheEnd() = withMedia { media ->
        coroutineScope {
            val expected = async(Dispatchers.IO) { local.inputStream().use { input -> digest { input.read(it) } } }
            val hash = MessageDigest.getInstance("SHA-256")
            val begin = System.nanoTime()
            media.stream(0, media.size - 1) { hash.update(it) }
            println("SMB1 read: ${media.size / 1_000_000 / ((System.nanoTime() - begin) / 1_000_000_000.0)} MB/s")
            assertArrayEquals(expected.await(), hash.digest())
        }
        assertEquals(media.size, media.bytesRead)
    }

    private fun digest(read: (ByteArray) -> Int): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 20)
        while (true) {
            val count = read(buffer)
            if (count < 0) return hash.digest()
            hash.update(buffer, 0, count)
        }
    }
}

class SmbRestartTest : SmbReadBase() {
    @Before
    fun startServer() = Lab.secondSamba("restart")

    @After
    fun stopServer() = Lab.secondSamba("stop")

    @Test
    fun continuesAfterADriveRestart() = withMedia(Lab.config(port = Lab.SECOND_PORT)) { media ->
        val before = Lab.log.lines.size
        coroutineScope {
            var restarted = false
            media.compare(4_000_000_000, 4_400_000_000) { done ->
                if (done > 50_000_000 && !restarted) {
                    restarted = true
                    launch(Dispatchers.IO) { Lab.secondSamba("restart") }.join()
                }
            }
        }
        val errors = Lab.log.lines.drop(before).filter { "read at" in it }
        println("Errors during the restart: $errors")
        assertTrue("The restart must break a read", errors.isNotEmpty())
    }
}

class SmbUnstableNetworkTest : SmbReadBase() {
    @Test
    fun readsWithLatency() = Toxiproxy().use { proxy ->
        withMedia(Lab.config(port = proxy.port)) { media ->
            proxy.toxic("latency", """{"latency":20,"jitter":10}""")
            media.compare(0, 20_000_000)
        }
    }

    @Test
    fun continuesWhenTheProxyDropsTheConnection() = Toxiproxy().use { proxy ->
        withMedia(Lab.config(port = proxy.port)) { media ->
            var down = false
            media.compare(0, 100_000_000) { done ->
                if (done > 10_000_000 && !down) {
                    down = true
                    proxy.enabled(false)
                    delay(3000)
                    proxy.enabled(true)
                }
            }
        }
    }
}

class SmbSilentConnectionTest : SmbReadBase() {
    /** The connection stays open, but no data comes. The read timeout must find this. */
    @Test
    fun continuesAfterASilentConnection() = Toxiproxy().use { proxy ->
        withMedia(Lab.config(port = proxy.port)) { media ->
            val before = Lab.log.lines.size
            proxy.toxic("timeout", """{"timeout":0}""")
            coroutineScope {
                val begin = System.nanoTime()
                launch {
                    delay(12_000)
                    proxy.removeToxic("timeout")
                }
                media.compare(0, 1_000_000)
                val seconds = (System.nanoTime() - begin) / 1e9
                println("Recovery from a silent connection: $seconds s")
                assertTrue("$seconds", seconds < 20)
            }
            val timeouts = Lab.log.lines.drop(before).filter { "Timeout" in it }
            assertTrue("The read timeout must find the problem", timeouts.isNotEmpty())
        }
    }
}
