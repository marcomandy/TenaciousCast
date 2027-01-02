package com.tenaciouscast.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.tenaciouscast.app.library.LibraryView
import com.tenaciouscast.app.ui.AppTheme
import com.tenaciouscast.app.ui.ControlScreen
import com.tenaciouscast.app.ui.DevicePickerScreen
import com.tenaciouscast.app.ui.DriveFormScreen
import com.tenaciouscast.app.ui.DriveFormViewModel
import com.tenaciouscast.app.ui.DrivesScreen
import com.tenaciouscast.app.ui.FolderScreen
import com.tenaciouscast.app.ui.FolderViewModel
import com.tenaciouscast.app.ui.HomeScreen
import com.tenaciouscast.app.ui.ItemsScreen
import com.tenaciouscast.app.ui.LibraryFolder
import com.tenaciouscast.app.ui.Permissions
import com.tenaciouscast.app.ui.PlaybackBar
import com.tenaciouscast.app.ui.SeriesScreen
import com.tenaciouscast.app.ui.UndoBar
import com.tenaciouscast.app.ui.WritesDialog
import com.tenaciouscast.cast.DeviceStatus
import com.tenaciouscast.core.Phase
import com.tenaciouscast.core.RemotePath
import com.tenaciouscast.core.RootKey
import com.tenaciouscast.core.RootKind
import com.tenaciouscast.core.VideoRef
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
data object HomeKey : NavKey

@Serializable
data object SeriesKey : NavKey

@Serializable
data object MoviesKey : NavKey

@Serializable
data object DrivesKey : NavKey

@Serializable
data class SeriesDetailKey(val id: String) : NavKey

@Serializable
data class DriveFormKey(val id: String?) : NavKey

@Serializable
data class FolderKey(val driveId: String, val title: String, val path: String) : NavKey

@Serializable
data object ControlKey : NavKey

/** Starts this video on the selected Chromecast. Null [positionMs] means the saved position. */
@Serializable
data class DevicePickerKey(val driveId: String, val path: String, val positionMs: Long?) : NavKey

class MainActivity : ComponentActivity() {
    private val playback get() = (application as App).playback

    /** The notification opens the Control screen. */
    private var opensControl by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as App
        if (savedInstanceState == null) opensControl = intent.action == ACTION_CONTROL
        setContent {
            AppTheme {
                Navigation(app, opensControl) { opensControl = false }
                Permissions()
                WritesDialog(app)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_CONTROL) opensControl = true
    }

    override fun onStart() {
        super.onStart()
        playback.onVisible(true)
    }

    override fun onStop() {
        playback.onVisible(false)
        super.onStop()
    }

    companion object {
        const val ACTION_CONTROL = "com.tenaciouscast.app.CONTROL"
    }
}

@Composable
private fun Navigation(app: App, opensControl: Boolean, onControlOpen: () -> Unit) {
    val playback = app.playback
    val state by playback.state.collectAsStateWithLifecycle()
    val stack = rememberNavBackStack(HomeKey)
    // A fast double tap must not remove the first screen.
    val back: () -> Unit = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    val open: (NavKey) -> Unit = { if (stack.last() != it) stack.add(it) }
    val control = {
        // There is only one Control screen in the stack.
        stack.removeAll { it is ControlKey || it is DevicePickerKey }
        open(ControlKey)
    }
    LaunchedEffect(opensControl) {
        if (opensControl) {
            control()
            onControlOpen()
        }
    }
    val play: (VideoRef) -> Unit = { video ->
        // The first device is the last used one.
        val device = playback.cast.devices.devices.value.orEmpty().firstOrNull()
            ?.takeIf { it.lastUsedMs > 0 && it.status != DeviceStatus.UNREACHABLE }
        if (device == null) {
            open(DevicePickerKey(video.driveId, video.path, null))
        } else {
            playback.start(video, device.target)
            control()
        }
    }
    val view = app.libraryView
    val tab: (NavKey) -> Unit = {
        stack.add(it)
        while (stack.size > 1) stack.removeAt(0)
    }
    val showsBar = state.phase != Phase.IDLE && stack.last() != ControlKey
    val showsTabs = stack.size == 1
    val mark by view.lastMark.collectAsStateWithLifecycle()
    Column {
        Box(Modifier.weight(1f).then(if (showsBar || showsTabs || mark != null) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier)) {
            NavDisplay(
                backStack = stack,
                onBack = back,
                entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
                entryProvider = entryProvider {
                    entry<HomeKey> { HomeScreen(view, play) { tab(DrivesKey) } }
                    entry<SeriesKey> {
                        ItemsScreen(RootKind.SERIES, view, { open(SeriesDetailKey(it.id)) }, play) { tab(DrivesKey) }
                    }
                    entry<MoviesKey> { ItemsScreen(RootKind.MOVIES, view, {}, play) { tab(DrivesKey) } }
                    entry<SeriesDetailKey> { key -> SeriesScreen(key.id, view, back, play) }
                    entry<DrivesKey> {
                        DrivesScreen(
                            repository = app.drives,
                            view = view,
                            onWrites = { drive, permitted -> app.scope.launch { app.setWrites(drive.id, permitted) } },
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
                            library = libraryFolder(view, RootKey(key.driveId, key.path)),
                            onBack = back,
                            onOpen = { open(FolderKey(key.driveId, RemotePath.name(it.path), it.path)) },
                            onPlay = { play(VideoRef(key.driveId, it.path)) },
                        )
                    }
                    entry<ControlKey> {
                        ControlScreen(playback, back) { 
                            // The recovery has the exact position. After the end, the saved position is correct.
                            open(DevicePickerKey(it.video.driveId, it.video.path, it.positionMs.takeIf { state.phase != Phase.IDLE }))
                        }
                    }
                    entry<DevicePickerKey> { key ->
                        // A network scan can take bandwidth from the video.
                        val canScan = state.phase == Phase.IDLE || state.phase == Phase.WAITING
                        DevicePickerScreen(playback.cast.devices, canScan, back) { target ->
                            playback.start(VideoRef(key.driveId, key.path), target, key.positionMs)
                            control()
                        }
                    }
                },
            )
        }
        mark?.let { UndoBar(it, isLast = !showsBar && !showsTabs) }
        if (showsBar) PlaybackBar(playback, state, isLast = !showsTabs, control)
        if (showsTabs) NavigationBar {
            TABS.forEach { (key, icon, text) ->
                NavigationBarItem(
                    selected = stack.last() == key, onClick = { if (stack.last() != key) tab(key) },
                    icon = { Icon(painterResource(icon), null) }, label = { Text(stringResource(text)) },
                )
            }
        }
    }
}

private val TABS = listOf(
    Triple(HomeKey, R.drawable.home, R.string.home), Triple(SeriesKey, R.drawable.series, R.string.series),
    Triple(MoviesKey, R.drawable.movie, R.string.movies), Triple(DrivesKey, R.drawable.folder, R.string.folders),
)

@Composable
private fun libraryFolder(view: LibraryView, key: RootKey): LibraryFolder {
    val roots by view.library.roots.collectAsStateWithLifecycle()
    val root = roots.orEmpty().firstOrNull {
        it.key.driveId == key.driveId && (it.key.path.isEmpty() || it.key.path == key.path || key.path.startsWith("${it.key.path}/"))
    }
    return LibraryFolder(root, root?.key == key, { view.addRoot(key, it) }) { owner, folder, kind, season ->
        view.correct(owner.key, folder, kind, season)
    }
}
