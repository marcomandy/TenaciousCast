package com.tenaciouscast.cast

import android.content.Context
import androidx.room3.AutoMigration
import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Upsert
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlinx.coroutines.flow.Flow

enum class DiscoveryChannel { CAST_SDK, MDNS, DIRECT_QUERY, NETWORK_SCAN, MANUAL }

/** One known Chromecast. The Cast ID is the key. Thus a new name or a new IP address is not a new device. */
@Entity(tableName = "cast_device")
internal data class KnownDevice(
    @PrimaryKey val castId: String,
    val name: String,
    val model: String,
    val host: String?,
    val lastSeenMs: Long,
    val channel: DiscoveryChannel,
    val lastUsedMs: Long = 0,
    /** The user enabled Dolby audio for the TV of this device. */
    @ColumnInfo(defaultValue = "0") val isDolbyOn: Boolean = false,
)

@Dao
internal interface DeviceStore {
    @Query("SELECT * FROM cast_device")
    fun all(): Flow<List<KnownDevice>>

    @Query("SELECT * FROM cast_device WHERE castId = :castId")
    suspend fun find(castId: String): KnownDevice?

    @Upsert
    suspend fun save(device: KnownDevice)

    @Query("UPDATE cast_device SET lastUsedMs = :timeMs WHERE castId = :castId")
    suspend fun used(castId: String, timeMs: Long)

    @Query("UPDATE cast_device SET isDolbyOn = :isOn WHERE castId = :castId")
    suspend fun setDolby(castId: String, isOn: Boolean)
}

@Database(entities = [KnownDevice::class], version = 2, autoMigrations = [AutoMigration(from = 1, to = 2)])
internal abstract class CastDatabase : RoomDatabase() {
    abstract fun devices(): DeviceStore

    companion object {
        fun open(context: Context) =
            Room.databaseBuilder<CastDatabase>(context, "cast.db").setDriver(AndroidSQLiteDriver()).build()
    }
}
