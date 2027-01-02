package com.tenaciouscast.app.ui

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenaciouscast.app.R
import com.tenaciouscast.core.FolderKind
import com.tenaciouscast.core.LibraryRoot
import com.tenaciouscast.core.RemoteEntry
import com.tenaciouscast.core.RootKind
import java.text.DateFormat
import java.util.Date

/** [root] is the library root that contains the folder of the screen. */
class LibraryFolder(
    val root: LibraryRoot?,
    val isRoot: Boolean,
    val onAdd: (RootKind) -> Unit,
    val onCorrect: (LibraryRoot, String, FolderKind, Int?) -> Unit,
)

@Composable
fun FolderScreen(
    model: FolderViewModel,
    title: String,
    library: LibraryFolder,
    onBack: () -> Unit,
    onOpen: (RemoteEntry) -> Unit,
    onPlay: (RemoteEntry) -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    var details by remember { mutableStateOf<RemoteEntry?>(null) }
    var asksRoot by remember { mutableStateOf(false) }
    var correction by remember { mutableStateOf<RemoteEntry?>(null) }

    AppScreen(
        title,
        onBack,
        actions = {
            if (!library.isRoot) IconButton({ asksRoot = true }) {
                Icon(painterResource(R.drawable.library_add), stringResource(R.string.library_folder))
            }
            IconButton(model::load) { Icon(painterResource(R.drawable.refresh), stringResource(R.string.read_again)) }
        },
    ) { padding ->
        when (val current = state) {
            FolderState.Loading -> Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) {
                CircularProgressIndicator()
            }
            is FolderState.Failed -> Column(
                Modifier.padding(padding).padding(16.dp), Arrangement.spacedBy(12.dp),
            ) {
                Text(errorText(current.error))
                Button(model::load) { Text(stringResource(R.string.try_again)) }
            }
            is FolderState.Content -> {
                if (current.entries.isEmpty()) {
                    Text(stringResource(R.string.empty_folder), Modifier.padding(padding).padding(16.dp))
                } else LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
                    items(current.entries, key = { it.path }) { entry ->
                        Entry(entry, library.root != null, onInfo = { if (entry.isDirectory) correction = entry else details = entry }) { if (entry.isDirectory) onOpen(entry) else onPlay(entry) }
                    }
                }
            }
        }
    }

    if (asksRoot) RootDialog(title, { asksRoot = false }, library.onAdd)
    correction?.let { entry ->
        val root = library.root ?: return@let
        val folder = entry.path.removePrefix(root.key.path).removePrefix("/")
        CorrectDialog(root, folder, { correction = null }) { kind, season -> library.onCorrect(root, folder, kind, season) }
    }
    details?.let { entry ->
        AlertDialog(
            onDismissRequest = { details = null },
            title = { Text(entry.name) },
            text = {
                val date = DateFormat.getDateTimeInstance().format(Date(entry.modifiedAtMs))
                Text(stringResource(R.string.file_details, fileSize(entry), date, entry.path))
            },
            confirmButton = { TextButton({ details = null }) { Text(stringResource(R.string.close)) } },
        )
    }
}

@Composable
private fun Entry(entry: RemoteEntry, isInLibrary: Boolean, onInfo: () -> Unit, onClick: () -> Unit) = ListItem(
    headlineContent = { Text(entry.name) },
    supportingContent = if (entry.isDirectory) null else ({ Text(fileSize(entry)) }),
    leadingContent = { Icon(painterResource(if (entry.isDirectory) R.drawable.folder else R.drawable.movie), null) },
    trailingContent = if (entry.isDirectory && !isInLibrary) null else ({
        IconButton(onInfo) {
            if (entry.isDirectory) Icon(painterResource(R.drawable.edit), stringResource(R.string.correct))
            else Icon(painterResource(R.drawable.info), stringResource(R.string.details))
        }
    }),
    modifier = Modifier.clickable(onClick = onClick),
)

@Composable
private fun fileSize(entry: RemoteEntry) = Formatter.formatFileSize(LocalContext.current, entry.sizeBytes)
