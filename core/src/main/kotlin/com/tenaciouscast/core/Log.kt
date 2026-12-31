package com.tenaciouscast.core

/** Never send passwords, tokens or media URLs to a log. */
interface Log {
    fun info(message: String)
    fun error(message: String, cause: Throwable?)
}
