package com.tenaciouscast.core

enum class Phase { IDLE, PREPARING, CONNECTING, LOADING, ACTIVE, INTERRUPTED }

enum class PauseCause { USER, EXTERNAL, TV_OFF }

enum class EndCause { FINISHED, STOPPED_BY_USER, STOPPED_ON_TV, TIMEOUT }

sealed interface Problem {
    data class Source(val error: SourceException) : Problem

    /** All connection attempts failed. */
    data object ConnectionFailed : Problem
    data object ConnectionLost : Problem

    /** The Chromecast refused the video or stopped with an error. */
    data object PlaybackFailed : Problem
    data object TvOff : Problem
}

/** The user intent. After a failure, the app goes back to it. */
data class PlaybackIntent(val video: VideoRef, val target: CastTarget, val positionMs: Long, val play: Boolean)

enum class Timer { CONNECT_RETRY, CONNECT_LIMIT, LOAD_LIMIT, RELEASE }

/** All times come from the clock of the controller. */
data class PlaybackState(
    val phase: Phase = Phase.IDLE,
    val intent: PlaybackIntent? = null,
    val media: PreparedMedia? = null,
    val requestId: Int = 0,
    val connectionId: Int = 0,
    val loadId: Int = 0,
    /** True from the "connected" event to the end of the connection. */
    val connected: Boolean = false,
    val failedAttempts: Int = 0,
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
    val isMoving get() = phase == Phase.ACTIVE && player == PlayerState.PLAYING && pause == null

    fun positionMs(nowMs: Long): Long {
        val known = intent?.positionMs ?: 0
        if (!isMoving) return known
        return (known + (nowMs - positionAtMs).coerceAtLeast(0)).coerceAtMost(durationMs ?: Long.MAX_VALUE)
    }
}

sealed interface PlaybackEvent {
    data class Start(val video: VideoRef, val target: CastTarget, val positionMs: Long = 0) : PlaybackEvent
    data object Play : PlaybackEvent
    data object Pause : PlaybackEvent
    data class SeekTo(val positionMs: Long) : PlaybackEvent
    data class SeekBy(val deltaMs: Long) : PlaybackEvent
    data object Stop : PlaybackEvent

    /** Goes back to the intent after an interruption. */
    data object Retry : PlaybackEvent

    data class Prepared(val requestId: Int, val media: PreparedMedia) : PlaybackEvent
    data class PreparationFailed(val requestId: Int, val error: SourceException) : PlaybackEvent
    data class Cast(val event: CastEvent) : PlaybackEvent
    data class TimerEnded(val timer: Timer, val serial: Int) : PlaybackEvent
}

sealed interface PlaybackCommand {
    data class Prepare(val requestId: Int, val video: VideoRef) : PlaybackCommand
    data object Release : PlaybackCommand
    data class Connect(val connectionId: Int, val target: CastTarget) : PlaybackCommand
    data class Disconnect(val stopReceiver: Boolean) : PlaybackCommand
    data class Load(val loadId: Int, val media: PreparedMedia, val startMs: Long, val autoplay: Boolean) :
        PlaybackCommand
    data object Play : PlaybackCommand
    data object Pause : PlaybackCommand
    data class Seek(val positionMs: Long) : PlaybackCommand
    data class StartTimer(val timer: Timer, val serial: Int, val delayMs: Long) : PlaybackCommand
}

data class Step(val state: PlaybackState, val commands: List<PlaybackCommand>)
