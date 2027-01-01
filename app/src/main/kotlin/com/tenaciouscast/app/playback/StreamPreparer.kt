package com.tenaciouscast.app.playback

import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.MediaPreparer
import com.tenaciouscast.core.PreparedMedia
import com.tenaciouscast.core.RemoteMedia
import com.tenaciouscast.core.SourceException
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

    val bytesRead get() = media?.bytesRead ?: 0
    val bytesServed get() = server?.bytesServed ?: 0

    override suspend fun prepare(video: VideoRef): PreparedMedia {
        release()
        val opened = RemoteMedia.open(drives.source(video.driveId), video.path, log, connections).also { media = it }
        val host = localAddress()?.hostAddress ?: throw SourceException.Unreachable("The phone has no local address")
        // Each session has a new server, and thus a new token.
        val http = MediaServer(log).also { server = it }
        try {
            http.start()
        } catch (e: IOException) {
            throw SourceException.Other("The HTTP server cannot start", e)
        }
        val extension = video.title.substringAfterLast('.', "").lowercase()
        http.publish(VIDEO_ID, extension, opened)
        log.info("Video ready: size=${opened.size} connections=$connections")
        return PreparedMedia(http.url(host, VIDEO_ID), VideoType.mime(extension), video.title)
    }

    override suspend fun release() = withContext(NonCancellable) {
        server?.stop()
        server = null
        media?.close()
        media = null
    }

    private companion object {
        const val VIDEO_ID = "0"
    }
}
