package com.tenaciouscast.app.data

import android.content.Context
import androidx.room3.AutoMigration
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Query
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Upsert
import androidx.sqlite.driver.AndroidSQLiteDriver
import com.tenaciouscast.core.AnalysisStore
import com.tenaciouscast.core.DeviceProfile
import com.tenaciouscast.core.LibraryIndex
import com.tenaciouscast.core.LibraryStore
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.MediaAction
import com.tenaciouscast.core.MediaInfo
import com.tenaciouscast.core.Progress
import com.tenaciouscast.core.ProgressStore
import com.tenaciouscast.core.RemoteEntry
import com.tenaciouscast.core.RemotePath
import com.tenaciouscast.core.RootKey
import com.tenaciouscast.core.RootKind
import com.tenaciouscast.core.StoredProgress
import com.tenaciouscast.core.StoredRoot
import com.tenaciouscast.core.VideoRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@Entity(tableName = "progress", primaryKeys = ["driveId", "path"])
internal data class ProgressRow(
    val driveId: String,
    val path: String,
    val positionMs: Long,
    val durationMs: Long?,
    val watched: Boolean,
    val updatedAtMs: Long,
    val sizeBytes: Long,
    val isPending: Boolean,
    val fileModifiedAtMs: Long?,
)

/** Android cannot read a row that is larger than 2 MB. Thus [content] is the compressed index. */
@Entity(tableName = "library_root", primaryKeys = ["driveId", "path"])
internal class RootRow(val driveId: String, val path: String, val kind: RootKind, val content: ByteArray)

/** The FFprobe result of one file, as JSON. */
@Entity(tableName = "media_info", primaryKeys = ["driveId", "path"])
internal data class MediaInfoRow(
    val driveId: String, val path: String, val sizeBytes: Long, val modifiedAtMs: Long, val content: String,
)

/** The player refused the cheaper actions for this file and this device profile. */
@Entity(tableName = "media_minimum", primaryKeys = ["driveId", "path", "profile"])
internal data class MinimumRow(
    val driveId: String, val path: String, val profile: String, val sizeBytes: Long, val modifiedAtMs: Long, val action: MediaAction,
)

@Dao
internal interface AnalysisDao {
    @Query("SELECT * FROM media_info WHERE driveId = :driveId AND path = :path")
    suspend fun info(driveId: String, path: String): MediaInfoRow?

    @Upsert
    suspend fun save(row: MediaInfoRow)

    @Query("SELECT * FROM media_minimum WHERE driveId = :driveId AND path = :path AND profile = :profile")
    suspend fun minimum(driveId: String, path: String, profile: String): MinimumRow?

    @Upsert
    suspend fun save(row: MinimumRow)
}

@Dao
internal interface ProgressDao {
    @Query("SELECT * FROM progress")
    fun all(): Flow<List<ProgressRow>>

    @Query("SELECT * FROM progress WHERE driveId = :driveId AND path = :path")
    suspend fun find(driveId: String, path: String): ProgressRow?

    @Query("SELECT * FROM progress WHERE isPending")
    suspend fun pending(): List<ProgressRow>

    @Upsert
    suspend fun save(rows: List<ProgressRow>)
}

@Dao
internal interface RootDao {
    @Query("SELECT * FROM library_root ORDER BY driveId, path")
    fun all(): Flow<List<RootRow>>

    @Upsert
    suspend fun save(row: RootRow)

    @Query("DELETE FROM library_root WHERE driveId = :driveId AND path = :path")
    suspend fun remove(driveId: String, path: String)
}

@Database(
    entities = [ProgressRow::class, RootRow::class, MediaInfoRow::class, MinimumRow::class], version = 2,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
internal abstract class AppDatabase : RoomDatabase() {
    abstract fun progress(): ProgressDao
    abstract fun roots(): RootDao
    abstract fun analysis(): AnalysisDao

    companion object {
        fun open(context: Context) =
            Room.databaseBuilder<AppDatabase>(context, "app.db").setDriver(AndroidSQLiteDriver()).build()
    }
}

internal class RoomProgressStore(private val dao: ProgressDao) : ProgressStore {
    override fun all() = dao.all().map { rows -> rows.map { it.value() } }
    override suspend fun find(driveId: String, path: String) = dao.find(driveId, path)?.value()
    override suspend fun pending() = dao.pending().map { it.value() }

    override suspend fun save(items: List<StoredProgress>) = dao.save(
        items.map {
            ProgressRow(
                it.driveId, it.path, it.progress.positionMs, it.progress.durationMs, it.progress.watched,
                it.progress.updatedAtMs, it.progress.sizeBytes, it.isPending, it.fileModifiedAtMs,
            )
        },
    )

    private fun ProgressRow.value() = StoredProgress(
        driveId, path, Progress(positionMs, durationMs, watched, updatedAtMs, sizeBytes), isPending, fileModifiedAtMs,
    )
}

internal class RoomAnalysisStore(private val dao: AnalysisDao, private val log: Log) : AnalysisStore {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun find(video: VideoRef, entry: RemoteEntry): MediaInfo? {
        val row = dao.info(video.driveId, video.path) ?: return null
        if (row.sizeBytes != entry.sizeBytes || row.modifiedAtMs != entry.modifiedAtMs) return null
        return try {
            json.decodeFromString<MediaInfo>(row.content)
        } catch (e: SerializationException) {
            log.error("A saved analysis is not readable", e)
            null
        }
    }

    override suspend fun save(video: VideoRef, entry: RemoteEntry, info: MediaInfo) =
        dao.save(MediaInfoRow(video.driveId, video.path, entry.sizeBytes, entry.modifiedAtMs, json.encodeToString(info)))

    override suspend fun minimum(video: VideoRef, entry: RemoteEntry, profile: DeviceProfile) =
        dao.minimum(video.driveId, video.path, profile.name)
            ?.takeIf { it.sizeBytes == entry.sizeBytes && it.modifiedAtMs == entry.modifiedAtMs }?.action ?: MediaAction.DIRECT

    override suspend fun saveMinimum(video: VideoRef, entry: RemoteEntry, profile: DeviceProfile, action: MediaAction) =
        dao.save(MinimumRow(video.driveId, video.path, profile.name, entry.sizeBytes, entry.modifiedAtMs, action))
}

internal class RoomLibraryStore(private val dao: RootDao, private val device: String, private val log: Log) : LibraryStore {
    override fun roots() = dao.all().map { rows ->
        rows.map { StoredRoot(RootKey(it.driveId, it.path), it.kind, IndexBytes.unpack(it.content, log) ?: LibraryIndex()) }
    }.flowOn(Dispatchers.Default)

    override suspend fun save(root: StoredRoot) {
        val content = withContext(Dispatchers.Default) { IndexBytes.pack(root.index, RemotePath.name(root.key.path), device) }
        dao.save(RootRow(root.key.driveId, root.key.path, root.kind, content))
    }

    override suspend fun remove(key: RootKey) = dao.remove(key.driveId, key.path)
}

internal object IndexBytes {
    fun pack(index: LibraryIndex, rootName: String, device: String): ByteArray = ByteArrayOutputStream().also { output ->
        GZIPOutputStream(output).use { it.write(index.encode(rootName, device)) }
    }.toByteArray()

    fun unpack(bytes: ByteArray, log: Log): LibraryIndex? = try {
        LibraryIndex.decode(GZIPInputStream(bytes.inputStream()).use { it.readBytes() }, log)
    } catch (e: IOException) {
        log.error("The saved library is not readable", e)
        null
    }
}
