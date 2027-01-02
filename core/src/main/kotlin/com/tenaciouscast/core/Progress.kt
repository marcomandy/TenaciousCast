package com.tenaciouscast.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.format.DateTimeParseException

enum class WatchStatus { NOT_STARTED, IN_PROGRESS, WATCHED }

/** The watch data of one video. All positions refer to the source video. */
data class Progress(
    val positionMs: Long,
    val durationMs: Long?,
    val watched: Boolean,
    val updatedAtMs: Long,
    val sizeBytes: Long,
) {
    val status
        get() = when {
            watched -> WatchStatus.WATCHED
            positionMs >= MINIMUM_MS -> WatchStatus.IN_PROGRESS
            else -> WatchStatus.NOT_STARTED
        }

    /** The start position of the next playback. */
    val resumeMs get() = if (status == WatchStatus.IN_PROGRESS) positionMs - BACK_MS else 0

    companion object {
        /** A shorter position is the same as no position. */
        const val MINIMUM_MS = 30_000L
        const val BACK_MS = 5_000L
        private const val WATCHED_PERCENT = 95

        fun isComplete(positionMs: Long, durationMs: Long?) =
            durationMs != null && durationMs > 0 && positionMs * 100 > durationMs * WATCHED_PERCENT
    }
}

/** The text file next to the video. See "Progress files next to the videos" in docs/DESIGN.md. */
@Serializable
data class ProgressFile(
    val version: Int = VERSION,
    val file: String,
    val sizeBytes: Long = 0,
    val positionMs: Long = 0,
    val durationMs: Long? = null,
    val watched: Boolean = false,
    val updatedAt: String,
    val device: String = "",
) {
    companion object {
        const val VERSION = 1
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

        fun encode(videoName: String, progress: Progress, device: String): ByteArray = json.encodeToString(
            ProgressFile(
                file = videoName, sizeBytes = progress.sizeBytes, positionMs = progress.positionMs,
                durationMs = progress.durationMs, watched = progress.watched,
                updatedAt = Instant.ofEpochMilli(progress.updatedAtMs).toString(), device = device,
            ),
        ).encodeToByteArray()

        /** Returns null for a file that is not readable. The next write replaces it. */
        fun decode(bytes: ByteArray, log: Log): Progress? = try {
            val value = json.decodeFromString<ProgressFile>(bytes.decodeToString())
            Progress(
                value.positionMs.coerceAtLeast(0), value.durationMs?.takeIf { it > 0 }, value.watched,
                Instant.parse(value.updatedAt).toEpochMilli(), value.sizeBytes,
            )
        } catch (e: SerializationException) {
            log.error("A progress file is not readable", e)
            null
        } catch (e: DateTimeParseException) {
            log.error("A progress file has no valid time", e)
            null
        } catch (e: ArithmeticException) {
            log.error("A progress file has no valid time", e)
            null
        }
    }
}
