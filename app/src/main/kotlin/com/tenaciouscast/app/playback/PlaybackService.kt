package com.tenaciouscast.app.playback

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import com.tenaciouscast.app.App
import com.tenaciouscast.app.AppLog
import com.tenaciouscast.app.MainActivity
import com.tenaciouscast.app.R
import com.tenaciouscast.core.Phase
import com.tenaciouscast.core.PlaybackEvent
import com.tenaciouscast.core.PlaybackState
import com.tenaciouscast.core.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import android.media.session.PlaybackState as SessionState

/** Keeps the process active during playback: notification, media session and locks. The controller makes the decisions. */
class PlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val playback get() = (application as App).playback
    private lateinit var session: MediaSession
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var wifiLock: WifiManager.WifiLock
    private var display: Job? = null
    private var end: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout") // onDestroy always releases the locks.
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.playback_channel), NotificationManager.IMPORTANCE_LOW),
        )
        session = MediaSession(this, "TenaciousCast").apply {
            setCallback(callback)
            // The sound comes from the TV. Thus the phone must not show its own volume.
            setPlaybackToRemote(object : VolumeProvider(VOLUME_CONTROL_FIXED, 1, 1) {})
            isActive = true
        }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TenaciousCast:playback").apply { acquire() }
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        // Low latency mode does not operate with the screen off. See docs/FASE0.md.
        @Suppress("DEPRECATION")
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "TenaciousCast:playback").apply { acquire() }
        // Android requires this also when playback ends immediately.
        startInForeground()
        AppLog.info("Playback service started")
        scope.launch { measure() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        // Android starts the service again with no intent after a process kill.
        if (intent == null && playback.isIdle) {
            scope.launch { if (playback.restore()) show() else finish() }
            return START_STICKY
        }
        when (intent?.action) {
            ACTION_TOGGLE -> playback.toggle()
            ACTION_BACK -> playback.send(PlaybackEvent.SeekBy(-STEP_MS))
            ACTION_FORWARD -> playback.send(PlaybackEvent.SeekBy(STEP_MS))
            ACTION_NEXT -> playback.send(PlaybackEvent.Next)
            ACTION_STOP -> playback.send(PlaybackEvent.Stop)
        }
        if (playback.isIdle) {
            finish()
            return START_NOT_STICKY
        }
        show()
        return START_STICKY
    }

    private fun show() {
        if (display == null) display = scope.launch { observe() }
    }

    private suspend fun observe() {
        var shown: Any? = null
        playback.state.collect { state ->
            if (state.phase == Phase.IDLE) return@collect finish()
            showSession(state)
            val content = listOf(state.intent?.video, state.describe(resources), state.isPausable, state.queue.isEmpty())
            // Android limits the rate of notification updates.
            if (content != shown) {
                shown = content
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(state))
            }
        }
    }

    /** One line each 10 s. A gap shows that Android suspended the CPU. */
    private suspend fun measure() {
        val power = getSystemService(PowerManager::class.java)
        var time = SystemClock.elapsedRealtime()
        var read = playback.preparer.bytesRead
        var served = playback.preparer.bytesServed
        while (true) {
            delay(METRIC_MS)
            val now = SystemClock.elapsedRealtime()
            val nextRead = playback.preparer.bytesRead
            val nextServed = playback.preparer.bytesServed
            val seconds = (now - time) / 1000.0
            AppLog.context = AppLog.context.substringBefore(" pos=") + " pos=${playback.positionMs}"
            AppLog.info(
                String.format(
                    Locale.ROOT, "METRIC smb=%.2fMB/s http=%.2fMB/s served=%d gap=%d screen=%b doze=%b",
                    (nextRead - read).coerceAtLeast(0) / 1e6 / seconds,
                    (nextServed - served).coerceAtLeast(0) / 1e6 / seconds,
                    nextServed, now - time - METRIC_MS, power.isInteractive, power.isDeviceIdleMode,
                ),
            )
            time = now
            read = nextRead
            served = nextServed
        }
    }

    private val PlaybackState.isPausable get() = phase != Phase.WAITING && pause == null

    private fun showSession(state: PlaybackState) {
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, state.intent?.video?.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, state.describe(resources))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, state.durationMs ?: -1)
                .build(),
        )
        val value = when {
            !state.isPausable -> SessionState.STATE_PAUSED
            state.phase == Phase.ACTIVE && state.player == PlayerState.PLAYING -> SessionState.STATE_PLAYING
            else -> SessionState.STATE_BUFFERING
        }
        val now = SystemClock.elapsedRealtime()
        session.setPlaybackState(
            SessionState.Builder()
                .setState(value, state.positionMs(now), if (state.isMoving) 1f else 0f, now)
                .setActions(
                    (if (state.queue.isEmpty()) 0 else SessionState.ACTION_SKIP_TO_NEXT) or SessionState.ACTION_PLAY or SessionState.ACTION_PAUSE or SessionState.ACTION_PLAY_PAUSE or
                        SessionState.ACTION_STOP or SessionState.ACTION_SEEK_TO or SessionState.ACTION_REWIND or
                        SessionState.ACTION_FAST_FORWARD,
                )
                // Android 13 and later makes the notification buttons from this list.
                .addCustomAction(ACTION_BACK, getString(R.string.back_10), R.drawable.back_10)
                .addCustomAction(ACTION_FORWARD, getString(R.string.forward_10), R.drawable.forward_10)
                .addCustomAction(ACTION_STOP, getString(R.string.stop), R.drawable.stop)
                .build(),
        )
    }

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() = playback.send(PlaybackEvent.Play)
        override fun onPause() = playback.send(PlaybackEvent.Pause)
        override fun onStop() = playback.send(PlaybackEvent.Stop)
        override fun onSkipToNext() = playback.send(PlaybackEvent.Next)
        override fun onSeekTo(position: Long) = playback.send(PlaybackEvent.SeekTo(position))
        override fun onRewind() = playback.send(PlaybackEvent.SeekBy(-STEP_MS))
        override fun onFastForward() = playback.send(PlaybackEvent.SeekBy(STEP_MS))
        override fun onCustomAction(action: String, extras: Bundle?) {
            when (action) {
                ACTION_BACK -> onRewind()
                ACTION_FORWARD -> onFastForward()
                ACTION_STOP -> onStop()
            }
        }
    }

    private fun startInForeground() {
        val notification = notification(playback.state.value)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: IllegalStateException) {
            // After a process kill, Android can refuse this if the battery exemption is not active.
            AppLog.error("Android refused the foreground service", e)
            stopSelf()
        }
    }

    private fun notification(state: PlaybackState): Notification {
        val open = Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_CONTROL)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val toggle = if (state.isPausable) R.drawable.pause to R.string.pause else R.drawable.play to R.string.play
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.cast)
            .setContentTitle(state.intent?.video?.title ?: getString(R.string.app_name))
            .setContentText(state.describe(resources))
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .addAction(action(R.drawable.back_10, R.string.back_10, ACTION_BACK))
            .addAction(action(toggle.first, toggle.second, ACTION_TOGGLE))
            .addAction(action(R.drawable.forward_10, R.string.forward_10, ACTION_FORWARD))
            .apply { if (state.queue.isNotEmpty()) addAction(action(R.drawable.next, R.string.next, ACTION_NEXT)) }
            .addAction(action(R.drawable.stop, R.string.stop, ACTION_STOP))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(false)
            .setOngoing(true)
            .build()
    }

    private fun action(icon: Int, text: Int, action: String) = Notification.Action.Builder(
        Icon.createWithResource(this, icon), getString(text),
        PendingIntent.getService(
            this, 0, Intent(this, PlaybackService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
        ),
    ).build()

    /** The locks stay active until the last position is on the drive. */
    private fun finish() {
        if (end?.isActive == true) return
        end = scope.launch {
            // The record of the last position starts immediately after the change of the state.
            delay(200)
            withTimeoutOrNull(FLUSH_LIMIT_MS) { playback.flush() }
            if (!playback.isIdle) return@launch
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        AppLog.info("The user closed the app. Playback continues")
    }

    override fun onDestroy() {
        AppLog.info("Playback service stopped")
        scope.cancel()
        // Without the service, Android can stop the process at any time.
        if (!playback.isIdle) playback.send(PlaybackEvent.Stop)
        session.release()
        if (wifiLock.isHeld) wifiLock.release()
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "playback"
        const val NOTIFICATION_ID = 1
        const val METRIC_MS = 10_000L
        const val FLUSH_LIMIT_MS = 15_000L
        const val STEP_MS = 10_000L
        const val ACTION_TOGGLE = "com.tenaciouscast.app.TOGGLE"
        const val ACTION_BACK = "com.tenaciouscast.app.BACK_10"
        const val ACTION_FORWARD = "com.tenaciouscast.app.FORWARD_10"
        const val ACTION_NEXT = "com.tenaciouscast.app.NEXT"
        const val ACTION_STOP = "com.tenaciouscast.app.STOP"
    }
}
