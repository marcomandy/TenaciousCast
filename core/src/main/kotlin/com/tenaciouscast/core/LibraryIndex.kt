package com.tenaciouscast.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.format.DateTimeParseException

/** The result of a scan and the corrections of the user. The app calculates the classification from these values. */
data class LibraryIndex(
    val files: List<LibraryFile> = emptyList(),
    val corrections: Map<String, Correction> = emptyMap(),
    val updatedAtMs: Long = 0,
) {
    /** Adds the values of a different phone. For each folder, the most recent correction wins. */
    fun merge(other: LibraryIndex): LibraryIndex {
        val all = (corrections.keys + other.corrections.keys).associateWith { folder ->
            listOfNotNull(corrections[folder], other.corrections[folder]).maxBy { it.updatedAtMs }
        }
        return copy(corrections = all, files = files.withInfoOf(other.files))
    }

    /** Has no effect if the file changed after the analysis. */
    fun withInfo(analyzed: LibraryFile) = copy(files = files.withInfoOf(listOf(analyzed), replace = true))

    private fun List<LibraryFile>.withInfoOf(others: List<LibraryFile>, replace: Boolean = false): List<LibraryFile> {
        val known = others.filter { it.info != null }.associateBy { it.path }
        if (known.isEmpty()) return this
        return map { file ->
            val other = known[file.path]?.takeIf { it.isSameContent(file) && (replace || file.info == null) }
            if (other == null) file else file.copy(info = other.info)
        }
    }

    /** Replaces the files below [folder]. An empty [folder] is the root. Files that did not change keep their analysis. */
    fun withFiles(folder: String, files: List<LibraryFile>, updatedAtMs: Long): LibraryIndex {
        val others = if (folder.isEmpty()) emptyList() else this.files.filterNot { it.path.startsWith("$folder/") }
        return copy(files = others + files.withInfoOf(this.files), updatedAtMs = updatedAtMs)
    }

    fun encode(rootName: String, device: String): ByteArray = json.encodeToString(
        IndexFile(
            root = rootName, updatedAt = Instant.ofEpochMilli(updatedAtMs).toString(), device = device,
            folders = corrections.mapValues { (_, it) ->
                IndexFolder(it.kind.name.lowercase(), it.season, updatedAt = Instant.ofEpochMilli(it.updatedAtMs).toString())
            },
            files = files.associate { it.path to IndexVideo(it.sizeBytes, Instant.ofEpochMilli(it.modifiedAtMs).toString(), it.info) },
        ),
    ).encodeToByteArray()

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        /** Returns null for an index that is not readable. Then the app makes a full scan. */
        fun decode(bytes: ByteArray, log: Log): LibraryIndex? = try {
            val value = json.decodeFromString<IndexFile>(bytes.decodeToString())
            LibraryIndex(
                value.files.map { (path, file) -> LibraryFile(RemotePath.requireValid(path), file.size, Instant.parse(file.modifiedAt).toEpochMilli(), info = file.probe) },
                value.folders.mapNotNull { (path, folder) ->
                    // A later version can have more types.
                    val kind = FolderKind.entries.firstOrNull { it.name.equals(folder.kind, ignoreCase = true) } ?: return@mapNotNull null
                    RemotePath.requireValid(path) to Correction(kind, folder.season, Instant.parse(folder.updatedAt).toEpochMilli())
                }.toMap(),
                Instant.parse(value.updatedAt).toEpochMilli(),
            )
        } catch (e: SerializationException) {
            unreadable(e, log)
        } catch (e: DateTimeParseException) {
            unreadable(e, log)
        } catch (e: ArithmeticException) {
            unreadable(e, log)
        } catch (e: SourceException) {
            unreadable(e, log)
        }

        private fun unreadable(error: Exception, log: Log): LibraryIndex? {
            log.error("The library index is not readable", error)
            return null
        }
    }
}

@Serializable
private data class IndexFile(
    val version: Int = 1,
    val root: String,
    val updatedAt: String,
    val device: String = "",
    val folders: Map<String, IndexFolder> = emptyMap(),
    val files: Map<String, IndexVideo> = emptyMap(),
)

@Serializable
private data class IndexFolder(val kind: String, val season: Int? = null, val source: String = "manual", val updatedAt: String)

@Serializable
private data class IndexVideo(val size: Long, @SerialName("mtime") val modifiedAt: String, val probe: MediaInfo? = null)
