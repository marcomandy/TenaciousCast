package com.tenaciouscast.media

import com.tenaciouscast.core.Log
import com.tenaciouscast.core.MediaContent
import com.tenaciouscast.core.RemoteMedia
import com.tenaciouscast.core.SourceException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.BitSet

/**
 * Copies a video to the phone while the Chromecast plays it. The Chromecast reads only from the copy.
 * The drive is faster than the path to the Chromecast. Thus the copy stays ahead, also at bitrate peaks.
 * After a seek, the copy continues from the new position. Then it fills the gaps.
 * The copy and the Chromecast use the same Wi-Fi channel. Thus the copy waits if it is far ahead,
 * and it stays only a little ahead while the buffer of the Chromecast is not full.
 */
class CopyingMedia(
    private val scope: CoroutineScope,
    private val remote: MediaContent,
    private val part: File,
    private val log: Log,
    /** The average bitrate of the video. */
    private val bytesPerSecond: Long = Long.MAX_VALUE / 1_000,
    /** Makes the complete copy available for the next playback. */
    private val onComplete: suspend () -> Unit,
) : MediaContent {
    private class Reader(val startedAt: Long) {
        var served = 0L

        /** The time when the current block went to the network. Null between two blocks. */
        var sendingSince: Long? = null
    }

    private class Failure(val error: SourceException)

    override val size = remote.size
    private val output = RandomAccessFile(part, "rw")
    private val count = ((size + BLOCK - 1) / BLOCK).toInt()

    /** All functions that use these values are synchronized. */
    private val copied = BitSet(count)
    private var wanted: Int? = null
    private var position = 0
    private var failure: Failure? = null
    private var job: Job? = null
    private var reader: Reader? = null

    /** Changes after each block and after each failure. */
    private val version = MutableStateFlow(0)

    val isComplete get() = synchronized(this) { copied.cardinality() == count }

    /** The part of the next 32 MB that is on the phone, from 0 to 1. */
    val bufferLevel: Double
        get() = synchronized(this) {
            val end = minOf(position + AHEAD, count)
            if (position >= end) 1.0 else (minOf(copied.nextClearBit(position), end) - position).toDouble() / (end - position)
        }

    fun start() = synchronized(this) {
        if (job?.isActive != true && !isComplete) job = scope.launch(Dispatchers.IO) { copy() }
    }

    private suspend fun copy() {
        while (true) {
            val start = nextBlock() ?: break
            val end = synchronized(this) { copied.nextSetBit(start).let { if (it < 0) count else it } }
            try {
                copy(start, end)
            } catch (e: SourceException) {
                return fail(e)
            } catch (e: IOException) {
                return fail(SourceException.NoSpace("The copy on the phone failed: ${e.message}"))
            }
        }
        log.info("The copy on the phone is complete: bytes=$size")
        onComplete()
    }

    private fun nextBlock(): Int? = synchronized(this) {
        val start = wanted ?: 0
        wanted = null
        val next = copied.nextClearBit(start)
        if (next < count) next else copied.nextClearBit(0).takeIf { it < count }
    }

    /** Stops early if a reader needs a block that is far away. */
    private suspend fun copy(start: Int, end: Int) {
        var block = start
        try {
            remote.stream(start.toLong() * BLOCK, minOf(end.toLong() * BLOCK, size) - 1) { bytes ->
                synchronized(this) {
                    output.seek(block.toLong() * BLOCK)
                    output.write(bytes)
                    copied.set(block++)
                }
                version.update { it + 1 }
                while (mustWait(block)) delay(WAIT_MS)
                if (synchronized(this) { wanted?.let { it !in block..block + NEAR } == true }) throw Moved()
            }
        } catch (_: Moved) {
            // The loop continues from the new position.
        }
    }

    private fun mustWait(block: Int): Boolean = synchronized(this) {
        val reader = reader ?: return false
        if (wanted != null) return false
        val now = now()
        // The Chromecast reads nothing now, for example during a pause.
        if (reader.sendingSince?.let { now - it > FULL_MS } == true) return false
        val target = bytesPerSecond / 1_000 * (now - reader.startedAt + BUFFER_MS)
        block - position >= if (reader.served < target) NEAR else FAR
    }

    private fun now() = System.nanoTime() / 1_000_000

    private class Moved : RuntimeException(null, null, false, false)

    private fun fail(error: SourceException) {
        log.error("The copy on the phone stopped", error)
        synchronized(this) { failure = Failure(error) }
        version.update { it + 1 }
    }

    override suspend fun stream(start: Long, end: Long, sink: suspend (ByteArray) -> Unit) {
        val current = Reader(now())
        synchronized(this) { reader = current }
        try {
            stream(start, end, current, sink)
        } finally {
            synchronized(this) { if (reader === current) reader = null }
        }
    }

    private suspend fun stream(start: Long, end: Long, current: Reader, sink: suspend (ByteArray) -> Unit) = withContext(Dispatchers.IO) {
        RandomAccessFile(part, "r").use { input ->
            var offset = start
            while (offset <= end && isActive) {
                val block = (offset / BLOCK).toInt()
                await(block)
                val bytes = ByteArray((minOf((block + 1L) * BLOCK, end + 1) - offset).toInt())
                input.seek(offset)
                input.readFully(bytes)
                synchronized(this@CopyingMedia) { current.sendingSince = now() }
                sink(bytes)
                synchronized(this@CopyingMedia) {
                    current.sendingSince = null
                    current.served += bytes.size
                }
                offset += bytes.size
            }
        }
    }

    private suspend fun await(block: Int) {
        // A failure from before this request is old. Thus a new request starts the copy again.
        val old = synchronized(this) {
            position = block
            failure
        }
        while (true) {
            val seen = version.value
            val isReady = synchronized(this) {
                if (!copied[block]) {
                    wanted = block
                    failure.takeIf { it !== old }?.let { throw it.error }
                }
                copied[block]
            }
            if (isReady) return
            start()
            version.first { it != seen }
        }
    }

    /** Does not delete the file. */
    suspend fun close() {
        job?.cancelAndJoin()
        withContext(Dispatchers.IO) { output.close() }
    }

    companion object {
        /** A larger value takes the network from the Chromecast, because the copy cannot stop blocks that are on their way. */
        const val READ_AHEAD_BYTES = 4 * RemoteMedia.BLOCK

        private const val BLOCK = RemoteMedia.BLOCK
        private const val AHEAD = 64
        private const val NEAR = 8
        private const val FAR = 256
        private const val WAIT_MS = 50L
        private const val FULL_MS = 3_000L

        /** The video that the Chromecast keeps in its memory. */
        private const val BUFFER_MS = 10_000L
    }
}
