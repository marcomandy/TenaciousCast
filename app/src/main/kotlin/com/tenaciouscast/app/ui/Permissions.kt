package com.tenaciouscast.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import com.tenaciouscast.app.AppLog
import com.tenaciouscast.app.R

/** Asks for the notification permission and the battery exemption. Asks again at the next start if the user refuses. */
@SuppressLint("BatteryLife") // The app is for personal use and is not on Google Play.
@Composable
fun Permissions() {
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        AppLog.info("Notification permission: $it")
    }
    val power = context.getSystemService(PowerManager::class.java)
    var asks by rememberSaveable { mutableStateOf(!power.isIgnoringBatteryOptimizations(context.packageName)) }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    if (asks) AlertDialog(
        onDismissRequest = { asks = false },
        title = { Text(stringResource(R.string.battery_title)) },
        text = { Text(stringResource(R.string.battery_text)) },
        confirmButton = {
            TextButton({
                asks = false
                val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri())
                try {
                    context.startActivity(request)
                } catch (e: ActivityNotFoundException) {
                    AppLog.error("The phone has no battery exemption screen", e)
                }
            }) { Text(stringResource(R.string.allow)) }
        },
        dismissButton = { TextButton({ asks = false }) { Text(stringResource(R.string.later)) } },
    )
}
