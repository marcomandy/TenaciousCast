package com.tenaciouscast.core

import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Tries an operation again after a temporary error. The first new try has no pause. */
class Retry(
    private val limit: Duration = 30.seconds,
    private val pause: Duration = 1.seconds,
    private val time: TimeSource = TimeSource.Monotonic,
) {
    suspend fun <T> run(onError: suspend (SourceException) -> Unit, block: suspend () -> T): T {
        var mark = time.markNow()
        var failed = false
        while (true) {
            try {
                return block()
            } catch (e: SourceException) {
                onError(e)
                if (!e.isTemporary) throw e
                if (!failed) {
                    failed = true
                    mark = time.markNow()
                } else {
                    if (mark.elapsedNow() >= limit) throw e
                    delay(pause)
                }
            }
        }
    }
}
