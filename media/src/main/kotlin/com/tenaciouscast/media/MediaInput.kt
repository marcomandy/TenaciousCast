package com.tenaciouscast.media

import com.tenaciouscast.core.Log
import com.tenaciouscast.core.MediaContent
import com.tenaciouscast.core.NetworkSource
import com.tenaciouscast.core.RemoteMedia
import com.tenaciouscast.core.Retry
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.VideoFiles
import com.tenaciouscast.server.MediaServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.time.Duration

/** FFmpeg reads the source file from this HTTP server on the phone. Thus there is only one read path to the drive. */
internal class MediaInput(
    private val source: NetworkSource,
    private val path: String,
    private val log: Log,
    private val connections: Int,
    private val readAheadBytes: Int,
    private val retryLimit: Duration,
    /** Waits while the conversion must not read. */
    private val gate: suspend () -> Unit = {},
) {
    /** FFmpeg does not report the cause of a read error. */
    @Volatile
    var error: SourceException? = null
        private set

    suspend fun <T> use(block: suspend (url: String) -> T): T {
        val media = RemoteMedia.open(source, path, log, connections, readAheadBytes, Retry(retryLimit))
        val server = MediaServer(log, address = MediaServer.LOCAL)
        try {
            try {
                server.start(listOf(0))
            } catch (e: IOException) {
                throw SourceException.ConversionFailed("The local HTTP server cannot start", e)
            }
            server.publish(ID, VideoFiles.extension(path), Content(media))
            return block(server.url(MediaServer.LOCAL, ID))
        } finally {
            withContext(NonCancellable) {
                server.stop()
                media.close()
            }
        }
    }

    private inner class Content(private val media: MediaContent) : MediaContent {
        override val size get() = media.size

        override suspend fun stream(start: Long, end: Long, sink: suspend (ByteArray) -> Unit) = try {
            media.stream(start, end) {
                gate()
                sink(it)
            }
        } catch (e: SourceException) {
            error = e
            throw e
        }
    }

    private companion object {
        const val ID = "0"
    }
}

/** A complete file on the phone. */
class FileMedia(private val file: File) : MediaContent {
    override val size = file.length()

    override suspend fun stream(start: Long, end: Long, sink: suspend (ByteArray) -> Unit) = withContext(Dispatchers.IO) {
        RandomAccessFile(file, "r").use { input ->
            input.seek(start)
            var left = end - start + 1
            while (left > 0) {
                val block = ByteArray(minOf(left, BLOCK).toInt())
                input.readFully(block)
                sink(block)
                left -= block.size
            }
        }
    }

    private companion object {
        const val BLOCK = 256 * 1024L
    }
}
