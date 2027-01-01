package com.tenaciouscast.core

import com.tenaciouscast.core.PlaybackCommand as Command
import com.tenaciouscast.core.PlaybackEvent as Event

/**
 * The state machine: state + event = new state + commands. It has no clock, no thread and no I/O.
 * Phase 3 adds the recovery. It replaces [interrupt]. The intent is already in the state.
 */
object PlaybackMachine {
    const val CONNECT_LIMIT_MS = 60_000L
    const val LOAD_LIMIT_MS = 45_000L
    const val RELEASE_MS = 30 * 60_000L
    const val TV_OFF_WINDOW_MS = 120_000L
    const val CONFIRM_MS = 5_000L
    const val SEEK_MS = 5_000L
    val RETRY_DELAYS_MS = listOf(1_000L, 2_000L)

    fun step(state: PlaybackState, event: Event, nowMs: Long): Step = Change(state, nowMs).run {
        handle(event)
        Step(next, commands)
    }

    private class Change(var next: PlaybackState, val now: Long) {
        val commands = mutableListOf<Command>()

        fun handle(event: Event) {
            when (event) {
                is Event.Start -> start(event)
                Event.Play -> play()
                Event.Pause -> pause()
                is Event.SeekTo -> seek(event.positionMs)
                is Event.SeekBy -> seek(next.positionMs(now) + event.deltaMs)
                Event.Stop -> if (next.phase != Phase.IDLE) end(EndCause.STOPPED_BY_USER, stopReceiver = true)
                Event.Retry -> if (next.phase == Phase.INTERRUPTED) retry()
                is Event.Prepared -> if (isCurrent(event.requestId)) prepared(event.media)
                is Event.PreparationFailed -> if (isCurrent(event.requestId)) interrupt(Problem.Source(event.error))
                is Event.Cast -> if (event.event.connectionId == next.connectionId) cast(event.event)
                is Event.TimerEnded -> if (next.timers[event.timer] == event.serial) timer(event.timer)
            }
        }

        private fun isCurrent(requestId: Int) = next.phase == Phase.PREPARING && requestId == next.requestId

        private fun start(event: Event.Start) {
            val sameDevice = next.connected && next.intent?.target?.castId == event.target.castId
            if (!sameDevice && next.phase != Phase.IDLE) commands += Command.Disconnect(stopReceiver = true)
            next = PlaybackState(
                requestId = next.requestId,
                loadId = next.loadId,
                // A new ID makes the events of the old device invalid.
                connectionId = if (sameDevice) next.connectionId else next.connectionId + 1,
                connected = sameDevice,
                tv = next.tv.takeIf { sameDevice },
                timerSerial = next.timerSerial,
                intent = PlaybackIntent(event.video, event.target, event.positionMs, play = true),
            )
            prepare()
        }

        private fun retry() {
            val intent = next.intent ?: return
            next = next.copy(
                intent = intent.copy(play = true), problem = null, pause = null, player = null, failedAttempts = 0,
                timers = emptyMap(),
            )
            prepare()
        }

        private fun prepare() {
            val intent = next.intent ?: return
            next = next.copy(phase = Phase.PREPARING, requestId = next.requestId + 1)
            commands += Command.Prepare(next.requestId, intent.video)
        }

        private fun prepared(media: PreparedMedia) {
            next = next.copy(media = media)
            if (next.connected) load() else connect()
        }

        private fun connect() {
            val intent = next.intent ?: return
            next = next.copy(phase = Phase.CONNECTING, connectionId = next.connectionId + 1, connected = false, tv = null)
            commands += Command.Connect(next.connectionId, intent.target)
            startTimer(Timer.CONNECT_LIMIT, CONNECT_LIMIT_MS)
        }

        private fun load() {
            val intent = next.intent ?: return
            val media = next.media ?: return
            next = next.copy(
                phase = Phase.LOADING, loadId = next.loadId + 1, player = null,
                expectedPlay = true.takeIf { intent.play }, expectedUntilMs = now + LOAD_LIMIT_MS,
                // The first status can have the position 0.
                seekUntilMs = now + LOAD_LIMIT_MS,
            )
            commands += Command.Load(next.loadId, media, intent.positionMs, intent.play)
            stopTimer(Timer.CONNECT_LIMIT)
            startTimer(Timer.LOAD_LIMIT, LOAD_LIMIT_MS)
        }

