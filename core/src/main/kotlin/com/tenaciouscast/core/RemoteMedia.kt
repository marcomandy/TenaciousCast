package com.tenaciouscast.core

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Content that the HTTP server can send. */
interface MediaContent {
    val size: Long

    /** Sends the bytes from [start] to [end] (inclusive) to [sink], in order. */
    suspend fun stream(start: Long, end: Long, sink: suspend (ByteArray) -> Unit)
}

/**
 * One file of any [NetworkSource], with read-ahead and retries.
 * All streams use the same [connections]. Each stream has its own buffer of [readAheadBytes].
 */
class RemoteMedia private constructor(
    private val source: NetworkSource,
    private val path: String,
    private val log: Log,
    private val connections: Int,
    private val readAheadBytes: Int,
    private val retry: Retry,
) : MediaContent {
    private class Connection(val index: Int) {
        var reader: RandomAccessReader? = null
    }

    private val permits = Semaphore(connections)
    private val idle = ConcurrentLinkedDeque(List(connections) { Connection(it) })
    private val readCount = AtomicLong()

    @Volatile
    private var closed = false

    override var size = 0L
        private set

    val bytesRead get() = readCount.get()

    /** The blocks that are in memory, and the blocks that the buffer can hold now. */
    private class Buffer(@Volatile var capacity: Int) {
        val ready = AtomicInteger()
    }

    private val buffers = ConcurrentHashMap.newKeySet<Buffer>()

    /** The lowest level of the active streams, from 0 to 1. It is 1 if there is no stream. */
    val bufferLevel: Double get() = buffers.minOfOrNull { it.ready.get().toDouble() / it.capacity.coerceAtLeast(1) } ?: 1.0

    override suspend fun stream(start: Long, end: Long, sink: suspend (ByteArray) -> Unit) {
        require(start >= 0 && end < size) { "The range is outside the file" }
        val buffer = Buffer(readAheadBytes / BLOCK)
        buffers += buffer
        try {
            stream(start, end, buffer, sink)
        } finally {
            buffers -= buffer
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun stream(start: Long, end: Long, buffer: Buffer, sink: suspend (ByteArray) -> Unit) {
        coroutineScope {
            // The producer holds one block and the sink holds one block. The channel holds the rest.
            val capacity = (readAheadBytes / BLOCK - 2).coerceAtLeast(0)
            val blocks = produce<Deferred<ByteArray>>(capacity = capacity) {
                var position = start
                while (position <= end) {
                    val offset = position
                    val length = minOf(BLOCK.toLong(), end - offset + 1).toInt()
                    send(async { readBlock(offset, length).also { buffer.ready.incrementAndGet() } })
                    position += length
                }
            }
            var left = (end - start) / BLOCK + 1
            for (block in blocks) {
                // Near the end, fewer blocks fill the buffer.
                buffer.capacity = minOf(capacity + 1L, left).toInt()
                val bytes = block.await()
                sink(bytes)
                buffer.ready.decrementAndGet()
                left--
            }
        }
    }

    private suspend fun readBlock(offset: Long, length: Int): ByteArray = withConnection("read at $offset") { reader ->
        // The buffer starts here. Thus a block that waits for a connection uses no memory.
        val buffer = ByteArray(length)
        val count = reader.readAt(offset, buffer)
        if (count != length) throw SourceException.Other("The file ended at ${offset + count}")
        readCount.addAndGet(length.toLong())
        buffer
    }

    private suspend fun <T> withConnection(action: String, block: suspend (RandomAccessReader) -> T): T =
        permits.withPermit {
            val connection = idle.pop()
            try {
                retry.run(
                    onError = { error ->
                        log.error("Source $action failed on connection ${connection.index}", error)
                        connection.close()
                    },
                ) {
                    if (closed) throw SourceException.Other("The file is closed")
                    block(connection.reader ?: source.open(path).also { connection.accept(it) })
                }
            } finally {
                idle.push(connection)
            }
        }

    private fun Connection.accept(opened: RandomAccessReader) {
        reader = opened
        if (size != 0L && opened.size != size) throw SourceException.Other("The file size changed")
        size = opened.size
    }

    private suspend fun Connection.close() = withContext(NonCancellable) {
        val old = reader
        reader = null
        try {
            old?.close()
        } catch (e: SourceException) {
            log.error("Reader close failed on connection $index", e)
        }
    }

    /** Waits for the reads that are in progress. */
    suspend fun close() = withContext(NonCancellable) {
        closed = true
        repeat(connections) { permits.acquire() }
        idle.forEach { it.close() }
        repeat(connections) { permits.release() }
    }

    companion object {
        const val BLOCK = 512 * 1024

        suspend fun open(
            source: NetworkSource,
            path: String,
            log: Log,
            connections: Int = 2,
            readAheadBytes: Int = 32 * 1024 * 1024,
            retry: Retry = Retry(),
        ): RemoteMedia {
            require(connections > 0)
            val media = RemoteMedia(source, path, log, connections, readAheadBytes, retry)
            media.withConnection("open") { }
            return media
        }
    }
}
