package com.tenaciouscast.app.playback

import android.content.res.Resources
import com.tenaciouscast.app.R
import com.tenaciouscast.core.EndCause
import com.tenaciouscast.core.MediaAction
import com.tenaciouscast.core.MediaProgress
import com.tenaciouscast.core.NextPreparation
import com.tenaciouscast.core.PauseCause
import com.tenaciouscast.core.Phase
import com.tenaciouscast.core.PlaybackState
import com.tenaciouscast.core.PlayerState
import com.tenaciouscast.core.Problem
import com.tenaciouscast.core.SourceException

fun SourceException.text() = when (this) {
    is SourceException.Unreachable -> R.string.error_unreachable
    is SourceException.AccessDenied -> R.string.error_access_denied
    is SourceException.NotFound -> R.string.error_not_found
    is SourceException.ReadOnly -> R.string.error_read_only
    is SourceException.Unsupported -> R.string.error_unsupported
    is SourceException.NoSpace -> R.string.error_no_space
    is SourceException.ConversionFailed -> R.string.error_conversion
    is SourceException.Other -> R.string.error_other
}

/** The status in plain words, for the notification and the Control screen. */
fun PlaybackState.describe(resources: Resources): String {
    val device = intent?.target?.name.orEmpty()
    val cause = problem?.describe(resources, device)
    if (phase == Phase.WAITING) {
        if (problem == Problem.ReadyLate) return resources.getString(R.string.problem_ready_late)
        val next = if (recovery?.isAutomatic == true) R.string.waiting_automatic else R.string.waiting_user
        return listOfNotNull(cause, resources.getString(next)).joinToString(" ")
    }
    preparation?.takeIf { phase == Phase.PREPARING }?.let { return it.describe(resources) }
    if (recovery != null && cause != null) return "$cause ${resources.getString(R.string.status_recovering)}"
    return when (phase) {
        Phase.IDLE -> when (end) {
            EndCause.FINISHED -> resources.getString(R.string.status_finished)
            EndCause.STOPPED_ON_TV -> resources.getString(R.string.status_stopped_on_tv, device)
            EndCause.TIMEOUT -> resources.getString(R.string.status_timeout)
            EndCause.STOPPED_BY_USER, null -> resources.getString(R.string.status_stopped)
        }
        Phase.PREPARING -> resources.getString(R.string.status_preparing)
        Phase.CONNECTING -> resources.getString(R.string.status_connecting, device)
        Phase.LOADING -> resources.getString(R.string.status_loading, device)
        Phase.RECOVERING, Phase.WAITING -> resources.getString(R.string.status_recovering)
        Phase.ACTIVE -> when {
            pause == PauseCause.USER -> resources.getString(R.string.status_paused, device)
            pause == PauseCause.EXTERNAL -> resources.getString(R.string.status_paused_on_tv, device)
            pause == PauseCause.TV_OFF -> resources.getString(R.string.status_tv_off)
            player == PlayerState.PLAYING -> resources.getString(R.string.status_playing, device)
            else -> resources.getString(R.string.status_loading, device)
        }
    }
}

/** For example "Preparing the video: 43%. 2 min left." */
fun MediaProgress.describe(resources: Resources): String {
    val percent = ((fraction ?: 0.0) * 100).toInt()
    val text = resources.getString(if (action == MediaAction.FULL) R.string.status_converting else R.string.status_copying, percent)
    val minutes = ((remainingMs ?: return text) + 59_999) / 60_000
    return "$text ${resources.getString(R.string.time_left, minutes.toInt().coerceAtLeast(1))}"
}

/** One line below the title of the next video. */
fun NextPreparation.describe(resources: Resources): String {
    val progress = progress
    return when {
        error != null -> resources.getString(error!!.text())
        progress == null -> resources.getString(R.string.next_ready)
        progress.isWaiting -> resources.getString(R.string.next_waiting)
        else -> progress.describe(resources)
    }
}

private fun Problem.describe(resources: Resources, device: String) = when (this) {
    is Problem.Source -> resources.getString(error.text())
    Problem.ConnectionFailed -> resources.getString(R.string.problem_connection_failed, device)
    Problem.ConnectionLost -> resources.getString(R.string.problem_connection_lost, device)
    Problem.PlaybackFailed -> resources.getString(R.string.problem_playback_failed, device)
    Problem.Stalled -> resources.getString(R.string.problem_stalled, device)
    Problem.AddressChanged -> resources.getString(R.string.problem_address_changed)
    Problem.TvOff -> resources.getString(R.string.problem_tv_off)
    Problem.PlayerClosed -> resources.getString(R.string.problem_player_closed, device)
    Problem.ReadyLate -> resources.getString(R.string.problem_ready_late)
    Problem.ProcessKilled -> resources.getString(R.string.problem_process_killed)
}
