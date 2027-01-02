package com.tenaciouscast.core

import com.tenaciouscast.core.PlaybackCommand as Command
import com.tenaciouscast.core.PlaybackEvent as Event
import kotlin.math.abs

/**
 * The state machine: state + event = new state + commands. It has no clock, no thread and no I/O.
 * After a failure, the recovery prepares the video again, connects and then attaches or loads.
 */
object PlaybackMachine {
    const val CONNECT_LIMIT_MS = 60_000L
    const val LOAD_LIMIT_MS = 45_000L
    const val RELEASE_MS = 30 * 60_000L
    const val TV_OFF_WINDOW_MS = 120_000L
    const val CONFIRM_MS = 5_000L
    const val SEEK_MS = 5_000L
    val RETRY_DELAYS_MS = listOf(1_000L, 2_000L, 5_000L, 10_000L)
    const val RECOVERY_LIMIT_MS = 10 * 60_000L
    const val WAITING_RETRY_MS = 60_000L
    const val STALL_MS = 20_000L
    const val SILENCE_MS = 15_000L
    const val SLOW_LIMIT_MS = 60_000L
    const val SLOW_CHECK_MS = 10_000L
    const val BACK_MS = 5_000L
    const val SAME_POSITION_MS = 30_000L
    const val MAXIMUM_FAILURES = 3
    const val RECORD_MS = 30_000L
    const val EARLY_END_MS = 30_000L
    const val LATE_MS = 30 * 60_000L

    fun step(state: PlaybackState, event: Event, nowMs: Long): Step = Change(state, nowMs).run {
        handle(event)
        Step(next, commands)
    }

    private class Change(var next: PlaybackState, val now: Long) {
        val commands = mutableListOf<Command>()

        fun handle(event: Event) {
            when (event) {
                is Event.Start -> start(event)
                is Event.Queue -> next.intent?.takeIf { it.video.isSameFile(event.video) }?.let {
                    next = next.copy(queue = event.next, intent = it.copy(video = event.video))
                }
                Event.Next -> if (next.phase != Phase.IDLE && next.queue.isNotEmpty()) {
                    record()
                    advance(isAutomatic = false)
                }
                is Event.Autoplay -> next = next.copy(autoplay = event.enabled)
                Event.Play -> play()
                Event.Pause -> pause()
                is Event.SeekTo -> seek(event.positionMs)
                is Event.SeekBy -> seek(next.positionMs(now) + event.deltaMs)
                Event.Stop -> if (next.phase != Phase.IDLE) end(EndCause.STOPPED_BY_USER, stopReceiver = true)
                Event.Retry -> retry()
                is Event.Restore -> if (next.phase == Phase.IDLE) restore(event.saved)
                is Event.Network -> network(event.host)
                is Event.Prepared -> if (isCurrent(event.requestId)) prepared(event.media, event.positionMs)
                is Event.PreparationProgress -> if (isCurrent(event.requestId)) preparing(event.progress)
                is Event.NextStatus -> if (next.askedNext?.isSameFile(event.video) == true) next = next.copy(nextPreparation = event.status)
                is Event.PreparationFailed -> if (isCurrent(event.requestId)) sourceFailed(event.error)
                is Event.Cast -> if (event.event.connectionId == next.connectionId) cast(event.event)
                is Event.TimerEnded -> if (next.timers[event.timer] == event.serial) timer(event.timer, event.dataIdleMs)
            }
        }

        private fun isCurrent(requestId: Int) = next.phase == Phase.PREPARING && requestId == next.requestId

        private fun start(event: Event.Start) {
            if (next.phase != Phase.IDLE) record()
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
                host = next.host,
                autoplay = next.autoplay,
                needsPosition = event.positionMs == null,
                intent = PlaybackIntent(event.video, event.target, event.positionMs ?: 0, play = true),
            )
            prepare()
        }

        /** Starts the next video of the queue on the same connection. */
        private fun advance(isAutomatic: Boolean) {
            val intent = next.intent ?: return
            next = PlaybackState(
                requestId = next.requestId, loadId = next.loadId, connectionId = next.connectionId,
                connected = next.connected, tv = next.tv, timerSerial = next.timerSerial, host = next.host,
                hadPlayer = next.hadPlayer, autoplay = next.autoplay, queue = next.queue.drop(1),
                needsPosition = true, heardAtMs = now, isAutomatic = isAutomatic, preparedSinceMs = now,
                intent = intent.copy(video = next.queue.first(), positionMs = 0, play = true),
            )
            prepare()
        }

