package com.tenaciouscast.app.lab

import android.content.Context
import com.tenaciouscast.app.AppLog
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .setCastMediaOptions(
            CastMediaOptions.Builder().setNotificationOptions(null).setMediaSessionEnabled(false).build(),
        )
        .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/** Call all functions from the main thread. */
class CastController private constructor(private val castContext: CastContext, context: Context) {
    private val router = MediaRouter.getInstance(context)
    private var target: String? = null
    private var pendingLoad: (() -> Unit)? = null
    private var client: RemoteMediaClient? = null

    val devices = MutableStateFlow<List<String>>(emptyList())
    var onState: (String) -> Unit = {}

    private val routes = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = update()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = update()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = update()
    }

    private val sessions = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) = report("SESSION_STARTING")
        override fun onSessionStarted(session: CastSession, id: String) = connected(session, "SESSION_STARTED")
        override fun onSessionStartFailed(session: CastSession, error: Int) = failed("SESSION_START_FAILED", error)
        override fun onSessionEnding(session: CastSession) = report("SESSION_ENDING")
        override fun onSessionEnded(session: CastSession, error: Int) = failed("SESSION_ENDED", error)
        override fun onSessionResuming(session: CastSession, id: String) = report("SESSION_RESUMING")
        override fun onSessionResumed(session: CastSession, suspended: Boolean) = connected(session, "SESSION_RESUMED")
        override fun onSessionResumeFailed(session: CastSession, error: Int) = failed("SESSION_RESUME_FAILED", error)
        override fun onSessionSuspended(session: CastSession, reason: Int) = failed("SESSION_SUSPENDED", reason)
    }

    private val media = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val status = client?.mediaStatus ?: return
            report(playerState(status))
        }
    }

    init {
        castContext.sessionManager.addSessionManagerListener(sessions, CastSession::class.java)
    }

    val positionMs get() = client?.approximateStreamPosition ?: 0L
    val durationMs get() = client?.streamDuration ?: 0L

    fun startScan() {
        val selector = castContext.mergedSelector ?: return
        router.addCallback(selector, routes, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        update()
    }

    fun stopScan() = router.removeCallback(routes)

    /** Connects to the device with the name [device]. Then loads [url]. */
    fun play(device: String, url: String, type: String, title: String, loadId: Int) {
        pendingLoad = { load(url, type, title, loadId) }
        val current = castContext.sessionManager.currentCastSession
        if (current?.isConnected == true && current.castDevice?.friendlyName == device) {
            connected(current, "SESSION_ALREADY_OPEN")
        } else {
            target = device
            report("SEARCHING")
            update()
        }
    }

    fun stop() {
        target = null
        pendingLoad = null
        castContext.sessionManager.endCurrentSession(true)
    }

    private fun update() {
        val selector = castContext.mergedSelector ?: return
        val found = router.routes.filter { it.matchesSelector(selector) && !it.isDefault }.mapNotNull { route ->
            val device = CastDevice.getFromBundle(route.extras) ?: return@mapNotNull null
            // Audio-only devices and groups cannot show video.
            if (!device.hasCapability(CastDevice.CAPABILITY_VIDEO_OUT)) return@mapNotNull null
            route to device.friendlyName
        }
        val names = found.map { it.second }.distinct().sorted()
        if (names != devices.value) {
            AppLog.info("Video Cast devices found: $names")
            devices.value = names
        }
        val match = found.firstOrNull { it.second == target } ?: return
        target = null
        AppLog.info("Select Cast device ${match.second}")
        router.selectRoute(match.first)
    }

    private fun connected(session: CastSession, state: String) {
        client?.unregisterCallback(media)
        client = session.remoteMediaClient?.also { it.registerCallback(media) }
        report(state)
        pendingLoad?.invoke()
        pendingLoad = null
    }

    private fun load(url: String, type: String, title: String, loadId: Int) {
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply { putString(MediaMetadata.KEY_TITLE, title) }
        val info = MediaInfo.Builder(url)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(type)
            .setMetadata(metadata)
            .build()
        val request = MediaLoadRequestData.Builder()
            .setMediaInfo(info)
            .setAutoplay(true)
            .setCustomData(JSONObject().put("loadId", loadId))
            .build()
        client?.load(request)?.setResultCallback { result ->
            AppLog.info("Cast load result: ${result.status.statusCode} ${result.status.statusMessage.orEmpty()}")
        }
    }

    private fun report(state: String) = onState(state)

    /** The reason is a value of CastReasonCodes. */
    private fun failed(event: String, code: Int) {
        val reason = castContext.getCastReasonCodeForCastStatusCode(code)
        report("$event($code reason=$reason)")
    }

    private fun playerState(status: MediaStatus) = when (status.playerState) {
        MediaStatus.PLAYER_STATE_PLAYING -> "PLAYING"
        MediaStatus.PLAYER_STATE_PAUSED -> "PAUSED"
        MediaStatus.PLAYER_STATE_BUFFERING -> "BUFFERING"
        MediaStatus.PLAYER_STATE_LOADING -> "LOADING"
        MediaStatus.PLAYER_STATE_IDLE -> "IDLE_" + when (status.idleReason) {
            MediaStatus.IDLE_REASON_FINISHED -> "FINISHED"
            MediaStatus.IDLE_REASON_CANCELED -> "CANCELED"
            MediaStatus.IDLE_REASON_INTERRUPTED -> "INTERRUPTED"
            MediaStatus.IDLE_REASON_ERROR -> "ERROR"
            else -> "NONE"
        }
        else -> "UNKNOWN"
    }

    companion object {
        private var instance: CastController? = null

        fun get(context: Context, ready: (CastController) -> Unit, failed: (Exception) -> Unit) {
            instance?.let { return ready(it) }
            val app = context.applicationContext
            CastContext.getSharedInstance(app, app.mainExecutorCompat())
                .addOnSuccessListener { cast ->
                    ready(instance ?: CastController(cast, app).also { instance = it })
                }
                .addOnFailureListener(failed)
        }

        private fun Context.mainExecutorCompat() = androidx.core.content.ContextCompat.getMainExecutor(this)
    }
}
