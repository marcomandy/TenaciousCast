package com.tenaciouscast.core

/** Finds series, seasons, movies and collections from names and folders. See "Library" in docs/DESIGN.md. */
object LibraryClassifier {
    fun classify(
        kind: RootKind, rootName: String, files: List<LibraryFile>, corrections: Map<String, Correction> = emptyMap(),
    ): Library {
        val root = Folder("", rootName)
        files.filter { VideoFiles.isPlayable(RemotePath.name(it.path), it.sizeBytes) }.forEach { root.add(it) }
        val rules = Rules(corrections.filterValues { it.kind != FolderKind.AUTO })
        val items = if (kind == RootKind.SERIES) rules.seriesRoot(root) else rules.moviesRoot(root)
        return Library(items.sortedWith { a, b -> NaturalOrder.compare(a.title, b.title) })
    }

    private class Folder(val path: String, val name: String) {
        val folders = sortedMapOf<String, Folder>(NaturalOrder)
        val files = mutableListOf<LibraryFile>()

        fun add(file: LibraryFile) {
            var folder = this
            for (part in RemotePath.parent(file.path).split('/').filter { it.isNotEmpty() }) {
                folder = folder.folders.getOrPut(part) { Folder(RemotePath.join(folder.path, part), part) }
            }
            folder.files += file
        }

        fun allFiles(): List<LibraryFile> = files + folders.values.flatMap { it.allFiles() }
    }

    private class Rules(private val corrections: Map<String, Correction>) {
        private fun correction(folder: Folder) = corrections[folder.path]

        private fun isIgnored(folder: Folder): Boolean = when (val kind = correction(folder)?.kind) {
            null -> MediaNames.isIgnoredFolder(folder.name) || (folder.files.isEmpty() && folder.folders.values.all(::isIgnored))
            else -> kind == FolderKind.IGNORE
        }

        private fun subfolders(folder: Folder) = folder.folders.values.filterNot(::isIgnored)

        /** The files of the folder and of its subfolders that the library uses. */
        private fun files(folder: Folder): List<LibraryFile> = folder.files + subfolders(folder).flatMap(::files)

        private fun season(folder: Folder): Int? {
            val correction = correction(folder) ?: return MediaNames.season(folder.name)
            return correction.season.takeIf { correction.kind == FolderKind.SEASON }
        }

        // Series

        fun seriesRoot(root: Folder): List<LibraryItem> {
            if (isIgnored(root)) return emptyList()
            // The user can select the folder of one series.
            val hasSeasons = subfolders(root).any { season(it) != null }
            val isFlat = subfolders(root).isEmpty() && root.files.any { MediaNames.explicitEpisode(RemotePath.name(it.path)) != null }
            if (correction(root)?.kind == FolderKind.SERIES || hasSeasons || isFlat) return listOf(series(root, null))
            return category(root, null)
        }

        private fun category(folder: Folder, category: String?): List<LibraryItem> =
            folder.files.map { singleVideoSeries(it, category) } + subfolders(folder).flatMap {
                if (isSeries(it)) listOf(series(it, category)) else category(it, it.name)
            }

        private fun isSeries(folder: Folder): Boolean {
            when (correction(folder)?.kind) {
                FolderKind.CATEGORY -> return false
                null -> Unit
                else -> return true
            }
            val children = subfolders(folder)
            return when {
                children.any { season(it) != null } -> true
                folder.files.isEmpty() -> false
                children.isEmpty() -> true
                // One video without a number must not change a category into a series.
                else -> folder.files.any { MediaNames.explicitEpisode(RemotePath.name(it.path)) != null }
            }
        }

        private fun singleVideoSeries(file: LibraryFile, category: String?): Series {
            val name = MediaNames.title(RemotePath.name(file.path))
            val episode = Episode(file, 1, 1, 1, null, false)
            return Series(file.path, name.title, name.year, category, listOf(Season(1, listOf(episode), null, false)))
        }

        private inner class SeriesFiles(private val series: Folder) {
            val seasons = sortedMapOf<Int, MutableList<LibraryFile>>()
            val folders = mutableMapOf<Int, String>()
            val uncertain = mutableSetOf<Int>()

            fun put(season: Int, files: List<LibraryFile>) {
                if (files.isNotEmpty()) seasons.getOrPut(season) { mutableListOf() } += files
            }

            fun collect() {
                val children = subfolders(series)
                val named = children.filter { season(it) != null }
                named.forEach {
                    val number = season(it)!!
                    folders.putIfAbsent(number, it.path)
                    put(number, files(it))
                }
                val loose = series.files.toMutableList()
                val others = (children - named.toSet()).filter { folder ->
                    val isNumbered = files(folder).all { MediaNames.seasonInName(RemotePath.name(it.path)) != null }
                    if (isNumbered) loose += files(folder)
                    !isNumbered
                }
                val fallback = if (named.any { season(it)!! > 0 }) 0 else 1
                loose.forEach { put(MediaNames.seasonInName(RemotePath.name(it.path)) ?: fallback, listOf(it)) }
                others.forEach {
                    val number = (seasons.keys.maxOrNull() ?: 0) + 1
                    folders[number] = it.path
                    uncertain += number
                    put(number, files(it))
                }
            }
        }

        private fun series(folder: Folder, category: String?): Series {
            val name = MediaNames.title(folder.name)
            val content = SeriesFiles(folder).apply { collect() }
            val seasons = content.seasons.map { (number, files) ->
                Season(number, episodes(number, files, folder.name), content.folders[number], number in content.uncertain)
            }
            return Series(folder.path, name.title, name.year, category, seasons)
        }

