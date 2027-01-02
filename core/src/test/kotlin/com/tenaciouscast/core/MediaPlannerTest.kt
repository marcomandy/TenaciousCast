package com.tenaciouscast.core

import com.tenaciouscast.core.MediaAction.AUDIO
import com.tenaciouscast.core.MediaAction.DIRECT
import com.tenaciouscast.core.MediaAction.FULL
import com.tenaciouscast.core.MediaAction.REMUX
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The files in `ffprobe` are real FFprobe outputs of invented test videos. */
class MediaPlannerTest {
    private val log = ListLog()

    private fun info(name: String): MediaInfo {
        val text = requireNotNull(javaClass.getResource("/ffprobe/$name.json")) { name }.readText()
        return requireNotNull(FfprobeOutput.parse(text, log)) { name }
    }

    private fun action(name: String, profile: DeviceProfile, dolby: Boolean = false, language: String? = null, minimum: MediaAction = DIRECT) =
        try {
            MediaPlanner.plan(info(name), PlaybackTarget(profile, dolby, language), minimum).action
        } catch (e: SourceException.Unsupported) {
            null
        }

    @Test
    fun `each file gets the action with the lowest cost`() {
        // The columns are: safe profile, Ultra, Google TV 4K, Streamer. Null means not supported.
        val table = mapOf(
            "mp4-h264-aac" to listOf(DIRECT, DIRECT, DIRECT, DIRECT),
            "mkv-h264-aac" to listOf(DIRECT, DIRECT, DIRECT, DIRECT),
            "mkv-h264-ac3" to listOf(AUDIO, AUDIO, AUDIO, AUDIO),
            "mkv-h264-dts" to listOf(AUDIO, AUDIO, AUDIO, AUDIO),
            "mkv-aac51" to listOf(AUDIO, AUDIO, AUDIO, AUDIO),
            "mkv-h264-10bit" to listOf(FULL, FULL, FULL, FULL),
            "mkv-hevc10-ac3" to listOf(FULL, AUDIO, AUDIO, AUDIO),
            "avi-xvid-mp3" to listOf(FULL, FULL, FULL, FULL),
            "wmv" to listOf(FULL, FULL, FULL, FULL),
            "mpg-dvd" to listOf(FULL, FULL, FULL, FULL),
            "ts-mpeg2-interlaced" to listOf(FULL, FULL, FULL, FULL),
            "mp4-1080p60" to listOf(FULL, DIRECT, DIRECT, DIRECT),
            "mp4-level51" to listOf(DIRECT, DIRECT, DIRECT, DIRECT),
            "mov-h264-aac" to listOf(REMUX, REMUX, REMUX, REMUX),
            "mkv-hdr" to listOf(null, AUDIO, AUDIO, AUDIO),
        )
        val profiles = listOf(DeviceProfile.SAFE, DeviceProfile.ULTRA, DeviceProfile.GOOGLE_TV_4K, DeviceProfile.STREAMER)
        for ((name, expected) in table) assertEquals(name, expected, profiles.map { action(name, it) })
    }

    @Test
    fun `Dolby audio needs no conversion if the user enabled it`() {
        assertEquals(DIRECT, action("mkv-h264-ac3", DeviceProfile.SAFE, dolby = true))
        assertEquals(AUDIO, action("mkv-h264-dts", DeviceProfile.SAFE, dolby = true))
        assertEquals(DIRECT, action("mkv-hdr", DeviceProfile.ULTRA, dolby = true))
    }

    @Test
    fun `the preferred language selects the audio track`() {
        assertEquals(DIRECT, action("mkv-eng-ita", DeviceProfile.SAFE, language = "en"))
        assertEquals(REMUX, action("mkv-eng-ita", DeviceProfile.SAFE, language = "it"))
        assertEquals(DIRECT, action("mkv-eng-ita", DeviceProfile.SAFE, language = "fr"))
        val tracks = listOf(AudioTrack(1, "aac", 2, "eng"), AudioTrack(2, "aac", 2, "ger"), AudioTrack(3, "aac", 2))
        assertEquals(2, MediaPlanner.selectAudio(tracks, "de")?.index)
        assertEquals(1, MediaPlanner.selectAudio(tracks, null)?.index)
        assertNull(MediaPlanner.selectAudio(emptyList(), "it"))
    }

    @Test
    fun `after a failure, the plan uses the next possible action`() {
        assertEquals(REMUX, action("mkv-h264-aac", DeviceProfile.SAFE, minimum = REMUX))
        assertEquals(AUDIO, action("mkv-h264-aac", DeviceProfile.SAFE, minimum = AUDIO))
        assertEquals(FULL, action("mkv-h264-aac", DeviceProfile.SAFE, minimum = FULL))
        // A copy of the audio is not possible.
        assertEquals(AUDIO, action("mkv-h264-dts", DeviceProfile.SAFE, minimum = REMUX))
        assertNull(FULL.next)
    }

