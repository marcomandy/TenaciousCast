package com.tenaciouscast.media

import com.tenaciouscast.core.Log
import com.tenaciouscast.core.MediaPlan
import com.tenaciouscast.core.RemoteEntry
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.VideoRef
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * The converted files on the phone. The file system contains all data: the name is the key,
 * and the modification time is the last use. The functions block.
 */
class MediaCache(
    private val folder: File,
    private val log: Log,
    private val limitBytes: Long = 20 * GB,
    private val reserveBytes: Long = 2 * GB,
    private val freeBytes: () -> Long = { folder.usableSpace },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** A changed source file, or a different plan, has a different key. */
    fun key(video: VideoRef, entry: RemoteEntry, plan: MediaPlan): String {
        val text = listOf(video.driveId, video.path, entry.sizeBytes, entry.modifiedAtMs, plan.action, plan.audioIndex, plan.lines)
        return MessageDigest.getInstance("SHA-256").digest(text.joinToString("\n").toByteArray())
            .take(16).joinToString("") { "%02x".format(it) }
    }

    fun find(key: String): File? = file(key).takeIf { it.isFile && it.length() > 0 }?.also { it.setLastModified(clock()) }

    private fun file(key: String) = File(folder, "$key.mp4")

    /** FFmpeg writes this file. Only [commit] makes it visible. */
    fun part(key: String): File {
        folder.mkdirs()
        return File(folder, "$key.part")
    }

    fun commit(key: String): File = try {
        Files.move(part(key).toPath(), file(key).toPath(), StandardCopyOption.REPLACE_EXISTING)
        file(key).also { it.setLastModified(clock()) }
    } catch (e: IOException) {
        throw SourceException.ConversionFailed("The converted file is not in the cache", e)
    }

    /** A process kill leaves an incomplete file. */
    fun removeParts() = files().filter { it.extension == "part" }.forEach(::delete)

    fun discard(key: String) = delete(part(key))

    /** Deletes the oldest files. Never deletes the files in [used]: the current video and the next one. */
    fun makeSpace(bytes: Long, used: Set<String>) {
        // The free space of a missing folder is 0.
        folder.mkdirs()
        val complete = files().filter { it.extension == "mp4" }
        var total = complete.sumOf { it.length() }
        for (file in complete.filter { it.nameWithoutExtension !in used }.sortedBy { it.lastModified() }) {
            if (total + bytes <= limitBytes && freeBytes() >= bytes + reserveBytes) return
            val size = file.length()
            if (delete(file)) total -= size
        }
        if (total + bytes > limitBytes || freeBytes() < bytes + reserveBytes) {
            throw SourceException.NoSpace("The video needs ${bytes / 1_000_000} MB. The phone has ${freeBytes() / 1_000_000} MB free")
        }
    }

    private fun files() = folder.listFiles().orEmpty().toList()

    private fun delete(file: File): Boolean = try {
        Files.deleteIfExists(file.toPath())
        true
    } catch (e: IOException) {
        log.error("A cache file is not deleted", e)
        false
    }

    companion object {
        const val GB = 1_000_000_000L
    }
}
