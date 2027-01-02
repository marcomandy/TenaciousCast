package com.tenaciouscast.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.SourceException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Uses [FfmpegService] in the process `:media`. One command runs at a time. */
class FfmpegClient(private val context: Context, private val log: Log) : Ffmpeg {
    private class Result(val isSuccess: Boolean, val output: String, val isProcessLost: Boolean = false)

    private val mutex = Mutex()

    override suspend fun probe(arguments: List<String>) = execute(arguments, isProbe = true) { }

    override suspend fun convert(arguments: List<String>, onTime: (Long) -> Unit) {
        execute(arguments, isProbe = false, onTime)
    }

    private suspend fun execute(arguments: List<String>, isProbe: Boolean, onTime: (Long) -> Unit): String = mutex.withLock {
        withContext(Dispatchers.Main) {
            val service = CompletableDeferred<Messenger>()
            val result = CompletableDeferred<Result>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    // Android starts the process again after a crash. The old command does not run there.
                    service.complete(Messenger(binder))
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    result.complete(Result(false, "The FFmpeg process stopped", isProcessLost = true))
                }
            }
            val replies = Messenger(object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(message: Message) {
                    val data = message.data
                    when (message.what) {
                        FfmpegService.TIME -> onTime(data.getLong(FfmpegService.VALUE))
                        FfmpegService.DONE -> result.complete(
                            Result(data.getBoolean(FfmpegService.IS_SUCCESS), data.getString(FfmpegService.OUTPUT).orEmpty()),
                        )
                    }
                }
            })
            try {
                // The app has a foreground service. With this connection, the FFmpeg process gets the same priority.
                val flags = Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
                if (!context.bindService(Intent(context, FfmpegService::class.java), connection, flags)) {
                    throw SourceException.ConversionFailed("Android did not start the FFmpeg process")
                }
                val messenger = withTimeoutOrNull(START_LIMIT_MS) { service.await() }
                    ?: throw SourceException.ConversionFailed("The FFmpeg process does not start")
                messenger.send(FfmpegService.START, replies) {
                    putStringArray(FfmpegService.ARGUMENTS, arguments.toTypedArray())
                    putBoolean(FfmpegService.IS_PROBE, isProbe)
                }
                val end = result.await()
                if (!end.isSuccess) throw SourceException.ConversionFailed("FFmpeg failed: ${withoutToken(end.output)}", isProcessLost = end.isProcessLost)
                end.output
            } finally {
                withContext(NonCancellable) {
                    if (service.isCompleted && !result.isCompleted) stop(service.await(), result)
                    context.unbindService(connection)
                }
            }
        }
    }

    private suspend fun stop(service: Messenger, result: CompletableDeferred<Result>) {
        try {
            service.send(FfmpegService.CANCEL)
            if (withTimeoutOrNull(STOP_LIMIT_MS) { result.await() } != null) return
            log.info("FFmpeg did not stop. The app closes its process")
            service.send(FfmpegService.KILL)
        } catch (e: SourceException) {
            log.error("The FFmpeg process is not reachable", e)
        }
    }

    private fun Messenger.send(what: Int, replies: Messenger? = null, fill: Bundle.() -> Unit = {}) = try {
        send(Message.obtain(null, what).also { it.data = Bundle().apply(fill); it.replyTo = replies })
    } catch (e: RemoteException) {
        throw SourceException.ConversionFailed("The FFmpeg process stopped", e, isProcessLost = true)
    }

    private companion object {
        const val START_LIMIT_MS = 15_000L
        const val STOP_LIMIT_MS = 5_000L

        /** The FFmpeg messages contain the input URL. */
        fun withoutToken(text: String) = text.replace(Regex("/v/[0-9a-f]+/"), "/v/<token>/").trim()
    }
}
