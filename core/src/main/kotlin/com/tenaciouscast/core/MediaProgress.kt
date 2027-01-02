package com.tenaciouscast.core

/** The progress of a conversion. [fraction] is between 0 and 1. It is null if the app does not know it. */
data class MediaProgress(
    val action: MediaAction,
    val fraction: Double? = null,
    val remainingMs: Long? = null,
    /** The conversion of the next video waits: for the current video, the battery or the temperature. */
    val isWaiting: Boolean = false,
)

/** The preparation of the next video. With no [progress] and no [error], the video is ready. */
data class NextPreparation(val progress: MediaProgress? = null, val error: SourceException? = null)

/** [minimum] is higher than DIRECT if the player refused the cheaper actions. */
data class MediaRequest(val video: VideoRef, val target: CastTarget, val minimum: MediaAction = MediaAction.DIRECT)
