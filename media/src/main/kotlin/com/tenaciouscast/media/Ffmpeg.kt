package com.tenaciouscast.media

/** Runs FFmpeg and FFprobe. Both functions throw `SourceException.ConversionFailed`. A cancellation stops the process. */
interface Ffmpeg {
    /** Returns the output of FFprobe. */
    suspend fun probe(arguments: List<String>): String

    /** [onTime] gets the position in the output, in milliseconds. It can come from any thread. */
    suspend fun convert(arguments: List<String>, onTime: (Long) -> Unit)
}
