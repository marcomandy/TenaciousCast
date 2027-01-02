package com.tenaciouscast.core

import java.net.URI

/** One video on a saved drive. */
data class VideoRef(val driveId: String, val path: String) {
    val title get() = RemotePath.name(path)
}

/** A WebVTT track that the HTTP server can send. */
data class TextTrack(val id: Int, val url: String, val language: String?, val name: String) {
    /** The URL contains the token. */
    override fun toString() = "TextTrack(id=$id, language=$language)"
}

/** A video that the Chromecast can read now. Phase 7 fills in [textTracks]. */
data class PreparedMedia(
    val url: String,
    val contentType: String,
    val title: String,
    val textTracks: List<TextTrack> = emptyList(),
) {
    val host: String? get() = URI(url).host

    /** The URL contains the token. Thus a log must not show it. */
    override fun toString() = "PreparedMedia($contentType, textTracks=${textTracks.size})"
}

interface MediaPreparer {
    /** The time since the last byte to the Chromecast. Null means that there was no byte. */
    val dataIdleMs: Long? get() = null

    /**
     * Replaces the previous video. Throws only [SourceException].
     * For the same video, this checks the source and keeps the URL if possible.
     */
    suspend fun prepare(video: VideoRef): PreparedMedia

    /** Closes the video and its connections. */
    suspend fun release()
}
