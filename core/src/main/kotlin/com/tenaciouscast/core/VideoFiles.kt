package com.tenaciouscast.core

/** The video files that the app shows, with the content subtype of each file extension. */
object VideoFiles {
    private val types = mapOf(
        "mp4" to "mp4", "m4v" to "mp4", "mkv" to "x-matroska", "webm" to "webm", "avi" to "x-msvideo",
        "ts" to "mp2t", "m2ts" to "mp2t", "mts" to "mp2t", "mov" to "quicktime", "mpg" to "mpeg", "mpeg" to "mpeg",
        "wmv" to "x-ms-wmv", "flv" to "x-flv",
    )

    fun extension(name: String) = name.substringAfterLast('.', "").lowercase()

    fun isVideo(name: String) = extension(name) in types

    /** TypeScript source code also has the extension "ts". A real recording is larger. */
    fun isVideo(name: String, sizeBytes: Long) = isVideo(name) && (extension(name) != "ts" || sizeBytes >= MINIMUM_TS_BYTES)

    /** Null means that the type is not known. */
    fun subtype(extension: String) = types[extension.lowercase()]

    /** Hidden files, samples and trailers are not in the library and not in the queue. */
    fun isPlayable(name: String, sizeBytes: Long) =
        isVideo(name, sizeBytes) && !name.startsWith(".") && !MediaNames.isExtra(name)

    private const val MINIMUM_TS_BYTES = 1_000_000L
}
