package com.tenaciouscast.core

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.Collections
import kotlin.time.Duration

/** Reads the folders below a root. Changes nothing on the drive. */
class LibraryScanner(private val log: Log, private val isPlaying: () -> Boolean) {
    private val permits = Semaphore(PARALLEL_FOLDERS)
    private val slowMutex = Mutex()

    /**
     * Returns the videos below [folder], with paths relative to [root].
     * [onFolder] gets the videos that the scan found until now.
     * [onProgressFile] gets the path of the video on the share.
     */
    suspend fun scan(
        source: NetworkSource,
        root: String,
        folder: String,
        onFolder: (List<LibraryFile>) -> Unit,
        onProgressFile: suspend (videoPath: String, file: RemoteEntry) -> Unit,
    ): List<LibraryFile> {
        val found = Collections.synchronizedList(mutableListOf<LibraryFile>())
        coroutineScope {
            suspend fun visit(relative: String, depth: Int) {
                val path = listOf(root, relative).filter { it.isNotEmpty() }.joinToString("/")
                val entries = try {
                    limited { request { source.list(path) } }
                } catch (e: SourceException) {
                    // One folder that refuses access must not stop the scan.
                    if (e.isTemporary || relative == folder) throw e
                    log.error("The scan ignored a folder", e)
                    return
                }
                val videos = entries.filter { !it.isDirectory && VideoFiles.isPlayable(it.name, it.sizeBytes) }
                found += videos.map { LibraryFile(RemotePath.join(relative, it.name), it.sizeBytes, it.modifiedAtMs) }
                onFolder(synchronized(found) { found.toList() })
                entries.filter { it.isDirectory && !it.name.startsWith(".") && !it.name.startsWith("$") }.forEach {
                    if (depth < MAXIMUM_DEPTH) launch { visit(RemotePath.join(relative, it.name), depth + 1) }
                }
                val names = videos.associateBy { it.name }
                entries.filter { !it.isDirectory }.forEach { entry ->
                    val video = names[AppFiles.videoOf(entry.name)] ?: return@forEach
                    launch { limited { onProgressFile(video.path, entry) } }
                }
            }
            visit(folder, if (folder.isEmpty()) 0 else folder.count { it == '/' } + 1)
        }
        return found.toList()
    }

    /** During playback, the scan must not take bandwidth from the video. */
    private suspend fun <T> limited(block: suspend () -> T): T = permits.withPermit {
        if (isPlaying()) slowMutex.withLock { block().also { delay(SLOW_DELAY_MS) } } else block()
    }

    /** The drive can close an idle connection. Thus one immediate new try is necessary. */
    private suspend fun <T> request(block: suspend () -> T): T =
        Retry(limit = Duration.ZERO).run({ if (it.isTemporary) log.error("A scan request failed", it) }, block)

    companion object {
        const val MAXIMUM_DEPTH = 8
        private const val PARALLEL_FOLDERS = 4
        private const val SLOW_DELAY_MS = 250L
    }
}
