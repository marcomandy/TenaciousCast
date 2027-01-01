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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.tenaciouscast.app.ui.AppTheme
import com.tenaciouscast.app.ui.ControlScreen
import com.tenaciouscast.app.ui.DevicePickerScreen
import com.tenaciouscast.app.ui.DriveFormScreen
import com.tenaciouscast.app.ui.DriveFormViewModel
import com.tenaciouscast.app.ui.DrivesScreen
import com.tenaciouscast.app.ui.FolderScreen
import com.tenaciouscast.app.ui.FolderViewModel
import com.tenaciouscast.app.ui.Permissions
import com.tenaciouscast.app.ui.PlaybackBar
import com.tenaciouscast.cast.DeviceStatus
import com.tenaciouscast.core.Phase
import com.tenaciouscast.core.RemotePath
import com.tenaciouscast.core.VideoRef
import kotlinx.serialization.Serializable

@Serializable
data object DrivesKey : NavKey

@Serializable
data class DriveFormKey(val id: String?) : NavKey

@Serializable
data class FolderKey(val driveId: String, val title: String, val path: String) : NavKey

@Serializable
data object ControlKey : NavKey

/** Starts this video on the selected Chromecast. */
@Serializable
data class DevicePickerKey(val driveId: String, val path: String, val positionMs: Long) : NavKey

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
    val stack = rememberNavBackStack(DrivesKey)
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
            open(DevicePickerKey(video.driveId, video.path, 0))
        } else {
            playback.start(video, device.target)
            control()
        }
    }
    val showsBar = state.phase != Phase.IDLE && stack.last() != ControlKey
    Column {
        Box(Modifier.weight(1f).then(if (showsBar) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier)) {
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
                            onPlay = { play(VideoRef(key.driveId, it.path)) },
                        )
                    }
                    entry<ControlKey> {
                        ControlScreen(playback, back) { open(DevicePickerKey(it.video.driveId, it.video.path, it.positionMs)) }
                    }
                    entry<DevicePickerKey> { key ->
                        // A network scan can take bandwidth from the video.
                        val canScan = state.phase == Phase.IDLE || state.phase == Phase.INTERRUPTED
                        DevicePickerScreen(playback.cast.devices, canScan, back) { target ->
                            playback.start(VideoRef(key.driveId, key.path), target, key.positionMs)
                            control()
                        }
                    }
                },
            )
        }
        if (showsBar) PlaybackBar(playback, state, control)
    }
}