        private fun finished() {
            record(isFinished = true)
            if (next.autoplay && next.queue.isNotEmpty()) advance(isAutomatic = true) else end(EndCause.FINISHED, stopReceiver = true)
        }

        /** A very short playback does not replace the saved position. */
        private fun record(isFinished: Boolean = false) {
            val intent = next.intent ?: return
            val position = next.positionMs(now)
            val isShort = next.recordedAtMs == null && position < Progress.MINIMUM_MS
            if (!isFinished && (!next.hasPosition || isShort)) return
            next = next.copy(recordedAtMs = now)
            commands += Command.Record(intent.video, position, next.durationMs, isFinished, next.media?.sizeBytes ?: 0)
        }

        private fun restore(saved: SavedPlayback) {
            next = PlaybackState(
                requestId = next.requestId, connectionId = next.connectionId, loadId = saved.loadId,
                timerSerial = next.timerSerial, host = next.host, intent = saved.intent, pause = saved.pause,
                durationMs = saved.durationMs, hadPlayer = true, hasProgress = true,
                queue = saved.queue, autoplay = saved.autoplay, isLoaded = saved.isLoaded, needsPosition = !saved.isLoaded,
                hasPosition = saved.isLoaded, isAutomatic = saved.isAutomatic && !saved.isLoaded, preparedSinceMs = now,
                lostAtMs = now.takeIf { saved.intent.play }, problem = Problem.ProcessKilled,
                recovery = Recovery(now),
            )
            if (!saved.intent.play) startTimer(Timer.RELEASE, RELEASE_MS)
            prepare()
        }

        private fun retry() {
            // There is no player to join. The user wants to see the video again.
            val isClosed = next.phase == Phase.WAITING && next.recovery?.isAutomatic == false &&
                (next.problem == Problem.PlayerClosed || next.problem == Problem.TvOff)
            if (isClosed) play() else if (next.isInterrupted) recoverNow()
        }

        /** The user or the network gives a reason for a new attempt. */
        private fun recoverNow() {
            val old = next.recovery
            next = next.copy(
                recovery = Recovery(now, needsReload = old?.needsReload == true),
                failures = if (next.phase == Phase.WAITING) 0 else next.failures,
                // The user started the video that was ready too late.
                isAutomatic = next.isAutomatic && next.problem != Problem.ReadyLate,
            )
            stopTimer(Timer.RETRY)
            if (next.intent?.play == true) stopTimer(Timer.RELEASE)
            prepare()
        }

        private fun network(host: String?) {
            if (host == next.host) return
            next = next.copy(host = host)
            val used = next.media?.host
            if (host == null || next.phase == Phase.IDLE) return
            if (used != null && host != used) addressChanged()
            if (next.phase == Phase.RECOVERING || (next.phase == Phase.WAITING && next.recovery?.isAutomatic == true)) {
                recoverNow()
            }
        }

        private fun addressChanged() {
            val recovery = next.recovery
            when {
                next.phase != Phase.PREPARING && !next.isInterrupted -> fail(Problem.AddressChanged, needsReload = true)
                recovery != null -> {
                    next = next.copy(recovery = recovery.copy(needsReload = true))
                    disconnect()
                    if (next.phase == Phase.PREPARING) prepare()
                }
            }
        }

        private fun sourceFailed(error: SourceException) {
            val problem = Problem.Source(error)
            // The player can still have data. Thus keep the connection.
            if (error is SourceException.Unreachable) fail(problem, keepConnection = true)
            else fail(problem, keepConnection = true, isPermanent = true)
        }

        private fun prepare() {
            val intent = next.intent ?: return
            next = next.copy(phase = Phase.PREPARING, requestId = next.requestId + 1, preparation = null)
            commands += Command.Prepare(next.requestId, MediaRequest(intent.video, intent.target, next.minimum), next.needsPosition)
        }

        /** A conversion is not a failure. Thus the time limit of the recovery starts after it. */
        private fun preparing(progress: MediaProgress) {
            next = next.copy(preparation = progress, recovery = next.recovery?.copy(startedAtMs = now))
        }

