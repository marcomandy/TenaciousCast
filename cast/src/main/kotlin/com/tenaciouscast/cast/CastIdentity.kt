package com.tenaciouscast.cast

/** What a device tells about itself. [castId] has no dashes and no capital letters. */
data class CastIdentity(
    val castId: String,
    val name: String,
    val model: String,
    val hasVideo: Boolean,
    val host: String?,
)

/** Each discovery channel writes the ID in a different form. */
internal fun normalizeId(id: String) = id.replace("-", "").lowercase()

/** Bit 0 is "video out". An unknown value must not hide a device. */
internal fun hasVideo(capabilities: Int?) = capabilities == null || capabilities and 1 != 0