        /** Two files with the same season and episode are two versions. A name with HEVC is the second choice. */
        private fun versions(season: Int, files: List<LibraryFile>): List<LibraryFile> =
            files.sortedWith { a, b -> NaturalOrder.compare(a.path, b.path) }.groupBy { file ->
                MediaNames.explicitEpisode(RemotePath.name(file.path))?.let { Triple(it.season ?: season, it.first, it.last) } ?: file.path
            }.values.map { group ->
                val main = group.firstOrNull { !MediaNames.isHevc(RemotePath.name(it.path)) } ?: group[0]
                main.copy(copies = group - main)
            }

        private fun episodes(season: Int, allFiles: List<LibraryFile>, seriesName: String): List<Episode> {
            val files = versions(season, allFiles)
            val numbers = files.associateWith { MediaNames.episode(RemotePath.name(it.path), seriesName) }
            val used = numbers.values.filterNotNull().flatMap { it.first..it.last }.toMutableSet()
            val twice = numbers.values.filterNotNull().groupingBy { (it.season ?: season) to it.first }.eachCount().filterValues { it > 1 }.keys
            return files.sortedWith { a, b -> NaturalOrder.compare(a.path, b.path) }.map { file ->
                val number = numbers[file]
                if (number == null) {
                    // The file gets the first free number.
                    val free = generateSequence(1) { it + 1 }.first { it !in used }.also { used += it }
                    val title = MediaNames.title(RemotePath.name(file.path)).title
                    Episode(file, season, free, free, title, true)
                } else {
                    val nameSeason = number.season ?: season
                    Episode(
                        file, nameSeason, number.first, number.last, MediaNames.episodeTitle(number.rest, seriesName),
                        (nameSeason to number.first) in twice,
                    )
                }
            }.sortedWith(compareBy({ it.nameSeason }, { it.number }))
        }

        // Movies

        fun moviesRoot(root: Folder): List<LibraryItem> = if (isIgnored(root)) emptyList() else movieItems(root, null, isCategory = true)

        private fun movieItems(folder: Folder, category: String?, isCategory: Boolean): List<LibraryItem> =
            movies(folder, category) + subfolders(folder).flatMap {
                when (movieKind(it, isCategory)) {
                    FolderKind.CATEGORY -> movieItems(it, it.name, isCategory = true)
                    FolderKind.MOVIE -> listOf(movie(it, category))
                    else -> listOf(collection(it, category))
                }
            }

        private fun movieKind(folder: Folder, isParentCategory: Boolean): FolderKind {
            correction(folder)?.kind?.takeIf { it != FolderKind.SEASON && it != FolderKind.SERIES }?.let { return it }
            val files = files(folder)
            val isCategory = MediaNames.isCategory(folder.name) || subfolders(folder).any { movieKind(it, false) == FolderKind.COLLECTION }
            return when {
                isParentCategory && isCategory -> FolderKind.CATEGORY
                files.size == 1 || isOneMovie(files) -> FolderKind.MOVIE
                else -> FolderKind.COLLECTION
            }
        }

        private fun isOneMovie(files: List<LibraryFile>): Boolean {
            val names = files.map { RemotePath.name(it.path) }
            return isGroup(names.map(MediaNames::disc)) || isGroup(names.map(MediaNames::part))
        }

        private fun isGroup(parts: List<Pair<String, Int>?>) =
            parts.size > 1 && parts.all { it != null && it.first == parts[0]?.first } && parts.distinct().size == parts.size

        private fun movie(folder: Folder, category: String?): Movie {
            val files = files(folder).sortedWith { a, b -> NaturalOrder.compare(a.path, b.path) }
            val name = MediaNames.title(folder.name)
            val year = name.year ?: files.firstNotNullOfOrNull { MediaNames.title(RemotePath.name(it.path)).year }
            return Movie(folder.path, name.title, year, category, files)
        }

        private fun collection(folder: Folder, category: String?): MovieCollection {
            val name = MediaNames.title(folder.name)
            val items = movieItems(folder, category, isCategory = false).sortedWith { a, b -> NaturalOrder.compare(a.path, b.path) }
            val sorted = if (items.all { it.year != null }) items.sortedBy { it.year } else items
            return MovieCollection(folder.path, name.title, name.year, category, sorted)
        }

        /** The videos directly in the folder. `CD1` and `CD2` are one movie. `Part 1` and `Part 2` can be two movies. */
        private fun movies(folder: Folder, category: String?): List<Movie> =
            folder.files.groupBy { file -> MediaNames.disc(RemotePath.name(file.path))?.first ?: file.path }.values.flatMap { group ->
                val files = group.sortedWith { a, b -> NaturalOrder.compare(a.path, b.path) }
                val isMovie = files.size == 1 || isGroup(files.map { MediaNames.disc(RemotePath.name(it.path)) })
                if (isMovie) listOf(movie(files, category)) else files.map { movie(listOf(it), category) }
            }

        private fun movie(files: List<LibraryFile>, category: String?): Movie {
            val fileName = RemotePath.name(files[0].path)
            val name = MediaNames.title(if (files.size > 1) MediaNames.disc(fileName)!!.first else fileName)
            val title = if (files.size > 1) fileName.take(name.title.length).ifEmpty { name.title } else name.title
            return Movie(files[0].path, title, name.year, category, files)
        }
    }
}
