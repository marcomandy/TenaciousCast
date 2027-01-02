package com.tenaciouscast.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteMediaTest {
    private val size = 5 * RemoteMedia.BLOCK + 123
    private val log = ListLog()
    private val source = FakeNetworkSource().apply { put("a.mkv", pattern(0, size)) }

    private suspend fun TestScope.media(readAhead: Int = 4 * RemoteMedia.BLOCK) =
        RemoteMedia.open(source, "a.mkv", log, readAheadBytes = readAhead, retry = Retry(time = testTimeSource))

    private suspend fun RemoteMedia.bytes(start: Long, end: Long) =
        ByteArrayOutputStream().also { output -> stream(start, end) { output.write(it) } }.toByteArray()

    @Test
    fun streamsTheCorrectBytesInOrder() = runTest {
        val media = media()
        source.readDelay(1.milliseconds)
        assertEquals(size.toLong(), media.size)
        assertArrayEquals(pattern(0, size), media.bytes(0, size - 1L))
        assertArrayEquals(pattern(700_001, 900_000), media.bytes(700_001, 1_600_000))
        assertArrayEquals(pattern(size - 1L, 1), media.bytes(size - 1L, size - 1L))
        assertEquals(2, source.maximumOpenReaders)
        media.close()
        assertEquals(0, source.openReaders.get())
    }

    @Test
    fun showsTheLevelOfTheBuffer() = runTest {
        val media = media()
        assertEquals(1.0, media.bufferLevel, 0.0)
        val isOpen = CompletableDeferred<Unit>()
        val stream = launch { media.stream(0, size - 1L) { isOpen.await() } }
        testScheduler.advanceUntilIdle()
        // The client does not read. Thus the buffer is full.
        assertTrue("level ${media.bufferLevel}", media.bufferLevel >= 0.9)
        source.readDelay(1000.milliseconds)
        isOpen.complete(Unit)
        testScheduler.advanceTimeBy(500)
        // The client reads faster than the drive.
        assertTrue("level ${media.bufferLevel}", media.bufferLevel < 0.5)
        stream.cancelAndJoin()
        assertEquals(1.0, media.bufferLevel, 0.0)
        media.close()
    }

    @Test
    fun readsInParallel() = runTest {
        val media = media()
        source.readDelay(100.milliseconds)
        val start = currentTime
        media.bytes(0, 4L * RemoteMedia.BLOCK - 1)
        assertEquals(200, currentTime - start)
    }

    @Test
    fun theReadAheadHasALimit() = runTest {
        val media = media()
        val reads = mutableListOf<Long>()
        source.onRead = { reads += it }
        val job = launch { media.stream(0, size - 1L) { awaitCancellation() } }
        testScheduler.advanceUntilIdle()
        assertEquals(4, reads.size)
        job.cancelAndJoin()
    }

    @Test
    fun repairsATemporaryError() = runTest {
        val media = media()
        var errors = 0
        source.onRead = { offset ->
            if (offset == 1L * RemoteMedia.BLOCK && errors++ < 5) throw SourceException.Unreachable("test")
        }
        assertArrayEquals(pattern(0, size), media.bytes(0, size - 1L))
        assertEquals(6, errors)
        assertEquals("The first new try has no pause", 4000, currentTime)
        assertEquals(5, log.lines.size)
        media.close()
        assertEquals(0, source.openReaders.get())
    }

    @Test
    fun givesTheErrorAfter30Seconds() = runTest {
        val media = media()
        source.onRead = { throw SourceException.Unreachable("test") }
        try {
            media.bytes(0, 10)
            fail("Expected an error")
        } catch (e: SourceException.Unreachable) {
            assertEquals(30_000, currentTime)
        }
    }

    @Test
    fun givesAPermanentErrorImmediately() = runTest {
        val media = media()
        source.onRead = { throw SourceException.AccessDenied("test") }
        try {
            media.bytes(0, 10)
            fail("Expected an error")
        } catch (e: SourceException.AccessDenied) {
            assertEquals(0, currentTime)
        }
    }

    @Test
    fun aChangedFileSizeIsAnError() = runTest {
        val media = media()
        source.put("a.mkv", pattern(0, size + 1))
        var first = true
        source.onRead = { if (first) { first = false; throw SourceException.Unreachable("test") } }
        try {
            media.bytes(0, 10)
            fail("Expected an error")
        } catch (e: SourceException.Other) {
            assertTrue(e.message!!.contains("size changed"))
        }
    }

    @Test
    fun manyCanceledStreamsDoNotLoseConnections() = runTest {
        val media = media()
        source.readDelay(10.milliseconds)
        repeat(50) { index ->
            val started = CompletableDeferred<Unit>()
            val job = launch { media.stream(0, size - 1L) { started.complete(Unit) } }
            if (index % 2 == 0) started.await() else testScheduler.advanceTimeBy(index.toLong())
            job.cancelAndJoin()
        }
        source.onRead = {}
        assertArrayEquals(pattern(0, size), media.bytes(0, size - 1L))
        assertEquals(2, source.maximumOpenReaders)
        media.close()
        assertEquals(0, source.openReaders.get())
    }
}
