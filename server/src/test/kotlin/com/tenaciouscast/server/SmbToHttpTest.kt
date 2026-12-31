package com.tenaciouscast.server

import com.tenaciouscast.core.ListLog
import com.tenaciouscast.core.RemoteMedia
import com.tenaciouscast.smb.SmbConfig
import com.tenaciouscast.smb.SmbNetworkSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.random.Random

/** Reads a file larger than 4 GB: test share, SMB1 source, read-ahead, HTTP server. See `Lab` in `:smb`. */
class SmbToHttpTest {
    private val host = System.getenv("SMB_TEST_HOST").orEmpty()
    private val lab = System.getenv("TENACIOUSCAST_LAB") ?: "${System.getProperty("user.home")}/.cache/tenaciouscast-lab"
    private val local = File(lab, "videos/long.mp4")

    private fun withUrl(block: suspend (String) -> Unit) = runBlocking {
        assumeTrue("SMB_TEST_HOST is not set", host.isNotEmpty())
        val log = ListLog()
        val source = SmbNetworkSource(SmbConfig("test", host, "videos", 1445), log)
        val media = RemoteMedia.open(source, "long.mp4", log)
        val server = MediaServer(log)
        try {
            server.start(listOf(0))
            server.publish("long", "mp4", media)
            block(server.url("127.0.0.1", "long"))
        } finally {
            server.stop()
            media.close()
            source.close()
        }
    }

    @Test
    fun servesRandomRanges() = withUrl { url ->
        val random = Random(3)
        RandomAccessFile(local, "r").use { file ->
            val starts = List(30) { random.nextLong(file.length()) } + ((1L shl 32) - 500) + (file.length() - 1)
            for (start in starts) {
                val end = minOf(start + random.nextInt(2_000_000), file.length() - 1)
                val expected = ByteArray((end - start + 1).toInt())
                file.seek(start)
                file.readFully(expected)
                val reply = request(url, "bytes=$start-$end")
                assertEquals(206, reply.responseCode)
                assertArrayEquals("start=$start", expected, reply.inputStream.readBytes())
            }
        }
    }

    @Test
    fun servesTheFullFile() = withUrl { url ->
        runBlocking(Dispatchers.IO) {
            val expected = async { local.inputStream().use(::digest) }
            val reply = request(url)
            assertEquals(local.length(), reply.contentLengthLong)
            assertArrayEquals(expected.await(), reply.inputStream.use(::digest))
        }
    }

    private fun digest(input: InputStream): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 20)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return hash.digest()
            hash.update(buffer, 0, count)
        }
    }
}
