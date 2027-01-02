package com.tenaciouscast.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A folder that the user selected. An empty [path] is the full share. */
data class RootKey(val driveId: String, val path: String)

data class StoredRoot(val key: RootKey, val kind: RootKind, val index: LibraryIndex)

/** The phone database. */
interface LibraryStore {
    fun roots(): Flow<List<StoredRoot>>
    suspend fun save(root: StoredRoot)
    suspend fun remove(key: RootKey)
}

data class LibraryRoot(val stored: StoredRoot, val library: Library, val scan: ScanState?) {
    val key get() = stored.key

    /** The path on the share. */
    fun fullPath(path: String) = listOf(key.path, path).filter { it.isNotEmpty() }.joinToString("/")
}

/** A scan that operates, or the error of the last scan. */
data class ScanState(val videos: Int = 0, val error: SourceException? = null) {
    val isActive get() = error == null
}

/** The movies and series of all roots. Scans only when the user asks for it. */
class LibraryRepository(
    private val scope: CoroutineScope,
    private val store: LibraryStore,
    private val drives: DriveAccess,
    private val progress: ProgressRepository,
    private val progressStore: ProgressStore,
    private val device: String,
    private val clock: () -> Long,
    private val log: Log,
    isPlaying: () -> Boolean,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val scanner = LibraryScanner(log, isPlaying)
    private val scans = MutableStateFlow(emptyMap<RootKey, ScanState>())

    /** The first scan shows its results before its end. */
    private val partial = MutableStateFlow(emptyMap<RootKey, LibraryIndex>())
    private val jobs = mutableMapOf<RootKey, Job>()
    private val mutex = Mutex()
    private var classified = emptyMap<RootKey, Pair<StoredRoot, Library>>()

    /** Null until the app reads the database. */
    val roots: StateFlow<List<LibraryRoot>?> = combine(store.roots(), scans, partial) { roots, scans, partial ->
        val next = roots.associate { root ->
            val shown = partial[root.key]?.let { root.copy(index = it) } ?: root
            val old = classified[root.key]?.takeIf { it.first == shown }
            root.key to (old ?: (shown to classify(shown)))
        }
        classified = next
        next.map { (key, value) -> LibraryRoot(value.first, value.second, scans[key]) }
    }.flowOn(dispatcher).stateIn(scope, SharingStarted.Eagerly, null)

    private fun classify(root: StoredRoot) =
        LibraryClassifier.classify(root.kind, RemotePath.name(root.key.path), root.index.files, root.index.corrections)

    /** Uses the index on the drive immediately, then makes a full scan. */
    suspend fun addRoot(key: RootKey, kind: RootKind) {
        mutex.withLock {
            val old = stored(key)
            store.save(StoredRoot(key, kind, old?.index ?: LibraryIndex()))
        }
        refresh(key)
    }

    /** Removes the root from the phone. The files on the drive do not change. */
    suspend fun removeRoot(key: RootKey) {
        jobs.remove(key)?.cancel()
        store.remove(key)
        scans.update { it - key }
        partial.update { it - key }
    }

    /** Scans the full root, or only [folder]. Returns immediately. Has no effect during a scan of the same root. */
    fun refresh(key: RootKey, folder: String = "") {
        if (jobs[key]?.isActive == true) return
        scans.update { it + (key to ScanState()) }
        jobs[key] = scope.launch {
            try {
                scan(key, folder)
                scans.update { it - key }
            } catch (e: SourceException) {
                log.error("The library scan failed", e)
                scans.update { it + (key to ScanState(error = e)) }
            } finally {
                partial.update { it - key }
            }
        }
    }

    private suspend fun scan(key: RootKey, folder: String) {
        val begin = clock()
        val source = drives.source(key.driveId)
        val known = stored(key)?.index ?: return
        val remote = readIndex(source, key)
        val isFirst = known.files.isEmpty()
        if (isFirst && remote != null) save(key) { it.copy(files = remote.files, updatedAtMs = remote.updatedAtMs) }
        if (remote != null) save(key) { it.merge(remote) }
        val showsPartial = isFirst && remote == null
        var progressFiles = 0
        val files = scanner.scan(
            source, key.path, folder,
            onFolder = { found ->
                scans.update { it + (key to ScanState(found.size)) }
                if (showsPartial) partial.update { it + (key to LibraryIndex(found)) }
            },
            onProgressFile = { video, file ->
                val saved = progressStore.find(key.driveId, video)
                if (saved?.fileModifiedAtMs != file.modifiedAtMs) {
                    try {
                        progress.read(source, key.driveId, video, file.modifiedAtMs)
                        progressFiles++
                    } catch (e: SourceException) {
                        if (e.isTemporary) throw e
                        log.error("The scan ignored a progress file", e)
                    }
                }
            },
        )
        save(key) { it.withFiles(folder, files, clock()) }
        log.info("Library scan: videos=${files.size} progressFiles=$progressFiles time=${clock() - begin} ms")
        writeIndex(key)
    }

    /** Changes the classification of a folder. [FolderKind.AUTO] removes the correction. */
    suspend fun correct(key: RootKey, folder: String, kind: FolderKind, season: Int? = null) {
        log.info("Correction: $kind")
        save(key) { index ->
            val time = maxOf(clock(), (index.corrections[folder]?.updatedAtMs ?: 0) + 1)
            index.copy(corrections = index.corrections + (folder to Correction(kind, season, time)))
        }
        scope.launch { writeIndex(key) }
    }

    /** The analysis of a file, also from a different phone. */
    suspend fun info(video: VideoRef, entry: RemoteEntry): MediaInfo? = rootsOf(video).firstNotNullOfOrNull { (root, path) ->
        val file = LibraryFile(path, entry.sizeBytes, entry.modifiedAtMs)
        root.index.files.firstOrNull { it.isSameContent(file) }?.info
    }

    /** Has no effect outside the library. [writeChanges] copies the result to the drive. */
    suspend fun saveInfo(video: VideoRef, entry: RemoteEntry, info: MediaInfo) = rootsOf(video).forEach { (root, path) ->
        save(root.key) { it.withInfo(LibraryFile(path, entry.sizeBytes, entry.modifiedAtMs, info = info)) }
        changed += root.key
    }

    /** Writes the new analysis results. Call this after playback, because an index can be large. */
    fun writeChanges() {
        val keys = changed.toList()
        changed.clear()
        scope.launch { keys.forEach { writeIndex(it) } }
    }

    private val changed = mutableSetOf<RootKey>()

    private suspend fun rootsOf(video: VideoRef) = store.roots().first().mapNotNull { root ->
        val prefix = if (root.key.path.isEmpty()) "" else "${root.key.path}/"
        if (root.key.driveId != video.driveId || !video.path.startsWith(prefix)) null else root to video.path.removePrefix(prefix)
    }

    private suspend fun stored(key: RootKey) = store.roots().first().firstOrNull { it.key == key }

    private suspend fun save(key: RootKey, change: (LibraryIndex) -> LibraryIndex) = mutex.withLock {
        val root = stored(key) ?: return@withLock
        val next = change(root.index)
        if (next != root.index) store.save(root.copy(index = next))
    }

    private suspend fun readIndex(source: NetworkSource, key: RootKey): LibraryIndex? = try {
        val bytes = source.readSmallFile(RemotePath.join(key.path, AppFiles.LIBRARY))
        withContext(dispatcher) { LibraryIndex.decode(bytes, log) }
    } catch (e: SourceException.NotFound) {
        null
    }

    private val writeMutex = Mutex()

    init {
        // Android can stop the app during the first scan. Then the library has no content.
        scope.launch { store.roots().first().filter { it.index.updatedAtMs == 0L }.forEach { refresh(it.key) } }
    }

    /** The index on the drive is a copy. Thus an error does not change the library on the phone. */
    private suspend fun writeIndex(key: RootKey) = writeMutex.withLock {
        try {
            if (!drives.canWrite(key.driveId)) return@withLock
            val source = drives.source(key.driveId)
            readIndex(source, key)?.let { remote -> save(key) { it.merge(remote) } }
            val index = stored(key)?.index ?: return@withLock
            // The first scan is not complete. An empty index has no use for a different phone.
            if (index.updatedAtMs == 0L && index.corrections.isEmpty()) return@withLock
            val bytes = withContext(dispatcher) { index.encode(RemotePath.name(key.path), device) }
            source.writeSmallFile(RemotePath.join(key.path, AppFiles.LIBRARY), bytes)
        } catch (e: SourceException) {
            log.error("The library index is not on the drive", e)
        }
    }

    /** The user permitted writes on this drive. */
    fun writeIndexes(driveId: String) {
        scope.launch { store.roots().first().filter { it.key.driveId == driveId }.forEach { writeIndex(it.key) } }
    }

    /** The videos from [video] to the end of its series or collection. Null if the library does not contain it. */
    fun queue(video: VideoRef): List<VideoRef>? {
        for (root in roots.value.orEmpty().filter { it.key.driveId == video.driveId }) {
            val prefix = if (root.key.path.isEmpty()) "" else "${root.key.path}/"
            if (!video.path.startsWith(prefix)) continue
            val queue = root.library.queueFrom(video.path.removePrefix(prefix)) ?: continue
            return queue.map { VideoRef(video.driveId, root.fullPath(it.file.path), it.label) }
        }
        return null
    }

    /** The videos of the folder from [video], for a video that is not in the library. */
    suspend fun folderQueue(video: VideoRef): List<VideoRef> {
        val names = drives.source(video.driveId).list(RemotePath.parent(video.path))
            .filter { !it.isDirectory && (VideoFiles.isPlayable(it.name, it.sizeBytes) || it.path == video.path) }
        return folderOrder(names.map { it.path }).dropWhile { it != video.path }.map { VideoRef(video.driveId, it) }
    }

    companion object {
        /** Season and episode if each name has them. If not, natural order. */
        fun folderOrder(paths: List<String>): List<String> {
            val numbers = paths.associateWith { path ->
                MediaNames.explicitEpisode(RemotePath.name(path))?.takeIf { it.season != null }
            }
            val sorted = paths.sortedWith(NaturalOrder)
            if (numbers.values.any { it == null }) return sorted
            return sorted.sortedWith(compareBy({ numbers[it]!!.season }, { numbers[it]!!.first }))
        }
    }
}
