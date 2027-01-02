package com.tenaciouscast.app.lab

import android.app.Activity
import android.os.Bundle
import com.tenaciouscast.app.App
import com.tenaciouscast.app.AppLog
import com.tenaciouscast.app.drives.Credentials
import com.tenaciouscast.app.drives.Drive
import com.tenaciouscast.app.drives.DriveInput
import com.tenaciouscast.app.library.LibraryView
import com.tenaciouscast.cast.DiscoveryChannel
import com.tenaciouscast.cast.GatewayChoice
import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.DeviceProfile
import com.tenaciouscast.core.FolderKind
import com.tenaciouscast.core.LibraryItem
import com.tenaciouscast.core.LibraryRoot
import com.tenaciouscast.core.MediaRequest
import com.tenaciouscast.core.MovieCollection
import com.tenaciouscast.core.PlaybackEvent
import com.tenaciouscast.core.RemoteMedia
import com.tenaciouscast.core.RootKey
import com.tenaciouscast.core.RootKind
import com.tenaciouscast.core.Series
import com.tenaciouscast.core.VideoRef
import com.tenaciouscast.core.WatchStatus
import com.tenaciouscast.core.WatchSummary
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
            // Selects a device profile, for example ULTRA. With no "name", the model selects it.
            "profile" -> playback.profile = extras.getString("name")?.let { name -> DeviceProfile.all.first { it.name == name } }
            "dolby" -> playback.cast.devices.setDolby(extras.required("castId"), extras.getBoolean("enabled"))
            "copy" -> playback.factory.isCopyOn = extras.getBoolean("enabled")
            "connections" -> playback.preparer.connections = extras.getInt("count").coerceIn(1, 4)
            "search" -> playback.cast.devices.search(scanNetwork = true)
            "add" -> AppLog.info("ADB add: ${playback.cast.devices.add(extras.required("host"))?.target?.name}")
            "devices" -> playback.cast.devices.devices.value.orEmpty().forEach { AppLog.info("ADB device: $it") }
            "next" -> playback.send(PlaybackEvent.Next)
            "autoplay" -> playback.setAutoplay(extras.getBoolean("enabled"))
            "writes" -> app.setWrites(drive(extras).id, extras.getBoolean("permitted"))
            "root" -> root(extras)
            "refresh" -> RootKind.entries.forEach(app.libraryView::refresh)
            "library" -> library()
            "correct" -> correct(extras)
            "mark" -> mark(extras)
            "undo" -> requireNotNull(app.libraryView.lastMark.value) { "There is no action to undo" }.undo()
            "progress" -> progress(extras)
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

    private suspend fun drive(extras: Bundle): Drive {
        val share = extras.required("share")
        return requireNotNull(app.drives.drives.first().firstOrNull { it.share == share }) { "The drive is not saved" }
    }

    private suspend fun Bundle.video() = VideoRef(drive(this).id, required("path"))

    /** With no extra "kind", removes the root. */
    private suspend fun root(extras: Bundle) {
        val key = RootKey(drive(extras).id, extras.getString("path").orEmpty())
        val kind = extras.getString("kind") ?: return app.library.removeRoot(key)
        app.library.addRoot(key, RootKind.valueOf(kind))
    }

    /** Waits for the scans, then writes the classification and the status to the log. */
    private suspend fun library() {
        withTimeout(120_000) { app.library.roots.first { roots -> roots != null && roots.none { it.scan?.isActive == true } } }
        val entries = app.libraryView.entries.first { it != null }.orEmpty()
        entries.forEach { entry ->
            val item = entry.item
            AppLog.info("ADB library: ${item.line()} ${entry.summary.line()} next=${entry.next?.path}")
            if (item is Series) item.seasons.forEach { season ->
                val summary = entry.summary(season.episodes.map { it.file })
                AppLog.info("ADB library:   season ${season.number} ${summary.line()} ${season.episodes.joinToString { it.code }}")
            }
            if (item is MovieCollection) item.items.forEach { AppLog.info("ADB library:   ${it.line()} ${entry.summary(it.videos).line()}") }
        }
        for (status in listOf(null) + WatchStatus.entries) {
            val counts = RootKind.entries.associateWith { LibraryView.filter(entries, it, status, null).size }
            AppLog.info("ADB filter: ${status ?: "ALL"} $counts")
        }
        AppLog.info("ADB continue: ${LibraryView.continueWatching(entries).map { it.item.title }}")
    }

    private fun LibraryItem.line() = "${javaClass.simpleName} \"$title\" year=$year category=$category videos=${videos.size}"
    private fun WatchSummary.line() = "$status $watched/$total"

    private suspend fun correct(extras: Bundle) {
        val (root, folder) = find(extras)
        app.library.correct(root.key, folder, FolderKind.valueOf(extras.required("kind")), extras.getInt("season").takeIf { it > 0 })
    }

    /** Returns the root and the path relative to it. */
    private suspend fun find(extras: Bundle): Pair<LibraryRoot, String> {
        val drive = drive(extras).id
        val path = extras.required("path")
        val root = app.library.roots.first { it != null }.orEmpty()
            .firstOrNull { it.key.driveId == drive && (it.key.path.isEmpty() || path.startsWith("${it.key.path}/")) }
        requireNotNull(root) { "The library does not contain the path" }
        return root to path.removePrefix(root.key.path).removePrefix("/")
    }

    /** Marks a video, or all videos of an item below a folder. */
    private suspend fun mark(extras: Bundle) {
        val (root, path) = find(extras)
        val entries = app.libraryView.entries.first { it != null }.orEmpty().filter { it.root.key == root.key }
        val (entry, files) = entries.firstNotNullOfOrNull { entry ->
            val files = entry.item.videos.filter { it.path == path || it.path.startsWith("$path/") }
            if (files.isEmpty()) null else entry to files
        } ?: throw IllegalArgumentException("The library does not contain the path")
        app.libraryView.mark(entry, files, extras.getBoolean("watched", true))
    }

    private suspend fun progress(extras: Bundle) {
        val video = extras.video()
        val resume = app.progress.resumeMs(video)
        val saved = app.progress.all.first().firstOrNull { it.driveId == video.driveId && it.path == video.path }
        AppLog.info("ADB progress: resume=$resume saved=${saved?.progress} pending=${saved?.isPending}")
    }

    private suspend fun play(extras: Bundle) {
        val name = extras.required("device")
        // After a process start, the registry needs a short time.
        val device = withTimeout(5_000) { playback.cast.devices.devices.first { it != null } }
            .orEmpty().firstOrNull { it.target.name == name || it.host == name }
        requireNotNull(device) { "The Chromecast is not in the registry" }
        // With no extra "seconds", the video starts from the saved position.
        playback.start(extras.video(), device.target, if (extras.containsKey("seconds")) extras.getInt("seconds") * 1000L else null)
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
        val preparer = playback.newPreparer()
        val target = CastTarget("", "")
        try {
            val media = preparer.prepare(MediaRequest(extras.video(), target)) { }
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
