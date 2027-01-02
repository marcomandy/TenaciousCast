package com.tenaciouscast.core

enum class Phase {
    IDLE, PREPARING, CONNECTING, LOADING, ACTIVE,

    /** Between two recovery attempts. An attempt uses the phases from [PREPARING] to [ACTIVE]. */
    RECOVERING,

    /** The automatic recovery ended, or it is slow. The user can try again. */
    WAITING,
}

enum class PauseCause { USER, EXTERNAL, TV_OFF }

enum class EndCause { FINISHED, STOPPED_BY_USER, STOPPED_ON_TV, TIMEOUT }

sealed interface Problem {
    data class Source(val error: SourceException) : Problem

    data object ConnectionFailed : Problem
    data object ConnectionLost : Problem

    /** The Chromecast refused the video or stopped with an error. */
    data object PlaybackFailed : Problem

    /** The position did not change during playback. */
    data object Stalled : Problem
    data object AddressChanged : Problem
    data object TvOff : Problem

    /** The player closed during a pause. */
    data object PlayerClosed : Problem

    /** Android stopped the process. */
    data object ProcessKilled : Problem

    /** The next video was ready too late for an automatic start. */
    data object ReadyLate : Problem
}

/** The user intent. After a failure, the app goes back to it. */
data class PlaybackIntent(val video: VideoRef, val target: CastTarget, val positionMs: Long, val play: Boolean)

/** The data that permits a recovery after a process kill. */
data class SavedPlayback(
    val intent: PlaybackIntent,
    val loadId: Int,
    val pause: PauseCause?,
    val durationMs: Long?,
    val queue: List<VideoRef> = emptyList(),
    val autoplay: Boolean = true,
    val isLoaded: Boolean = true,
    val isAutomatic: Boolean = false,
)

/** [needsReload] means that the player on the TV cannot continue. If not, the app attaches to it. */
data class Recovery(
    val startedAtMs: Long,
    val attempts: Int = 0,
    val needsReload: Boolean = false,
    val isAutomatic: Boolean = true,
    /** The user possibly stopped the video. The first reply of the Chromecast decides. */
    val isStopPossible: Boolean = false,
)

enum class Timer { RETRY, CONNECT_LIMIT, LOAD_LIMIT, STALL, RELEASE }

/** All times come from the clock of the controller. */
data class PlaybackState(
    val phase: Phase = Phase.IDLE,
    val intent: PlaybackIntent? = null,
    /** The videos after the current one. */
    val queue: List<VideoRef> = emptyList(),
    /** At the end of a video, the next one starts. */
    val autoplay: Boolean = true,
    /** The start position is not known. The preparation reads it. */
    val needsPosition: Boolean = false,
    /** The app loaded this video. False means that [loadId] is the ID of an older video. */
    val isLoaded: Boolean = false,
    /** The start position of the last load. */
    val startMs: Long = 0,
    /** The video advanced, or the user selected a position. Before this, the app records no position. */
    val hasPosition: Boolean = false,
    val recordedAtMs: Long? = null,
    val media: PreparedMedia? = null,
    /** The conversion before the load. Null if there is no conversion. */
    val preparation: MediaProgress? = null,
    /** The video started because the previous one ended, not because the user selected it. */
    val isAutomatic: Boolean = false,
    val preparedSinceMs: Long = 0,
    /** The player refused the actions below this one. */
    val minimum: MediaAction = MediaAction.DIRECT,
    /** The app asked for the preparation of this video. */
    val askedNext: VideoRef? = null,
    val nextPreparation: NextPreparation? = null,
    val requestId: Int = 0,
    val connectionId: Int = 0,
    val loadId: Int = 0,
    /** True from the "connected" event to the end of the connection. */
    val connected: Boolean = false,
    /** Not null from a failure to the next progress of the video. */
    val recovery: Recovery? = null,
    /** Our player was open on the TV during this playback. */
    val hadPlayer: Boolean = false,
    /** The last position that the Chromecast sent. */
    val seenPositionMs: Long? = null,
    /** The video advanced after the last load. */
    val hasProgress: Boolean = false,
    val heardAtMs: Long = 0,
    /** The start of the stall check. */
    val watchedAtMs: Long = 0,
    /** The time of a failure during playback. The TV can continue from its buffer. */
    val lostAtMs: Long? = null,
    val failedPositionMs: Long = 0,
    val failures: Int = 0,
    /** The phone address. Null means no network. */
    val host: String? = null,
    val player: PlayerState? = null,
    val positionAtMs: Long = 0,
    val durationMs: Long? = null,
    val pause: PauseCause? = null,
    val pausedAtMs: Long = 0,
    val problem: Problem? = null,
    val end: EndCause? = null,
    val tv: CastEvent.TvState? = null,
    /** The app sent play (true) or pause (false), and the Chromecast did not confirm it. */
    val expectedPlay: Boolean? = null,
    val expectedUntilMs: Long = 0,
    val seekUntilMs: Long = 0,
    val timers: Map<Timer, Int> = emptyMap(),
    val timerSerial: Int = 0,
) {
    val isInterrupted get() = phase == Phase.RECOVERING || phase == Phase.WAITING
    val isMoving get() = phase == Phase.ACTIVE && player == PlayerState.PLAYING && pause == null

    fun positionMs(nowMs: Long): Long {
        val known = intent?.positionMs ?: 0
        if (!isMoving) return known
        return (known + (nowMs - positionAtMs).coerceAtLeast(0)).coerceAtMost(durationMs ?: Long.MAX_VALUE)
    }
}

