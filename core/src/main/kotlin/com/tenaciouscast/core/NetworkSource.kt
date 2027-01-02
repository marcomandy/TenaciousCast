package com.tenaciouscast.core

data class Capabilities(val canWrite: Boolean, val canReplaceOnRename: Boolean)

data class RemoteEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val modifiedAtMs: Long,
)

sealed interface SourceHealth {
    data object Healthy : SourceHealth
    data class Failed(val error: SourceException) : SourceHealth
}

/**
 * A network drive. Paths are relative to the share and use `/`. An empty path is the root of the share.
 * All functions throw only [SourceException], and they do their I/O on `Dispatchers.IO`.
 */
interface NetworkSource {
    /** Stable: this is a part of the cache and progress keys. */
    val id: String
    val capabilities: Capabilities

    suspend fun check(): SourceHealth
    suspend fun list(path: String): List<RemoteEntry>
    suspend fun stat(path: String): RemoteEntry

    /** Each reader has its own connection. */
    suspend fun open(path: String): RandomAccessReader

    /**
     * Reads a file that [writeSmallFile] wrote. Uses the temporary file if a write stopped before its end.
     * Accepts only the paths that [AppFiles] permits.
     */
    suspend fun readSmallFile(path: String): ByteArray

    /** Accepts only the paths that [AppFiles] permits. Do not write the same file two times in parallel. */
    suspend fun writeSmallFile(path: String, bytes: ByteArray)

    suspend fun close()
}

/** Use a reader from one coroutine at a time. */
interface RandomAccessReader {
    val size: Long

    /** Fills [buffer] from [offset]. Returns a smaller count only at the end of the file. */
    suspend fun readAt(offset: Long, buffer: ByteArray): Int

    suspend fun close()
}
