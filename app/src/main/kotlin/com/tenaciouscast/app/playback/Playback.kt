package com.tenaciouscast.app.playback

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.tenaciouscast.app.AppLog
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.app.drives.localAddresses
import com.tenaciouscast.app.drives.localHosts
import com.tenaciouscast.cast.CastModule
import com.tenaciouscast.core.AnalysisStore
import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.DeviceProfile
import com.tenaciouscast.core.LibraryRepository
import com.tenaciouscast.core.Phase
import com.tenaciouscast.core.PlaybackController
import com.tenaciouscast.core.PlaybackEvent
import com.tenaciouscast.core.PlaybackHistory
import com.tenaciouscast.core.PlaybackState
import com.tenaciouscast.core.PlaybackTarget
import com.tenaciouscast.core.ProgressRepository
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.VideoRef
import com.tenaciouscast.media.FfmpegClient
import com.tenaciouscast.media.MediaCache
import com.tenaciouscast.media.MediaFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Connects the controller, the Chromecasts and the service. Use it only from the main thread. */
class Playback(
    private val context: Context,
    private val scope: CoroutineScope,
    private val drives: DriveRepository,
    private val store: PlaybackStore,
    private val progress: ProgressRepository,
    private val analysis: AnalysisStore,
    private val library: () -> LibraryRepository,
) {
    private val saved = Channel<SavedSession?>(Channel.CONFLATED)
    private var lastSaved: SavedSession? = null

    private val localAddress = { localAddresses(context).firstOrNull() }
    val cast = CastModule(context, scope, AppLog, localAddress) { localHosts(context) }
    private val limits = WorkLimits(context)
    private val factory = MediaFactory(
        scope, drives, analysis, FfmpegClient(context, AppLog), MediaCache(context.filesDir.resolve("converted"), AppLog), AppLog,
        mayWork = { action -> preparer.isBufferGood && limits.permits(action) },
    )

    /** Only for the test lab. Null selects the profile from the model. */
    var profile: DeviceProfile? = null
    val preparer: StreamPreparer = StreamPreparer(scope, drives, factory, ::settings, AppLog, localAddress = localAddress)

    /** Only for the test lab: reads a file without playback. */
    fun newPreparer() = StreamPreparer(scope, drives, factory, ::settings, AppLog, localAddress = localAddress).also { it.connections = preparer.connections }
    private var lastRecord: Job? = null
    private val history = object : PlaybackHistory {
        override suspend fun resumeMs(video: VideoRef) = progress.resumeMs(video)

        override fun record(video: VideoRef, positionMs: Long, durationMs: Long?, isFinished: Boolean, sizeBytes: Long) {
            val previous = lastRecord
            lastRecord = scope.launch {
                previous?.join()
                progress.record(video, positionMs, durationMs, isFinished, sizeBytes)
            }
        }
    }
    private val controller =
        PlaybackController(scope, cast.gateway, preparer, SystemClock::elapsedRealtime, AppLog, history, ::onState)
    private var isVisible = false

    init {
        scope.launch(Dispatchers.IO) { for (session in saved) if (session == null) store.delete() else store.save(session) }
        NetworkMonitor(context) {
            send(PlaybackEvent.Network(it))
            if (it != null) progress.sync()
        }
        scope.launch { drives.autoplay.collect { send(PlaybackEvent.Autoplay(it)) } }
    }

    /** The profile of the Chromecast. After a process start, the registry needs a short time. */
    private suspend fun settings(target: CastTarget): PlaybackTarget {
        val device = cast.devices.devices.first { it != null }.orEmpty().firstOrNull { it.target.castId == target.castId }
        return PlaybackTarget(
            profile ?: DeviceProfile.of(device?.model.orEmpty()), device?.isDolbyOn == true,
            context.resources.configuration.locales[0].language,
        )
    }

    val state: StateFlow<PlaybackState> get() = controller.state
    val positionMs get() = controller.positionMs
    val isIdle get() = state.value.phase == Phase.IDLE

    /**
     * Starts the video and its queue. Null [positionMs] means the saved position.
     * Call this only while the app is visible. Android refuses a service start from the background.
     */
    fun start(video: VideoRef, target: CastTarget, positionMs: Long? = null) {
        cast.devices.stopSearch()
        // The library is in memory, unless the process started now.
        val queue = library().queue(video)
        controller.send(PlaybackEvent.Start(queue?.first() ?: video, target, positionMs))
        if (queue != null) setQueue(queue) else scope.launch { findQueue(video) }
        scope.launch { cast.devices.markUsed(target.castId) }
        try {
            context.startForegroundService(Intent(context, PlaybackService::class.java))
        } catch (e: IllegalStateException) {
            AppLog.error("Android refused the playback service", e)
            controller.send(PlaybackEvent.Stop)
        }
    }

    private fun setQueue(queue: List<VideoRef>) = controller.send(PlaybackEvent.Queue(queue.first(), queue.drop(1)))

    private suspend fun findQueue(video: VideoRef) {
        try {
            library().roots.first { it != null }
            val queue = library().queue(video) ?: library().folderQueue(video)
            if (queue.isNotEmpty()) setQueue(queue)
        } catch (e: SourceException) {
            AppLog.error("The folder gave no queue", e)
        }
    }

    suspend fun setAutoplay(enabled: Boolean) = drives.setAutoplay(enabled)

    /** Waits until the app tried to write the last position. */
    suspend fun flush() {
        lastRecord?.join()
        progress.flush()
    }

    /** Continues the video after a process kill. Returns false if there is no video to continue. */
    suspend fun restore(): Boolean {
        val session = withContext(Dispatchers.IO) { store.load(System.currentTimeMillis()) }
        // The user can start a video during this read.
        if (!isIdle) return true
        if (session == null) return false
        AppLog.info("Android stopped the process. The app continues the video")
        preparer.restore(session.stream)
        controller.send(PlaybackEvent.Restore(session.playback()))
        return true
    }

    fun send(event: PlaybackEvent) = controller.send(event)

    /** Play, pause, or a new try while the app waits. */
    fun toggle() {
        val now = state.value
        send(if (now.phase == Phase.WAITING || now.pause != null) PlaybackEvent.Play else PlaybackEvent.Pause)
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
        save(state, position)
    }

    private fun save(state: PlaybackState, position: Long) {
        val intent = state.intent
        val last = lastSaved
        val next = if (state.phase == Phase.IDLE || intent == null) null else SavedSession(
            intent.video.driveId, intent.video.path, intent.target.castId, intent.target.name, position, intent.play,
            state.loadId, state.pause, state.durationMs, preparer.key ?: last?.stream, System.currentTimeMillis(),
            intent.video.label, state.queue.map { SavedVideo(it.path, it.label) }, state.autoplay, state.isLoaded, state.isAutomatic,
        )
        if (next == null && last == null) return
        if (next == null) library().writeChanges()
        // The Chromecast sends a status each 10 s. Fast changes of the position are not useful.
        val isSame = next != null && last != null && abs(next.positionMs - last.positionMs) < SAVE_STEP_MS &&
            next.copy(positionMs = 0, savedAtMs = 0) == last.copy(positionMs = 0, savedAtMs = 0) &&
            next.savedAtMs - last.savedAtMs < SAVE_LIMIT_MS
        if (isSame) return
        lastSaved = next
        saved.trySend(next)
    }

    private companion object {
        const val SAVE_STEP_MS = 5_000L
        const val SAVE_LIMIT_MS = 60_000L
    }
}
