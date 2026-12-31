package com.tenaciouscast.app

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import kotlin.random.Random

class HttpServerTest {
    /** A 5 GB source with no storage. Each byte depends on its position. */
    private class PatternSource(override val size: Long) : ByteSource {
        override suspend fun stream(start: Long, end: Long, sink: suspend (ByteArray, Int) -> Unit) {
            var position = start
            while (position <= end) {
                val count = minOf(100_000L, end - position + 1).toInt()
                sink(expected(position, count), count)
                position += count
            }
        }
    }

    private val size = 5_000_000_000L
    private val server = HttpServer(PatternSource(size))

    @Before
    fun start() = runBlocking { server.start(listOf(0)) }

    @After
    fun stop() = server.stop()

    private fun request(range: String?, method: String = "GET", url: String = server.url("127.0.0.1")) =
        (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = method
            range?.let { setRequestProperty("Range", it) }
        }

    @Test
    fun servesRandomRangesAbove4Gb() {
        val random = Random(1)
        repeat(50) {
            val start = random.nextLong(size)
            val count = random.nextInt(1, 300_000)
            val end = minOf(start + count - 1, size - 1)
            val reply = request("bytes=$start-$end")
            assertEquals(206, reply.responseCode)
            assertEquals("bytes $start-$end/$size", reply.getHeaderField("Content-Range"))
            assertEquals("video/mp4", reply.contentType)
            assertArrayEquals(expected(start, (end - start + 1).toInt()), reply.inputStream.readBytes())
        }
    }

    @Test
    fun headGivesTheSizeWithNoBody() {
        val reply = request(null, "HEAD")
        assertEquals(200, reply.responseCode)
        assertEquals(size, reply.contentLengthLong)
        assertEquals("bytes", reply.getHeaderField("Accept-Ranges"))
        assertEquals("*", reply.getHeaderField("Access-Control-Allow-Origin"))
    }

    @Test
    fun getWithNoRangeReturns200() {
        val reply = request(null)
        assertEquals(200, reply.responseCode)
        assertEquals(size, reply.contentLengthLong)
        assertArrayEquals(expected(0, 1000), reply.inputStream.readNBytes(1000))
        reply.disconnect()
    }

    @Test
    fun rangeAfterTheEndReturns416() {
        val reply = request("bytes=$size-")
        assertEquals(416, reply.responseCode)
        assertEquals("bytes */$size", reply.getHeaderField("Content-Range"))
    }

    @Test
    fun wrongTokenReturns404() {
        val url = server.url("127.0.0.1").replace(Regex("/v/[0-9a-f]+/"), "/v/bad/")
        assertEquals(404, request(null, url = url).responseCode)
    }

    private companion object {
        fun expected(start: Long, count: Int) = ByteArray(count) {
            val position = start + it
            (position xor (position shr 8) xor (position shr 32)).toByte()
        }
    }
}
