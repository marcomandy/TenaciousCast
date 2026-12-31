package com.tenaciouscast.app

import android.app.Application
import androidx.datastore.dataStoreFile
import com.tenaciouscast.app.drives.AesGcmCipher
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.app.drives.driveSettingsStore
import com.tenaciouscast.app.drives.keystoreKey
import com.tenaciouscast.smb.SmbNetworkSource

class App : Application() {
    val drives by lazy {
        DriveRepository(
            driveSettingsStore(AppLog) { dataStoreFile("drives.json") },
            AesGcmCipher(::keystoreKey),
            AppLog,
        ) { SmbNetworkSource(it, AppLog) }
    }

    override fun onCreate() {
        super.onCreate()
        getExternalFilesDir(null)?.let(AppLog::open)
        AppLog.info("Process started")
    }
}
