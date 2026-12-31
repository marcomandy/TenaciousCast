package com.tenaciouscast.app

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        getExternalFilesDir(null)?.let(AppLog::open)
        AppLog.info("Process started")
    }
}
