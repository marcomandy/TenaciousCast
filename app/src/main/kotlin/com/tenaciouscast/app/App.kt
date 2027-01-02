package com.tenaciouscast.app

import android.app.Application
import androidx.datastore.dataStoreFile
import com.tenaciouscast.app.drives.AesGcmCipher
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.app.drives.driveSettingsStore
import com.tenaciouscast.app.drives.keystoreKey
import com.tenaciouscast.app.drives.localHosts
import com.tenaciouscast.app.playback.Playback
import com.tenaciouscast.app.playback.PlaybackStore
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

    val playback by lazy {
        Playback(this, scope, drives, PlaybackStore(filesDir.resolve("playback.bin"), AesGcmCipher(::keystoreKey), AppLog))
    }

    override fun onCreate() {
        super.onCreate()
        getExternalFilesDir(null)?.let(AppLog::open)
        AppLog.info("Process started")
    }
}
