package com.tenaciouscast.app.drives

import androidx.datastore.core.DataStore
import com.tenaciouscast.core.DriveAccess
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.NetworkSource
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.SourceHealth
import com.tenaciouscast.smb.SmbConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.GeneralSecurityException
import java.util.Base64
import java.util.UUID

@Serializable
class Credentials(val user: String, val password: String) {
    /** Does not show the credentials. */
    override fun toString() = "Credentials"
}

/** The values that the user types. [id] is null for a new drive. Null [credentials] means guest access. */
class DriveInput(val id: String?, val host: String, val port: Int, val share: String, val credentials: Credentials?)

/** Keeps the saved drives and one open [NetworkSource] for each drive. */
class DriveRepository(
    private val store: DataStore<DriveSettings>,
    private val cipher: AesGcmCipher,
    private val log: Log,
    private val connect: (SmbConfig) -> NetworkSource,
) : DriveAccess {
    private val sources = mutableMapOf<String, NetworkSource>()
    private val mutex = Mutex()

    val drives: Flow<List<Drive>> = store.data.map { it.drives }
    val smb1WarningAccepted: Flow<Boolean> = store.data.map { it.smb1WarningAccepted }

    val autoplay: Flow<Boolean> = store.data.map { it.autoplay }.distinctUntilChanged()

    suspend fun setAutoplay(enabled: Boolean) {
        store.updateData { it.copy(autoplay = enabled) }
    }

    /** The user decides if the app can write progress files and the library index on the drive. */
    suspend fun setWrites(id: String, permitted: Boolean) {
        store.updateData { settings ->
            settings.copy(drives = settings.drives.map { if (it.id == id) it.copy(writes = permitted) else it })
        }
        log.info("Writes on the drive: $permitted")
    }

    override suspend fun canWrite(driveId: String) = drives.first().firstOrNull { it.id == driveId }?.writes == true

    suspend fun acceptSmb1Warning() {
        store.updateData { it.copy(smb1WarningAccepted = true) }
    }

    /** Tests the connection. Saves the drive only if the test passes. Returns null, or the cause of the failure. */
    suspend fun testAndSave(input: DriveInput): SourceException? {
        val id = input.id ?: UUID.randomUUID().toString()
        val test = connect(config(id, input.host, input.port, input.share, input.credentials))
        val health = try {
            test.check()
        } finally {
            test.close()
        }
        if (health is SourceHealth.Failed) {
            log.error("Drive connection test failed", health.error)
            return health.error
        }
        val credentials = input.credentials?.let { encrypt(it, id) }
        store.updateData { settings ->
            val old = settings.drives.firstOrNull { it.id == id }
            val known = old != null
            // A different share needs a new decision of the user.
            val writes = old?.writes?.takeIf { old.host == input.host && old.share == input.share }
            val drive = Drive(id, input.host, input.port, input.share, credentials, writes)
            settings.copy(
                drives = if (known) settings.drives.map { if (it.id == id) drive else it } else settings.drives + drive,
            )
        }
        closeSource(id)
        log.info("Drive saved: $id")
        return null
    }

    /** Removes the drive from the phone. The files on the drive do not change. */
    suspend fun remove(id: String) {
        store.updateData { settings -> settings.copy(drives = settings.drives.filter { it.id != id }) }
        closeSource(id)
        log.info("Drive removed: $id")
    }

    suspend fun drive(id: String): Drive =
        drives.first().firstOrNull { it.id == id } ?: throw SourceException.NotFound("The drive is not saved")

    override suspend fun source(driveId: String): NetworkSource = mutex.withLock {
        sources[driveId] ?: drive(driveId).run { connect(config(id, host, port, share, credentials(this))) }
            .also { sources[driveId] = it }
    }

    /** Returns null for guest access. Gives [SourceException.AccessDenied] if the phone lost the key. */
    suspend fun credentials(drive: Drive): Credentials? {
        val saved = drive.credentials ?: return null
        return withContext(Dispatchers.IO) {
            try {
                Json.decodeFromString<Credentials>(cipher.decrypt(Base64.getDecoder().decode(saved), drive.id).decodeToString())
            } catch (e: GeneralSecurityException) {
                log.error("The saved credentials are not readable", e)
                throw SourceException.AccessDenied("The saved credentials are not readable", e)
            }
        }
    }

    private suspend fun encrypt(credentials: Credentials, id: String): String = withContext(Dispatchers.IO) {
        try {
            Base64.getEncoder().encodeToString(cipher.encrypt(Json.encodeToString(credentials).encodeToByteArray(), id))
        } catch (e: GeneralSecurityException) {
            log.error("The phone cannot encrypt the credentials", e)
            throw SourceException.Other("The phone cannot encrypt the credentials", e)
        }
    }

    private fun config(id: String, host: String, port: Int, share: String, credentials: Credentials?) =
        SmbConfig(id, host, share, port, credentials?.user.orEmpty(), credentials?.password.orEmpty())

    private suspend fun closeSource(id: String) = mutex.withLock { sources.remove(id) }?.close()
}
