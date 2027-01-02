package com.tenaciouscast.core

import java.io.IOException

/** The errors that all network sources use. */
sealed class SourceException(message: String, cause: Throwable?) : IOException(message, cause) {
    /** A new try can repair only a temporary error. */
    val isTemporary get() = this is Unreachable

    class Unreachable(message: String, cause: Throwable? = null) : SourceException(message, cause)
    class AccessDenied(message: String, cause: Throwable? = null) : SourceException(message, cause)
    class NotFound(message: String, cause: Throwable? = null) : SourceException(message, cause)
    class ReadOnly(message: String, cause: Throwable? = null) : SourceException(message, cause)

    /** The Chromecast cannot play the video, and the app cannot convert it. */
    class Unsupported(message: String) : SourceException(message, null)

    /** The phone has no space for the converted file. */
    class NoSpace(message: String) : SourceException(message, null)

    /** FFmpeg failed. The drive is not the cause. If Android stopped the process, [isProcessLost] is true. */
    class ConversionFailed(message: String, cause: Throwable? = null, val isProcessLost: Boolean = false) : SourceException(message, cause)
    class Other(message: String, cause: Throwable? = null) : SourceException(message, cause)
}
