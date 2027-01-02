package com.tenaciouscast.core

import java.util.Locale
import java.util.MissingResourceException

/** What the app does with a file before playback. The order is the order of the cost. */
enum class MediaAction {
    DIRECT,

    /** Copies the tracks to an MP4 file. */
    REMUX,

    /** Copies the video and converts the audio. */
    AUDIO,

    /** Converts the video and the audio. */
    FULL;

    /** The next try after a failure of the player. */
    val next get() = entries.getOrNull(ordinal + 1)
}

/**
 * [audioIndex] is the stream number of the audio track. Null means a video with no sound.
 * [lines] is the largest height of a converted video.
 */
data class MediaPlan(val action: MediaAction, val audioIndex: Int? = null, val lines: Int = 1080)

/** The Chromecast and the user settings that have an effect on the plan. [language] is a code such as "it" or "ita". */
data class PlaybackTarget(val profile: DeviceProfile, val isDolbyOn: Boolean = false, val language: String? = null)

/** Selects the action with the lowest cost. */
object MediaPlanner {
    /** [minimum] is higher than DIRECT if the player refused the cheaper actions. */
    fun plan(info: MediaInfo, target: PlaybackTarget, minimum: MediaAction = MediaAction.DIRECT): MediaPlan {
        val video = info.video ?: throw SourceException.Unsupported("The file has no video track")
        // Without a color conversion, the colors are wrong.
        if (video.isHdr && !target.profile.hasHdr) throw SourceException.Unsupported("The video is HDR")
        val audio = selectAudio(info.audio, target.language)
        val isVideoReady = isCompatible(video, target.profile)
        val isAudioReady = audio == null || isCompatible(audio, target.isDolbyOn)
        // The player always uses the first audio track.
        val isFirst = audio == null || audio == info.audio.first()
        val canCopyVideo = isVideoReady && video.codec in MP4_VIDEO
        val canCopyAudio = isAudioReady && (audio == null || audio.codec in MP4_AUDIO)
        val cheapest = when {
            isVideoReady && isAudioReady && isFirst && isDirect(info.container, video) -> MediaAction.DIRECT
            !canCopyVideo -> MediaAction.FULL
            canCopyAudio -> MediaAction.REMUX
            else -> MediaAction.AUDIO
        }
        // A higher minimum must not select a copy that is not possible.
        val action = when (val wanted = maxOf(cheapest, minimum)) {
            MediaAction.REMUX -> if (!canCopyVideo) MediaAction.FULL else if (!canCopyAudio) MediaAction.AUDIO else wanted
            MediaAction.AUDIO -> if (canCopyVideo) wanted else MediaAction.FULL
            else -> wanted
        }
        return MediaPlan(action, audio?.index, if (action == MediaAction.FULL) target.profile.lines else 1080)
    }

    /** Google does not list MKV. All tested models play it. */
    private fun isDirect(container: String, video: VideoTrack) = when (container) {
        "mp4", "matroska", "webm" -> true
        "mpegts" -> video.codec == "h264"
        else -> false
    }

    private fun isCompatible(video: VideoTrack, profile: DeviceProfile): Boolean {
        val modes = profile.modes[video.codec] ?: return false
        // Main10 is part of the profiles of HEVC, VP9 and AV1. H.264 has only 8 bits.
        val formats = if (video.codec == "h264") setOf("yuv420p", "yuvj420p") else setOf("yuv420p", "yuv420p10le", "yuvj420p")
        val isKnownFormat = video.pixelFormat == null || video.pixelFormat in formats
        return isKnownFormat && !video.isInterlaced && modes.any { it.accepts(video) }
    }

    /** More than two channels of AAC become stereo. All TVs can play it. */
    private fun isCompatible(audio: AudioTrack, isDolbyOn: Boolean) = when (audio.codec) {
        "aac" -> audio.channels <= 2
        "mp3", "opus", "vorbis", "flac" -> audio.channels <= 2
        "ac3", "eac3" -> isDolbyOn
        else -> false
    }

    /** The first track of the language, or else the first track. */
    fun selectAudio(tracks: List<AudioTrack>, language: String?): AudioTrack? {
        val wanted = language?.let(::normalize)
        return tracks.firstOrNull { wanted != null && it.language?.let(::normalize) == wanted } ?: tracks.firstOrNull()
    }

    /** Files use codes with two or three letters. Some languages have two different codes with three letters. */
    private fun normalize(language: String): String {
        val code = language.lowercase(Locale.ROOT).substringBefore('-')
        if (code.length != 2) return BIBLIOGRAPHIC[code] ?: code
        return try {
            Locale.forLanguageTag(code).isO3Language
        } catch (e: MissingResourceException) {
            // An unknown code is equal only to itself.
            code
        }
    }

    private val BIBLIOGRAPHIC = mapOf(
        "ger" to "deu", "fre" to "fra", "dut" to "nld", "chi" to "zho", "gre" to "ell", "cze" to "ces", "rum" to "ron", "slo" to "slk",
    )
    private val MP4_VIDEO = setOf("h264", "hevc", "vp9", "av1")
    private val MP4_AUDIO = setOf("aac", "mp3", "ac3", "eac3", "flac", "opus")
}
