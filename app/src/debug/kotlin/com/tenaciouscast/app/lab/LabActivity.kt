package com.tenaciouscast.app.lab

import android.Manifest
import com.tenaciouscast.app.AppLog
import com.tenaciouscast.app.R
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Test lab screen: plays one file with the new modules. Phase 2 removes it.
 * `adb` starts an action with intent extras: `action` (play, test, verify, write or stop),
 * `url`, `user`, `password`, `device`, `connections`.
 */
class LabActivity : Activity() {
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var url: EditText
    private lateinit var user: EditText
    private lateinit var password: EditText
    private lateinit var devices: Spinner
    private lateinit var status: TextView
    private lateinit var battery: Button
    private var cast: CastController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        val saved = getPreferences(MODE_PRIVATE)
        url.setText(saved.getString("url", "smb://192.168.1.103:1445/videos/"))
        user.setText(saved.getString("user", ""))
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        if (savedInstanceState == null) handleAction(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAction(intent)
    }

    override fun onStart() {
        super.onStart()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope.launch { statusFlow.collect(::show) }
        val power = getSystemService(PowerManager::class.java)
        battery.visibility = if (power.isIgnoringBatteryOptimizations(packageName)) View.GONE else View.VISIBLE
        CastController.get(
            this,
            ready = { controller ->
                cast = controller
                controller.startScan()
                scope.launch { controller.devices.collect(::showDevices) }
            },
            failed = { AppLog.error("Cast SDK is not available", it) },
        )
    }

    override fun onStop() {
        scope.cancel()
        // The service needs the scan until the session starts.
        if (statusFlow.value.service == "IDLE") cast?.stopScan()
        super.onStop()
    }

    private fun handleAction(intent: Intent) {
        val action = intent.getStringExtra("action") ?: return
        when (action) {
            "stop" -> stopService(Intent(this, LabService::class.java))
            "play" -> start(LabService.ACTION_PLAY, intent)
            "test" -> start(LabService.ACTION_TEST, intent)
            "verify" -> start(LabService.ACTION_VERIFY, intent)
            "write" -> start(LabService.ACTION_WRITE, intent)
        }
    }

    private fun start(action: String, extras: Intent? = null) {
        val request = Intent(this, LabService::class.java).setAction(action)
        if (extras != null) {
            extras.extras?.let(request::putExtras)
        } else {
            getPreferences(MODE_PRIVATE).edit()
                .putString("url", url.text.toString()).putString("user", user.text.toString()).apply()
            request.putExtra(LabService.EXTRA_URL, url.text.toString())
                .putExtra(LabService.EXTRA_USER, user.text.toString())
                .putExtra(LabService.EXTRA_PASSWORD, password.text.toString())
                .putExtra(LabService.EXTRA_DEVICE, devices.selectedItem as? String)
        }
        startForegroundService(request)
    }

    private fun show(value: Status) {
        status.text = getString(
            R.string.lab_status, value.service, String.format(Locale.getDefault(), "%.2f", value.smbSpeed),
            (value.smbBytes / 1_000_000).toString(), (value.servedBytes / 1_000_000).toString(), value.cast,
            time(value.positionMs), time(value.durationMs), value.speedTest, value.error,
        )
    }

    private fun showDevices(names: List<String>) {
        val items = names.ifEmpty { listOf(getString(R.string.lab_no_device)) }
        devices.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
        devices.isEnabled = names.isNotEmpty()
    }

    private fun time(millis: Long): String {
        val seconds = millis / 1000
        return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    @SuppressLint("BatteryLife") // The app is for personal use and is not on Google Play.
    private fun buildScreen() {
        fun field(hint: Int, type: Int) = EditText(this).apply {
            setHint(hint)
            inputType = InputType.TYPE_CLASS_TEXT or type
        }
        fun button(text: Int, action: () -> Unit) = Button(this).apply {
            setText(text)
            setOnClickListener { action() }
        }
        url = field(R.string.lab_hint_url, InputType.TYPE_TEXT_VARIATION_URI)
        user = field(R.string.lab_hint_user, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        password = field(R.string.lab_hint_password, InputType.TYPE_TEXT_VARIATION_PASSWORD)
        devices = Spinner(this)
        status = TextView(this).apply { textSize = 18f }
        battery = button(R.string.lab_battery) {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
            )
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            addView(url)
            addView(user)
            addView(password)
            addView(devices)
            addView(button(R.string.lab_play) { start(LabService.ACTION_PLAY) })
            addView(button(R.string.lab_stop) { stopService(Intent(this@LabActivity, LabService::class.java)) })
            addView(button(R.string.lab_speed_test) { start(LabService.ACTION_TEST) })
            addView(battery)
            addView(status)
        }
        setContentView(ScrollView(this).apply {
            addView(column)
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                }
                insets
            }
        })
    }
}
