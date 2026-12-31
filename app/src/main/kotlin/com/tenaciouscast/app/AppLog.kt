package com.tenaciouscast.app

import android.util.Log as AndroidLog
import com.tenaciouscast.core.Log
import java.io.File
import java.io.IOException
import java.time.LocalDateTime

/** Writes to logcat and to a file. Never send passwords, tokens or media URLs to this log. */
object AppLog : Log {
    private const val TAG = "TenaciousCast"
    private const val MAXIMUM_BYTES = 10_000_000L
    private var file: File? = null

    /** The state, the load ID and the position. */
    @Volatile
    var context = "state=IDLE load=0"

    @Synchronized
    fun open(directory: File) {
        file = File(directory, "app.log")
    }

    override fun info(message: String) {
        AndroidLog.i(TAG, "$context | $message")
        append("I", message)
    }

    override fun error(message: String, cause: Throwable?) {
        AndroidLog.e(TAG, "$context | $message", cause)
        append("E", "$message | cause=$cause")
    }

    @Synchronized
    private fun append(level: String, message: String) {
        val target = file ?: return
        try {
            if (target.length() > MAXIMUM_BYTES) target.renameTo(File(target.path + ".old"))
            target.appendText("${LocalDateTime.now()} $level $context | $message\n")
        } catch (e: IOException) {
            AndroidLog.e(TAG, "Log file write failed", e)
        }
    }
}