        private fun prepared(media: PreparedMedia, positionMs: Long?) {
            if (next.needsPosition && positionMs != null) setIntent(positionMs = positionMs)
            next = next.copy(media = media, needsPosition = next.needsPosition && positionMs == null, preparation = null)
            when {
                // The TV must not start by itself after a long time.
                next.isAutomatic && !next.isLoaded && now - next.preparedSinceMs > LATE_MS -> {
                    disconnect()
                    wait(Problem.ReadyLate, isAutomatic = false)
                }
                next.connected -> load()
                else -> connect()
            }
        }

        private fun connect() {
            val intent = next.intent ?: return
            next = next.copy(phase = Phase.CONNECTING, connectionId = next.connectionId + 1, connected = false, tv = null)
            val mode = when {
                !next.hadPlayer -> ConnectMode.NEW
                next.recovery?.isStopPossible == true -> ConnectMode.JOIN
                intent.play -> ConnectMode.JOIN_OR_OPEN
                else -> ConnectMode.JOIN
            }
            commands += Command.Connect(next.connectionId, intent.target, mode)
            startTimer(Timer.CONNECT_LIMIT, CONNECT_LIMIT_MS)
        }

        private fun load() {
            val intent = next.intent ?: return
            val media = next.media ?: return
            // Without progress after the last load, the position already contains the step back.
            val isReload = next.recovery != null && next.hasProgress && next.isLoaded
            val start = if (isReload) (intent.positionMs - BACK_MS).coerceAtLeast(0) else intent.positionMs
            setIntent(positionMs = start)
            next = next.copy(
                phase = Phase.LOADING, hadPlayer = true, isLoaded = true, startMs = start, hasProgress = false, loadId = next.loadId + 1, player = null, seenPositionMs = null, heardAtMs = now,
                expectedPlay = true.takeIf { intent.play }, expectedUntilMs = now + LOAD_LIMIT_MS,
                // The first status can have the position 0.
                seekUntilMs = now + LOAD_LIMIT_MS,
            )
            commands += Command.Load(next.loadId, media, start, intent.play)
            stopTimer(Timer.CONNECT_LIMIT)
            startTimer(Timer.LOAD_LIMIT, LOAD_LIMIT_MS)
        }

        private fun play() {
            val wasPaused = next.pause != null
            if (next.phase == Phase.IDLE) return
            setIntent(play = true)
            next = next.copy(pause = null)
            stopTimer(Timer.RELEASE)
            when {
                next.phase == Phase.ACTIVE -> if (wasPaused) {
                    next = next.copy(positionAtMs = now)
                    send(Command.Play, expectPlay = true)
                    watch()
                }
                next.phase == Phase.LOADING || next.recovery == null -> Unit
                else -> {
                    // The command goes out after the connection.
                    if (wasPaused) expect(play = true)
                    if (next.isInterrupted) recoverNow()
                }
            }
        }

        private fun pause() {
            if (next.phase == Phase.IDLE || next.phase == Phase.WAITING || next.pause != null) return
            setIntent(play = false, positionMs = next.positionMs(now))
            next = next.copy(pause = PauseCause.USER, pausedAtMs = now)
            record()
            startTimer(Timer.RELEASE, RELEASE_MS)
            stopTimer(Timer.STALL)
            // During the preparation, the load gets this value. During the load, the first status sends the command.
            if (next.phase == Phase.ACTIVE) send(Command.Pause, expectPlay = false)
            else if (next.phase != Phase.LOADING && next.recovery != null) expect(play = false)
        }

        private fun expect(play: Boolean) {
            next = next.copy(expectedPlay = play, expectedUntilMs = Long.MAX_VALUE)
        }

        private fun send(command: Command, expectPlay: Boolean) {
            commands += command
            next = next.copy(expectedPlay = expectPlay, expectedUntilMs = now + CONFIRM_MS)
        }

        private fun seek(positionMs: Long) {
            if (next.phase != Phase.ACTIVE) return
            val target = positionMs.coerceIn(0, next.durationMs ?: Long.MAX_VALUE)
            setIntent(positionMs = target)
            next = next.copy(positionAtMs = now, seekUntilMs = now + SEEK_MS, hasPosition = true)
            record()
            commands += Command.Seek(target)
            watch()
        }

        private fun setIntent(play: Boolean? = null, positionMs: Long? = null) {
            val intent = next.intent ?: return
            next = next.copy(intent = intent.copy(play = play ?: intent.play, positionMs = positionMs ?: intent.positionMs))
        }

