package com.tenaciouscast.app.playback

import com.tenaciouscast.app.drives.AesGcmCipher
import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.PauseCause
import com.tenaciouscast.core.PlaybackIntent
import com.tenaciouscast.core.SavedPlayback
import com.tenaciouscast.core.VideoRef
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException

/** The HTTP address of the video. The same values make the same URL after a process kill. */
@Serializable
data class StreamKey(val port: Int, val token: String) {
    override fun toString() = "StreamKey(port=$port)"
}

@Serializable
data class SavedVideo(val path: String, val label: String?)

@Serializable
data class SavedSession(
    val driveId: String,
    val path: String,
    val castId: String,
    val deviceName: String,
    val positionMs: Long,
    val play: Boolean,
    val loadId: Int,
    val pause: PauseCause?,
    val durationMs: Long?,
    val stream: StreamKey?,
    val savedAtMs: Long,
    val label: String? = null,
    /** All videos of a queue are on one drive. */
    val queue: List<SavedVideo> = emptyList(),
    val autoplay: Boolean = true,
    val isLoaded: Boolean = true,
    val isAutomatic: Boolean = false,
) {
    fun playback() = SavedPlayback(
        PlaybackIntent(VideoRef(driveId, path, label), CastTarget(castId, deviceName), positionMs, play), loadId, pause, durationMs,
        queue.map { VideoRef(driveId, it.path, it.label) }, autoplay, isLoaded, isAutomatic,
    )
}

/** One encrypted file for the recovery after a process kill. The functions block. */
class PlaybackStore(private val file: File, private val cipher: AesGcmCipher, private val log: Log) {
    fun save(session: SavedSession) {
        try {
            val next = File(file.path + ".tmp")
            next.writeBytes(cipher.encrypt(Json.encodeToString(session).encodeToByteArray(), CONTEXT))
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            log.error("The playback state is not saved", e)
        } catch (e: GeneralSecurityException) {
            log.error("The phone cannot encrypt the playback state", e)
        }
    }

    /** Returns null if there is no file, or if the file is not readable or too old. */
    fun load(nowMs: Long): SavedSession? {
        if (!file.exists()) return null
        val saved = try {
            Json.decodeFromString<SavedSession>(cipher.decrypt(file.readBytes(), CONTEXT).decodeToString())
        } catch (e: IOException) {
            return unreadable(e)
        } catch (e: GeneralSecurityException) {
            return unreadable(e)
        } catch (e: SerializationException) {
            return unreadable(e)
        }
        if (nowMs - saved.savedAtMs in 0..MAXIMUM_AGE_MS) return saved
        log.info("The saved playback state is too old")
        delete()
        return null
    }

    private fun unreadable(error: Exception): SavedSession? {
        log.error("The saved playback state is not readable", error)
        delete()
        return null
    }

    fun delete() {
        try {
            Files.deleteIfExists(file.toPath())
        } catch (e: IOException) {
            log.error("The saved playback state is not deleted", e)
        }
    }

    companion object {
        const val MAXIMUM_AGE_MS = 30 * 60_000L
        private const val CONTEXT = "playback"
    }
}
