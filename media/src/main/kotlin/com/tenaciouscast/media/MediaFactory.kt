package com.tenaciouscast.media

import com.tenaciouscast.core.AnalysisStore
import com.tenaciouscast.core.DriveAccess
import com.tenaciouscast.core.FfmpegCommand
import com.tenaciouscast.core.FfprobeOutput
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.MediaAction
import com.tenaciouscast.core.MediaContent
import com.tenaciouscast.core.MediaInfo
import com.tenaciouscast.core.MediaPlan
import com.tenaciouscast.core.MediaPlanner
import com.tenaciouscast.core.MediaProgress
import com.tenaciouscast.core.PlaybackTarget
import com.tenaciouscast.core.RemoteEntry
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.VideoRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A source file with its analysis and the selected action. [key] identifies the converted file. */
data class PlannedMedia(val video: VideoRef, val entry: RemoteEntry, val info: MediaInfo, val plan: MediaPlan, val key: String)

/** Analyzes videos and converts them. It runs one conversion at a time. */
class MediaFactory(
    private val scope: CoroutineScope,
    private val drives: DriveAccess,
    private val store: AnalysisStore,
    private val ffmpeg: Ffmpeg,
    private val cache: MediaCache,
    private val log: Log,
    /** Returns false if the conversion of the next video must wait. Does not apply to the current video. */
    private val mayWork: (MediaAction) -> Boolean = { true },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class Work(val key: String, val progress: MutableStateFlow<MediaProgress>, @Volatile var isUrgent: Boolean) {
        lateinit var job: Deferred<File>
    }

    /** Only for the test lab: a comparison needs playback without the copy. */
    @Volatile
    var isCopyOn = true

    private val mutex = Mutex()
    private var work: Work? = null

    /** The cache keeps these files. */
    @Volatile
    private var used = emptySet<String>()

    init {
        scope.launch(Dispatchers.IO) { cache.removeParts() }
    }

    /** Reads the file only if the phone has no result for it. */
    suspend fun plan(video: VideoRef, target: PlaybackTarget, minimum: MediaAction = MediaAction.DIRECT): PlannedMedia {
        val entry = drives.source(video.driveId).stat(video.path)
        val info = store.find(video, entry) ?: analyze(video).also { store.save(video, entry, it) }
        val saved = store.minimum(video, entry, target.profile)
        if (minimum > saved) store.saveMinimum(video, entry, target.profile, minimum)
        val plan = MediaPlanner.plan(info, target, maxOf(saved, minimum))
        log.info("Plan: $plan profile=${target.profile.name} container=${info.container} video=${info.video} audio=${info.audio}")
        return PlannedMedia(video, entry, info, plan, cache.key(video, entry, plan))
    }

    private suspend fun analyze(video: VideoRef): MediaInfo {
        val begin = clock()
        val input = MediaInput(drives.source(video.driveId), video.path, log, 2, PROBE_BYTES, 10.seconds)
        val info = try {
            probe(input)
        } catch (e: SourceException.ConversionFailed) {
            throw input.error ?: e
        }
        log.info("Analysis complete: time=${clock() - begin} ms")
        // An unreadable result can have a read error as its cause.
        return info ?: throw input.error ?: SourceException.Unsupported("FFprobe cannot read the file")
    }

    private suspend fun probe(input: MediaInput) = input.use { url ->
        FfprobeOutput.parse(withProcess { ffmpeg.probe(FfprobeOutput.ARGUMENTS + url) }, log)
    }

    suspend fun cached(media: PlannedMedia): File? = withContext(Dispatchers.IO) { cache.find(media.key) }

    /**
     * A video with a high bitrate needs a copy on the phone, because the path to the Chromecast is slow at its peaks.
     * Returns null if the copy is not necessary or if the phone has no space. [open] gets the size of the read-ahead.
     */
    suspend fun copy(media: PlannedMedia, open: suspend (readAheadBytes: Int) -> MediaContent): CopyingMedia? = withContext(Dispatchers.IO) {
        val duration = media.info.durationMs ?: return@withContext null
        val rate = media.entry.sizeBytes * 1_000 / duration.coerceAtLeast(1)
        if (!isCopyOn || rate <= COPY_BYTES_PER_SECOND) return@withContext null
        try {
            cache.makeSpace(media.entry.sizeBytes, used + media.key)
            cache.discard(media.key)
            CopyingMedia(scope, open(CopyingMedia.READ_AHEAD_BYTES), cache.part(media.key), log, rate) { cache.commit(media.key) }.also { it.start() }
        } catch (e: SourceException) {
            log.error("The video plays without a copy on the phone", e)
            null
        } catch (e: IOException) {
            log.error("The video plays without a copy on the phone", e)
            null
        }
    }

    /** Stops the copy. An incomplete copy has no value. */
    suspend fun close(media: PlannedMedia, copy: CopyingMedia) = withContext(Dispatchers.IO) {
        copy.close()
        cache.discard(media.key)
    }

    /** The cache never deletes the files of these videos. */
    fun keep(vararg media: PlannedMedia?) {
        used = media.mapNotNull { it?.key }.toSet()
    }

    /**
     * Returns the converted file. If the same conversion is already active, this waits for it.
     * An urgent conversion replaces a different one. If its caller stops to wait, the conversion stops.
     */
    suspend fun convert(media: PlannedMedia, isUrgent: Boolean, onProgress: (MediaProgress) -> Unit): File {
        cached(media)?.let { return it }
        val current = select(media, isUrgent)
        return coroutineScope {
            val observer = launch { current.progress.collect { onProgress(it) } }
            try {
                current.job.await()
            } catch (e: CancellationException) {
                // The current video can use the conversion that the next video started.
                if (isUrgent || !current.isUrgent) withContext(NonCancellable) { current.job.cancelAndJoin() }
                throw e
            } finally {
                observer.cancel()
            }
        }
    }

    private suspend fun select(media: PlannedMedia, isUrgent: Boolean): Work = mutex.withLock {
        val old = work
        if (old != null && old.key == media.key && old.job.isActive) {
            if (isUrgent) old.isUrgent = true
            return@withLock old
        }
        // The current video always comes first.
        if (old != null) if (isUrgent) old.job.cancelAndJoin() else old.job.join()
        Work(media.key, MutableStateFlow(MediaProgress(media.plan.action)), isUrgent).also { next ->
            work = next
            next.job = scope.async(Dispatchers.IO) { run(media, next) }
        }
    }

    private suspend fun run(media: PlannedMedia, work: Work): File {
        val begin = clock()
        cache.makeSpace(FfmpegCommand.expectedBytes(media.info, media.plan, media.entry.sizeBytes), used + media.key)
        val part = cache.part(media.key)
        try {
            work.waitForPermission(media.plan.action)
            val input = MediaInput(
                drives.source(media.video.driveId), media.video.path, log, if (work.isUrgent) 4 else 2,
                if (work.isUrgent) 4 * NEXT_BYTES else NEXT_BYTES, READ_LIMIT,
            ) { work.waitForPermission(media.plan.action) }
            try {
                input.use { url -> encode(media, work, url, part) }
                check(media, part, input.error)
            } catch (e: SourceException.ConversionFailed) {
                throw input.error ?: e
            }
            log.info("Conversion complete: ${media.plan.action} bytes=${part.length()} time=${clock() - begin} ms")
            return cache.commit(media.key)
        } finally {
            cache.discard(media.key)
        }
    }

    private suspend fun encode(media: PlannedMedia, work: Work, url: String, part: File) {
        val commands = listOf(true, false)
            .map { FfmpegCommand.convert(url, part.path, media.info, media.plan, isHardwareDecoder = it) }.distinct()
        commands.forEachIndexed { index, command ->
            val begin = clock()
            try {
                return withProcess { ffmpeg.convert(command) { time -> work.report(time, media.info.durationMs, clock() - begin) } }
            } catch (e: SourceException.ConversionFailed) {
                if (index == commands.lastIndex) throw e
                log.error("The hardware decoder failed. The app tries the software decoder", e)
            }
        }
    }

    /** Android can stop the process if the phone has little memory. */
    private suspend fun <T> withProcess(block: suspend () -> T): T {
        repeat(PROCESS_LOSSES) {
            try {
                return block()
            } catch (e: SourceException.ConversionFailed) {
                if (!e.isProcessLost) throw e
                log.error("The FFmpeg process is lost. The command starts again", e)
            }
        }
        return block()
    }

    private fun Work.report(timeMs: Long, durationMs: Long?, elapsedMs: Long) {
        val fraction = durationMs?.let { (timeMs.toDouble() / it).coerceIn(0.0, 1.0) }
        val remaining = fraction?.takeIf { it > 0.005 }?.let { (elapsedMs * (1 - it) / it).toLong() }
        progress.value = progress.value.copy(fraction = fraction, remainingMs = remaining)
    }

    /** FFmpeg waits when its input waits. */
    private suspend fun Work.waitForPermission(action: MediaAction) {
        while (!isUrgent && !mayWork(action)) {
            progress.value = progress.value.copy(isWaiting = true)
            delay(WAIT_MS)
        }
        if (progress.value.isWaiting) progress.value = progress.value.copy(isWaiting = false)
    }

    /** FFmpeg also reports success for an input that ended too early. */
    private suspend fun check(media: PlannedMedia, part: File, inputError: SourceException?) {
        val result = FfprobeOutput.parse(withProcess { ffmpeg.probe(FfprobeOutput.ARGUMENTS + part.path) }, log)
            ?: throw SourceException.ConversionFailed("The converted file is not readable")
        if (result.video == null || result.audio.size != (if (media.plan.audioIndex == null) 0 else 1)) {
            throw SourceException.ConversionFailed("The converted file has not all tracks")
        }
        val expected = media.info.durationMs ?: return
        val difference = abs(expected - (result.durationMs ?: 0))
        if (difference <= maxOf(1_000, expected / 200)) return
        // Without a read error, the duration in the source file is not exact. This is frequent for AVI.
        if (inputError == null && difference <= expected / 20) return log.info("The duration is different: $difference ms")
        throw SourceException.ConversionFailed("The converted file has a wrong duration: difference=$difference ms")
    }

    private companion object {
        const val PROBE_BYTES = 2 * 1024 * 1024
        const val NEXT_BYTES = 8 * 1024 * 1024
        const val WAIT_MS = 1_000L
        const val PROCESS_LOSSES = 2
        const val COPY_BYTES_PER_SECOND = 1_000_000L

        /** A new start of a long conversion costs more than a long wait. */
        val READ_LIMIT = 10.minutes
    }
}
