package com.tenaciouscast.app

import jcifs.CIFSContext
import jcifs.SmbConstants
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.IOException
import java.util.Properties
import java.util.concurrent.atomic.AtomicLong

/**
 * Reads one file from an SMB1 share through [connections] separate TCP connections.
 * The file is always open in read-only mode.
 */
class SmbSource(
    private val url: String,
    private val user: String,
    private val password: String,
    connections: Int = 2,
    private val readAheadBytes: Int = 32 * 1024 * 1024,
) : ByteSource, AutoCloseable {

    private val all = List(connections) { Connection(it) }
    private val idle = Channel<Connection>(connections)
    val bytesRead = AtomicLong()

    override var size = 0L
        private set

    suspend fun open() = withContext(Dispatchers.IO) {
        size = all.first().length()
        all.forEach { idle.trySend(it) }
    }

    override suspend fun stream(start: Long, end: Long, sink: suspend (ByteArray, Int) -> Unit) = coroutineScope {
        // The channel limits the memory. The connection pool limits the parallel reads.
        val blocks = produce<Deferred<ByteArray>>(capacity = readAheadBytes / BLOCK - 1) {
            var position = start
            while (position <= end) {
                val offset = position
                val length = minOf(BLOCK.toLong(), end - offset + 1).toInt()
                send(async(Dispatchers.IO) { readBlock(offset, length) })
                position += length
            }
        }
        for (block in blocks) {
            val bytes = block.await()
            sink(bytes, bytes.size)
        }
    }

    private suspend fun readBlock(offset: Long, length: Int): ByteArray {
        val connection = idle.receive()
        try {
            val deadline = System.nanoTime() + RETRY_NANOS
            val buffer = ByteArray(length)
            while (true) {
                currentCoroutineContext().ensureActive()
                try {
                    connection.readFully(offset, buffer)
                    bytesRead.addAndGet(length.toLong())
                    return buffer
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // jcifs can also throw unchecked exceptions when a connection breaks.
                    AppLog.error("SMB read failed at $offset on connection ${connection.index}. Open it again.", e)
                    connection.close()
                    if (System.nanoTime() > deadline) throw IOException("SMB read failed for 30 s", e)
                    delay(1000)
                }
            }
        } finally {
            idle.trySend(connection)
        }
    }

    override fun close() = all.forEach { it.close() }

    /** One jcifs context has its own transport pool. Thus each context has its own TCP connection. */
    private inner class Connection(val index: Int) {
        private var context: CIFSContext? = null
        private var file: SmbRandomAccessFile? = null

        @Synchronized
        fun length(): Long = opened().length()

        @Synchronized
        fun readFully(offset: Long, buffer: ByteArray) {
            val input = opened()
            input.seek(offset)
            var done = 0
            while (done < buffer.size) {
                val count = input.read(buffer, done, buffer.size - done)
                if (count <= 0) throw EOFException("End of file at ${offset + done}")
                done += count
            }
        }

        private fun opened(): SmbRandomAccessFile = file ?: run {
            val base = context ?: BaseContext(PropertyConfiguration(smb1Properties())).also { context = it }
            val login = if (user.isEmpty()) base.withGuestCrendentials()
            else base.withCredentials(NtlmPasswordAuthenticator(null, user, password))
            val share = SmbConstants.FILE_SHARE_READ or SmbConstants.FILE_SHARE_WRITE or SmbConstants.FILE_SHARE_DELETE
            SmbFile(url, login).openRandomAccess("r", share).also { file = it }
        }

        @Synchronized
        fun close() {
            try {
                file?.close()
            } catch (e: Exception) {
                AppLog.error("SMB file close failed on connection $index", e)
            }
            try {
                context?.close()
            } catch (e: Exception) {
                AppLog.error("SMB connection close failed on connection $index", e)
            }
            file = null
            context = null
        }
    }

    companion object {
        const val BLOCK = 512 * 1024
        private const val RETRY_NANOS = 30_000_000_000L

        private fun smb1Properties() = Properties().apply {
            setProperty("jcifs.smb.client.minVersion", "SMB1")
            setProperty("jcifs.smb.client.maxVersion", "SMB1")
            setProperty("jcifs.resolveOrder", "DNS")
            setProperty("jcifs.smb.client.connTimeout", "10000")
            setProperty("jcifs.smb.client.responseTimeout", "10000")
            setProperty("jcifs.smb.client.soTimeout", "35000")
        }
    }
}
