package com.tenaciouscast.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenaciouscast.app.R
import com.tenaciouscast.app.drives.Drive
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.app.library.LibraryView
import com.tenaciouscast.core.RootKind
import com.tenaciouscast.smb.SmbConfig
import kotlinx.coroutines.launch

@Composable
fun DrivesScreen(
    repository: DriveRepository,
    view: LibraryView,
    onWrites: (Drive, Boolean) -> Unit,
    onAdd: () -> Unit,
    onEdit: (Drive) -> Unit,
    onOpen: (Drive) -> Unit,
) {
    val roots by view.library.roots.collectAsStateWithLifecycle()
    val drives by repository.drives.collectAsStateWithLifecycle(null)
    var removal by remember { mutableStateOf<Drive?>(null) }
    val scope = rememberCoroutineScope()

    AppScreen(
        title = stringResource(R.string.folders),
        onBack = null,
        actions = {
            IconButton(onAdd) { Icon(painterResource(R.drawable.add), stringResource(R.string.add_drive)) }
        },
    ) { padding ->
        // The list is null until the app reads the settings.
        val saved = drives ?: return@AppScreen
        if (saved.isEmpty()) {
            Text(stringResource(R.string.no_drives), Modifier.padding(padding).padding(16.dp))
            return@AppScreen
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            items(saved, key = { it.id }) { drive ->
                ListItem(
                    headlineContent = { Text(drive.share) },
                    supportingContent = {
                        Text(if (drive.port == SmbConfig.DEFAULT_PORT) drive.host else "${drive.host}:${drive.port}")
                    },
                    leadingContent = { Icon(painterResource(R.drawable.drive), null) },
                    trailingContent = {
                        Row {
                            IconButton({ onEdit(drive) }) {
                                Icon(painterResource(R.drawable.edit), stringResource(R.string.edit_drive))
                            }
                            IconButton({ removal = drive }) {
                                Icon(painterResource(R.drawable.delete), stringResource(R.string.remove_drive))
                            }
                        }
                    },
                    modifier = Modifier.clickable { onOpen(drive) },
                )
                ListItem(
                    headlineContent = { Text(stringResource(R.string.writes_switch), style = MaterialTheme.typography.bodyMedium) },
                    trailingContent = { Switch(drive.writes == true, { onWrites(drive, it) }) },
                    modifier = Modifier.padding(start = 40.dp),
                )
            }
            if (!roots.isNullOrEmpty()) item {
                Text(stringResource(R.string.library_folders), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
            }
            items(roots.orEmpty(), key = { "root ${it.key}" }) { root ->
                ListItem(
                    headlineContent = { Text(root.fullPath("").ifEmpty { "/" }) },
                    supportingContent = {
                        Text(
                            listOfNotNull(
                                stringResource(if (root.stored.kind == RootKind.SERIES) R.string.series else R.string.movies),
                                saved.firstOrNull { it.id == root.key.driveId }?.share,
                            ).joinToString(" · "),
                        )
                    },
                    leadingContent = { Icon(painterResource(R.drawable.folder), null) },
                    trailingContent = {
                        IconButton({ view.removeRoot(root.key) }) {
                            Icon(painterResource(R.drawable.delete), stringResource(R.string.remove_from_library))
                        }
                    },
                )
            }
        }
    }

    removal?.let { drive ->
        AlertDialog(
            onDismissRequest = { removal = null },
            title = { Text(stringResource(R.string.remove_drive)) },
            text = { Text(stringResource(R.string.remove_drive_text, drive.share)) },
            confirmButton = {
                TextButton({
                    removal = null
                    scope.launch {
                        roots.orEmpty().filter { it.key.driveId == drive.id }.forEach { view.removeRoot(it.key) }
                        repository.remove(drive.id)
                    }
                }) { Text(stringResource(R.string.remove)) }
            },
            dismissButton = { TextButton({ removal = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