        private fun play() {
            when (next.phase) {
                Phase.INTERRUPTED -> retry()
                Phase.IDLE -> Unit
                else -> {
                    val wasPaused = next.pause != null
                    setIntent(play = true)
                    next = next.copy(pause = null)
                    stopTimer(Timer.RELEASE)
                    if (next.phase == Phase.ACTIVE && wasPaused) {
                        next = next.copy(positionAtMs = now)
                        send(Command.Play, expectPlay = true)
                    }
                }
            }
        }

        private fun pause() {
            if (next.phase == Phase.IDLE || next.phase == Phase.INTERRUPTED || next.pause != null) return
            setIntent(play = false, positionMs = next.positionMs(now))
            next = next.copy(pause = PauseCause.USER, pausedAtMs = now)
            startTimer(Timer.RELEASE, RELEASE_MS)
            // During the preparation, the load gets this value. During the load, the first status sends the command.
            if (next.phase == Phase.ACTIVE) send(Command.Pause, expectPlay = false)
        }

        private fun send(command: Command, expectPlay: Boolean) {
            commands += command
            next = next.copy(expectedPlay = expectPlay, expectedUntilMs = now + CONFIRM_MS)
        }

        private fun seek(positionMs: Long) {
            if (next.phase != Phase.ACTIVE) return
            val target = positionMs.coerceIn(0, next.durationMs ?: Long.MAX_VALUE)
            setIntent(positionMs = target)
            next = next.copy(positionAtMs = now, seekUntilMs = now + SEEK_MS)
            commands += Command.Seek(target)
        }

        private fun setIntent(play: Boolean? = null, positionMs: Long? = null) {
            val intent = next.intent ?: return
            next = next.copy(intent = intent.copy(play = play ?: intent.play, positionMs = positionMs ?: intent.positionMs))
        }

        private fun cast(event: CastEvent) {
            if (next.phase == Phase.IDLE || next.phase == Phase.INTERRUPTED) return
            when (event) {
                is CastEvent.Connected -> if (next.phase == Phase.CONNECTING) {
                    next = next.copy(connected = true)
                    load()
                }
                is CastEvent.Disconnected -> disconnected(event)
                is CastEvent.Media -> if (event.loadId == next.loadId) media(event)
                is CastEvent.LoadFailed ->
                    if (event.loadId == next.loadId && next.phase != Phase.PREPARING) interrupt(Problem.PlaybackFailed)
                is CastEvent.TvState -> tv(event)
            }
        }

        private fun disconnected(event: CastEvent.Disconnected) {
            next = next.copy(connected = false)
            when (next.phase) {
                // The next connection starts after the preparation.
                Phase.PREPARING -> Unit
                Phase.CONNECTING -> connectionFailed()
                Phase.LOADING ->
                    if (event.reason == DisconnectReason.CLOSED) end(EndCause.STOPPED_ON_TV, stopReceiver = false)
                    else connectionFailed()
                else -> when {
                    event.reason == DisconnectReason.CLOSED -> end(EndCause.STOPPED_ON_TV, stopReceiver = false)
                    isPossibleTvOff() -> tvOff()
                    else -> interrupt(Problem.ConnectionLost)
                }
            }
        }

        private fun connectionFailed() {
            val delay = RETRY_DELAYS_MS.getOrNull(next.failedAttempts)
            next = next.copy(connected = false, failedAttempts = next.failedAttempts + 1)
            if (delay == null) return interrupt(Problem.ConnectionFailed)
            commands += Command.Disconnect(stopReceiver = false)
            next = next.copy(phase = Phase.CONNECTING, connectionId = next.connectionId + 1)
            stopTimer(Timer.CONNECT_LIMIT)
            stopTimer(Timer.LOAD_LIMIT)
            startTimer(Timer.CONNECT_RETRY, delay)
        }

        private fun media(event: CastEvent.Media) {
            if (next.phase != Phase.LOADING && next.phase != Phase.ACTIVE) return
            if (event.player == PlayerState.IDLE) return idle(event)
            val previous = next
            next = next.copy(player = event.player, durationMs = event.durationMs ?: next.durationMs)
            if (event.player == PlayerState.LOADING) return
            // A status that is older than the seek has the old position.
            val target = previous.intent?.positionMs ?: 0
            val isOld = now < next.seekUntilMs && kotlin.math.abs(event.positionMs - target) > SEEK_MS
            if (!isOld) {
                setIntent(positionMs = event.positionMs)
                next = next.copy(positionAtMs = now, seekUntilMs = 0)
            }
            if (next.phase == Phase.LOADING) accepted()
            when (event.player) {
                PlayerState.PLAYING -> confirm(playing = true)
                PlayerState.PAUSED -> confirm(playing = false)
                else -> Unit
            }
        }

