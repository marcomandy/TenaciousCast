package com.tenaciouscast.app.drives

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream

/** [credentials] is encrypted and in Base64. It is null for guest access. */
@Serializable
data class Drive(
    val id: String,
    val host: String,
    val port: Int,
    val share: String,
    val credentials: String? = null,
)

@Serializable
data class DriveSettings(val drives: List<Drive> = emptyList(), val smb1WarningAccepted: Boolean = false)

object DriveSettingsSerializer : Serializer<DriveSettings> {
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
