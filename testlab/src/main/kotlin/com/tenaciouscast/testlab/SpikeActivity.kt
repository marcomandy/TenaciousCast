package com.tenaciouscast.testlab

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Runs one experiment and writes the result to the log.
 * Extras: `mode` is `codecs`, `ffmpeg`, `probe` or `cast`.
 * `ffmpeg` uses `args` and the input: `name` (a file) or `url`. `cancel` stops it after some seconds.
 * `probe` uses `url`. `cast` uses `host` and the optional `url`.
 */
class SpikeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (savedInstanceState != null) return finish()
        thread {
            // Android blocks the network of an app for a short time after its start from the background.
            Thread.sleep(2000)
            try {
                when (intent.getStringExtra("mode")) {
                    "codecs" -> codecs()
                    "ffmpeg" -> ffmpeg()
                    "probe" -> probe()
                    "cast" -> DirectCast(intent.getStringExtra("host")!!).run(intent.getStringExtra("url"))
                }
            } catch (e: Exception) {
                Log.e(TAG, "SPIKE failed", e)
            }
            Log.i(TAG, "SPIKE_DONE")
            runOnUiThread(::finish)
        }
    }

    private fun codecs() {
        for ((option, wanted) in listOf(
            "-decoders" to "ac3|eac3|dca|truehd|flac|hevc|h264|mpeg4|h264_mediacodec|hevc_mediacodec",
            "-encoders" to "aac|h264_mediacodec|webvtt",
        )) {
            val output = FFmpegKit.execute("-hide_banner $option").output.orEmpty()
            val pattern = Regex("""^\s*[A-Z.]{6}\s+($wanted)\s""")
            val found = output.lines().mapNotNull { pattern.find(it)?.groupValues?.get(1) }
            Log.i(TAG, "CODECS $option found=$found missing=${wanted.split('|') - found.toSet()}")
        }
    }

    private fun ffmpeg() {
        val folder = getExternalFilesDir(null)!!
        val input = intent.getStringExtra("url") ?: File(folder, intent.getStringExtra("name")!!).path
        val output = File(folder, "out.mp4")
        val before = intent.getStringExtra("before").orEmpty()
        val arguments = "-hide_banner -y $before -i $input ${intent.getStringExtra("args")} " +
            "-movflags +faststart -f mp4 ${output.path}"
        val begin = System.nanoTime()
        val cancelSeconds = intent.getIntExtra("cancel", 0)
        if (cancelSeconds > 0) thread {
            Thread.sleep(cancelSeconds * 1000L)
            FFmpegKit.cancel()
        }
        val session = FFmpegKit.execute(arguments)
        val seconds = (System.nanoTime() - begin) / 1e9
        val success = ReturnCode.isSuccess(session.returnCode)
        val text = String.format(Locale.ROOT, "time=%.1fs output=%d", seconds, output.length())
        Log.i(TAG, "FFMPEG ${input.substringAfterLast('/')} [${intent.getStringExtra("args")}] success=$success $text")
        if (!success) session.output.orEmpty().lines().takeLast(12).forEach { Log.e(TAG, "FFMPEG $it") }
    }

    private fun probe() {
        val begin = System.nanoTime()
        val session = FFprobeKit.executeWithArguments(
            arrayOf("-v", "error", "-of", "json", "-show_format", "-show_streams", intent.getStringExtra("url")!!),
        )
        val seconds = (System.nanoTime() - begin) / 1e9
        Log.i(TAG, String.format(Locale.ROOT, "PROBE code=%s time=%.1fs", session.returnCode, seconds))
        session.output.orEmpty().lines().forEach { Log.i(TAG, "PROBE $it") }
    }

    companion object {
        const val TAG = "TenaciousTestLab"
    }
}
