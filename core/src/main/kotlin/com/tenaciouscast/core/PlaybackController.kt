package com.tenaciouscast.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The only component that changes the playback state. Use it only from the thread of [scope].
 * [clock] gives milliseconds and must also count during device sleep.
 */
class PlaybackController(
    private val scope: CoroutineScope,
    private val gateway: CastGateway,
    private val preparer: MediaPreparer,
    private val clock: () -> Long,
    private val log: Log,
    private val history: PlaybackHistory,
    private val onState: (PlaybackState) -> Unit = {},
) {
    private val mutableState = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = mutableState.asStateFlow()

    private val queue = ArrayDeque<PlaybackEvent>()
    private var isActive = false
    private var media: Job? = null
    private val timers = mutableMapOf<Timer, Job>()

    init {
        scope.launch { gateway.events.collect { send(PlaybackEvent.Cast(it)) } }
    }

    val positionMs get() = state.value.positionMs(clock())

    /** The new state is ready when this function returns. */
    fun send(event: PlaybackEvent) {
        queue += event
        // A command can send an event. That event waits for the end of the current step.
        if (isActive) return
        isActive = true
        try {
            while (queue.isNotEmpty()) process(queue.removeFirst())
        } finally {
            isActive = false
        }
    }

    private fun process(event: PlaybackEvent) {
        val old = state.value
        val step = PlaybackMachine.step(old, event, clock())
        mutableState.value = step.state
        onState(step.state)
        val new = step.state
        // A status that changes only the position, and an old timer, are not useful in the log.
        val isRoutine = event is PlaybackEvent.Cast || event is PlaybackEvent.TimerEnded ||
            event is PlaybackEvent.PreparationProgress || event is PlaybackEvent.NextStatus
        if (!isRoutine || step.commands.isNotEmpty() || old.summary() != new.summary()) {
            log.info("${old.phase} -> ${new.phase} pause=${new.pause} player=${new.player} event=$event")
        }
        if (new.problem != null && new.problem != old.problem) {
            log.error("Playback problem: ${new.problem}", (new.problem as? Problem.Source)?.error)
        }
        step.commands.forEach(::execute)
    }

    private fun PlaybackState.summary() = listOf(phase, pause, player, problem, tv, preparation.step(), nextPreparation?.progress.step(), nextPreparation?.error)

    /** One line in the log for each 10%. */
    private fun MediaProgress?.step() = this?.let { Triple(it.action, it.isWaiting, ((it.fraction ?: 0.0) * 10).toInt()) }

    private fun execute(command: PlaybackCommand) {
        when (command) {
            is PlaybackCommand.Prepare -> replaceMedia { prepare(command) }
            is PlaybackCommand.PrepareNext -> preparer.prepareNext(command.request) { status ->
                command.request?.let { send(PlaybackEvent.NextStatus(it.video, status)) }
            }
            PlaybackCommand.Release -> replaceMedia { preparer.release() }
            is PlaybackCommand.Record ->
                history.record(command.video, command.positionMs, command.durationMs, command.isFinished, command.sizeBytes)
            is PlaybackCommand.Connect -> gateway.connect(command.connectionId, command.target, command.mode)
            is PlaybackCommand.Disconnect -> gateway.disconnect(command.stopReceiver)
            is PlaybackCommand.Load -> gateway.load(command.loadId, command.media, command.startMs, command.autoplay)
            PlaybackCommand.Play -> gateway.play()
            PlaybackCommand.Pause -> gateway.pause()
            is PlaybackCommand.Seek -> gateway.seek(command.positionMs)
            is PlaybackCommand.StartTimer -> {
                timers.remove(command.timer)?.cancel()
                timers[command.timer] = scope.launch {
                    delay(command.delayMs)
                    send(PlaybackEvent.TimerEnded(command.timer, command.serial, preparer.dataIdleMs))
                }
            }
        }
    }

    /** The next operation waits for the end of the previous one. */
    private fun replaceMedia(block: suspend () -> Unit) {
        val previous = media
        media = scope.launch {
            previous?.cancel()
            previous?.join()
            block()
        }
    }

    private suspend fun prepare(command: PlaybackCommand.Prepare) {
        val event = try {
            val media = preparer.prepare(command.request) { send(PlaybackEvent.PreparationProgress(command.requestId, it)) }
            PlaybackEvent.Prepared(command.requestId, media, if (command.needsPosition) history.resumeMs(command.request.video) else null)
        } catch (e: SourceException) {
            PlaybackEvent.PreparationFailed(command.requestId, e)
        }
        send(event)
    }
}
