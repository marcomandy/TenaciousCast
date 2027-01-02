package com.tenaciouscast.server

import com.tenaciouscast.core.VideoFiles
import io.ktor.http.ContentType

/** The exact content type for each video file extension. */
object VideoType {
    fun mime(extension: String) = of(extension).toString()

    internal fun of(extension: String) =
        VideoFiles.subtype(extension)?.let { ContentType("video", it) } ?: ContentType.Application.OctetStream
}