        private fun accepted() {
            next = next.copy(phase = Phase.ACTIVE, failedAttempts = 0)
            stopTimer(Timer.LOAD_LIMIT)
            // The user paused during the load.
            if (next.intent?.play == false && next.expectedPlay == true) send(Command.Pause, expectPlay = false)
        }

        private fun confirm(playing: Boolean) {
            val expected = next.expectedPlay
            if (expected != null && expected != playing && now < next.expectedUntilMs) return
            next = next.copy(expectedPlay = null)
            if (next.intent?.play == playing) return
            // Somebody used a different remote control.
            setIntent(play = playing)
            if (playing) {
                next = next.copy(pause = null)
                stopTimer(Timer.RELEASE)
            } else {
                next = next.copy(pause = PauseCause.EXTERNAL, pausedAtMs = now)
                startTimer(Timer.RELEASE, RELEASE_MS)
            }
        }

        private fun idle(event: CastEvent.Media) {
            when (event.idleReason) {
                IdleReason.FINISHED -> end(EndCause.FINISHED, stopReceiver = true)
                IdleReason.CANCELED -> end(EndCause.STOPPED_ON_TV, stopReceiver = false)
                // The ID is the current one. Thus a different sender loaded a video.
                IdleReason.INTERRUPTED -> end(EndCause.STOPPED_ON_TV, stopReceiver = false)
                IdleReason.ERROR -> interrupt(Problem.PlaybackFailed)
                // The player is idle for a short time before it starts.
                null -> Unit
            }
        }

        private fun tv(event: CastEvent.TvState) {
            val old = next.tv
            next = next.copy(
                tv = event.copy(standby = event.standby ?: old?.standby, activeInput = event.activeInput ?: old?.activeInput),
            )
            val wentOff = (old?.standby == false && event.standby == true) ||
                (old?.activeInput == true && event.activeInput == false)
            if (wentOff && isPossibleTvOff()) next = next.copy(pause = PauseCause.TV_OFF)
        }

        private fun isPossibleTvOff() = next.pause == PauseCause.TV_OFF ||
            (next.pause == PauseCause.EXTERNAL && now - next.pausedAtMs <= TV_OFF_WINDOW_MS)

        private fun tvOff() {
            next = next.copy(pause = PauseCause.TV_OFF)
            interrupt(Problem.TvOff)
        }

        /** Keeps the video available, because the Chromecast can still play it. */
        private fun interrupt(problem: Problem) {
            val position = next.positionMs(now)
            setIntent(positionMs = position)
            commands += Command.Disconnect(stopReceiver = false)
            next = next.copy(
                phase = Phase.INTERRUPTED, problem = problem, connected = false, player = null, expectedPlay = null,
                connectionId = next.connectionId + 1, timers = emptyMap(),
            )
            startTimer(Timer.RELEASE, RELEASE_MS)
        }

        private fun end(cause: EndCause, stopReceiver: Boolean) {
            commands += Command.Disconnect(stopReceiver)
            commands += Command.Release
            next = PlaybackState(
                requestId = next.requestId + 1, connectionId = next.connectionId + 1, loadId = next.loadId,
                timerSerial = next.timerSerial, end = cause,
                // The UI shows the last video.
                intent = next.intent?.copy(positionMs = next.positionMs(now), play = false),
                durationMs = next.durationMs,
            )
        }

        private fun timer(timer: Timer) {
            stopTimer(timer)
            when (timer) {
                Timer.CONNECT_RETRY -> if (next.phase == Phase.CONNECTING) connect()
                Timer.CONNECT_LIMIT -> if (next.phase == Phase.CONNECTING) connectionFailed()
                Timer.LOAD_LIMIT -> if (next.phase == Phase.LOADING) interrupt(Problem.PlaybackFailed)
                // After an interruption, the video can still play. Do not close the player.
                Timer.RELEASE -> end(EndCause.TIMEOUT, stopReceiver = next.phase != Phase.INTERRUPTED)
            }
        }

        private fun startTimer(timer: Timer, delayMs: Long) {
            val serial = next.timerSerial + 1
            next = next.copy(timers = next.timers + (timer to serial), timerSerial = serial)
            commands += Command.StartTimer(timer, serial, delayMs)
        }

        /** The controller does not have to stop the timer. An old serial number has no effect. */
        private fun stopTimer(timer: Timer) {
            next = next.copy(timers = next.timers - timer)
        }
    }
}
