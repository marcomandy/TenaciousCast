package com.tenaciouscast.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration

/** [fileModifiedAtMs] is the time of the drive file that the app read last. */
data class StoredProgress(
    val driveId: String,
    val path: String,
    val progress: Progress,
    /** The drive does not have this value yet. */
    val isPending: Boolean,
    val fileModifiedAtMs: Long? = null,
)

/** The phone database. */
interface ProgressStore {
    fun all(): Flow<List<StoredProgress>>
    suspend fun find(driveId: String, path: String): StoredProgress?
    suspend fun pending(): List<StoredProgress>
    suspend fun save(items: List<StoredProgress>)
}

/** Access to the drives. [canWrite] is false until the user permits the app to write on the drive. */
interface DriveAccess {
    suspend fun source(driveId: String): NetworkSource
    suspend fun canWrite(driveId: String): Boolean
}

/** One video for "mark as watched". */
data class VideoSize(val path: String, val sizeBytes: Long)

/**
 * Keeps the positions. Each change goes to the phone first, then to the drive.
 * A drive that does not respond never stops playback.
 */
class ProgressRepository(
    private val scope: CoroutineScope,
    private val store: ProgressStore,
    private val drives: DriveAccess,
    private val device: String,
    private val clock: () -> Long,
    private val log: Log,
) {
    private val storeMutex = Mutex()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val requested = MutableStateFlow(0)
    private val done = MutableStateFlow(0)

    /** These drives refused a write. The app tries again after a process start, or when the user permits writes. */
    private val refused = ConcurrentHashMap.newKeySet<String>()

    init {
        scope.launch {
            for (request in signal) {
                do {
                    val number = requested.value
                    val isComplete = writePending()
                    done.value = number
                    if (!isComplete) withTimeoutOrNull(RETRY_MS) { signal.receive() }
                } while (!isComplete)
            }
        }
    }

    val all: Flow<List<StoredProgress>> get() = store.all()

    /** Reads the file on the drive first, because a different phone can have a newer position. */
    suspend fun resumeMs(video: VideoRef): Long {
        // A blocked read does not stop at once. Thus it must not be a child of this function.
        val read = scope.async {
            try {
                read(drives.source(video.driveId), video.driveId, video.path)
            } catch (e: SourceException) {
                if (e !is SourceException.NotFound) log.error("The progress file is not available", e)
            }
        }
        withTimeoutOrNull(READ_LIMIT_MS) { read.await() } ?: log.info("The drive did not send the progress file in time")
        return store.find(video.driveId, video.path)?.progress?.resumeMs ?: 0
    }

    /** Reads one progress file. The newest value wins. Throws only [SourceException]. */
    suspend fun read(source: NetworkSource, driveId: String, videoPath: String, modifiedAtMs: Long? = null) {
        val remote = readFile(source, videoPath)
        storeMutex.withLock {
            val local = store.find(driveId, videoPath)
            if (remote != null && (local == null || remote.updatedAtMs > local.progress.updatedAtMs)) {
                store.save(listOf(StoredProgress(driveId, videoPath, remote, false, modifiedAtMs)))
            } else if (local != null && modifiedAtMs != null) {
                store.save(listOf(local.copy(fileModifiedAtMs = modifiedAtMs)))
            }
        }
    }

    /** Saves the position of the video that plays. */
    suspend fun record(video: VideoRef, positionMs: Long, durationMs: Long?, isFinished: Boolean, sizeBytes: Long) {
        val watched = isFinished || Progress.isComplete(positionMs, durationMs)
        save(video.driveId, listOf(VideoSize(video.path, sizeBytes))) { _, old ->
            Progress(if (isFinished) 0 else positionMs, durationMs ?: old?.durationMs, watched, 0, 0)
        }
    }

    /** The position becomes 0. */
    suspend fun mark(driveId: String, videos: List<VideoSize>, watched: Boolean) {
        log.info("Mark: videos=${videos.size} watched=$watched")
        save(driveId, videos) { _, old -> Progress(0, old?.durationMs, watched, 0, 0) }
    }

    /** "Undo": gives the previous values back. A video with no previous value becomes "not started". */
    suspend fun restore(driveId: String, videos: List<VideoSize>, previous: Map<String, Progress>) {
        save(driveId, videos) { path, _ -> previous[path] ?: Progress(0, null, false, 0, 0) }
    }

    private suspend fun save(driveId: String, videos: List<VideoSize>, change: (path: String, old: Progress?) -> Progress) {
        storeMutex.withLock {
            store.save(
                videos.map { video ->
                    val old = store.find(driveId, video.path)
                    // The new value must win, also if the clock of a different phone is fast.
                    val time = maxOf(clock(), (old?.progress?.updatedAtMs ?: 0) + 1)
                    val size = video.sizeBytes.takeIf { it > 0 } ?: old?.progress?.sizeBytes ?: 0
                    val next = change(video.path, old?.progress).copy(updatedAtMs = time, sizeBytes = size)
                    StoredProgress(driveId, video.path, next, true, old?.fileModifiedAtMs)
                },
            )
        }
        sync()
    }

    /** Writes the values that the drives do not have yet. Returns immediately. */
    fun sync() {
        requested.update { it + 1 }
        signal.trySend(Unit)
    }

    /** The user permitted writes, or changed the drive. */
    fun tryAgain(driveId: String) {
        refused -= driveId
        sync()
    }

    /** Waits until the app tried to write all values. */
    suspend fun flush() {
        val number = requested.value
        done.first { it >= number }
    }

    /** Returns false if a new try is necessary. */
    private suspend fun writePending(): Boolean = coroutineScope {
        store.pending().groupBy { it.driveId }.map { (driveId, items) -> async { writeDrive(driveId, items) } }.awaitAll().all { it }
    }

    private suspend fun writeDrive(driveId: String, items: List<StoredProgress>): Boolean {
        val isReachable = AtomicBoolean(true)
        try {
            if (driveId in refused || !drives.canWrite(driveId)) return true
            val source = drives.source(driveId)
            val permits = Semaphore(PARALLEL_WRITES)
            coroutineScope {
                items.forEach { item ->
                    launch { permits.withPermit { if (isReachable.get() && driveId !in refused) write(source, item, isReachable) } }
                }
            }
        } catch (e: SourceException) {
            log.error("The drive is not available for the progress files", e)
            return !e.isTemporary
        }
        return isReachable.get()
    }

    private suspend fun write(source: NetworkSource, item: StoredProgress, isReachable: AtomicBoolean) {
        try {
            val remote = try {
                readFile(source, item.path)
            } catch (e: SourceException.NotFound) {
                null
            }
            val isNewer = remote != null && remote.updatedAtMs > item.progress.updatedAtMs
            if (!isNewer) {
                val bytes = ProgressFile.encode(RemotePath.name(item.path), item.progress, device)
                request { source.writeSmallFile(filePath(item.path), bytes) }
            }
            written(item, remote.takeIf { isNewer })
        } catch (e: SourceException.Unreachable) {
            log.error("A progress file waits for the drive", e)
            isReachable.set(false)
        } catch (e: SourceException.NotFound) {
            log.error("The folder of a progress file does not exist", e)
            written(item, null)
        } catch (e: SourceException) {
            log.error("The drive refused a progress file. The phone keeps the position", e)
            refused += item.driveId
        }
    }

    /** The user can change the value during the write. Then the value must go out again. */
    private suspend fun written(item: StoredProgress, newer: Progress?) = storeMutex.withLock {
        val current = store.find(item.driveId, item.path)
        if (current?.progress == item.progress) {
            store.save(listOf(current.copy(progress = newer ?: item.progress, isPending = false)))
        }
    }

    private suspend fun readFile(source: NetworkSource, videoPath: String) =
        ProgressFile.decode(request { source.readSmallFile(filePath(videoPath)) }, log)

    /** The drive can close an idle connection. Thus one immediate new try is necessary. */
    private suspend fun <T> request(block: suspend () -> T): T =
        Retry(limit = Duration.ZERO).run({ if (it.isTemporary) log.error("A progress request failed", it) }, block)

    private fun filePath(videoPath: String) =
        RemotePath.join(RemotePath.parent(videoPath), AppFiles.progress(RemotePath.name(videoPath)))

    private companion object {
        const val READ_LIMIT_MS = 5_000L
        const val RETRY_MS = 60_000L
        const val PARALLEL_WRITES = 4
    }
}
