package com.tenaciouscast.app

import android.util.Log
import java.io.File
import java.io.IOException
import java.time.LocalDateTime

/** Writes to logcat and to a file. Never send passwords, tokens or media URLs to this log. */
object AppLog {
    private const val TAG = "TenaciousCast"
    private var file: File? = null

    /** The controller sets this text: state, load ID and position. */
    @Volatile
    var context = "state=IDLE load=0"

    @Synchronized
    fun open(directory: File) {
        file = File(directory, "phase0.log")
    }

    fun info(message: String) {
        Log.i(TAG, "$context | $message")
        append("I", message)
    }

    fun error(message: String, cause: Throwable?) {
        Log.e(TAG, "$context | $message", cause)
        append("E", "$message | cause=$cause")
    }

    @Synchronized
    private fun append(level: String, message: String) {
        try {
            file?.appendText("${LocalDateTime.now()} $level $context | $message\n")
        } catch (e: IOException) {
            Log.e(TAG, "Log file write failed", e)
        }
    }
}
