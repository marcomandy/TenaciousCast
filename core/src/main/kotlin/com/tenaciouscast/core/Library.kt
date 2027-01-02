package com.tenaciouscast.core

enum class RootKind { SERIES, MOVIES }

/** AUTO removes a correction. */
enum class FolderKind { AUTO, SERIES, SEASON, MOVIE, COLLECTION, CATEGORY, IGNORE }

/** All paths in this file are relative to the root folder. */
data class LibraryFile(
    val path: String,
    val sizeBytes: Long,
    val modifiedAtMs: Long,
    /** Different versions of the same episode. The queue plays only one version. */
    val copies: List<LibraryFile> = emptyList(),
    /** Null until the app analyzed the file. */
    val info: MediaInfo? = null,
) {
    fun isSameContent(other: LibraryFile) = path == other.path && sizeBytes == other.sizeBytes && modifiedAtMs == other.modifiedAtMs

    val versions get() = listOf(this) + copies

    /** All versions have the same status. The newest value is valid. */
    fun progress(of: (path: String) -> Progress?) = versions.mapNotNull { of(it.path) }.maxByOrNull { it.updatedAtMs }
}

/** The user changed the classification of a folder. */
data class Correction(val kind: FolderKind, val season: Int? = null, val updatedAtMs: Long = 0)

/** An item that the library shows: a series or a movie, or a group of movies. */
sealed interface LibraryItem {
    /** The folder of the item, or its file. This is the identifier. */
    val path: String
    val title: String
    val year: Int?
    val category: String?

    /** The videos that count for the status, in the order of playback. */
    val videos: List<LibraryFile>
}

/** [nameSeason] can be different from the season of the folder. */
data class Episode(
    val file: LibraryFile,
    val nameSeason: Int,
    val number: Int,
    val lastNumber: Int,
    val title: String?,
    val isUncertain: Boolean,
) {
    val code get() = "S%02dE%02d".format(nameSeason, number) + if (lastNumber > number) "-E%02d".format(lastNumber) else ""
}

data class Season(val number: Int, val episodes: List<Episode>, val folder: String?, val isUncertain: Boolean)

data class Series(
    override val path: String,
    override val title: String,
    override val year: Int?,
    override val category: String?,
    val seasons: List<Season>,
) : LibraryItem {
    /** Special episodes do not count, unless there are no other episodes. */
    val episodes = (seasons.filter { it.number > 0 }.ifEmpty { seasons }).flatMap { it.episodes }
    override val videos = episodes.map { it.file }
    val isUncertain get() = seasons.any { season -> season.isUncertain || season.episodes.any { it.isUncertain } }
}

data class Movie(
    override val path: String,
    override val title: String,
    override val year: Int?,
    override val category: String?,
    /** More than one file for a movie in parts. */
    override val videos: List<LibraryFile>,
) : LibraryItem

data class MovieCollection(
    override val path: String,
    override val title: String,
    override val year: Int?,
    override val category: String?,
    val items: List<LibraryItem>,
) : LibraryItem {
    override val videos = items.flatMap { it.videos }
}

data class QueuedVideo(val file: LibraryFile, val label: String)

data class Library(val items: List<LibraryItem>) {
    val categories = items.mapNotNull { it.category }.distinct().sortedWith(NaturalOrder)

    /** The video and all videos after it, or null if the library does not contain it. */
    fun queueFrom(path: String): List<QueuedVideo>? {
        for (item in items) {
            val list = when (item) {
                is Series -> {
                    val isSpecial = item.seasons.any { season -> season.number == 0 && season.episodes.any { episode -> episode.file.versions.any { it.path == path } } }
                    val episodes = if (isSpecial) item.seasons.first { it.number == 0 }.episodes else item.episodes
                    episodes.map { QueuedVideo(it.file, item.label(it)) }
                }
                is Movie -> item.queue()
                is MovieCollection -> item.movies().flatMap { it.queue() }
            }
            val index = list.indexOfFirst { video -> video.file.versions.any { it.path == path } }
            if (index < 0) continue
            // The user can select a different version of the first video.
            val first = list[index].run { copy(file = file.versions.first { it.path == path }) }
            return listOf(first) + list.drop(index + 1)
        }
        return null
    }

    private fun Series.label(episode: Episode) = listOfNotNull(title, episode.code, episode.title).joinToString(" · ")

    private fun Movie.queue() = videos.mapIndexed { index, file ->
        QueuedVideo(file, if (videos.size == 1) title else "$title (${index + 1}/${videos.size})")
    }

    private fun MovieCollection.movies(): List<Movie> = items.flatMap {
        when (it) {
            is Movie -> listOf(it)
            is MovieCollection -> it.movies()
            is Series -> emptyList()
        }
    }
}

/** The status of some videos. The app calculates it each time and never saves it. */
data class WatchSummary(val watched: Int, val started: Int, val total: Int, val lastWatchedMs: Long) {
    val status
        get() = when {
            total > 0 && watched == total -> WatchStatus.WATCHED
            watched + started > 0 -> WatchStatus.IN_PROGRESS
            else -> WatchStatus.NOT_STARTED
        }

    companion object {
        fun of(videos: List<LibraryFile>, progress: (path: String) -> Progress?): WatchSummary {
            val used = videos.mapNotNull { it.progress(progress) }.filter { it.status != WatchStatus.NOT_STARTED }
            val watched = used.count { it.watched }
            return WatchSummary(watched, used.size - watched, videos.size, used.maxOfOrNull { it.updatedAtMs } ?: 0)
        }
    }
}

/** The video that the user wants to see next, or null if all are watched. */
fun nextVideo(videos: List<LibraryFile>, progress: (path: String) -> Progress?): LibraryFile? {
    val last = videos.withIndex()
        .filter { (_, file) -> (file.progress(progress)?.status ?: WatchStatus.NOT_STARTED) != WatchStatus.NOT_STARTED }
        .maxByOrNull { (_, file) -> file.progress(progress)!!.updatedAtMs }
    fun isOpen(file: LibraryFile) = file.progress(progress)?.watched != true
    return videos.drop(last?.index ?: 0).firstOrNull(::isOpen) ?: videos.firstOrNull(::isOpen)
}
