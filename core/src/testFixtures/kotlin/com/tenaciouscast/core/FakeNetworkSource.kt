package com.tenaciouscast.core

import kotlinx.coroutines.delay
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration

/** Keeps files in memory. [onRead] and [onOpen] can throw an error or make a delay. */
class FakeNetworkSource(override val id: String = "fake") : NetworkSource {
    override val capabilities = Capabilities(canWrite = true, canReplaceOnRename = true)
    private val files = Collections.synchronizedSortedMap(sortedMapOf<String, ByteArray>())
    private val times = Collections.synchronizedMap(mutableMapOf<String, Long>())
    private val folders = Collections.synchronizedSet(mutableSetOf(""))
    val openReaders = AtomicInteger()
    var maximumOpenReaders = 0
    var onRead: suspend (offset: Long) -> Unit = {}
    var onOpen: suspend () -> Unit = {}
    var onList: suspend (path: String) -> Unit = {}
    var onReadSmall: suspend (path: String) -> Unit = {}
    var onWrite: suspend (path: String) -> Unit = {}
    private var time = 0L

    fun putFolder(path: String) {
        var folder = path
        while (folders.add(folder)) folder = RemotePath.parent(folder)
    }

    fun put(path: String, bytes: ByteArray) {
        putFolder(RemotePath.parent(path))
        files[path] = bytes
        times[path] = ++time
    }

    fun text(path: String) = files[path]?.decodeToString()

    fun remove(path: String) {
        files.remove(path)
    }

    fun readDelay(duration: Duration) {
        onRead = { delay(duration) }
    }

    override suspend fun check(): SourceHealth = SourceHealth.Healthy

    override suspend fun list(path: String): List<RemoteEntry> {
        RemotePath.requireValid(path)
        onList(path)
        if (path !in folders) throw SourceException.NotFound("No folder")
        return (folders - "" + files.keys).filter { RemotePath.parent(it) == path }.map { entry(it) }
    }

    override suspend fun stat(path: String) = entry(RemotePath.requireValid(path))

    private fun entry(path: String): RemoteEntry {
        val bytes = files[path]
        if (bytes == null && path !in folders) throw SourceException.NotFound("No file")
        return RemoteEntry(RemotePath.name(path), path, bytes == null, bytes?.size?.toLong() ?: 0, times[path] ?: 0)
    }

    override suspend fun open(path: String): RandomAccessReader {
        onOpen()
        val bytes = files[RemotePath.requireValid(path)] ?: throw SourceException.NotFound("No file")
        maximumOpenReaders = maxOf(maximumOpenReaders, openReaders.incrementAndGet())
        return object : RandomAccessReader {
            override val size = bytes.size.toLong()

            override suspend fun readAt(offset: Long, buffer: ByteArray): Int {
                onRead(offset)
                if (offset >= size) return 0
                val count = minOf(buffer.size.toLong(), size - offset).toInt()
                bytes.copyInto(buffer, 0, offset.toInt(), offset.toInt() + count)
                return count
            }

            override suspend fun close() {
                openReaders.decrementAndGet()
            }
        }
    }

    override suspend fun readSmallFile(path: String): ByteArray {
        AppFiles.requirePermitted(path)
        onReadSmall(path)
        return files[path] ?: files[path + AppFiles.TEMPORARY_END] ?: throw SourceException.NotFound("No file")
    }

    override suspend fun writeSmallFile(path: String, bytes: ByteArray) {
        AppFiles.requirePermitted(path)
        onWrite(path)
        put(path, bytes)
    }

    override suspend fun close() = Unit
}

class ListLog : Log {
    val lines: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    override fun info(message: String) {
        lines += message
    }

    override fun error(message: String, cause: Throwable?) {
        lines += "$message | cause=$cause"
    }
}

/** Content of any size with no storage. Each byte depends on its position. */
class PatternContent(override val size: Long) : MediaContent {
    override suspend fun stream(start: Long, end: Long, sink: suspend (ByteArray) -> Unit) {
        var position = start
        while (position <= end) {
            val count = minOf(100_000L, end - position + 1).toInt()
            sink(pattern(position, count))
            position += count
        }
    }
}

fun pattern(start: Long, count: Int) = ByteArray(count) {
    val position = start + it
    (position xor (position shr 8) xor (position shr 32)).toByte()
}
