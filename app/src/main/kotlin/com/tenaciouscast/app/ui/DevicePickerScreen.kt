package com.tenaciouscast.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenaciouscast.app.R
import com.tenaciouscast.cast.CastDevices
import com.tenaciouscast.cast.DeviceStatus
import com.tenaciouscast.cast.PickerDevice
import com.tenaciouscast.core.CastTarget
import kotlinx.coroutines.launch

/** [scanNetwork] must be false during playback. */
@Composable
fun DevicePickerScreen(registry: CastDevices, scanNetwork: Boolean, onBack: () -> Unit, onSelect: (CastTarget) -> Unit) {
    val devices by registry.devices.collectAsStateWithLifecycle()
    val isSearching by registry.isSearching.collectAsStateWithLifecycle()
    var isAdding by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    DisposableEffect(registry) {
        registry.search(scanNetwork)
        onDispose { registry.stopSearch() }
    }
    AppScreen(
        title = stringResource(R.string.select_chromecast),
        onBack = onBack,
        actions = {
            IconButton({ registry.search(scanNetwork) }) {
                Icon(painterResource(R.drawable.refresh), stringResource(R.string.search_again))
            }
            IconButton({ isAdding = true }) {
                Icon(painterResource(R.drawable.add), stringResource(R.string.add_by_ip))
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (isSearching) LinearProgressIndicator(Modifier.fillMaxWidth())
            val known = devices ?: return@Column
            if (known.isEmpty()) {
                Text(
                    stringResource(if (isSearching) R.string.searching_chromecast else R.string.no_chromecast),
                    Modifier.padding(16.dp),
                )
            }
            LazyColumn {
                items(known, key = { it.target.castId }) { device ->
                    Device(device, { isOn -> scope.launch { registry.setDolby(device.target.castId, isOn) } }) { onSelect(device.target) }
                }
                if (known.isNotEmpty()) item {
                    Text(stringResource(R.string.dolby_help), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (isAdding) AddDialog(registry) { isAdding = false }
}

@Composable
private fun Device(device: PickerDevice, onDolby: (Boolean) -> Unit, onClick: () -> Unit) {
    val status = when (device.status) {
        DeviceStatus.READY -> R.string.status_ready
        DeviceStatus.SEARCHING -> R.string.status_searching
        DeviceStatus.UNREACHABLE -> R.string.status_unreachable
    }
    ListItem(
        headlineContent = { Text(device.target.name) },
        supportingContent = { Text(listOf(device.model, stringResource(status)).filter { it.isNotEmpty() }.joinToString(" · ")) },
        leadingContent = { Icon(painterResource(R.drawable.cast), null) },
        trailingContent = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.dolby), style = MaterialTheme.typography.labelSmall)
                Switch(device.isDolbyOn, onDolby)
            }
        },
        // A device that is not reachable can be on again. Thus the user can always try it.
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun AddDialog(registry: CastDevices, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var isTesting by remember { mutableStateOf(false) }
    var hasFailed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.add_by_ip)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    host, { host = it; hasFailed = false },
                    label = { Text(stringResource(R.string.ip_address)) },
                    isError = hasFailed,
                    supportingText = if (hasFailed) ({ Text(stringResource(R.string.no_cast_reply)) }) else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                if (isTesting) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(
                {
                    isTesting = true
                    scope.launch {
                        val found = registry.add(host.trim())
                        isTesting = false
                        if (found == null) hasFailed = true else onClose()
                    }
                },
                enabled = !isTesting && host.isNotBlank(),
            ) { Text(stringResource(R.string.add)) }
        },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}
