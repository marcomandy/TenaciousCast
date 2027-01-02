package com.tenaciouscast.app.drives

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import com.tenaciouscast.core.Log
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * [credentials] is encrypted and in Base64. It is null for guest access.
 * [writes] is null until the user decides if the app can write its small files on the drive.
 */
@Serializable
data class Drive(
    val id: String,
    val host: String,
    val port: Int,
    val share: String,
    val credentials: String? = null,
    val writes: Boolean? = null,
)

@Serializable
data class DriveSettings(
    val drives: List<Drive> = emptyList(),
    val smb1WarningAccepted: Boolean = false,
    val autoplay: Boolean = true,
)

/** Starts with no drives if the file is not readable. The user must then add the drives again. */
fun driveSettingsStore(log: Log, file: () -> File): DataStore<DriveSettings> = DataStoreFactory.create(
    DriveSettingsSerializer,
    ReplaceFileCorruptionHandler {
        log.error("The drive settings are not readable. The app starts with no drives.", it)
        DriveSettings()
    },
    produceFile = file,
)

private object DriveSettingsSerializer : Serializer<DriveSettings> {
    private val json = Json { ignoreUnknownKeys = true }
    override val defaultValue = DriveSettings()

    override suspend fun readFrom(input: InputStream): DriveSettings = try {
        json.decodeFromString(input.readBytes().decodeToString())
    } catch (e: SerializationException) {
        throw CorruptionException("The drive settings are not readable", e)
    }

    override suspend fun writeTo(t: DriveSettings, output: OutputStream) =
        output.write(json.encodeToString(t).encodeToByteArray())
}
