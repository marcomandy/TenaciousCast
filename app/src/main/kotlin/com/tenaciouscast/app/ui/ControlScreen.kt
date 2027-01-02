package com.tenaciouscast.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenaciouscast.app.R
import com.tenaciouscast.app.playback.Playback
import com.tenaciouscast.app.playback.describe
import com.tenaciouscast.core.Phase
import com.tenaciouscast.core.PlaybackEvent
import com.tenaciouscast.core.PlaybackIntent
import com.tenaciouscast.core.PlaybackState
import com.tenaciouscast.core.Problem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun ControlScreen(playback: Playback, onBack: () -> Unit, onSelectDevice: (PlaybackIntent) -> Unit) {
    val state by playback.state.collectAsStateWithLifecycle()
    AppScreen(stringResource(R.string.control), onBack) { padding ->
        Column(
            Modifier.padding(padding).padding(24.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            Arrangement.spacedBy(24.dp),
        ) {
            val intent = state.intent
            if (intent == null) {
                Text(stringResource(R.string.nothing_plays))
                return@Column
            }
            Text(intent.video.title, style = MaterialTheme.typography.headlineSmall)
            Text(
                state.describe(LocalContext.current.resources),
                color = if (state.recovery != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.preparation?.fraction?.let { LinearProgressIndicator({ it.toFloat() }, Modifier.fillMaxWidth()) }
            Position(playback, state)
            if (state.isInterrupted && state.problem != Problem.ReadyLate) {
                Button({ playback.send(PlaybackEvent.Retry) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.try_again)) }
            }
            Buttons(playback, state)
            Queue(playback, state)
            Device(state, intent, onSelectDevice)
        }
    }
}

@Composable
private fun Position(playback: Playback, state: PlaybackState) {
    var position by remember { mutableLongStateOf(playback.positionMs) }
    var drag by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(state) {
        while (true) {
            position = playback.positionMs
            delay(500)
        }
    }
    val duration = state.durationMs ?: 0
    val shown = drag?.toLong() ?: position
    Column {
        Slider(
            value = shown.toFloat().coerceIn(0f, duration.toFloat()),
            onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let { playback.send(PlaybackEvent.SeekTo(it.toLong())) }
                position = playback.positionMs
                drag = null
            },
            valueRange = 0f..duration.toFloat().coerceAtLeast(1f),
            enabled = state.phase == Phase.ACTIVE && duration > 0,
        )
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(time(shown))
            Text(if (duration > 0) time(duration) else "–")
        }
    }
}

@Composable
private fun Buttons(playback: Playback, state: PlaybackState) {
    val isActive = state.phase == Phase.ACTIVE
    val showsPlay = state.pause != null || state.phase == Phase.WAITING || state.phase == Phase.IDLE
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
        IconButton({ playback.send(PlaybackEvent.SeekBy(-10_000)) }, Modifier.size(56.dp), enabled = isActive) {
            Icon(painterResource(R.drawable.back_10), stringResource(R.string.back_10), Modifier.size(36.dp))
        }
        FilledIconButton(
            {
                val intent = state.intent
                if (state.phase == Phase.IDLE && intent != null) playback.start(intent.video, intent.target)
                else playback.toggle()
            },
            Modifier.size(72.dp),
        ) {
            Icon(
                painterResource(if (showsPlay) R.drawable.play else R.drawable.pause),
                stringResource(
                    when {
                        showsPlay -> R.string.play
                        else -> R.string.pause
                    },
                ),
                Modifier.size(40.dp),
            )
        }
        IconButton({ playback.send(PlaybackEvent.SeekBy(10_000)) }, Modifier.size(56.dp), enabled = isActive) {
            Icon(painterResource(R.drawable.forward_10), stringResource(R.string.forward_10), Modifier.size(36.dp))
        }
        IconButton({ playback.send(PlaybackEvent.Next) }, Modifier.size(56.dp), enabled = state.phase != Phase.IDLE && state.queue.isNotEmpty()) {
            Icon(painterResource(R.drawable.next), stringResource(R.string.next), Modifier.size(36.dp))
        }
        IconButton({ playback.send(PlaybackEvent.Stop) }, Modifier.size(56.dp), enabled = state.phase != Phase.IDLE) {
            Icon(painterResource(R.drawable.stop), stringResource(R.string.stop), Modifier.size(36.dp))
        }
    }
}

@Composable
private fun Queue(playback: Playback, state: PlaybackState) {
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth()) {
        val next = state.queue.firstOrNull()
        if (next != null && state.phase != Phase.IDLE) Text(stringResource(R.string.next_video, next.title))
        state.nextPreparation?.takeIf { next != null && state.phase != Phase.IDLE }?.let {
            Text(
                it.describe(LocalContext.current.resources), style = MaterialTheme.typography.bodySmall,
                color = if (it.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            it.progress?.fraction?.let { value -> LinearProgressIndicator({ value.toFloat() }, Modifier.fillMaxWidth().padding(top = 4.dp)) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.autoplay), Modifier.weight(1f))
            Switch(state.autoplay, { enabled -> scope.launch { playback.setAutoplay(enabled) } })
        }
    }
}

@Composable
private fun Device(state: PlaybackState, intent: PlaybackIntent, onSelectDevice: (PlaybackIntent) -> Unit) {
    val canChange = state.phase == Phase.IDLE || state.phase == Phase.WAITING
    Column(Modifier.fillMaxWidth()) {
        OutlinedButton({ onSelectDevice(intent) }, Modifier.fillMaxWidth(), enabled = canChange) {
            Icon(painterResource(R.drawable.cast), null)
            Text(intent.target.name, Modifier.padding(start = 12.dp))
        }
        // The switch during playback is part of phase 6.
        if (!canChange) Text(stringResource(R.string.change_after_stop), style = MaterialTheme.typography.bodySmall)
    }
}

/** Shows the active video below the other screens. */
@Composable
fun PlaybackBar(playback: Playback, state: PlaybackState, isLast: Boolean, onOpen: () -> Unit) = Surface(tonalElevation = 3.dp) {
    val showsPlay = state.pause != null || state.phase == Phase.WAITING
    ListItem(
        headlineContent = { Text(state.intent?.video?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(state.describe(LocalContext.current.resources), maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = { Icon(painterResource(R.drawable.cast), null) },
        trailingContent = {
            IconButton(playback::toggle) {
                Icon(
                    painterResource(if (showsPlay) R.drawable.play else R.drawable.pause),
                    stringResource(if (showsPlay) R.string.play else R.string.pause),
                )
            }
        },
        modifier = Modifier.clickable(onClick = onOpen).then(if (isLast) Modifier.navigationBarsPadding() else Modifier),
    )
}

internal fun time(millis: Long): String {
    val seconds = millis / 1000
    return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
}
