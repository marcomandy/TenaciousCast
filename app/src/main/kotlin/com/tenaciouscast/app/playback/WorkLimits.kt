package com.tenaciouscast.app.playback

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.tenaciouscast.core.MediaAction

/** A full conversion of the next video uses much power. It waits if the battery is low or the phone is hot. */
class WorkLimits(private val context: Context) {
    @Volatile
    private var checkedAtMs = Long.MIN_VALUE / 2

    @Volatile
    private var isPermitted = true

    fun permits(action: MediaAction): Boolean {
        if (action != MediaAction.FULL) return true
        val now = SystemClock.elapsedRealtime()
        if (now - checkedAtMs >= CHECK_MS) {
            checkedAtMs = now
            isPermitted = check()
        }
        return isPermitted
    }

    private fun check(): Boolean {
        // This intent always stays available. Thus there is no receiver.
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return true
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val isCharging = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val isHot = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) > MAXIMUM_TENTHS ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                context.getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE)
        return isPermitted(level, isCharging, isHot)
    }

    companion object {
        const val MINIMUM_LEVEL = 30
        private const val MAXIMUM_TENTHS = 420
        private const val CHECK_MS = 5_000L

        fun isPermitted(level: Int, isCharging: Boolean, isHot: Boolean) = !isHot && (isCharging || level > MINIMUM_LEVEL)
    }
}
