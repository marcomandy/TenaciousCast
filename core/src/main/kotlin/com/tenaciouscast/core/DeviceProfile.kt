package com.tenaciouscast.core

/** The largest picture and frame rate that a device can decode. */
data class VideoMode(val width: Int, val height: Int, val frameRate: Int) {
    fun accepts(video: VideoTrack): Boolean {
        // Encoders add lines up to a multiple of 16. A telephone video can be vertical.
        val isInside = maxOf(video.width, video.height) <= width + 15 && minOf(video.width, video.height) <= height + 15
        return isInside && (video.frameRate ?: 30.0) <= frameRate + 0.5
    }
}

/** The formats that a Chromecast model plays. See "Device profiles" in docs/DESIGN.md. */
data class DeviceProfile(val name: String, val modes: Map<String, List<VideoMode>>, val hasHdr: Boolean = false) {
    /** The height of a converted H.264 video. */
    val lines get() = modes.getValue("h264").maxOf { it.height }.coerceAtMost(1080)

    companion object {
        private val HD_60 = VideoMode(1280, 720, 60)
        private val FULL_HD_30 = VideoMode(1920, 1080, 30)
        private val FULL_HD_60 = VideoMode(1920, 1080, 60)
        private val UHD_30 = VideoMode(4096, 2160, 30)
        private val UHD_60 = VideoMode(4096, 2160, 60)

        /**
         * Also for the models "Chromecast": generations 1, 2 and 3 have the same model name.
         * All models can play this profile.
         */
        val SAFE = DeviceProfile("SAFE", mapOf("h264" to listOf(FULL_HD_30, HD_60)))
        val NEST_HUB = DeviceProfile("NEST_HUB", mapOf("h264" to listOf(HD_60), "vp9" to listOf(HD_60)))
        val NEST_HUB_MAX = VideoMode(1280, 720, 30).let { mode ->
            DeviceProfile("NEST_HUB_MAX", mapOf("h264" to listOf(mode), "vp9" to listOf(mode)))
        }
        val ULTRA = DeviceProfile(
            "ULTRA",
            mapOf("h264" to listOf(FULL_HD_60), "hevc" to listOf(UHD_60), "vp8" to listOf(UHD_30), "vp9" to listOf(UHD_60)),
            hasHdr = true,
        )
        val GOOGLE_TV_4K = DeviceProfile(
            "GOOGLE_TV_4K", mapOf("h264" to listOf(UHD_30, FULL_HD_60), "hevc" to listOf(UHD_60), "vp9" to listOf(UHD_60)),
            hasHdr = true,
        )
        val STREAMER = DeviceProfile(
            "STREAMER", listOf("h264", "hevc", "vp9", "av1").associateWith { listOf(UHD_60) }, hasHdr = true,
        )

        private val models = mapOf(
            "chromecast ultra" to ULTRA,
            "chromecast with google tv" to GOOGLE_TV_4K,
            "google tv streamer" to STREAMER,
            "google nest hub" to NEST_HUB,
            "google home hub" to NEST_HUB,
            "google nest hub max" to NEST_HUB_MAX,
        )
        val all = listOf(SAFE, NEST_HUB, NEST_HUB_MAX, ULTRA, GOOGLE_TV_4K, STREAMER)

        /** An unknown model gets the safe profile. */
        fun of(model: String) = models[model.trim().lowercase()] ?: SAFE
    }
}
