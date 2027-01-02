package com.tenaciouscast.app

import android.app.Application
import android.os.Build
import androidx.datastore.dataStoreFile
import com.tenaciouscast.app.data.AppDatabase
import com.tenaciouscast.app.data.RoomLibraryStore
import com.tenaciouscast.app.data.RoomProgressStore
import com.tenaciouscast.app.drives.AesGcmCipher
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.app.drives.driveSettingsStore
import com.tenaciouscast.app.drives.keystoreKey
import com.tenaciouscast.app.drives.localHosts
import com.tenaciouscast.app.library.LibraryView
import com.tenaciouscast.app.playback.Playback
import com.tenaciouscast.app.playback.PlaybackStore
import com.tenaciouscast.core.LibraryRepository
import com.tenaciouscast.core.ProgressRepository
import com.tenaciouscast.smb.SmbDiscovery
import com.tenaciouscast.smb.SmbNetworkSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class App : Application() {
    val drives by lazy {
        DriveRepository(
            driveSettingsStore(AppLog) { dataStoreFile("drives.json") },
            AesGcmCipher(::keystoreKey),
            AppLog,
        ) { SmbNetworkSource(it, AppLog) }
    }

    val discovery by lazy { SmbDiscovery(AppLog, { localHosts(this) }) }

    /** Lives as long as the process. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val database by lazy { AppDatabase.open(this) }
    private val progressStore by lazy { RoomProgressStore(database.progress()) }

    val progress by lazy {
        ProgressRepository(scope, progressStore, drives, Build.MODEL, System::currentTimeMillis, AppLog)
    }

    val library: LibraryRepository by lazy {
        LibraryRepository(
            scope, RoomLibraryStore(database.roots(), Build.MODEL, AppLog), drives, progress, progressStore, Build.MODEL,
            System::currentTimeMillis, AppLog, { !playback.isIdle },
        )
    }

    val libraryView by lazy { LibraryView(scope, library, progress) }

    val playback: Playback by lazy {
        val store = PlaybackStore(filesDir.resolve("playback.bin"), AesGcmCipher(::keystoreKey), AppLog)
        Playback(this, scope, drives, store, progress) { library }
    }

    suspend fun setWrites(driveId: String, permitted: Boolean) {
        drives.setWrites(driveId, permitted)
        if (!permitted) return
        progress.tryAgain(driveId)
        library.writeIndexes(driveId)
    }

    override fun onCreate() {
        super.onCreate()
        getExternalFilesDir(null)?.let(AppLog::open)
        AppLog.info("Process started")
    }
}
