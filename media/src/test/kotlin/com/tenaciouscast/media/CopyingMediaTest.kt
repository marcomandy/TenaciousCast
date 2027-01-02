package com.tenaciouscast.media

import com.tenaciouscast.core.ListLog
import com.tenaciouscast.core.MediaContent
import com.tenaciouscast.core.PatternContent
import com.tenaciouscast.core.RemoteMedia
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.pattern
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList

class CopyingMediaTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val block = RemoteMedia.BLOCK
    private val size = 40L * block + 77
    private val done = CompletableDeferred<Unit>()
    private val file by lazy { folder.root.resolve("a.part") }

    /** Gives the same blocks as [RemoteMedia], and waits before each block. */
    private inner class Remote(private val gate: suspend (Int) -> Unit = {}) : MediaContent {
        val reads = CopyOnWriteArrayList<Int>()
        override val size = this@CopyingMediaTest.size

        override suspend fun stream(start: Long, end: Long, sink: suspend (ByteArray) -> Unit) {
            var offset = start
            while (offset <= end) {
                val index = (offset / block).toInt()
                gate(index)
                reads += index
                val last = minOf(offset + block - 1, end)
                val buffer = ByteArrayOutputStream()
                PatternContent(size).stream(offset, last) { part -> buffer.write(part) }
                sink(buffer.toByteArray())
                offset = last + 1
            }
        }
    }

    private fun media(remote: MediaContent) = CopyingMedia(scope, remote, file, ListLog()) { done.complete(Unit) }

    private suspend fun MediaContent.bytes(start: Long, end: Long) =
        ByteArrayOutputStream().also { output -> stream(start, end) { output.write(it) } }.toByteArray()

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000) { block() } }

    @After
    fun stop() = scope.cancel()

    @Test
    fun `the readers get the correct bytes and each block is read one time`() = test {
        val remote = Remote()
        val media = media(remote)
        media.start()
        listOf(0L to size - 1, size - 100 to size - 1, 20L * block + 5 to 22L * block + 9, 7L to 7L).map { (start, end) ->
            async(Dispatchers.Default) { assertArrayEquals(pattern(start, (end - start + 1).toInt()), media.bytes(start, end)) }
        }.awaitAll()
        done.await()
        assertTrue(media.isComplete)
        assertEquals(1.0, media.bufferLevel, 0.0)
        assertEquals((0..40).toList(), remote.reads.sorted())
        media.close()
        assertArrayEquals(pattern(0, size.toInt()), file.readBytes())
    }

    @Test
    fun `a seek moves the copy to the new position and then the copy fills the gap`() = test {
        val isOpen = CompletableDeferred<Unit>()
        val remote = Remote { if (it == 2) isOpen.await() }
        val media = media(remote)
        media.start()
        val end = async(Dispatchers.Default) { media.bytes(30L * block, 31L * block - 1) }
        isOpen.complete(Unit)
        assertArrayEquals(pattern(30L * block, block), end.await())
        done.await()
        assertTrue("reads ${remote.reads}", remote.reads.indexOf(30) < remote.reads.indexOf(20))
        media.close()
    }

    @Test
    fun `the copy gives the network to a reader that has an empty buffer`() = test {
        val remote = Remote()
        val isPaused = CompletableDeferred<Unit>()
        // 40 blocks in 40 s. The time of this test is very short. Thus the reader needs 10 more blocks.
        val media = CopyingMedia(scope, remote, file, ListLog(), bytesPerSecond = block.toLong()) { done.complete(Unit) }
        // The first request of the reader starts the copy. Before it, the copy has no limit.
        var highest = 0
        val reader = async(Dispatchers.Default) {
            var index = 0
            media.stream(0, size - 1) {
                delay(30)
                if (index < 8) highest = maxOf(highest, remote.reads.size - index)
                if (index++ == 9) isPaused.await()
            }
        }
        delay(200)
        assertTrue("ahead=$highest", highest <= 12)
        assertFalse(done.isCompleted)
        // A reader that stops to read has a full buffer. Thus the copy continues.
        done.await()
        isPaused.complete(Unit)
        reader.await()
        media.close()
    }

    @Test
    fun `an error goes to the reader and the next request continues the copy`() = test {
        var isBroken = true
        val remote = Remote { if (it == 5 && isBroken) throw SourceException.Unreachable("test") }
        val media = media(remote)
        media.start()
        assertTrue(runCatching { media.bytes(0, size - 1) }.exceptionOrNull() is SourceException.Unreachable)
        isBroken = false
        assertArrayEquals(pattern(0, size.toInt()), media.bytes(0, size - 1))
        assertEquals((0..40).toList(), remote.reads.sorted())
        media.close()
    }
}
