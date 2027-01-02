package com.tenaciouscast.media

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.arthenica.ffmpegkit.Session

/** Runs one FFmpeg command at a time in its own process. [FfmpegClient] is the only user. */
class FfmpegService : Service() {
    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(message: Message) {
            when (message.what) {
                START -> start(message.data, message.replyTo)
                CANCEL -> FFmpegKit.cancel()
                // FFmpeg did not stop. Android closes the process, and the app can continue.
                KILL -> Process.killProcess(Process.myPid())
            }
        }
    }
    private val messenger = Messenger(handler)

    override fun onCreate() {
        super.onCreate()
        FFmpegKitConfig.setSessionHistorySize(1)
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    private fun start(data: Bundle, client: Messenger) {
        val arguments = requireNotNull(data.getStringArray(ARGUMENTS))
        if (data.getBoolean(IS_PROBE)) {
            FFprobeKit.executeWithArgumentsAsync(arguments) { finish(it, client, MAXIMUM_PROBE) }
        } else {
            FFmpegKit.executeWithArgumentsAsync(
                arguments, { finish(it, client, MAXIMUM_ERROR) }, null,
                { client.reply(TIME, Bundle().apply { putLong(VALUE, it.time.toLong()) }) },
            )
        }
    }

    private fun finish(session: Session, client: Messenger, maximum: Int) {
        val isSuccess = ReturnCode.isSuccess(session.returnCode)
        val output = session.output.orEmpty()
        client.reply(
            DONE,
            Bundle().apply {
                putBoolean(IS_SUCCESS, isSuccess)
                putString(OUTPUT, if (isSuccess) output.take(maximum) else output.takeLast(MAXIMUM_ERROR))
            },
        )
    }

    private fun Messenger.reply(what: Int, data: Bundle) {
        try {
            send(Message.obtain(null, what).also { it.data = data })
        } catch (e: RemoteException) {
            // The app process stopped. Nobody waits for the result.
            android.util.Log.w("TenaciousCast", "FFmpeg has no client", e)
            FFmpegKit.cancel()
        }
    }

    internal companion object {
        const val START = 1
        const val CANCEL = 2
        const val KILL = 3
        const val TIME = 4
        const val DONE = 5
        const val ARGUMENTS = "arguments"
        const val IS_PROBE = "isProbe"
        const val VALUE = "value"
        const val IS_SUCCESS = "isSuccess"
        const val OUTPUT = "output"

        /** Android limits the size of a message to less than 1 MB. */
        private const val MAXIMUM_PROBE = 200_000
        private const val MAXIMUM_ERROR = 1_500
    }
}
