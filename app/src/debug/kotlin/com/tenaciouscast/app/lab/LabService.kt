package com.tenaciouscast.app.lab

import android.annotation.SuppressLint
import com.tenaciouscast.app.AppLog
import com.tenaciouscast.app.R
import com.tenaciouscast.core.AppFiles
import com.tenaciouscast.core.RemoteMedia
import com.tenaciouscast.core.RemotePath
import com.tenaciouscast.server.MediaServer
import com.tenaciouscast.smb.SmbConfig
import com.tenaciouscast.smb.SmbNetworkSource
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.Inet4Address
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/** Test lab code from phase 0. It has no recovery. Phase 2 replaces it with the playback controller. */
class LabService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var source: SmbNetworkSource? = null
    private var media: RemoteMedia? = null
    private var server: MediaServer? = null
    private var cast: CastController? = null
    private var work: Job? = null
    private var loadId = 0
    private var castState = "NOT_CONNECTED"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        when (intent?.action) {
            ACTION_PLAY -> begin("PREPARING") { play(intent) }
            ACTION_TEST -> begin("SPEED_TEST") { speedTest(intent) }
            ACTION_VERIFY -> begin("VERIFY") { verify(intent) }
            ACTION_WRITE -> begin("WRITE") { writeTest(intent) }
            else -> stopSelf()
        }
        // Recovery after a process kill is part of phase 3.
        return START_NOT_STICKY
    }

    private fun begin(state: String, block: suspend () -> Unit) {
        val previous = work
        work = scope.launch {
            previous?.cancel()
            previous?.join()
            releaseMedia()
            acquireLocks()
            setState(state)
            statusFlow.update { it.copy(error = "-", smbSpeed = 0.0, smbBytes = 0, servedBytes = 0) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("Operation failed", e)
                statusFlow.update { it.copy(error = "${e.javaClass.simpleName}: ${e.message}") }
                stopSelf()
            }
        }
    }

    private suspend fun play(intent: Intent) {
        val connections = intent.getIntExtra(EXTRA_CONNECTIONS, 2).coerceIn(1, 4)
        val input = open(intent, connections)
        val http = serve(input, intent)
        val url = http.url(wifiAddress(), VIDEO)
        AppLog.info("File ready: size=${input.size} connections=$connections")
        loadId++
        setState("CASTING")
        val device = intent.getStringExtra(EXTRA_DEVICE).orEmpty()
        val title = intent.getStringExtra(EXTRA_URL).orEmpty().substringAfterLast('/')
        CastController.get(
            this,
            ready = { controller ->
                cast = controller
                controller.onState = ::onCastState
                controller.startScan()
                controller.play(device, url, if (title.endsWith(".mkv")) "video/x-matroska" else "video/mp4", title, loadId)
            },
            failed = { e ->
                AppLog.error("Cast SDK is not available", e)
                statusFlow.update { it.copy(error = "Cast SDK: ${e.message}") }
                stopSelf()
            },
        )
        monitor(input, http)
    }

    private fun onCastState(state: String) {
        if (state == castState) return
        castState = state
        updateContext()
        AppLog.info("Cast state changed")
        statusFlow.update { it.copy(cast = state) }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        if (state == "IDLE_FINISHED") stopSelf()
    }

    private suspend fun monitor(input: RemoteMedia, http: MediaServer) {
        var lastBytes = 0L
        var lastTime = SystemClock.elapsedRealtime()
        var logBytes = 0L
        var logServed = 0L
        var logTime = lastTime
        while (true) {
            delay(1000)
            val now = SystemClock.elapsedRealtime()
            val bytes = input.bytesRead
            val served = http.bytesServed
            val position = cast?.positionMs ?: 0
            statusFlow.update {
                it.copy(
                    smbSpeed = megabytesPerSecond(bytes - lastBytes, now - lastTime),
                    smbBytes = bytes,
                    servedBytes = served,
                    positionMs = position,
                    durationMs = cast?.durationMs ?: 0,
                )
            }
            lastBytes = bytes
            // A gap shows that Android suspended the CPU.
            if (now - lastTime > 3000) AppLog.info("Timer gap: ${now - lastTime} ms")
            lastTime = now
            updateContext()
            if (now - logTime >= 10_000) {
                val smb = megabytesPerSecond(bytes - logBytes, now - logTime)
                val out = megabytesPerSecond(served - logServed, now - logTime)
                val power = getSystemService(PowerManager::class.java)
                AppLog.info(
                    String.format(
                        Locale.ROOT, "METRIC smb=%.2fMB/s http=%.2fMB/s read=%d served=%d screen=%b doze=%b",
                        smb, out, bytes, served, power.isInteractive, power.isDeviceIdleMode,
                    ),
                )
                logBytes = bytes
                logServed = served
                logTime = now
            }
        }
    }

    /** Reads the same quantity of data with 1, 2 and 4 connections. */
    private suspend fun speedTest(intent: Intent) {
        val results = mutableListOf<String>()
        for (connections in listOf(1, 2, 4)) {
            val input = open(intent, connections)
            // Each run uses a different file area.
            val start = TEST_BYTES * results.size
            val end = minOf(start + TEST_BYTES, input.size) - 1
            if (end <= start) throw IOException("The file is too small for the speed test")
            val begin = SystemClock.elapsedRealtime()
            input.stream(start, end) { }
            val elapsed = SystemClock.elapsedRealtime() - begin
            releaseMedia()
            results += String.format(Locale.ROOT, "%dx=%.2f", connections, megabytesPerSecond(end - start + 1, elapsed))
            AppLog.info("SPEED_TEST MB/s ${results.last()}")
            statusFlow.update { it.copy(speedTest = results.joinToString(" ")) }
        }
        stopSelf()
    }

    /** Reads the full file through the HTTP server. Compare the SHA-256 value with the file on the PC. */
    private suspend fun verify(intent: Intent) {
        val input = open(intent, 2)
        val http = serve(input, intent)
        val progress = scope.launch { monitor(input, http) }
        val begin = SystemClock.elapsedRealtime()
        val hash = withContext(Dispatchers.IO) {
            val connection = URL(http.url("127.0.0.1", VIDEO)).openConnection() as HttpURLConnection
            if (connection.contentLengthLong != input.size) throw IOException("The HTTP size is wrong")
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(256 * 1024)
            connection.inputStream.use { stream ->
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
        progress.cancel()
        val speed = megabytesPerSecond(input.size, SystemClock.elapsedRealtime() - begin)
        AppLog.info(String.format(Locale.ROOT, "VERIFY size=%d speed=%.2fMB/s sha256=%s", input.size, speed, hash))
        stopSelf()
    }

    /** Writes a progress file for the video in `url`, replaces it and reads it again. The file stays on the share. */
    private suspend fun writeTest(intent: Intent) {
        val (config, path) = intent.target()
        val drive = SmbNetworkSource(config, AppLog).also { source = it }
        val file = RemotePath.join(RemotePath.parent(path), AppFiles.progress(RemotePath.name(path)))
        for (text in listOf("first and longer", "second")) {
            drive.writeSmallFile(file, text.toByteArray())
            val reader = drive.open(file)
            val bytes = ByteArray(reader.size.toInt())
            reader.readAt(0, bytes)
            reader.close()
            if (String(bytes) != text) throw IOException("The file content is wrong")
        }
        AppLog.info("WRITE passed")
        stopSelf()
    }

    private suspend fun open(intent: Intent, connections: Int): RemoteMedia {
        val (config, path) = intent.target()
        val drive = SmbNetworkSource(config, AppLog).also { source = it }
        return RemoteMedia.open(drive, path, AppLog, connections).also { media = it }
    }

    private suspend fun serve(input: RemoteMedia, intent: Intent): MediaServer {
        val http = MediaServer(AppLog).also { server = it }
        http.start()
        http.publish(VIDEO, intent.target().second.substringAfterLast('.'), input)
        return http
    }

    private fun megabytesPerSecond(bytes: Long, millis: Long) = if (millis <= 0) 0.0 else bytes / 1000.0 / millis

    /** Splits `smb://host:port/share/path`. */
    private fun Intent.target(): Pair<SmbConfig, String> {
        val match = URL_PARTS.matchEntire(getStringExtra(EXTRA_URL).orEmpty()) ?: throw IOException("The URL is not valid")
        val (host, port, share, path) = match.destructured
        val config = SmbConfig(
            "lab", host, share, port.toIntOrNull() ?: SmbConfig.DEFAULT_PORT,
            getStringExtra(EXTRA_USER).orEmpty(), getStringExtra(EXTRA_PASSWORD).orEmpty(),
        )
        return config to path
    }

    private fun wifiAddress(): String {
        val manager = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val wifi = manager.allNetworks.firstOrNull {
            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        return manager.getLinkProperties(wifi)?.linkAddresses?.map { it.address }
            ?.firstOrNull { it is Inet4Address }?.hostAddress ?: throw IOException("No Wi-Fi IPv4 address")
    }

    /** onDestroy always releases the locks. */
    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        if (wakeLock != null) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TenaciousCast:playback").apply { acquire() }
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        // Low latency mode operates only with the screen on. Phase 0 tests this mode with the screen off.
        @Suppress("DEPRECATION")
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "TenaciousCast:playback").apply { acquire() }
        AppLog.info("Wake lock and Wi-Fi lock acquired")
    }

    private suspend fun releaseMedia() {
        val oldServer = server
        val oldMedia = media
        val oldSource = source
        server = null
        media = null
        source = null
        oldServer?.stop()
        oldMedia?.close()
        oldSource?.close()
    }

    override fun onDestroy() {
        AppLog.info("Service stops")
        scope.cancel()
        cast?.apply {
            onState = {}
            stopScan()
            stop()
        }
        // The timeout of the server stop is short. The service must release all resources here.
        runBlocking { releaseMedia() }
        wifiLock?.takeIf { it.isHeld }?.release()
        wakeLock?.takeIf { it.isHeld }?.release()
        castState = "NOT_CONNECTED"
        statusFlow.update { it.copy(service = "IDLE", cast = castState, smbSpeed = 0.0) }
        AppLog.context = "state=IDLE load=$loadId"
        super.onDestroy()
    }

    private fun setState(state: String) {
        statusFlow.update { it.copy(service = state) }
        updateContext()
        AppLog.info("Service state changed")
    }

    private fun updateContext() {
        val status = statusFlow.value
        AppLog.context = "state=${status.service}/$castState load=$loadId pos=${status.positionMs}"
    }

    private fun startInForeground() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.lab_notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID, notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, LabActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.lab_notification_text, statusFlow.value.service, castState))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_PLAY = "com.tenaciouscast.app.PLAY"
        const val ACTION_TEST = "com.tenaciouscast.app.TEST"
        const val ACTION_VERIFY = "com.tenaciouscast.app.VERIFY"
        const val ACTION_WRITE = "com.tenaciouscast.app.WRITE"
        const val EXTRA_URL = "url"
        const val EXTRA_USER = "user"
        const val EXTRA_PASSWORD = "password"
        const val EXTRA_DEVICE = "device"
        const val EXTRA_CONNECTIONS = "connections"
        private const val VIDEO = "0"
        private val URL_PARTS = Regex("smb://([^:/]+)(?::(\\d+))?/([^/]+)/(.+)")
        private const val CHANNEL = "playback"
        private const val NOTIFICATION_ID = 1
        private const val TEST_BYTES = 64L * 1024 * 1024
    }
}
