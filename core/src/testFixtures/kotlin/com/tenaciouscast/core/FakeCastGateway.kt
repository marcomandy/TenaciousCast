package com.tenaciouscast.core

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

/** Records the commands. The test sends the events. */
class FakeCastGateway : CastGateway {
    private val channel = Channel<CastEvent>(Channel.UNLIMITED)
    override val events = channel.receiveAsFlow()
    val calls = mutableListOf<String>()
    var connectionId = 0
        private set
    var loadId = 0
        private set

    fun emit(event: CastEvent) {
        channel.trySend(event)
    }

    fun connected(id: Int = connectionId, load: Int? = null) = emit(CastEvent.Connected(id, load))

    /** The player has a video from before a process kill. */
    fun restored(load: Int) {
        loadId = load
    }

    fun noPlayer(id: Int = connectionId) = emit(CastEvent.Disconnected(id, DisconnectReason.NO_PLAYER, "test"))

    fun lost(id: Int = connectionId) = emit(CastEvent.Disconnected(id, DisconnectReason.LOST, "test"))

    fun unclear(id: Int = connectionId) = emit(CastEvent.Disconnected(id, DisconnectReason.UNCLEAR, "test"))

    fun closed(id: Int = connectionId) = emit(CastEvent.Disconnected(id, DisconnectReason.CLOSED, "test"))

    fun media(
        player: PlayerState,
        positionMs: Long = 0,
        idle: IdleReason? = null,
        load: Int? = loadId,
        connection: Int = connectionId,
    ) = emit(CastEvent.Media(connection, load, player, idle, positionMs, 600_000))

    fun tv(standby: Boolean?, activeInput: Boolean? = null) =
        emit(CastEvent.TvState(connectionId, standby, activeInput))

    override fun connect(connectionId: Int, target: CastTarget, mode: ConnectMode) {
        this.connectionId = connectionId
        calls += "connect ${target.castId}" + if (mode == ConnectMode.NEW) "" else " $mode"
    }

    override fun disconnect(stopReceiver: Boolean) {
        calls += "disconnect $stopReceiver"
    }

    override fun load(loadId: Int, media: PreparedMedia, startMs: Long, autoplay: Boolean) {
        this.loadId = loadId
        calls += "load $startMs $autoplay"
    }

    override fun play() {
        calls += "play"
    }

    override fun pause() {
        calls += "pause"
    }

    override fun seek(positionMs: Long) {
        calls += "seek $positionMs"
    }
}
