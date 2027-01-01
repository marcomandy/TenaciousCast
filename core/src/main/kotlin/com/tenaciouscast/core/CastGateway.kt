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
    fun connect(connectionId: Int, target: CastTarget)

    /** [stopReceiver] also closes the player on the TV. Gives no event. */
    fun disconnect(stopReceiver: Boolean)

    fun load(loadId: Int, media: PreparedMedia, startMs: Long, autoplay: Boolean)
    fun play()
    fun pause()
    fun seek(positionMs: Long)
}

enum class PlayerState { LOADING, BUFFERING, PLAYING, PAUSED, IDLE }

enum class IdleReason { FINISHED, CANCELED, INTERRUPTED, ERROR }

enum class DisconnectReason {
    /** The network, the Chromecast or the session failed. */
    LOST,

    /** Somebody closed our player, or started a different app. */
    CLOSED,
}

/** Each event has the ID of its connection. Thus the state machine can discard a late event. */
sealed interface CastEvent {
    val connectionId: Int

    data class Connected(override val connectionId: Int) : CastEvent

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