        private fun cast(event: CastEvent) {
            if (next.phase == Phase.IDLE) return
            when (event) {
                is CastEvent.Connected -> if (next.phase == Phase.CONNECTING) connected(event.loadId)
                is CastEvent.Disconnected -> disconnected(event)
                is CastEvent.Media -> if (event.loadId == next.loadId && next.isLoaded) media(event)
                is CastEvent.LoadFailed ->
                    if (event.loadId == next.loadId && (next.phase == Phase.LOADING || next.phase == Phase.ACTIVE)) playerFailed()
                is CastEvent.TvState -> tv(event)
            }
        }

        private fun connected(loadId: Int?) {
            val couldEnd = next.hadPlayer && next.isLoaded && loadId == null && next.recovery?.needsReload == false
            next = next.copy(connected = true, hadPlayer = true)
            stopTimer(Timer.CONNECT_LIMIT)
            when {
                loadId != null && loadId == next.loadId && next.isLoaded && next.recovery?.needsReload == false -> attach()
                couldEnd && isCompleteByNow() -> finished()
                else -> load()
            }
        }

        private fun isCompleteByNow(): Boolean {
            val lostAt = next.lostAtMs ?: return false
            val duration = next.durationMs ?: return false
            return (next.intent?.positionMs ?: 0) + (now - lostAt) >= duration
        }

        /** The player on the TV still has our video. */
        private fun attach() {
            val command = next.expectedPlay
            next = next.copy(phase = Phase.ACTIVE, player = null, seenPositionMs = null, heardAtMs = now, seekUntilMs = 0)
            when (command) {
                true -> send(Command.Play, expectPlay = true)
                false -> send(Command.Pause, expectPlay = false)
                null -> Unit
            }
            watch()
        }

        private fun disconnected(event: CastEvent.Disconnected) {
            next = next.copy(connected = false)
            // The Chromecast closes an idle player after some minutes. A conversion can take longer.
            if (next.phase == Phase.PREPARING && next.preparation != null) return
            // Without a recovery, this is the time between two videos.
            val isJoin = next.hadPlayer && (next.recovery != null || !next.isLoaded)
            when {
                event.reason == DisconnectReason.NO_PLAYER && next.recovery?.isStopPossible == true ->
                    end(EndCause.STOPPED_ON_TV, stopReceiver = false)
                event.reason == DisconnectReason.NO_PLAYER ->
                    wait(if (next.pause == PauseCause.TV_OFF) Problem.TvOff else Problem.PlayerClosed, isAutomatic = false)
                event.reason == DisconnectReason.CLOSED && (next.phase == Phase.LOADING || next.phase == Phase.ACTIVE || isJoin) ->
                    end(EndCause.STOPPED_ON_TV, stopReceiver = false)
                next.phase == Phase.CONNECTING -> fail(Problem.ConnectionFailed)
                next.phase == Phase.LOADING -> connectionLost(event.reason)
                next.phase == Phase.ACTIVE -> if (isPossibleTvOff()) {
                    next = next.copy(pause = PauseCause.TV_OFF)
                    fail(Problem.TvOff)
                } else {
                    connectionLost(event.reason)
                }
                // The next connection starts after the preparation.
                else -> Unit
            }
        }

        private fun connectionLost(reason: DisconnectReason) {
            fail(Problem.ConnectionLost)
            next = next.copy(recovery = next.recovery?.copy(isStopPossible = reason == DisconnectReason.UNCLEAR))
        }

        private fun media(event: CastEvent.Media) {
            val isRecovering = next.isInterrupted || (next.phase == Phase.PREPARING && next.recovery != null)
            if (next.phase != Phase.LOADING && next.phase != Phase.ACTIVE && !isRecovering) return
            if (event.player == PlayerState.IDLE) return idle(event, isRecovering)
            val hasMoved = next.seenPositionMs?.let { it != event.positionMs } == true
            if (isRecovering) {
                // The player can continue by itself, for example when the drive replies again.
                val continues = (event.player == PlayerState.PLAYING && hasMoved) || event.player == PlayerState.PAUSED
                if (!continues) return
                next = next.copy(phase = Phase.ACTIVE, requestId = next.requestId + 1, expectedPlay = null)
                stopTimer(Timer.RETRY)
            }
            next = next.copy(heardAtMs = now, seenPositionMs = event.positionMs)
            val previous = next
            next = next.copy(player = event.player, durationMs = event.durationMs ?: next.durationMs)
            if (event.player == PlayerState.LOADING) return
            // A status that is older than the seek has the old position.
            val target = previous.intent?.positionMs ?: 0
            val isOld = now < next.seekUntilMs && abs(event.positionMs - target) > SEEK_MS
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
            if (event.player == PlayerState.PAUSED) recovered()
            if (event.player == PlayerState.PLAYING && hasMoved && !isOld) progress(event.positionMs)
        }

