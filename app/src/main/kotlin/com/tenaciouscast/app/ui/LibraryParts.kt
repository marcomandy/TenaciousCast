package com.tenaciouscast.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tenaciouscast.app.R
import com.tenaciouscast.app.library.LibraryEntry
import com.tenaciouscast.app.library.LibraryView
import com.tenaciouscast.core.FolderKind
import com.tenaciouscast.core.LibraryFile
import com.tenaciouscast.core.LibraryRoot
import com.tenaciouscast.core.RemotePath
import com.tenaciouscast.core.RootKind
import com.tenaciouscast.core.WatchStatus
import com.tenaciouscast.core.WatchSummary

/** The commands for an item, a season or an episode. */
class ItemMenu(
    val entry: LibraryEntry,
    val files: List<LibraryFile>,
    /** The folder for "Correct". Null hides the command. */
    val folder: String?,
    val asksBeforeMark: Boolean,
)

@Composable
fun ItemMenuButton(menu: ItemMenu, view: LibraryView, status: WatchStatus) {
    var isOpen by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf<Boolean?>(null) }
    var corrects by remember { mutableStateOf(false) }

    fun mark(watched: Boolean) {
        isOpen = false
        if (menu.asksBeforeMark) asked = watched else view.mark(menu.entry, menu.files, watched)
    }
    IconButton({ isOpen = true }) {
        Icon(painterResource(R.drawable.more), stringResource(R.string.more))
        DropdownMenu(isOpen, { isOpen = false }) {
            if (status != WatchStatus.WATCHED) {
                DropdownMenuItem({ Text(stringResource(R.string.mark_watched)) }, { mark(true) })
            }
            if (status != WatchStatus.NOT_STARTED) {
                DropdownMenuItem({ Text(stringResource(R.string.mark_not_watched)) }, { mark(false) })
            }
            if (menu.folder != null) DropdownMenuItem(
                { Text(stringResource(R.string.correct)) },
                {
                    isOpen = false
                    corrects = true
                },
            )
        }
    }
    asked?.let { watched ->
        AlertDialog(
            onDismissRequest = { asked = null },
            title = { Text(stringResource(if (watched) R.string.mark_watched else R.string.mark_not_watched)) },
            text = { Text(stringResource(R.string.mark_question, menu.files.size)) },
            confirmButton = {
                TextButton({
                    asked = null
                    view.mark(menu.entry, menu.files, watched)
                }) { Text(stringResource(R.string.continue_)) }
            },
            dismissButton = { TextButton({ asked = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (corrects && menu.folder != null) CorrectDialog(menu.entry.root, menu.folder, onClose = { corrects = false }) { kind, season ->
        view.correct(menu.entry.root.key, menu.folder, kind, season)
    }
}

/** [folder] is relative to the root. */
@Composable
fun CorrectDialog(root: LibraryRoot, folder: String, onClose: () -> Unit, onSelect: (FolderKind, Int?) -> Unit) {
    var season by remember { mutableStateOf(root.stored.index.corrections[folder]?.season?.toString().orEmpty()) }
    val current = root.stored.index.corrections[folder]?.kind ?: FolderKind.AUTO
    val kinds = listOf(FolderKind.AUTO to R.string.kind_auto) + if (root.stored.kind == RootKind.SERIES) {
        listOf(FolderKind.SERIES to R.string.kind_series, FolderKind.CATEGORY to R.string.kind_category)
    } else {
        listOf(
            FolderKind.MOVIE to R.string.kind_movie, FolderKind.COLLECTION to R.string.kind_collection,
            FolderKind.CATEGORY to R.string.kind_category,
        )
    } + listOf(FolderKind.IGNORE to R.string.kind_ignore)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.correct_title, RemotePath.name(root.fullPath(folder)))) },
        text = {
            Column {
                kinds.forEach { (kind, text) ->
                    Choice(stringResource(text), kind == current) {
                        onClose()
                        onSelect(kind, null)
                    }
                }
                if (root.stored.kind == RootKind.SERIES) Row {
                    OutlinedTextField(
                        season, { value -> season = value.filter { it.isDigit() }.take(2) }, Modifier.weight(1f),
                        label = { Text(stringResource(R.string.kind_season)) }, singleLine = true,
                    )
                    TextButton(
                        {
                            onClose()
                            onSelect(FolderKind.SEASON, season.toInt())
                        },
                        enabled = season.isNotEmpty(),
                    ) { Text(stringResource(R.string.continue_)) }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Choice(text: String, isSelected: Boolean, onClick: () -> Unit) = Text(
    text,
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
)

/** The user selects if the folder contains series or movies. */
@Composable
fun RootDialog(name: String, onClose: () -> Unit, onSelect: (RootKind) -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.library_folder)) },
    text = {
        Column {
            Text(stringResource(R.string.library_folder_text, name))
            listOf(RootKind.SERIES to R.string.series, RootKind.MOVIES to R.string.movies).forEach { (kind, text) ->
                Choice(stringResource(text), false) {
                    onClose()
                    onSelect(kind)
                }
            }
        }
    },
    confirmButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
)

@Composable
fun StatusIcon(status: WatchStatus) = Icon(
    painterResource(if (status == WatchStatus.WATCHED) R.drawable.check else R.drawable.movie),
    if (status == WatchStatus.WATCHED) stringResource(R.string.filter_watched) else null,
    tint = if (status == WatchStatus.NOT_STARTED) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
)

@Composable
fun SummaryText(summary: WatchSummary) = stringResource(R.string.watched_of_total, summary.watched, summary.total)

/** One video with its position. */
@Composable
fun VideoRow(title: String, detail: String?, file: LibraryFile, entry: LibraryEntry, view: LibraryView, menuFolder: String? = null, onPlay: () -> Unit) {
    val progress = entry.progress(file)
    val status = progress?.status ?: WatchStatus.NOT_STARTED
    val position = progress?.takeIf { status == WatchStatus.IN_PROGRESS }
    val duration = position?.durationMs
    val lines = listOfNotNull(
        detail,
        position?.let { if (duration == null) time(it.positionMs) else stringResource(R.string.position_of_duration, time(it.positionMs), time(duration)) },
    )
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (lines.isEmpty()) null else ({
            Column {
                Text(lines.joinToString(" · "))
                if (duration != null) LinearProgressIndicator(
                    { position.positionMs.toFloat() / duration }, Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
        }),
        leadingContent = { StatusIcon(status) },
        trailingContent = { ItemMenuButton(ItemMenu(entry, listOf(file), menuFolder, false), view, status) },
        modifier = Modifier.clickable(onClick = onPlay),
    )
}
