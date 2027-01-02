package com.tenaciouscast.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The FFprobe values that the app uses. The library index contains them. */
@Serializable
data class MediaInfo(
    val container: String,
    val durationMs: Long? = null,
    val video: VideoTrack? = null,
    val audio: List<AudioTrack> = emptyList(),
)

/** [index] is the stream number in the file. */
@Serializable
data class VideoTrack(
    val index: Int,
    val codec: String,
    val width: Int,
    val height: Int,
    val profile: String? = null,
    val pixelFormat: String? = null,
    val frameRate: Double? = null,
    /** The width of one pixel divided by its height. */
    val pixelRatio: Double = 1.0,
    val isInterlaced: Boolean = false,
    val isHdr: Boolean = false,
)

@Serializable
data class AudioTrack(val index: Int, val codec: String, val channels: Int, val language: String? = null)

/** Reads the output of `ffprobe -of json -show_format -show_streams`. */
object FfprobeOutput {
    val ARGUMENTS = listOf("-v", "quiet", "-of", "json", "-show_format", "-show_streams")
    private val json = Json { ignoreUnknownKeys = true }

    /** Returns null if the output is not readable. */
    fun parse(output: String, log: Log): MediaInfo? = try {
        val root = json.parseToJsonElement(output) as? JsonObject
        root?.objectAt("format")?.let { info(it, root["streams"] as? JsonArray) }
    } catch (e: SerializationException) {
        log.error("The FFprobe output is not readable", e)
        null
    }

    private fun info(format: JsonObject, streams: JsonArray?): MediaInfo {
        val all = streams.orEmpty().filterIsInstance<JsonObject>()
        // A cover picture is also a video stream.
        val video = all.firstOrNull { it.text("codec_type") == "video" && it.objectAt("disposition")?.text("attached_pic") != "1" }
        return MediaInfo(
            container = container(format),
            durationMs = format.text("duration")?.toDoubleOrNull()?.let { (it * 1000).toLong() }?.takeIf { it > 0 },
            video = video?.let(::video),
            audio = all.filter { it.text("codec_type") == "audio" }.map {
                AudioTrack(it.number("index"), it.text("codec_name").orEmpty(), it.number("channels"), it.objectAt("tags")?.text("language"))
            },
        )
    }

    /** FFprobe gives one name list for MP4 and MOV. The brand shows the difference. */
    private fun container(format: JsonObject): String {
        val names = format.text("format_name").orEmpty().split(',')
        return when {
            "mp4" in names -> if (format.objectAt("tags")?.text("major_brand")?.trim() == "qt") "mov" else "mp4"
            else -> names.first()
        }
    }

    private fun video(stream: JsonObject) = VideoTrack(
        index = stream.number("index"),
        codec = stream.text("codec_name").orEmpty(),
        width = stream.number("width"),
        height = stream.number("height"),
        profile = stream.text("profile"),
        pixelFormat = stream.text("pix_fmt"),
        frameRate = listOf("avg_frame_rate", "r_frame_rate").firstNotNullOfOrNull { key ->
            stream.text(key)?.let { ratio(it, '/') }?.takeIf { it in 1.0..MAXIMUM_RATE }
        },
        pixelRatio = stream.text("sample_aspect_ratio")?.let { ratio(it, ':') }?.takeIf { it in 0.2..5.0 } ?: 1.0,
        isInterlaced = stream.text("field_order") in setOf("tt", "bb", "tb", "bt"),
        isHdr = stream.text("color_transfer") in setOf("smpte2084", "arib-std-b67") ||
            (stream["side_data_list"] as? JsonArray).orEmpty()
                .any { (it as? JsonObject)?.text("side_data_type")?.startsWith("DOVI") == true },
    )

    private fun ratio(text: String, separator: Char): Double? {
        val parts = text.split(separator).map { it.toDoubleOrNull() ?: return null }
        return if (parts.size == 2 && parts[1] != 0.0) parts[0] / parts[1] else null
    }

    private fun JsonObject.objectAt(key: String) = this[key] as? JsonObject
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.number(key: String) = text(key)?.toIntOrNull() ?: 0

    private const val MAXIMUM_RATE = 240.0
}