sealed interface PlaybackEvent {
    /** Null [positionMs] means the saved position. */
    data class Start(val video: VideoRef, val target: CastTarget, val positionMs: Long? = null) : PlaybackEvent

    /** The videos after [video]. Has no effect if a different video plays now. */
    data class Queue(val video: VideoRef, val next: List<VideoRef>) : PlaybackEvent {
        override fun toString() = "Queue(${next.size})"
    }

    /** Starts the next video of the queue. */
    data object Next : PlaybackEvent
    data class Autoplay(val enabled: Boolean) : PlaybackEvent
    data object Play : PlaybackEvent
    data object Pause : PlaybackEvent
    data class SeekTo(val positionMs: Long) : PlaybackEvent
    data class SeekBy(val deltaMs: Long) : PlaybackEvent
    data object Stop : PlaybackEvent

    /** Starts the next recovery attempt now. */
    data object Retry : PlaybackEvent

    /** Continues after a process kill. */
    data class Restore(val saved: SavedPlayback) : PlaybackEvent

    /** The phone has a new address, or no address. */
    data class Network(val host: String?) : PlaybackEvent

    /** [positionMs] is the saved position, if the command asked for it. */
    data class Prepared(val requestId: Int, val media: PreparedMedia, val positionMs: Long? = null) : PlaybackEvent
    data class PreparationProgress(val requestId: Int, val progress: MediaProgress) : PlaybackEvent
    data class NextStatus(val video: VideoRef, val status: NextPreparation) : PlaybackEvent
    data class PreparationFailed(val requestId: Int, val error: SourceException) : PlaybackEvent
    data class Cast(val event: CastEvent) : PlaybackEvent

    /** [dataIdleMs] is the time since the HTTP server sent data. */
    data class TimerEnded(val timer: Timer, val serial: Int, val dataIdleMs: Long? = null) : PlaybackEvent
}

sealed interface PlaybackCommand {
    data class Prepare(val requestId: Int, val request: MediaRequest, val needsPosition: Boolean) : PlaybackCommand

    /** Null stops the preparation of the next video. */
    data class PrepareNext(val request: MediaRequest?) : PlaybackCommand
    data object Release : PlaybackCommand

    /** Saves the position in the history. */
    data class Record(
        val video: VideoRef, val positionMs: Long, val durationMs: Long?, val isFinished: Boolean, val sizeBytes: Long,
    ) : PlaybackCommand
    data class Connect(val connectionId: Int, val target: CastTarget, val mode: ConnectMode) : PlaybackCommand
    data class Disconnect(val stopReceiver: Boolean) : PlaybackCommand
    data class Load(val loadId: Int, val media: PreparedMedia, val startMs: Long, val autoplay: Boolean) :
        PlaybackCommand
    data object Play : PlaybackCommand
    data object Pause : PlaybackCommand
    data class Seek(val positionMs: Long) : PlaybackCommand
    data class StartTimer(val timer: Timer, val serial: Int, val delayMs: Long) : PlaybackCommand
}

data class Step(val state: PlaybackState, val commands: List<PlaybackCommand>)
