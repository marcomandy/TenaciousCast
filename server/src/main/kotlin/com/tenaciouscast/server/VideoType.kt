package com.tenaciouscast.server

import io.ktor.http.ContentType

/** The exact content type for each video file extension. */
object VideoType {
    private val types = mapOf(
        "mp4" to "mp4", "m4v" to "mp4", "mkv" to "x-matroska", "webm" to "webm", "avi" to "x-msvideo",
        "ts" to "mp2t", "m2ts" to "mp2t", "mts" to "mp2t", "mov" to "quicktime", "mpg" to "mpeg", "mpeg" to "mpeg",
        "wmv" to "x-ms-wmv", "flv" to "x-flv",
    )

    fun isVideo(fileName: String) = fileName.substringAfterLast('.', "").lowercase() in types

    fun mime(extension: String) = of(extension).toString()

    internal fun of(extension: String) =
        types[extension.lowercase()]?.let { ContentType("video", it) } ?: ContentType.Application.OctetStream
}