        private fun progress(positionMs: Long) {
            next = next.copy(hasProgress = true, hasPosition = true)
            if (now - (next.recordedAtMs ?: (now - RECORD_MS)) >= RECORD_MS) record()
            if (positionMs > next.failedPositionMs + SAME_POSITION_MS) next = next.copy(failures = 0)
            recovered()
            watch()
            askNext()
        }

        /** The next video gets its preparation only after the current video plays. */
        private fun askNext() {
            val intent = next.intent ?: return
            val wanted = next.queue.firstOrNull().takeIf { next.autoplay }
            if (wanted == next.askedNext) return
            next = next.copy(askedNext = wanted, nextPreparation = null)
            commands += Command.PrepareNext(wanted?.let { MediaRequest(it, intent.target) })
        }

        private fun recovered() {
            next = next.copy(recovery = null, problem = null, lostAtMs = null)
            if (next.pause == null) stopTimer(Timer.RELEASE)
        }

        /** Starts the stall check again. */
        private fun watch() {
            next = next.copy(watchedAtMs = now)
            if (next.phase == Phase.ACTIVE && next.pause == null) startTimer(Timer.STALL, STALL_MS) else stopTimer(Timer.STALL)
        }

        private fun stalled(dataIdleMs: Long?) {
            if (next.phase != Phase.ACTIVE || next.pause != null) return
            val isSlow = next.player == PlayerState.BUFFERING && dataIdleMs != null && dataIdleMs < SLOW_CHECK_MS
            when {
                now - next.heardAtMs >= SILENCE_MS -> fail(Problem.ConnectionLost)
                isSlow && now - next.watchedAtMs < SLOW_LIMIT_MS -> startTimer(Timer.STALL, SLOW_CHECK_MS)
                // A slow network gives the same signs as a file fault.
                else -> playerFailed(Problem.Stalled, isFileFault = next.player != PlayerState.BUFFERING)
            }
        }