    @Test
    fun `the model name selects the profile`() {
        assertEquals(DeviceProfile.SAFE, DeviceProfile.of("Chromecast"))
        assertEquals(DeviceProfile.SAFE, DeviceProfile.of("Chromecast HD"))
        assertEquals(DeviceProfile.SAFE, DeviceProfile.of("Unknown TV"))
        assertEquals(DeviceProfile.ULTRA, DeviceProfile.of("Chromecast Ultra"))
        assertEquals(DeviceProfile.STREAMER, DeviceProfile.of("Google TV Streamer"))
        assertEquals(DeviceProfile.NEST_HUB_MAX, DeviceProfile.of("Google Nest Hub Max"))
        val hub = MediaPlanner.plan(info("mp4-h264-aac"), PlaybackTarget(DeviceProfile.NEST_HUB))
        assertEquals(FULL to 720, hub.action to hub.lines)
    }

    @Test
    fun `the analysis reads the values of a real file`() {
        assertEquals(64.0 / 45, info("mpg-dvd").video!!.pixelRatio, 0.001)
        assertTrue(info("ts-mpeg2-interlaced").video!!.isInterlaced)
        assertEquals(600_000.0, info("mp4-h264-aac").durationMs!!.toDouble(), 100.0)
        assertEquals("mov", info("mov-h264-aac").container)
        assertEquals(listOf("eng", "ita"), info("mkv-eng-ita").audio.map { it.language })
    }

    @Test
    fun `an unreadable output and a file with no video are not a crash`() {
        assertNull(FfprobeOutput.parse("{ [mov] error", log))
        assertNull(FfprobeOutput.parse("{}", log))
        val sound = FfprobeOutput.parse(
            """{"format":{"format_name":"mp3"},"streams":[{"index":0,"codec_type":"audio","codec_name":"mp3"}]}""", log,
        )!!
        try {
            MediaPlanner.plan(sound, PlaybackTarget(DeviceProfile.SAFE))
            throw AssertionError("No exception")
        } catch (e: SourceException.Unsupported) {
            assertFalse(e.isTemporary)
        }
    }

    private fun command(name: String, profile: DeviceProfile = DeviceProfile.SAFE, hardware: Boolean = true) = info(name).let {
        FfmpegCommand.convert("URL", "OUT", it, MediaPlanner.plan(it, PlaybackTarget(profile)), hardware).joinToString(" ")
    }

    @Test
    fun `the commands copy or convert the tracks`() {
        val audio = command("mkv-h264-dts")
        assertTrue(audio, "-map 0:0 -map 0:1" in audio && "-c:v copy" in audio && "-c:a aac -ac 2" in audio)
        assertTrue("-c:a copy" in command("mov-h264-aac"))
        assertTrue("-tag:v hvc1" in command("mkv-hevc10-ac3", DeviceProfile.ULTRA))
        val full = command("mkv-hevc10-ac3")
        assertTrue(full, "-c:v hevc_mediacodec -i URL" in full && "fps=30.000,setsar=1,format=nv12" in full)
        assertFalse("hevc_mediacodec" in command("mkv-hevc10-ac3", hardware = false))
        assertFalse("h264_mediacodec -i" in command("mkv-h264-10bit"))
        assertTrue("yadif" in command("ts-mpeg2-interlaced"))
    }

    @Test
    fun `the output stays within the safe profile`() {
        val video = VideoTrack(0, "hevc", 3840, 1600, frameRate = 24000 / 1001.0)
        assertEquals(1920 to 800, FfmpegCommand.outputSize(video))
        assertEquals("24000/1001", FfmpegCommand.outputRate(video))
        assertEquals("30000/1001", FfmpegCommand.outputRate(video.copy(frameRate = 60000 / 1001.0)))
        assertEquals("25.000", FfmpegCommand.outputRate(video.copy(frameRate = 50.0)))
        assertEquals("30", FfmpegCommand.outputRate(video.copy(frameRate = null)))
        assertEquals("30", FfmpegCommand.outputRate(video.copy(frameRate = 120.0)))
        assertEquals(1024 to 576, FfmpegCommand.outputSize(VideoTrack(0, "mpeg2video", 720, 576, pixelRatio = 64.0 / 45)))
        assertEquals(1280 to 534, FfmpegCommand.outputSize(video, 720))
        assertEquals(1080 to 1920, FfmpegCommand.outputSize(VideoTrack(0, "h264", 2160, 3840)))
    }

    @Test
    fun `the expected size is large enough for the output`() {
        val info = info("mkv-hevc10-ac3")
        assertEquals(10_000_000L + 60 * 24_000, FfmpegCommand.expectedBytes(info, MediaPlan(AUDIO, 1), 10_000_000))
        assertEquals(60L * 6_000_000 / 8 * 5 / 4 + 60 * 24_000, FfmpegCommand.expectedBytes(info, MediaPlan(FULL, 1), 10_000_000))
    }
}
