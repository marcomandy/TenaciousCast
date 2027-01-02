package com.tenaciouscast.app.lab

import android.app.Activity
import android.os.Bundle
import com.tenaciouscast.app.App
import com.tenaciouscast.app.AppLog
import com.tenaciouscast.app.drives.Credentials
import com.tenaciouscast.app.drives.DriveInput
import com.tenaciouscast.app.drives.localAddresses
import com.tenaciouscast.app.playback.StreamPreparer
import com.tenaciouscast.cast.DiscoveryChannel
import com.tenaciouscast.cast.GatewayChoice
import com.tenaciouscast.core.PlaybackEvent
import com.tenaciouscast.core.RemoteMedia
import com.tenaciouscast.core.VideoRef
import com.tenaciouscast.smb.SmbConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * Lets `adb` control the app through the same functions as the UI. It has no screen. Each result goes to the log.
 * The commands are in `CLAUDE.md`.
 */
class AdbActivity : Activity() {
    private val app get() = application as App
    private val playback get() = app.playback

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val extras = intent.extras ?: Bundle.EMPTY
        val action = extras.getString("action").orEmpty()
        AppLog.info("ADB action: $action")
        app.scope.launch {
            try {
                run(action, extras)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("ADB action failed: $action", e)
            }
        }
        finish()
    }

    private suspend fun run(action: String, extras: Bundle) {
        when (action) {
            "drive" -> saveDrive(extras)
            "play" -> play(extras)
            "pause" -> playback.send(PlaybackEvent.Pause)
            "resume" -> playback.send(PlaybackEvent.Play)
            "stop" -> playback.send(PlaybackEvent.Stop)
            "retry" -> playback.send(PlaybackEvent.Retry)
            // Simulates a change of the phone address. The HTTP server does not change.
            "network" -> playback.send(PlaybackEvent.Network(extras.getString("host")))
            "seek" -> playback.send(PlaybackEvent.SeekTo(extras.getInt("seconds") * 1000L))
            "simulate" -> playback.cast.simulate(
                GatewayChoice.valueOf(extras.getString("gateway", "AUTO")),
                extras.getString("off").orEmpty().split(',').filter { it.isNotEmpty() }.map(DiscoveryChannel::valueOf).toSet(),
            )
            "connections" -> playback.preparer.connections = extras.getInt("count").coerceIn(1, 4)
            "search" -> playback.cast.devices.search(scanNetwork = true)
            "add" -> AppLog.info("ADB add: ${playback.cast.devices.add(extras.required("host"))?.target?.name}")
            "devices" -> playback.cast.devices.devices.value.orEmpty().forEach { AppLog.info("ADB device: $it") }
            "speed" -> speed(extras)
            "verify" -> verify(extras)
            else -> throw IllegalArgumentException("The action is not known")
        }
    }

    private fun Bundle.required(key: String) = requireNotNull(getString(key)) { "The extra $key is missing" }

    private suspend fun saveDrive(extras: Bundle) {
        val share = extras.required("share")
        val user = extras.getString("user").orEmpty()
        val error = app.drives.testAndSave(
            DriveInput(
                app.drives.drives.first().firstOrNull { it.share == share }?.id, extras.required("host"),
                extras.getInt("port", SmbConfig.DEFAULT_PORT), share,
                if (user.isEmpty()) null else Credentials(user, extras.getString("password").orEmpty()),
            ),
        )
        AppLog.info("ADB drive: ${error?.javaClass?.simpleName ?: "saved"}")
    }

    private suspend fun Bundle.video(): VideoRef {
        val share = required("share")
        val drive = requireNotNull(app.drives.drives.first().firstOrNull { it.share == share }) { "The drive is not saved" }
        return VideoRef(drive.id, required("path"))
    }

    private suspend fun play(extras: Bundle) {
        val name = extras.required("device")
        // After a process start, the registry needs a short time.
        val device = withTimeout(5_000) { playback.cast.devices.devices.first { it != null } }
            .orEmpty().firstOrNull { it.target.name == name || it.host == name }
        requireNotNull(device) { "The Chromecast is not in the registry" }
        playback.start(extras.video(), device.target, extras.getInt("seconds") * 1000L)
    }

    /** Reads the same quantity of data with 1, 2 and 4 connections. Each run uses a different file area. */
    private suspend fun speed(extras: Bundle) {
        val video = extras.video()
        val results = listOf(1, 2, 4).mapIndexed { index, connections ->
            val media = RemoteMedia.open(app.drives.source(video.driveId), video.path, AppLog, connections)
            try {
                val begin = System.nanoTime()
                media.stream(TEST_BYTES * index, minOf(TEST_BYTES * (index + 1), media.size) - 1) { }
                String.format(Locale.ROOT, "%dx=%.2f", connections, TEST_BYTES * 1e3 / (System.nanoTime() - begin))
            } finally {
                media.close()
            }
        }
        AppLog.info("ADB speed MB/s: $results")
    }

    /** Reads the full file through its own HTTP server. Compare the SHA-256 value with the file on the PC. */
    private suspend fun verify(extras: Bundle) {
        val preparer = StreamPreparer(app.drives, AppLog) { localAddresses(this).firstOrNull() }
        preparer.connections = playback.preparer.connections
        try {
            val media = preparer.prepare(extras.video())
            val hash = withContext(Dispatchers.IO) {
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(256 * 1024)
                URL(media.url).openStream().use { stream ->
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
            AppLog.info("ADB verify: bytes=${preparer.bytesRead} sha256=$hash")
        } finally {
            preparer.release()
        }
    }

    private companion object {
        const val TEST_BYTES = 64L * 1024 * 1024
    }
}
