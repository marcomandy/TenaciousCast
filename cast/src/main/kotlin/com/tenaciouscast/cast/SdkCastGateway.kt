package com.tenaciouscast.cast

import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastReasonCodes
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.tenaciouscast.core.CastEvent
import com.tenaciouscast.core.CastGateway
import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.ConnectMode
import com.tenaciouscast.core.DisconnectReason
import com.tenaciouscast.core.IdleReason
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.PlayerState
import com.tenaciouscast.core.PreparedMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Controls a Chromecast with the Cast SDK. The SDK must see the device first. Use it only from the main thread. */
internal class SdkCastGateway(
    private val scope: CoroutineScope,
    private val sdk: CastSdk,
    private val senderMark: String,
    private val log: Log,
) : CastGateway {
    private val channel = Channel<CastEvent>(Channel.UNLIMITED)
    override val events = channel.receiveAsFlow()

    private var id = 0
    private var isActive = false
    private var cast: CastContext? = null
    private var session: CastSession? = null
    private var client: RemoteMediaClient? = null
    private var start: Job? = null
    private var poll: Job? = null
    private var suspension: Job? = null

    private val sessions = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {
            if (isActive) this@SdkCastGateway.session = session
        }

        override fun onSessionStarted(session: CastSession, sessionId: String) = attach(session)
        override fun onSessionStartFailed(session: CastSession, error: Int) = ended(session, "start failed", error)
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionEnded(session: CastSession, error: Int) = ended(session, "ended", error)
        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = resumed(session)
        override fun onSessionResumeFailed(session: CastSession, error: Int) = ended(session, "resume failed", error)
        override fun onSessionSuspended(session: CastSession, reason: Int) = suspended(session, reason)
    }

    private val media = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() = report()
    }

    private val device = object : Cast.Listener() {
        override fun onActiveInputStateChanged(state: Int) = reportTv()
        override fun onStandbyStateChanged(state: Int) = reportTv()
        override fun onApplicationDisconnected(statusCode: Int) {
            log.info("Cast application disconnected: ${CastStatusCodes.getStatusCodeString(statusCode)}")
        }
    }

    /** The SDK cannot join a player without a launch. Thus it ignores [mode]. */
    override fun connect(connectionId: Int, target: CastTarget, mode: ConnectMode) {
        disconnect(stopReceiver = false)
        id = connectionId
        isActive = true
        start = scope.launch {
            val context = cast ?: sdk.context()?.also {
                cast = it
                it.sessionManager.addSessionManagerListener(sessions, CastSession::class.java)
            }
            val route = sdk.route(target.castId)
            if (context == null || route == null) return@launch end(DisconnectReason.LOST, "The Cast SDK does not see the device")
            route.select()
        }
    }

    override fun disconnect(stopReceiver: Boolean) {
        if (!isActive) return
        release()
        cast?.sessionManager?.endCurrentSession(stopReceiver)
    }

    private fun release() {
        isActive = false
        start?.cancel()
        poll?.cancel()
        suspension?.cancel()
        client?.unregisterCallback(media)
        client = null
        session?.removeCastListener(device)
        session = null
    }

    private fun attach(started: CastSession) {
        if (!isActive || started !== session) return
        val remote = started.remoteMediaClient ?: return end(DisconnectReason.LOST, "The session has no media client")
        client = remote.also { it.registerCallback(media) }
        started.addCastListener(device)
        channel.trySend(CastEvent.Connected(id))
        reportTv()
        poll = scope.launch {
            while (true) {
                delay(POLL_MILLIS)
                requestStatus()
            }
        }
    }

    private fun suspended(suspended: CastSession, reason: Int) {
        if (!isActive || suspended !== session) return
        log.info("The Cast session is suspended: reason=$reason")
        suspension?.cancel()
        suspension = scope.launch {
            delay(RESUME_MILLIS)
            ended(suspended, "suspended", reason)
        }
    }

    private fun resumed(resumed: CastSession) {
        if (!isActive || resumed !== session) return
        log.info("The Cast SDK resumed the session")
        suspension?.cancel()
        suspension = null
        client?.unregisterCallback(media)
        client = resumed.remoteMediaClient?.also { it.registerCallback(media) }
        requestStatus()
    }

    /** The SDK does not call [media] if the status did not change. But each reply shows that the Chromecast responds. */
    private fun requestStatus() {
        val asked = client ?: return
        asked.requestStatus().setResultCallback { if (it.status.isSuccess && asked === client) report() }
    }

    private fun ended(ended: CastSession, event: String, code: Int) {
        if (!isActive || ended !== session) return
        val reason = cast?.getCastReasonCodeForCastStatusCode(code)
        end(disconnectReason(reason, isSuspended = suspension?.isActive == true), "Session $event: code=$code reason=$reason")
    }

    private fun end(reason: DisconnectReason, detail: String) {
        val connection = id
        release()
        // The SDK must not resume a suspended session by itself. The player on the TV stays open.
        cast?.sessionManager?.endCurrentSession(false)
        channel.trySend(CastEvent.Disconnected(connection, reason, detail))
    }

    override fun load(loadId: Int, media: PreparedMedia, startMs: Long, autoplay: Boolean) {
        val connection = id
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE)
        metadata.putString(MediaMetadata.KEY_TITLE, media.title)
        val info = MediaInfo.Builder(media.url)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(media.contentType)
            .setMetadata(metadata)
            // Each status contains this data again.
            .setCustomData(JSONObject().put("loadId", loadId).put("sender", senderMark))
            .build()
        val request = MediaLoadRequestData.Builder()
            .setMediaInfo(info).setAutoplay(autoplay).setCurrentTime(startMs).build()
        client?.load(request)?.setResultCallback { result ->
            val code = result.status.statusCode
            log.info("Cast load result: load=$loadId code=$code")
            // A new load or a disconnection cancels the old load. This is not an error.
            val isError = code == CastStatusCodes.FAILED || code == CastStatusCodes.INVALID_REQUEST
            if (isError) channel.trySend(CastEvent.LoadFailed(connection, loadId, "code=$code"))
        }
    }

    override fun play() {
        client?.play()
    }

    override fun pause() {
        client?.pause()
    }

    override fun seek(positionMs: Long) {
        client?.seek(MediaSeekOptions.Builder().setPosition(positionMs).build())
    }

    private fun report() {
        val remote = client ?: return
        val status = remote.mediaStatus ?: return
        val mark = status.mediaInfo?.customData
        val loadId = mark?.takeIf { it.optString("sender") == senderMark }?.optInt("loadId")
        val player = when (status.playerState) {
            MediaStatus.PLAYER_STATE_PLAYING -> PlayerState.PLAYING
            MediaStatus.PLAYER_STATE_PAUSED -> PlayerState.PAUSED
            MediaStatus.PLAYER_STATE_BUFFERING -> PlayerState.BUFFERING
            MediaStatus.PLAYER_STATE_LOADING -> PlayerState.LOADING
            MediaStatus.PLAYER_STATE_IDLE -> PlayerState.IDLE
            else -> return
        }
        val idle = when (status.idleReason) {
            MediaStatus.IDLE_REASON_FINISHED -> IdleReason.FINISHED
            MediaStatus.IDLE_REASON_CANCELED -> IdleReason.CANCELED
            MediaStatus.IDLE_REASON_INTERRUPTED -> IdleReason.INTERRUPTED
            MediaStatus.IDLE_REASON_ERROR -> IdleReason.ERROR
            else -> null
        }
        channel.trySend(
            CastEvent.Media(
                id, loadId, player, idle.takeIf { player == PlayerState.IDLE }, remote.approximateStreamPosition,
                remote.streamDuration.takeIf { it > 0 },
            ),
        )
    }

    private fun reportTv() {
        val current = session ?: return
        val event = try {
            CastEvent.TvState(
                id,
                standby = when (current.standbyState) {
                    Cast.STANDBY_STATE_YES -> true
                    Cast.STANDBY_STATE_NO -> false
                    else -> null
                },
                activeInput = when (current.activeInputState) {
                    Cast.ACTIVE_INPUT_STATE_YES -> true
                    Cast.ACTIVE_INPUT_STATE_NO -> false
                    else -> null
                },
            )
        } catch (e: IllegalStateException) {
            return log.error("The TV state is not available", e)
        }
        channel.trySend(event)
    }

    private companion object {
        const val POLL_MILLIS = 10_000L
        const val RESUME_MILLIS = 15_000L
    }
}

/**
 * The Google Home app and a different Cast app give the first two reasons. All others are failures.
 * When the phone loses the network, the SDK suspends the session and then reports that casting stopped.
 */
internal fun disconnectReason(castReason: Int?, isSuspended: Boolean = false) = when (castReason) {
    CastReasonCodes.RECEIVER_APP_NOT_RUNNING -> DisconnectReason.CLOSED
    CastReasonCodes.CASTING_STOPPED -> if (isSuspended) DisconnectReason.LOST else DisconnectReason.CLOSED
    else -> DisconnectReason.LOST
}
