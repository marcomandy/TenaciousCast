package com.tenaciouscast.app.playback

import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.MediaPreparer
import com.tenaciouscast.core.PreparedMedia
import com.tenaciouscast.core.RemoteMedia
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.VideoFiles
import com.tenaciouscast.core.VideoRef
import com.tenaciouscast.server.MediaServer
import com.tenaciouscast.server.VideoType
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.Inet4Address

/** Opens a video on a drive and serves it over HTTP. Phase 5 adds the analysis and the transcode. */
class StreamPreparer(
    private val drives: DriveRepository,
    private val log: Log,
    private val localAddress: () -> Inet4Address?,
) : MediaPreparer {
    /** Parallel SMB reads for each video. See "SMB reader" in docs/DESIGN.md. */
    var connections = 4

    @Volatile
    private var media: RemoteMedia? = null

    @Volatile
    private var server: MediaServer? = null
    private var current: VideoRef? = null
    private var restored: StreamKey? = null

    val bytesRead get() = media?.bytesRead ?: 0
    val bytesServed get() = server?.bytesServed ?: 0
    override val dataIdleMs get() = server?.lastServedNanos?.let { (System.nanoTime() - it) / 1_000_000 }

    /** Identifies the URL of the current video. */
    val key get() = server?.let { StreamKey(it.port, it.token) }

    /** The next video gets the URL that it had before the process kill. */
    fun restore(key: StreamKey?) {
        restored = key
    }

    override suspend fun prepare(video: VideoRef): PreparedMedia {
        val host = localAddress()?.hostAddress ?: throw SourceException.Unreachable("The phone has no local address")
        val http = server
        val isSame = current?.isSameFile(video) == true
        if (isSame && http != null && isHealthy(video)) return prepared(video, http, host)
        val key = restored ?: key.takeIf { isSame }
        release()
        restored = key
        val opened = RemoteMedia.open(drives.source(video.driveId), video.path, log, connections).also { media = it }
        // A new video has a new token.
        val next = (if (key == null) MediaServer(log) else MediaServer(log, key.token)).also { server = it }
        try {
            next.start(listOfNotNull(key?.port) + MediaServer.DEFAULT_PORTS)
        } catch (e: IOException) {
            throw SourceException.Other("The HTTP server cannot start", e)
        }
        next.publish(VIDEO_ID, video.extension, opened)
        current = video
        restored = null
        log.info("Video ready: size=${opened.size} connections=$connections")
        return prepared(video, next, host)
    }

    /** Throws if the drive does not respond. Returns false if the video must be opened again. */
    private suspend fun isHealthy(video: VideoRef): Boolean {
        val entry = drives.source(video.driveId).stat(video.path)
        return entry.sizeBytes == media?.size && server?.isActive() == true
    }

    private fun prepared(video: VideoRef, http: MediaServer, host: String) =
        PreparedMedia(http.url(host, VIDEO_ID), VideoType.mime(video.extension), video.title, sizeBytes = media?.size ?: 0)

    private val VideoRef.extension get() = VideoFiles.extension(path)

    override suspend fun release() = withContext(NonCancellable) {
        server?.stop()
        server = null
        media?.close()
        media = null
        current = null
        restored = null
    }

    private companion object {
        const val VIDEO_ID = "0"
    }
}
