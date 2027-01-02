package com.tenaciouscast.media

import com.tenaciouscast.core.SourceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Runs the FFmpeg program of the PC. The PC has no MediaCodec. Thus this uses the software codecs. */
class LocalFfmpeg : Ffmpeg {
    val probes = AtomicInteger()
    val commands = mutableListOf<List<String>>()
    var failures = 0
    var processLosses = 0

    override suspend fun probe(arguments: List<String>): String {
        probes.incrementAndGet()
        return run(listOf("ffprobe") + arguments) { }
    }

    override suspend fun convert(arguments: List<String>, onTime: (Long) -> Unit) {
        commands += arguments
        if (processLosses-- > 0) throw SourceException.ConversionFailed("test", isProcessLost = true)
        if (failures-- > 0) throw SourceException.ConversionFailed("test")
        val input = arguments.indexOf("-i")
        val decoder = arguments.take(input).indexOf("-c:v")
        val all = if (decoder < 0) arguments else arguments.filterIndexed { index, _ -> index != decoder && index != decoder + 1 }
        run(listOf("ffmpeg", "-progress", "pipe:1") + all.map { if (it == "h264_mediacodec") "libx264" else it }) { line ->
            if (line.startsWith("out_time_us=")) line.substringAfter('=').toLongOrNull()?.let { onTime(it / 1000) }
        }
    }

    private suspend fun run(command: List<String>, onLine: (String) -> Unit): String = withContext(Dispatchers.IO) {
        val process = ProcessBuilder(command).redirectError(File("/dev/null")).start()
        try {
            val output = runInterruptible { process.inputStream.bufferedReader().useLines { lines -> lines.onEach(onLine).joinToString("\n") } }
            if (runInterruptible { process.waitFor() } != 0) throw SourceException.ConversionFailed("exit code")
            output
        } finally {
            process.destroy()
        }
    }

    companion object {
        /** Makes a small test video. */
        fun video(name: String, vararg arguments: String, seconds: Int = 3): ByteArray {
            val file = File.createTempFile("sample", ".$name")
            try {
                val command = listOf(
                    "ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=25",
                    "-f", "lavfi", "-i", "sine=frequency=440", "-t", "$seconds", "-pix_fmt", "yuv420p",
                ) + arguments + file.path
                check(ProcessBuilder(command).inheritIO().start().waitFor() == 0) { "FFmpeg is not available on the PC" }
                return file.readBytes()
            } finally {
                file.delete()
            }
        }
    }
}
