package com.tenaciouscast.core

import java.net.URI

/** One video on a saved drive. The library gives a [label], for example with the series name. */
data class VideoRef(val driveId: String, val path: String, val label: String? = null) {
    val title get() = label ?: RemotePath.name(path)

    fun isSameFile(other: VideoRef) = driveId == other.driveId && path == other.path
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
    /** The size of the source video. */
    val sizeBytes: Long = 0,
    /** How the app made this video from the source file. */
    val action: MediaAction = MediaAction.DIRECT,
) {
    val host: String? get() = URI(url).host

    /** The URL contains the token. Thus a log must not show it. */
    override fun toString() = "PreparedMedia($action, $contentType, textTracks=${textTracks.size})"
}

/** The saved positions. The functions have no errors: playback does not depend on them. */
interface PlaybackHistory {
    suspend fun resumeMs(video: VideoRef): Long

    /** Returns immediately. */
    fun record(video: VideoRef, positionMs: Long, durationMs: Long?, isFinished: Boolean, sizeBytes: Long)
}

interface MediaPreparer {
    /** The time since the last byte to the Chromecast. Null means that there was no byte. */
    val dataIdleMs: Long? get() = null

    /**
     * Replaces the previous video. Throws only [SourceException].
     * For the same video, this checks the source and keeps the URL if possible.
     * A conversion can take a long time. Then [onProgress] gets its progress.
     */
    suspend fun prepare(request: MediaRequest, onProgress: (MediaProgress) -> Unit): PreparedMedia

    /** Prepares the next video during playback. Replaces the previous request. Null stops it. Returns immediately. */
    fun prepareNext(request: MediaRequest?, onStatus: (NextPreparation) -> Unit) = Unit

    /** Closes the video and its connections. */
    suspend fun release()
}
