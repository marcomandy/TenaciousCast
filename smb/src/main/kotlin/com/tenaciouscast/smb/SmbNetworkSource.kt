package com.tenaciouscast.smb

import com.tenaciouscast.core.AppFiles
import com.tenaciouscast.core.Capabilities
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.NetworkSource
import com.tenaciouscast.core.RandomAccessReader
import com.tenaciouscast.core.RemoteEntry
import com.tenaciouscast.core.RemotePath
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.SourceHealth
import jcifs.CIFSContext
import jcifs.SmbConstants
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Properties

/** A share on an SMB1 drive. */
class SmbNetworkSource(private val config: SmbConfig, private val log: Log) : NetworkSource {
    override val id get() = config.id
    override val capabilities = Capabilities(canWrite = true, canReplaceOnRename = false)

    /** Lists, status requests and writes use one connection. */
    private val shared = SmbConnection(config, log)
    private val mutex = Mutex()

    override suspend fun check(): SourceHealth = try {
        request { it.file("").run { if (!exists()) throw SourceException.NotFound("The share does not exist") } }
        SourceHealth.Healthy
    } catch (e: SourceException) {
        SourceHealth.Failed(e)
    }

    override suspend fun list(path: String): List<RemoteEntry> {
        RemotePath.requireValid(path)
        return request { connection ->
            val entries = connection.file(path, folder = true).listFiles().map { it.entry(path) }
            // jcifs gives an empty list for a folder that does not exist.
            if (entries.isEmpty() && !connection.file(path).exists()) {
                throw SourceException.NotFound("The folder does not exist")
            }
            entries
        }
    }

    private fun SmbFile.entry(folder: String): RemoteEntry {
        val name = name.removeSuffix("/")
        val directory = isDirectory
        return RemoteEntry(
            name, RemotePath.join(folder, name), directory, if (directory) 0 else length(), lastModified(),
        )
    }

    override suspend fun stat(path: String): RemoteEntry {
        RemotePath.requireValid(path)
        return request { connection ->
            val file = connection.file(path)
            if (!file.exists()) throw SourceException.NotFound("The file does not exist")
            val directory = file.isDirectory
            RemoteEntry(
                RemotePath.name(path), path, directory, if (directory) 0 else file.length(), file.lastModified(),
            )
        }
    }

    override suspend fun open(path: String): RandomAccessReader {
        RemotePath.requireValid(path)
        val reader = SmbReader(SmbConnection(config, log), path)
        try {
            withContext(Dispatchers.IO) { convertErrors { reader.open() } }
        } catch (e: Exception) {
            reader.close()
            throw e
        }
        return reader
    }

    override suspend fun writeSmallFile(path: String, bytes: ByteArray) {
        AppFiles.requirePermitted(path)
        request(writes = true) { connection ->
            val main = connection.file(path)
            val temporary = connection.file("$path.tmp")
            // Only the temporary file exists after an interrupted write. Do not lose this copy.
            if (!main.exists() && temporary.exists()) temporary.renameTo(main)
            connection.file("$path.tmp").openOutputStream(false).use { it.write(bytes) }
            // SMB1 does not replace a file reliably when it renames.
            connection.file(path).run { if (exists()) delete() }
            connection.file("$path.tmp").renameTo(connection.file(path))
        }
    }

    override suspend fun close() = withContext(NonCancellable + Dispatchers.IO) { mutex.withLock { shared.close() } }

    private suspend fun <T> request(writes: Boolean = false, block: (SmbConnection) -> T): T =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    convertErrors(writes) { block(shared) }
                } catch (e: SourceException) {
                    if (e.isTemporary) shared.close()
                    throw e
                }
            }
        }
}

/** The caller must use `Dispatchers.IO`. */
internal inline fun <T> convertErrors(writes: Boolean = false, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    throw SmbErrors.convert(e, writes)
}

private class SmbReader(private val connection: SmbConnection, private val path: String) : RandomAccessReader {
    private var file: SmbRandomAccessFile? = null

    override var size = 0L
        private set

    fun open() {
        val share = SmbConstants.FILE_SHARE_READ or SmbConstants.FILE_SHARE_WRITE
        // jcifs makes an empty file when "r" opens a file that does not exist. An input stream does not do this.
        // While the stream is open, nobody can delete the file. Thus the second open always finds it.
        connection.file(path).openInputStream(share).use {
            val opened = connection.file(path).openRandomAccess("r", share or SmbConstants.FILE_SHARE_DELETE)
            file = opened
            size = opened.length()
        }
    }

    override suspend fun readAt(offset: Long, buffer: ByteArray): Int = withContext(Dispatchers.IO) {
        val input = file ?: throw SourceException.Other("The reader is closed")
        convertErrors {
            input.seek(offset)
            var done = 0
            while (done < buffer.size && offset + done < size) {
                val count = input.read(buffer, done, buffer.size - done)
                if (count <= 0) break
                done += count
            }
            done
        }
    }

    override suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        connection.closeQuietly("file") { file?.close() }
        file = null
        connection.close()
    }
}

/** One jcifs context has its own transport pool. Thus each instance has its own TCP connection. */
internal class SmbConnection(private val config: SmbConfig, private val log: Log) {
    private var base: CIFSContext? = null
    private var root: SmbFile? = null

    fun file(path: String, folder: Boolean = false): SmbFile {
        val root = root ?: connect().also { root = it }
        if (path.isEmpty()) return root
        return SmbFile(root, if (folder) "$path/" else path)
    }

    private fun connect(): SmbFile {
        if (config.share.isEmpty() || config.share.any { it in "/\\" }) {
            throw SourceException.NotFound("The share name is not valid")
        }
        return login("${config.share}/")
    }

    /** The parent of all shares. */
    fun server(): SmbFile = login("")

    private fun login(path: String): SmbFile {
        val address = PrivateAddress.resolve(config.host).hostAddress.substringBefore('%')
        val host = if (':' in address) "[$address]" else address
        val context = BaseContext(PropertyConfiguration(PROPERTIES)).also { base = it }
        val login = if (config.user.isEmpty()) context.withGuestCrendentials()
        else context.withCredentials(NtlmPasswordAuthenticator(null, config.user, config.password))
        return SmbFile("smb://$host:${config.port}/$path", login)
    }

    fun close() {
        root = null
        val old = base
        base = null
        closeQuietly("connection") { old?.close() }
    }

    /** A broken connection cannot close normally. This does not stop the caller. */
    fun closeQuietly(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            log.error("SMB $what close failed", SmbErrors.convert(e))
        }
    }

    private companion object {
        val PROPERTIES = Properties().apply {
            setProperty("jcifs.smb.client.minVersion", "SMB1")
            setProperty("jcifs.smb.client.maxVersion", "SMB1")
            setProperty("jcifs.resolveOrder", "DNS")
            setProperty("jcifs.smb.client.dfs.disabled", "true")
            // A guest session cannot sign. With the default value, jcifs cannot list the shares for a guest.
            setProperty("jcifs.smb.client.ipcSigningEnforced", "false")
            setProperty("jcifs.smb.client.connTimeout", "10000")
            setProperty("jcifs.smb.client.responseTimeout", "10000")
            setProperty("jcifs.smb.client.soTimeout", "35000")
            // A list keeps the attributes of each file. The default of 5 s is too short for a large folder.
            setProperty("jcifs.smb.client.attrExpirationPeriod", "60000")
        }
    }
}
