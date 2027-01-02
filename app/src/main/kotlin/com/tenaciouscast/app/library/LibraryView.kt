package com.tenaciouscast.app.library

import com.tenaciouscast.core.FolderKind
import com.tenaciouscast.core.LibraryFile
import com.tenaciouscast.core.LibraryItem
import com.tenaciouscast.core.LibraryRepository
import com.tenaciouscast.core.LibraryRoot
import com.tenaciouscast.core.NaturalOrder
import com.tenaciouscast.core.Progress
import com.tenaciouscast.core.ProgressRepository
import com.tenaciouscast.core.RootKey
import com.tenaciouscast.core.RootKind
import com.tenaciouscast.core.VideoRef
import com.tenaciouscast.core.VideoSize
import com.tenaciouscast.core.WatchStatus
import com.tenaciouscast.core.WatchSummary
import com.tenaciouscast.core.nextVideo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One series, movie or collection with its watch status. */
data class LibraryEntry(
    val root: LibraryRoot,
    val item: LibraryItem,
    val summary: WatchSummary,
    val next: LibraryFile?,
    private val progress: Map<String, Progress>,
) {
    val id get() = "${root.key.driveId}/${root.fullPath(item.path)}"

    fun progress(file: LibraryFile) = file.progress { progress[root.fullPath(it)] }
    fun summary(videos: List<LibraryFile>) = WatchSummary.of(videos) { progress[root.fullPath(it)] }
    fun next(videos: List<LibraryFile>) = nextVideo(videos) { progress[root.fullPath(it)] }
    fun video(file: LibraryFile) = VideoRef(root.key.driveId, root.fullPath(file.path))
}

/** "Undo" is available for some seconds. */
data class MarkAction(val count: Int, val watched: Boolean, val undo: () -> Unit)

/** The data of the library screens. */
class LibraryView(
    private val scope: CoroutineScope,
    val library: LibraryRepository,
    private val progress: ProgressRepository,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /** Null until the app reads the database. */
    val entries: StateFlow<List<LibraryEntry>?> = combine(library.roots, progress.all) { roots, saved ->
        val byDrive = saved.groupBy { it.driveId }.mapValues { (_, items) -> items.associate { it.path to it.progress } }
        roots?.flatMap { root ->
            val values = byDrive[root.key.driveId].orEmpty()
            val find = { path: String -> values[root.fullPath(path)] }
            root.library.items.map { LibraryEntry(root, it, WatchSummary.of(it.videos, find), nextVideo(it.videos, find), values) }
        }
    }.flowOn(dispatcher).stateIn(scope, SharingStarted.Eagerly, null)

    val lastMark = MutableStateFlow<MarkAction?>(null)
    private var undoLimit: Job? = null

    /** All versions of an episode have the status of the newest file. Thus one file for each episode is sufficient. */
    fun mark(entry: LibraryEntry, files: List<LibraryFile>, watched: Boolean) {
        val drive = entry.root.key.driveId
        val videos = files.map { VideoSize(entry.root.fullPath(it.path), it.sizeBytes) }
        val previous = files.mapNotNull { file -> entry.progress(file)?.let { entry.root.fullPath(file.path) to it } }.toMap()
        scope.launch { progress.mark(drive, videos, watched) }
        lastMark.value = MarkAction(videos.size, watched) {
            lastMark.value = null
            scope.launch { progress.restore(drive, videos, previous) }
        }
        undoLimit?.cancel()
        undoLimit = scope.launch {
            delay(UNDO_MS)
            lastMark.value = null
        }
    }

    fun refresh(kind: RootKind) =
        library.roots.value.orEmpty().filter { it.stored.kind == kind }.forEach { library.refresh(it.key) }

    fun correct(key: RootKey, folder: String, kind: FolderKind, season: Int?) {
        scope.launch { library.correct(key, folder, kind, season) }
    }

    fun addRoot(key: RootKey, kind: RootKind) {
        scope.launch { library.addRoot(key, kind) }
    }

    fun removeRoot(key: RootKey) {
        scope.launch { library.removeRoot(key) }
    }

    fun isRoot(key: RootKey) = library.roots.value.orEmpty().any { it.key == key }

    companion object {
        const val UNDO_MS = 10_000L

        fun continueWatching(entries: List<LibraryEntry>) =
            entries.filter { it.summary.status == WatchStatus.IN_PROGRESS }.sortedByDescending { it.summary.lastWatchedMs }

        /** Null [status] means "All". */
        fun filter(entries: List<LibraryEntry>, kind: RootKind, status: WatchStatus?, category: String?): List<LibraryEntry> {
            val result = entries.filter {
                it.root.stored.kind == kind && (status == null || it.summary.status == status) && (category == null || it.item.category == category)
            }
            return if (status == WatchStatus.IN_PROGRESS) continueWatching(result)
            else result.sortedWith { a, b -> NaturalOrder.compare(a.item.title, b.item.title) }
        }
    }
}
