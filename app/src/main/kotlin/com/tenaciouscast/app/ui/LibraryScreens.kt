package com.tenaciouscast.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenaciouscast.app.R
import com.tenaciouscast.app.library.LibraryEntry
import com.tenaciouscast.app.library.LibraryView
import com.tenaciouscast.core.Episode
import com.tenaciouscast.core.LibraryFile
import com.tenaciouscast.core.LibraryItem
import com.tenaciouscast.core.LibraryRoot
import com.tenaciouscast.core.Movie
import com.tenaciouscast.core.MovieCollection
import com.tenaciouscast.core.RootKind
import com.tenaciouscast.core.Season
import com.tenaciouscast.core.Series
import com.tenaciouscast.core.VideoRef
import com.tenaciouscast.core.WatchStatus

@Composable
fun HomeScreen(view: LibraryView, onPlay: (VideoRef) -> Unit, onFolders: () -> Unit) {
    val entries by view.entries.collectAsStateWithLifecycle()
    AppScreen(stringResource(R.string.home), null) { padding ->
        val all = entries ?: return@AppScreen
        if (all.isEmpty()) {
            Column(Modifier.padding(padding).padding(16.dp), Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.no_library))
                Button(onFolders) { Text(stringResource(R.string.open_folders)) }
            }
            return@AppScreen
        }
        val active = remember(all) { LibraryView.continueWatching(all) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            item { Header(stringResource(R.string.continue_watching)) }
            if (active.isEmpty()) item { Text(stringResource(R.string.nothing_in_progress), Modifier.padding(16.dp)) }
            items(active, key = { it.id }) { entry ->
                val next = entry.next ?: return@items
                VideoRow(entry.item.name(), entry.nextLabel(), next, entry, view, menuFolder = null) { onPlay(entry.video(next)) }
            }
        }
    }
}

private fun LibraryItem.name() = title + (year?.let { " ($it)" } ?: "")

/** For a series, the episode. For a collection, the movie. */
private fun LibraryEntry.nextLabel(): String? {
    val file = next ?: return null
    return when (val item = item) {
        is Series -> item.seasons.flatMap { it.episodes }.firstOrNull { it.file == file }?.let { listOfNotNull(it.code, it.title).joinToString(" · ") }
        is MovieCollection -> item.allMovies().firstOrNull { file in it.videos }?.name()
        is Movie -> null
    }
}

private fun MovieCollection.allMovies(): List<Movie> =
    items.flatMap { if (it is MovieCollection) it.allMovies() else listOfNotNull(it as? Movie) }

@Composable
private fun Header(text: String) = Text(text, Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)

/** The Series screen and the Movies screen. */
@Composable
fun ItemsScreen(kind: RootKind, view: LibraryView, onOpen: (LibraryEntry) -> Unit, onPlay: (VideoRef) -> Unit, onFolders: () -> Unit) {
    val entries by view.entries.collectAsStateWithLifecycle()
    val roots by view.library.roots.collectAsStateWithLifecycle()
    var status by rememberSaveable { mutableStateOf<WatchStatus?>(null) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    AppScreen(
        stringResource(if (kind == RootKind.SERIES) R.string.series else R.string.movies), null,
        actions = { RefreshButton { view.refresh(kind) } },
    ) { padding ->
        val all = entries ?: return@AppScreen
        val own = roots.orEmpty().filter { it.stored.kind == kind }
        if (own.isEmpty()) {
            Column(Modifier.padding(padding).padding(16.dp), Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.no_library))
                Button(onFolders) { Text(stringResource(R.string.open_folders)) }
            }
            return@AppScreen
        }
        val categories = remember(own) { own.flatMap { it.library.categories }.distinct() }
        // A refresh can remove the selected category.
        val selected = category?.takeIf { it in categories }
        val shown = remember(all, status, selected) { LibraryView.filter(all, kind, status, selected) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            item {
                Chips(
                    listOf(
                        null to stringResource(R.string.filter_all), WatchStatus.IN_PROGRESS to stringResource(R.string.filter_in_progress),
                        WatchStatus.NOT_STARTED to stringResource(R.string.filter_not_started), WatchStatus.WATCHED to stringResource(R.string.filter_watched),
                    ),
                    status,
                ) { status = it }
            }
            if (categories.isNotEmpty()) item {
                Chips(listOf(null to stringResource(R.string.filter_all)) + categories.map { it to it }, selected) { category = it }
            }
            items(own.filter { it.scan != null }, key = { "scan ${it.key}" }) { ScanRow(it) }
            if (shown.isEmpty()) item { Text(stringResource(R.string.no_items), Modifier.padding(16.dp)) }
            items(shown, key = { it.id }) { entry ->
                when (val item = entry.item) {
                    is Series -> ListItem(
                        headlineContent = { Text(item.name()) },
                        supportingContent = { Text(SummaryText(entry.summary)) },
                        leadingContent = { StatusIcon(entry.summary.status) },
                        trailingContent = { ItemMenuButton(ItemMenu(entry, item.videos, entry.folder(), true), view, entry.summary.status) },
                        modifier = Modifier.clickable { onOpen(entry) },
                    )
                    is Movie -> MovieRow(item, entry, view, onPlay)
                    is MovieCollection -> CollectionRow(item, entry, view, onPlay)
                }
            }
        }
    }
}

