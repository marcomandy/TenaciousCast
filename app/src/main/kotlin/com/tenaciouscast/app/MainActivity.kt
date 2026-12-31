package com.tenaciouscast.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.tenaciouscast.app.ui.AppTheme
import com.tenaciouscast.app.ui.DriveFormScreen
import com.tenaciouscast.app.ui.DriveFormViewModel
import com.tenaciouscast.app.ui.DrivesScreen
import com.tenaciouscast.app.ui.FolderScreen
import com.tenaciouscast.app.ui.FolderViewModel
import com.tenaciouscast.core.RemotePath
import kotlinx.serialization.Serializable

@Serializable
data object DrivesKey : NavKey

@Serializable
data class DriveFormKey(val id: String?) : NavKey

@Serializable
data class FolderKey(val driveId: String, val title: String, val path: String) : NavKey

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as App
        setContent { AppTheme { Navigation(app) } }
    }
}

@Composable
private fun Navigation(app: App) {
    val stack = rememberNavBackStack(DrivesKey)
    // A fast double tap must not remove the first screen.
    val back: () -> Unit = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    val open: (NavKey) -> Unit = { if (stack.last() != it) stack.add(it) }
    NavDisplay(
        backStack = stack,
        onBack = back,
        entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
        entryProvider = entryProvider {
            entry<DrivesKey> {
                DrivesScreen(
                    repository = app.drives,
                    onAdd = { open(DriveFormKey(null)) },
                    onEdit = { open(DriveFormKey(it.id)) },
                    onOpen = { open(FolderKey(it.id, it.share, "")) },
                )
            }
            entry<DriveFormKey> { key ->
                DriveFormScreen(viewModel { DriveFormViewModel(app.drives, app.discovery, key.id) }, isNew = key.id == null, onBack = back)
            }
            entry<FolderKey> { key ->
                FolderScreen(
                    model = viewModel { FolderViewModel(app.drives, AppLog, key.driveId, key.path) },
                    title = key.title,
                    onBack = back,
                    onOpen = { open(FolderKey(key.driveId, RemotePath.name(it.path), it.path)) },
                )
            }
        },
    )
}
