package com.tenaciouscast.core

/** The progress of a conversion. [fraction] is between 0 and 1. It is null if the app does not know it. */
data class MediaProgress(
    val action: MediaAction,
    val fraction: Double? = null,
    val remainingMs: Long? = null,
    /** The conversion of the next video waits: for the current video, the battery or the temperature. */
    val isWaiting: Boolean = false,
)
