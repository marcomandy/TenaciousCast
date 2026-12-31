package com.tenaciouscast.server

import com.tenaciouscast.core.ListLog
import com.tenaciouscast.core.MediaContent
import com.tenaciouscast.core.PatternContent
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.pattern
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import kotlin.random.Random

internal fun request(url: String, range: String? = null, method: String = "GET") =
    (URI(url).toURL().openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 10_000
        readTimeout = 10_000
        range?.let { setRequestProperty("Range", it) }
    }

class MediaServerTest {
    private val size = 5_000_000_000L
    private val log = ListLog()
    private val server = MediaServer(log)
    private val url get() = server.url("127.0.0.1", "1")

    @Before
    fun start() = runBlocking {
        server.start(listOf(0))
        server.publish("1", "mkv", PatternContent(size))
    }

    @After
    fun stop() {
        runBlocking { server.stop() }
        val token = Regex("[0-9a-f]{32}")
        assertFalse("The log must not contain the token", log.lines.any { token.containsMatchIn(it) })
    }

    @Test
    fun servesRandomRangesAbove4Gb() {
        val random = Random(1)
        assertNull(server.lastServedNanos)
        var total = 0L
        repeat(50) {
            val start = random.nextLong(size)
            val end = minOf(start + random.nextInt(300_000), size - 1)
            val reply = request(url, "bytes=$start-$end")
            assertEquals(206, reply.responseCode)
            assertEquals("bytes $start-$end/$size", reply.getHeaderField("Content-Range"))
            assertEquals(end - start + 1, reply.contentLengthLong)
            assertEquals("video/x-matroska", reply.contentType)
            assertArrayEquals(pattern(start, (end - start + 1).toInt()), reply.inputStream.readBytes())
            total += end - start + 1
        }
        assertEquals(total, server.bytesServed)
        assertTrue(System.nanoTime() - server.lastServedNanos!! < 10_000_000_000)
    }

    @Test
    fun headGivesTheSizeWithNoBody() {
        for (range in listOf(null, "bytes=10-19")) {
            val reply = request(url, range, "HEAD")
            assertEquals(200, reply.responseCode)
            assertEquals(size, reply.contentLengthLong)
            assertEquals("bytes", reply.getHeaderField("Accept-Ranges"))
            assertEquals("*", reply.getHeaderField("Access-Control-Allow-Origin"))
        }
    }

    @Test
    fun getWithNoRangeReturns200() {
        val reply = request(url)
        assertEquals(200, reply.responseCode)
        assertEquals(size, reply.contentLengthLong)
        assertArrayEquals(pattern(0, 1000), reply.inputStream.readNBytes(1000))
        reply.disconnect()
    }

    @Test
    fun rangeAfterTheEndReturns416() {
        val reply = request(url, "bytes=$size-")
        assertEquals(416, reply.responseCode)
        assertEquals("bytes */$size", reply.getHeaderField("Content-Range"))
    }

    @Test
    fun servesAnEmptyFile() {
        server.publish("empty", "mp4", PatternContent(0))
        val empty = server.url("127.0.0.1", "empty")
        val reply = request(empty)
        assertEquals(200, reply.responseCode)
        assertEquals(0L, reply.contentLengthLong)
        assertEquals("video/mp4", reply.contentType)
        assertEquals(416, request(empty, "bytes=0-").responseCode)
    }

    @Test
    fun wrongAddressesReturn404() {
        val token = Regex("/v/[0-9a-f]+/")
        val wrong = listOf(
            url.replace(token, "/v/bad/"), url.replace("1.mkv", "2.mkv"), url.replace("1.mkv", "1.mp4"),
            url.replace("1.mkv", "1"), url.replace(token, "/"),
        )
        for (address in wrong) {
            assertNotEquals(url, address)
            assertEquals(404, request(address).responseCode)
        }
        val old = url
        server.withdraw("1")
        assertEquals(404, request(old).responseCode)
    }

    @Test
    fun eachServerHasANewToken() = runBlocking {
        val other = MediaServer(log)
        other.publish("1", "mkv", PatternContent(1))
        assertNotEquals(url.substringAfter("/v/"), other.url("127.0.0.1", "1").substringAfter("/v/"))
    }

    @Test
    fun usesTheNextPortIfThePortIsBusy() = runBlocking {
        ServerSocket(0).use { busy ->
            val other = MediaServer(log)
            other.start(listOf(busy.localPort, 0))
            assertNotEquals(busy.localPort, other.port)
            other.stop()
        }
    }

    @Test
    fun aThirdResponseClosesTheOldest() {
        val replies = List(3) { index ->
            request(url, "bytes=${index * 1000}-").also { reply ->
                assertEquals(206, reply.responseCode)
                assertArrayEquals(pattern(index * 1000L, 10), reply.inputStream.readNBytes(10))
            }
        }
        try {
            // The network buffers can still contain some bytes.
            repeat(1000) { if (replies[0].inputStream.readNBytes(1_000_000).size < 1_000_000) throw IOException("End") }
            fail("The oldest response must end")
        } catch (e: java.net.SocketTimeoutException) {
            throw AssertionError("The connection must close", e)
        } catch (e: IOException) {
            assertTrue(log.lines.any { "A new request replaced this response" in it })
        }
        for (index in 1..2) {
            assertArrayEquals(pattern(index * 1000 + 10L, 5_000_000), replies[index].inputStream.readNBytes(5_000_000))
            replies[index].disconnect()
        }
    }

    @Test
    fun aSourceErrorClosesTheConnection() {
        server.publish("bad", "mp4", object : MediaContent {
            override val size = 1000L
            override suspend fun stream(start: Long, end: Long, sink: suspend (ByteArray) -> Unit) {
                sink(ByteArray(10))
                throw SourceException.Unreachable("test")
            }
        })
        val reply = request(server.url("127.0.0.1", "bad"))
        try {
            assertTrue(reply.inputStream.readBytes().size < 1000)
        } catch (e: java.net.SocketTimeoutException) {
            throw AssertionError("The connection must close", e)
        } catch (e: IOException) {
            assertTrue(log.lines.any { "Unreachable: test" in it })
        }
    }
}
