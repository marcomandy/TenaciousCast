package com.tenaciouscast.core

import kotlinx.coroutines.flow.Flow

/** [castId] is the key. The name is only a label. */
data class CastTarget(val castId: String, val name: String)

/**
 * Controls one Chromecast. The rest of the app does not know which implementation is active.
 * All functions return immediately. Call them from the main thread. The results come as [events].
 * One collector reads [events]. They are in order, and the gateway does not drop them.
 */
interface CastGateway {
    val events: Flow<CastEvent>

    /** Closes the previous connection first, with no event. */
    fun connect(connectionId: Int, target: CastTarget, mode: ConnectMode = ConnectMode.NEW)

    /** [stopReceiver] also closes the player on the TV. Gives no event. */
    fun disconnect(stopReceiver: Boolean)

    fun load(loadId: Int, media: PreparedMedia, startMs: Long, autoplay: Boolean)
    fun play()
    fun pause()
    fun seek(positionMs: Long)
}

enum class ConnectMode {
    /** Opens our player. Replaces a different app. */
    NEW,

    /** Joins our player if it is open. Opens it on an idle TV. Does not replace a different app or video. */
    JOIN_OR_OPEN,

    /** Joins our player if it is open. Opens nothing. */
    JOIN,
}

enum class PlayerState { LOADING, BUFFERING, PLAYING, PAUSED, IDLE }

enum class IdleReason { FINISHED, CANCELED, INTERRUPTED, ERROR }

enum class DisconnectReason {
    /** The network, the Chromecast or the session failed. */
    LOST,

    /** Somebody closed our player, or started a different app. */
    CLOSED,

    /** The Cast SDK reports a stop, but the phone network can also be the cause. Ask the Chromecast. */
    UNCLEAR,

    /** Only for [ConnectMode.JOIN]: the TV is idle. */
    NO_PLAYER,
}

/** Each event has the ID of its connection. Thus the state machine can discard a late event. */
sealed interface CastEvent {
    val connectionId: Int

    /** [loadId] is the video of this app that the player has now. */
    data class Connected(override val connectionId: Int, val loadId: Int? = null) : CastEvent

    /** Also tells that a connection attempt failed. */
    data class Disconnected(
        override val connectionId: Int,
        val reason: DisconnectReason,
        val detail: String,
    ) : CastEvent

    /** Null [loadId] means that a different sender loaded the video. */
    data class Media(
        override val connectionId: Int,
        val loadId: Int?,
        val player: PlayerState,
        val idleReason: IdleReason?,
        val positionMs: Long,
        val durationMs: Long?,
    ) : CastEvent

    data class LoadFailed(override val connectionId: Int, val loadId: Int, val detail: String) : CastEvent

    /** Null means that the Chromecast does not know the value. */
    data class TvState(override val connectionId: Int, val standby: Boolean?, val activeInput: Boolean?) : CastEvent
}