/** A single file has no folder for a correction. */
private fun LibraryEntry.folder(item: LibraryItem = this.item) = item.path.takeIf { path -> path.isNotEmpty() && item.videos.none { it.path == path } }

@Composable
private fun MovieRow(movie: Movie, entry: LibraryEntry, view: LibraryView, onPlay: (VideoRef) -> Unit) {
    if (movie.videos.size == 1) {
        return VideoRow(movie.name(), null, movie.videos[0], entry, view, entry.folder(movie)) { onPlay(entry.video(movie.videos[0])) }
    }
    val summary = entry.summary(movie.videos)
    ListItem(
        headlineContent = { Text(movie.name()) },
        supportingContent = { Text(SummaryText(summary)) },
        leadingContent = { StatusIcon(summary.status) },
        trailingContent = { ItemMenuButton(ItemMenu(entry, movie.videos, entry.folder(movie), false), view, summary.status) },
        modifier = Modifier.clickable { onPlay(entry.video(entry.next(movie.videos) ?: movie.videos[0])) },
    )
}

@Composable
private fun CollectionRow(collection: MovieCollection, entry: LibraryEntry, view: LibraryView, onPlay: (VideoRef) -> Unit) {
    var isOpen by rememberSaveable(collection.path) { mutableStateOf(false) }
    val summary = entry.summary(collection.videos)
    Column {
        ListItem(
            headlineContent = { Text(collection.name()) },
            supportingContent = { Text(SummaryText(summary)) },
            leadingContent = { Icon(painterResource(R.drawable.expand), null, Modifier.rotate(if (isOpen) 180f else 0f)) },
            trailingContent = { ItemMenuButton(ItemMenu(entry, collection.videos, entry.folder(collection), true), view, summary.status) },
            modifier = Modifier.clickable { isOpen = !isOpen },
        )
        if (isOpen) Column(Modifier.padding(start = 24.dp)) {
            collection.items.forEach {
                when (it) {
                    is Movie -> MovieRow(it, entry, view, onPlay)
                    is MovieCollection -> CollectionRow(it, entry, view, onPlay)
                    is Series -> Unit
                }
            }
        }
    }
}

@Composable
private fun RefreshButton(onClick: () -> Unit) =
    IconButton(onClick) { Icon(painterResource(R.drawable.refresh), stringResource(R.string.refresh)) }

@Composable
private fun <T> Chips(values: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp),
) {
    values.forEach { (value, text) -> FilterChip(value == selected, { onSelect(value) }, { Text(text) }) }
}

@Composable
private fun ScanRow(root: LibraryRoot) {
    val scan = root.scan ?: return
    val error = scan.error
    Text(
        if (error == null) stringResource(R.string.scanning, scan.videos) else errorText(error),
        Modifier.padding(16.dp),
        color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
    )
}

/** [id] is the identifier of the entry. */
@Composable
fun SeriesScreen(id: String, view: LibraryView, onBack: () -> Unit, onPlay: (VideoRef) -> Unit) {
    val entries by view.entries.collectAsStateWithLifecycle()
    val entry = entries?.firstOrNull { it.id == id }
    val series = entry?.item as? Series
    AppScreen(
        series?.name().orEmpty(), onBack,
        actions = {
            if (entry != null && series != null) {
                RefreshButton { view.library.refresh(entry.root.key, entry.folder().orEmpty()) }
                ItemMenuButton(ItemMenu(entry, series.videos, entry.folder(), true), view, entry.summary.status)
            }
        },
    ) { padding ->
        if (entry == null || series == null) {
            // A correction or a refresh can remove the series.
            if (entries != null) Text(stringResource(R.string.no_items), Modifier.padding(padding).padding(16.dp))
            return@AppScreen
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            if (entry.root.scan != null) item { ScanRow(entry.root) }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                    Text(SummaryText(entry.summary), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    entry.next?.let { next ->
                        Button({ onPlay(entry.video(next)) }, Modifier.fillMaxWidth()) {
                            Icon(painterResource(R.drawable.play), null)
                            Text(stringResource(R.string.next_episode, entry.nextLabel().orEmpty()), Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
            // Special episodes are at the end.
            (series.seasons.filter { it.number > 0 } + series.seasons.filter { it.number == 0 }).forEach { season(it, entry, view, onPlay) }
        }
    }
}

private fun LazyListScope.season(season: Season, entry: LibraryEntry, view: LibraryView, onPlay: (VideoRef) -> Unit) {
    val files: List<LibraryFile> = season.episodes.map { it.file }
    item(key = "season ${season.number}") {
        val summary = entry.summary(files)
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                Text(
                    if (season.number == 0) stringResource(R.string.specials) else stringResource(R.string.season_number, season.number),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    SummaryText(summary) + if (season.isUncertain) " · " + stringResource(R.string.uncertain) else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            ItemMenuButton(ItemMenu(entry, files, season.folder, true), view, summary.status)
        }
    }
    items(season.episodes, key = { it.file.path }) { episode ->
        VideoRow(listOfNotNull(episode.code, episode.title).joinToString(" · "), episode.detail(), episode.file, entry, view) {
            onPlay(entry.video(episode.file))
        }
    }
}

@Composable
private fun Episode.detail(): String? = listOfNotNull(
    if (isUncertain) stringResource(R.string.uncertain) else null,
    if (file.copies.isNotEmpty()) stringResource(R.string.versions, file.versions.size) else null,
).joinToString(" · ").ifEmpty { null }
