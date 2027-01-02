package com.tenaciouscast.app.playback

import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.DriveAccess
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.MediaAction
import com.tenaciouscast.core.MediaContent
import com.tenaciouscast.core.MediaPreparer
import com.tenaciouscast.core.MediaProgress
import com.tenaciouscast.core.MediaRequest
import com.tenaciouscast.core.NextPreparation
import com.tenaciouscast.core.PlaybackTarget
import com.tenaciouscast.core.PreparedMedia
import com.tenaciouscast.core.RemoteMedia
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.VideoFiles
import com.tenaciouscast.core.VideoRef
import com.tenaciouscast.media.CopyingMedia
import com.tenaciouscast.media.FileMedia
import com.tenaciouscast.media.MediaFactory
import com.tenaciouscast.media.PlannedMedia
import com.tenaciouscast.server.MediaServer
import com.tenaciouscast.server.VideoType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.Inet4Address

/**
 * Makes a video ready for the Chromecast and serves it over HTTP.
 * The content comes directly from the drive, or from the converted file on the phone.
 */
class StreamPreparer(
    private val scope: CoroutineScope,
    private val drives: DriveAccess,
    private val factory: MediaFactory,
    private val settings: suspend (CastTarget) -> PlaybackTarget,
    private val log: Log,
    private val nextDelayMs: Long = NEXT_DELAY_MS,
    private val localAddress: () -> Inet4Address?,
) : MediaPreparer {
    /** [file] is null if the content comes from the drive. */
    private class Current(val castId: String, val planned: PlannedMedia, val file: File?, val copy: CopyingMedia?) {
        /** A copy of the source keeps its format. */
        val extension = if (planned.plan.action == MediaAction.DIRECT) VideoFiles.extension(planned.video.path) else "mp4"
    }

    /** Parallel SMB reads for each video. See "SMB reader" in docs/DESIGN.md. */
    var connections = 4

    @Volatile
    private var media: RemoteMedia? = null

    @Volatile
    private var server: MediaServer? = null
    private var current: Current? = null
    private var restored: StreamKey? = null
    private var nextRequest: MediaRequest? = null
    private var nextPlanned: PlannedMedia? = null
    private var nextJob: Job? = null

    val bytesRead get() = media?.bytesRead ?: 0
    val bytesServed get() = server?.bytesServed ?: 0
    override val dataIdleMs get() = server?.lastServedNanos?.let { (System.nanoTime() - it) / 1_000_000 }

    /** The background work must not take bandwidth from the current video. */
    val isBufferGood get() = (current?.copy?.bufferLevel ?: media?.bufferLevel ?: 1.0) >= 0.5

    /** Identifies the URL of the current video. */
    val key get() = server?.let { StreamKey(it.port, it.token) }

    /** The next video gets the URL that it had before the process kill. */
    fun restore(key: StreamKey?) {
        restored = key
    }

    override suspend fun prepare(request: MediaRequest, onProgress: (MediaProgress) -> Unit): PreparedMedia {
        val host = localAddress()?.hostAddress ?: throw SourceException.Unreachable("The phone has no local address")
        val old = current
        val http = server
        val isSame = old?.planned?.video?.isSameFile(request.video) == true && old.castId == request.target.castId
        if (isSame && http != null && old.planned.plan.action >= request.minimum && isHealthy(old)) {
            return prepared(request, old, http, host)
        }
        val key = restored ?: key.takeIf { isSame }
        // A conversion of the next video continues if it is now the current video.
        if (nextRequest?.let { it.video.isSameFile(request.video) && it.target.castId == request.target.castId } != true) stopNext()
        closeCurrent()
        // A failed attempt must not lose the URL.
        restored = key
        val planned = factory.plan(request.video, settings(request.target), request.minimum)
        factory.keep(planned, nextPlanned)
        val file = if (planned.plan.action == MediaAction.DIRECT) factory.cached(planned) else factory.convert(planned, isUrgent = true, onProgress)
        val copy = if (file != null) null else factory.copy(planned) { open(request.video, it) }
        val opened = Current(request.target.castId, planned, file, copy).also { current = it }
        val content: MediaContent = copy ?: file?.let { FileMedia(it) } ?: open(request.video)
        // A new video has a new token.
        val next = (if (key == null) MediaServer(log) else MediaServer(log, key.token)).also { server = it }
        try {
            next.start(listOfNotNull(key?.port) + MediaServer.DEFAULT_PORTS)
        } catch (e: IOException) {
            throw SourceException.Other("The HTTP server cannot start", e)
        }
        next.publish(VIDEO_ID, opened.extension, content)
        restored = null
        log.info("Video ready: action=${planned.plan.action} size=${content.size} isCopying=${copy != null} isCached=${file != null} connections=$connections")
        return prepared(request, opened, next, host)
    }

    private suspend fun open(video: VideoRef, readAheadBytes: Int = READ_AHEAD_BYTES): RemoteMedia {
        media?.close()
        return RemoteMedia.open(drives.source(video.driveId), video.path, log, connections, readAheadBytes).also { media = it }
    }

    /** Throws if the drive does not respond. Returns false if the video must be opened again. */
    private suspend fun isHealthy(old: Current): Boolean {
        if (server?.isActive() != true) return false
        // A file on the phone does not need the drive.
        if (old.file != null || old.copy?.isComplete == true) return factory.cached(old.planned) != null
        return drives.source(old.planned.video.driveId).stat(old.planned.video.path).sizeBytes == media?.size
    }

    private fun prepared(request: MediaRequest, current: Current, http: MediaServer, host: String): PreparedMedia {
        return PreparedMedia(
            http.url(host, VIDEO_ID), VideoType.mime(current.extension), request.video.title,
            sizeBytes = current.planned.entry.sizeBytes, action = current.planned.plan.action,
        )
    }

    override fun prepareNext(request: MediaRequest?, onStatus: (NextPreparation) -> Unit) {
        stopNext()
        if (request == null) return
        nextRequest = request
        nextJob = scope.launch {
            // The current video fills its buffer first.
            delay(nextDelayMs)
            while (true) {
                try {
                    val planned = factory.plan(request.video, settings(request.target), request.minimum)
                    nextPlanned = planned
                    factory.keep(current?.planned, planned)
                    if (planned.plan.action != MediaAction.DIRECT) {
                        factory.convert(planned, isUrgent = false) { onStatus(NextPreparation(it)) }
                    }
                    onStatus(NextPreparation())
                    return@launch
                } catch (e: SourceException) {
                    log.error("The next video is not ready", e)
                    onStatus(NextPreparation(error = e))
                    // At the end of the current video, the app tries again in all cases.
                    if (!e.isTemporary) return@launch
                }
                delay(NEXT_RETRY_MS)
            }
        }
    }

    private fun stopNext() {
        nextJob?.cancel()
        nextJob = null
        nextRequest = null
        nextPlanned = null
    }

    private suspend fun closeCurrent() = withContext(NonCancellable) {
        server?.stop()
        server = null
        current?.let { old -> old.copy?.let { factory.close(old.planned, it) } }
        media?.close()
        media = null
        current = null
    }

    override suspend fun release() {
        stopNext()
        closeCurrent()
        restored = null
        factory.keep()
    }

    private companion object {
        const val VIDEO_ID = "0"
        const val READ_AHEAD_BYTES = 32 * 1024 * 1024
        const val NEXT_DELAY_MS = 10_000L
        const val NEXT_RETRY_MS = 60_000L
    }
}
