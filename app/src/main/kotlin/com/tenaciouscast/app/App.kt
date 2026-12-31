package com.tenaciouscast.app

import android.app.Application
import androidx.datastore.dataStoreFile
import com.tenaciouscast.app.drives.AesGcmCipher
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.app.drives.driveSettingsStore
import com.tenaciouscast.app.drives.keystoreKey
import com.tenaciouscast.app.drives.localHosts
import com.tenaciouscast.smb.SmbDiscovery
import com.tenaciouscast.smb.SmbNetworkSource

class App : Application() {
    val drives by lazy {
        DriveRepository(
            driveSettingsStore(AppLog) { dataStoreFile("drives.json") },
            AesGcmCipher(::keystoreKey),
            AppLog,
        ) { SmbNetworkSource(it, AppLog) }
    }

    val discovery by lazy { SmbDiscovery(AppLog, { localHosts(this) }) }

    override fun onCreate() {
        super.onCreate()
        getExternalFilesDir(null)?.let(AppLog::open)
        AppLog.info("Process started")
    }
}