        private fun accepted() {
            next = next.copy(phase = Phase.ACTIVE)
            stopTimer(Timer.LOAD_LIMIT)
            watch()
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
                watch()
            } else {
                next = next.copy(pause = PauseCause.EXTERNAL, pausedAtMs = now)
                record()
                stopTimer(Timer.STALL)
                startTimer(Timer.RELEASE, RELEASE_MS)
            }
        }

        private fun idle(event: CastEvent.Media, isRecovering: Boolean) {
            when (event.idleReason) {
                IdleReason.FINISHED -> when {
                    // The file is shorter than the saved position.
                    next.startMs > (event.durationMs ?: next.durationMs ?: Long.MAX_VALUE) -> {
                        setIntent(positionMs = 0)
                        next = next.copy(hasProgress = false)
                        load()
                    }
                    isEarlyEnd(event) -> if (!isRecovering) playerFailed()
                    else -> finished()
                }
                IdleReason.CANCELED -> end(EndCause.STOPPED_ON_TV, stopReceiver = false)
                // The ID is the current one. Thus a different sender loaded a video.
                IdleReason.INTERRUPTED -> end(EndCause.STOPPED_ON_TV, stopReceiver = false)
                IdleReason.ERROR -> if (!isRecovering) playerFailed()
                // The player is idle for a short time before it starts.
                null -> Unit
            }
        }

        /** A broken stream can also look like the end of the video. The queue must not skip the rest. */
        private fun isEarlyEnd(event: CastEvent.Media): Boolean {
            val duration = event.durationMs ?: next.durationMs ?: return false
            val lostMs = next.lostAtMs?.let { now - it } ?: 0
            val position = maxOf(event.positionMs, next.positionMs(now) + lostMs)
            return duration - position > EARLY_END_MS && !Progress.isComplete(position, duration)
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

        private fun playerFailed(
            problem: Problem = Problem.PlaybackFailed,
            keepConnection: Boolean = true,
            isFileFault: Boolean = true,
        ) {
            if (!isFileFault) return fail(problem, needsReload = true, keepConnection)
            val position = next.positionMs(now)
            val isSame = next.failures > 0 && abs(position - next.failedPositionMs) <= SAME_POSITION_MS
            next = next.copy(
                failures = if (isSame) next.failures + 1 else 1,
                failedPositionMs = if (isSame) next.failedPositionMs else position,
            )
            val isFileProblem = next.failures >= MAXIMUM_FAILURES
            val higher = next.media?.action?.next.takeIf { isFileProblem }
            // The next action by cost can make the file compatible.
            if (higher != null) next = next.copy(minimum = higher, failures = 0)
            fail(problem, needsReload = true, keepConnection, isPermanent = isFileProblem && higher == null)
        }

        /** Keeps the video available, because the Chromecast can still play it. */
        private fun fail(
            problem: Problem,
            needsReload: Boolean = false,
            keepConnection: Boolean = false,
            isPermanent: Boolean = false,
        ) {
            val old = next.recovery ?: Recovery(now)
            // A command that the Chromecast did not confirm goes out again after the connection.
            val command = next.expectedPlay.takeIf { next.phase != Phase.LOADING && now < next.expectedUntilMs }
            val wasMoving = next.isMoving
            setIntent(positionMs = next.positionMs(now))
            next = next.copy(
                phase = Phase.RECOVERING, problem = problem, player = null,
                expectedPlay = command, expectedUntilMs = Long.MAX_VALUE, lostAtMs = if (wasMoving) now else next.lostAtMs,
                // A failed attempt shows that the network is the cause.
                recovery = old.copy(
                    attempts = old.attempts + 1, needsReload = old.needsReload || needsReload, isStopPossible = false,
                ),
                timers = next.timers.filterKeys { it == Timer.RELEASE },
            )
            if (wasMoving) record()
            if (!keepConnection) disconnect()
            when {
                isPermanent -> wait(problem, isAutomatic = false)
                now - old.startedAtMs >= RECOVERY_LIMIT_MS -> wait(problem, isAutomatic = true)
                else -> startTimer(Timer.RETRY, RETRY_DELAYS_MS[old.attempts.coerceAtMost(RETRY_DELAYS_MS.lastIndex)])
            }
        }

        private fun disconnect() {
            commands += Command.Disconnect(stopReceiver = false)
            next = next.copy(connected = false, connectionId = next.connectionId + 1)
        }

        private fun wait(problem: Problem, isAutomatic: Boolean) {
            next = next.copy(
                phase = Phase.WAITING, problem = problem, player = null,
                recovery = (next.recovery ?: Recovery(now)).copy(isAutomatic = isAutomatic),
                timers = next.timers.filterKeys { it == Timer.RELEASE },
            )
            if (Timer.RELEASE !in next.timers) startTimer(Timer.RELEASE, RELEASE_MS)
            if (isAutomatic) startTimer(Timer.RETRY, WAITING_RETRY_MS)
        }

        private fun end(cause: EndCause, stopReceiver: Boolean) {
            if (cause != EndCause.FINISHED) record()
            commands += Command.Disconnect(stopReceiver)
            commands += Command.Release
            next = PlaybackState(
                requestId = next.requestId + 1, connectionId = next.connectionId + 1, loadId = next.loadId,
                timerSerial = next.timerSerial, end = cause, host = next.host,
                // The UI shows the last video.
                intent = next.intent?.copy(positionMs = next.positionMs(now), play = false),
                durationMs = next.durationMs, autoplay = next.autoplay, queue = next.queue,
            )
        }

        private fun timer(timer: Timer, dataIdleMs: Long?) {
            stopTimer(timer)
            when (timer) {
                Timer.RETRY -> if (next.isInterrupted) prepare()
                Timer.CONNECT_LIMIT -> if (next.phase == Phase.CONNECTING) fail(Problem.ConnectionFailed)
                Timer.LOAD_LIMIT -> if (next.phase == Phase.LOADING) playerFailed(keepConnection = false, isFileFault = false)
                Timer.STALL -> stalled(dataIdleMs)
                // After an interruption, the video can still play. Do not close the player.
                Timer.RELEASE -> end(EndCause.TIMEOUT, stopReceiver = next.phase == Phase.ACTIVE)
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
