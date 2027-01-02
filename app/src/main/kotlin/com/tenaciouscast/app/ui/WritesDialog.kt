package com.tenaciouscast.app.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenaciouscast.app.App
import com.tenaciouscast.app.R
import com.tenaciouscast.app.library.MarkAction
import kotlinx.coroutines.launch

/** Asks one time for each drive. The app writes nothing on a drive before the user permits it. */
@Composable
fun WritesDialog(app: App) {
    val drives by app.drives.drives.collectAsStateWithLifecycle(emptyList())
    val drive = drives.firstOrNull { it.writes == null } ?: return
    val decide = { permitted: Boolean -> app.scope.launch { app.setWrites(drive.id, permitted) } }
    AlertDialog(
        // Only a button is a decision.
        onDismissRequest = {},
        title = { Text(stringResource(R.string.writes_title)) },
        text = { Text(stringResource(R.string.writes_text, drive.share)) },
        confirmButton = { TextButton({ decide(true) }) { Text(stringResource(R.string.allow)) } },
        dismissButton = { TextButton({ decide(false) }) { Text(stringResource(R.string.writes_refuse)) } },
    )
}

@Composable
fun UndoBar(action: MarkAction, isLast: Boolean) = Surface(color = MaterialTheme.colorScheme.inverseSurface) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).then(if (isLast) Modifier.navigationBarsPadding() else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(if (action.watched) R.string.marked_watched else R.string.marked_not_watched, action.count), Modifier.weight(1f))
        TextButton(action.undo) { Text(stringResource(R.string.undo), color = MaterialTheme.colorScheme.inversePrimary) }
    }
}
