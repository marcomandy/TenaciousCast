package com.tenaciouscast.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Makes the FFmpeg arguments for a [MediaPlan]. The output is always an MP4 file. */
object FfmpegCommand {
    /**
     * [isHardwareDecoder] is for large videos. The software decoder is slower, but it accepts more files.
     * The input URL contains a token. Thus do not write the arguments to a log.
     */
    fun convert(url: String, output: String, info: MediaInfo, plan: MediaPlan, isHardwareDecoder: Boolean = true): List<String> {
        val video = requireNotNull(info.video) { "The file has no video" }
        require(plan.action != MediaAction.DIRECT) { "This file needs no conversion" }
        return buildList {
            add("-hide_banner", "-nostdin", "-y")
            if (plan.action == MediaAction.FULL && isHardwareDecoder && canUseHardware(video)) {
                HARDWARE_DECODERS[video.codec]?.let { add("-c:v", it) }
            }
            add("-i", url, "-map", "0:${video.index}")
            if (plan.audioIndex != null) add("-map", "0:${plan.audioIndex}")
            add("-sn", "-dn", "-map_chapters", "-1", "-map_metadata", "-1")
            if (plan.action == MediaAction.FULL) addAll(encode(video, plan.lines)) else add("-c:v", "copy")
            // Without this tag, Chromecasts do not accept HEVC in MP4.
            if (plan.action != MediaAction.FULL && video.codec == "hevc") add("-tag:v", "hvc1")
            if (plan.audioIndex != null) {
                // The filter fills in gaps in the sound. Thus picture and sound stay together.
                if (plan.action == MediaAction.REMUX) add("-c:a", "copy")
                else add("-af", "aresample=async=1000", "-c:a", "aac", "-ac", "2", "-ar", "48000", "-b:a", "$AUDIO_RATE")
            }
            add("-max_muxing_queue_size", "4096", "-movflags", "+faststart", "-f", "mp4", output)
        }
    }

    private fun MutableList<String>.add(vararg values: String) = addAll(values)

    private fun encode(video: VideoTrack, lines: Int): List<String> {
        val (width, height) = outputSize(video, lines)
        val rate = outputRate(video)
        val filters = listOfNotNull(
            "yadif".takeIf { video.isInterlaced },
            "fps=$rate",
            "scale=$width:$height".takeIf { width != video.width || height != video.height },
            "setsar=1",
            "format=nv12",
        )
        return listOf(
            "-vf", filters.joinToString(","), "-c:v", "h264_mediacodec", "-b:v", "${videoRate(width, height)}",
            "-g", "${(rate.toDouble() * 2).roundToInt()}",
        )
    }

    /** Phones have no hardware decoder for H.264 with 10 bits. For small videos, software is sufficient. */
    private fun canUseHardware(video: VideoTrack) =
        video.width.toLong() * video.height >= 1280 * 720 && (video.codec != "h264" || video.pixelFormat == "yuv420p")

    /** The output has square pixels and not more than [lines] lines. */
    internal fun outputSize(video: VideoTrack, lines: Int = 1080): Pair<Int, Int> {
        val width = video.width * video.pixelRatio
        val height = video.height.toDouble()
        val isVertical = height > width
        val scale = minOf(1.0, (if (isVertical) lines else lines * 16 / 9) / width, (if (isVertical) lines * 16 / 9 else lines) / height)
        fun even(value: Double) = ((value * scale / 2).roundToInt() * 2).coerceAtLeast(2)
        return even(width) to even(height)
    }

    /** At most 30 frames each second. A higher rate is half of the source, thus the motion stays regular. */
    internal fun outputRate(video: VideoTrack): String {
        val rate = video.frameRate ?: return "30"
        val result = if (rate > 30.5) rate / 2 else rate
        if (result > 30.5) return "30"
        val exact = listOf(24_000, 30_000).firstOrNull { abs(result - it / 1001.0) < 0.002 }
        return if (exact != null) "$exact/1001" else "%.3f".format(Locale.ROOT, result)
    }

    internal fun videoRate(width: Int, height: Int) = when {
        width.toLong() * height > 1280 * 720 -> 6_000_000
        width.toLong() * height > 720 * 576 -> 3_500_000
        else -> 1_800_000
    }

    /** The space that the output needs. [sourceBytes] is the limit for a copy of the video. */
    fun expectedBytes(info: MediaInfo, plan: MediaPlan, sourceBytes: Long): Long {
        val seconds = (info.durationMs ?: return sourceBytes) / 1000
        val sound = seconds * AUDIO_RATE / 8
        if (plan.action != MediaAction.FULL) return sourceBytes + sound
        val (width, height) = outputSize(info.video ?: return sourceBytes, plan.lines)
        // The encoder does not hold the rate exactly.
        return seconds * videoRate(width, height) / 8 * 5 / 4 + sound
    }

    private const val AUDIO_RATE = 192_000
    private val HARDWARE_DECODERS = mapOf("h264" to "h264_mediacodec", "hevc" to "hevc_mediacodec", "vp9" to "vp9_mediacodec")
}
