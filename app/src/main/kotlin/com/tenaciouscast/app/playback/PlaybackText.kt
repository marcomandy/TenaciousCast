package com.tenaciouscast.app.playback

import android.content.res.Resources
import com.tenaciouscast.app.R
import com.tenaciouscast.core.EndCause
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
    is SourceException.Other -> R.string.error_other
}

/** The status in plain words, for the notification and the Control screen. */
fun PlaybackState.describe(resources: Resources): String {
    val device = intent?.target?.name.orEmpty()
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
        Phase.ACTIVE -> when {
            pause == PauseCause.USER -> resources.getString(R.string.status_paused, device)
            pause == PauseCause.EXTERNAL -> resources.getString(R.string.status_paused_on_tv, device)
            pause == PauseCause.TV_OFF -> resources.getString(R.string.status_tv_off)
            player == PlayerState.PLAYING -> resources.getString(R.string.status_playing, device)
            else -> resources.getString(R.string.status_loading, device)
        }
        Phase.INTERRUPTED -> when (val cause = problem) {
            is Problem.Source -> resources.getString(cause.error.text())
            Problem.ConnectionFailed -> resources.getString(R.string.problem_connection_failed, device)
            Problem.PlaybackFailed -> resources.getString(R.string.problem_playback_failed, device)
            Problem.TvOff -> resources.getString(R.string.status_tv_off)
            Problem.ConnectionLost, null -> resources.getString(R.string.problem_connection_lost, device)
        }
    }
}
