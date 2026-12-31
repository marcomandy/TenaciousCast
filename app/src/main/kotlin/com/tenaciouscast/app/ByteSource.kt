package com.tenaciouscast.app

interface ByteSource {
    val size: Long

    /** Sends the bytes from [start] to [end] (inclusive) to [sink], in order. */
    suspend fun stream(start: Long, end: Long, sink: suspend (ByteArray, Int) -> Unit)
}
