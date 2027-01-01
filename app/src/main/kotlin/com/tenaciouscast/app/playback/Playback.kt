package com.tenaciouscast.app.playback

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.tenaciouscast.app.AppLog
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.app.drives.localAddresses
import com.tenaciouscast.app.drives.localHosts
import com.tenaciouscast.cast.CastModule
import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.Phase
import com.tenaciouscast.core.PlaybackController
import com.tenaciouscast.core.PlaybackEvent
import com.tenaciouscast.core.PlaybackState
import com.tenaciouscast.core.VideoRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Connects the controller, the Chromecasts and the service. Use it only from the main thread. */
class Playback(private val context: Context, private val scope: CoroutineScope, drives: DriveRepository) {
    private val localAddress = { localAddresses(context).firstOrNull() }
    val cast = CastModule(context, scope, AppLog, localAddress) { localHosts(context) }
    val preparer = StreamPreparer(drives, AppLog, localAddress)
    private val controller =
        PlaybackController(scope, cast.gateway, preparer, SystemClock::elapsedRealtime, AppLog, ::onState)
    private var isVisible = false

    val state: StateFlow<PlaybackState> get() = controller.state
    val positionMs get() = controller.positionMs
    val isIdle get() = state.value.phase == Phase.IDLE

    /** Call this only while the app is visible. Android refuses a service start from the background. */
    fun start(video: VideoRef, target: CastTarget, positionMs: Long = 0) {
        cast.devices.stopSearch()
        controller.send(PlaybackEvent.Start(video, target, positionMs))
        scope.launch { cast.devices.markUsed(target.castId) }
        try {
            context.startForegroundService(Intent(context, PlaybackService::class.java))
        } catch (e: IllegalStateException) {
            AppLog.error("Android refused the playback service", e)
            controller.send(PlaybackEvent.Stop)
        }
    }

    fun send(event: PlaybackEvent) = controller.send(event)

    /** Play, pause, or a new try after an interruption. */
    fun toggle() {
        val now = state.value
        send(if (now.phase == Phase.INTERRUPTED || now.pause != null) PlaybackEvent.Play else PlaybackEvent.Pause)
    }

    fun onVisible(visible: Boolean) {
        isVisible = visible
        cast.setSdkScan(isVisible || !isIdle)
        if (visible) cast.devices.search(scanNetwork = false) else cast.devices.stopSearch()
    }

    private fun onState(state: PlaybackState) {
        val position = state.positionMs(SystemClock.elapsedRealtime())
        AppLog.context = "state=${state.phase}/${state.player} load=${state.loadId} pos=$position"
        cast.setSdkScan(isVisible || state.phase != Phase.IDLE)
    }
}
