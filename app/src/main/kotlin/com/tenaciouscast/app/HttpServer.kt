package com.tenaciouscast.app

import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.http.HttpMethod
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.options
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong

/** Serves one MP4 file at `/v/<token>/0.mp4`. */
class HttpServer(private val source: ByteSource) {
    val bytesServed = AtomicLong()
    private val token = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private val path = "/v/$token/0.mp4"
    private var server: EmbeddedServer<*, *>? = null
    private var port = 0

    fun url(host: String) = "http://$host:$port$path"

    /** Tries each port in order. Port 0 selects a free port. */
    suspend fun start(ports: List<Int> = listOf(8899, 8900, 8901, 0)) {
        for ((index, candidate) in ports.withIndex()) {
            val next = embeddedServer(CIO, port = candidate, host = "0.0.0.0") {
                routing {
                    get("/v/{token}/{file}") { call.serve() }
                    head("/v/{token}/{file}") { call.serve() }
                    options("/v/{token}/{file}") {
                        call.respond(Reply(HttpStatusCode.NoContent, cors(), null))
                    }
                }
            }
            try {
                next.startSuspend(wait = false)
                port = next.engine.resolvedConnectors().first().port
                server = next
                AppLog.info("HTTP server started on port $port")
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("HTTP server cannot use port $candidate", e)
                next.stop(0, 0)
                if (index == ports.lastIndex) throw IOException("No free HTTP port", e)
            }
        }
    }

    fun stop() {
        server?.stop(0, 500)
        server = null
    }

    private suspend fun ApplicationCall.serve() {
        if (parameters["token"] != token || parameters["file"] != "0.mp4") {
            respond(Reply(HttpStatusCode.NotFound, Headers.Empty, 0))
            return
        }
        val header = request.headers[HttpHeaders.Range]
        val range = ByteRange.parse(header, source.size)
        AppLog.info("HTTP ${request.httpMethod.value} range=${header ?: "none"} result=$range")
        when (range) {
            ByteRange.Unsatisfiable -> respond(
                Reply(
                    HttpStatusCode.RequestedRangeNotSatisfiable,
                    cors(HttpHeaders.ContentRange to "bytes */${source.size}"),
                    0,
                ),
            )
            ByteRange.Full -> send(HttpStatusCode.OK, 0, source.size - 1, cors())
            is ByteRange.Partial -> send(
                HttpStatusCode.PartialContent,
                range.start,
                range.end,
                cors(HttpHeaders.ContentRange to "bytes ${range.start}-${range.end}/${source.size}"),
            )
        }
    }

    private suspend fun ApplicationCall.send(status: HttpStatusCode, start: Long, end: Long, headers: Headers) {
        val length = end - start + 1
        if (request.httpMethod == HttpMethod.Head) {
            respond(Reply(status, headers, length, MP4))
        } else {
            respond(Body(status, headers, start, end))
        }
    }

    private fun cors(vararg extra: Pair<String, String>) = Headers.build {
        append(HttpHeaders.AcceptRanges, "bytes")
        append(HttpHeaders.AccessControlAllowOrigin, "*")
        append(HttpHeaders.AccessControlAllowHeaders, "Range, Content-Type, Accept-Encoding")
        append(HttpHeaders.AccessControlExposeHeaders, "Content-Range, Content-Length, Accept-Ranges")
        extra.forEach { (name, value) -> append(name, value) }
    }

    private class Reply(
        override val status: HttpStatusCode,
        override val headers: Headers,
        override val contentLength: Long?,
        override val contentType: ContentType? = null,
    ) : OutgoingContent.NoContent()

    private inner class Body(
        override val status: HttpStatusCode,
        override val headers: Headers,
        private val start: Long,
        private val end: Long,
    ) : OutgoingContent.WriteChannelContent() {
        override val contentLength = end - start + 1
        override val contentType = MP4

        override suspend fun writeTo(channel: ByteWriteChannel) {
            var sent = 0L
            try {
                source.stream(start, end) { bytes, count ->
                    // Small steps keep the counter close to the real network progress.
                    var offset = 0
                    while (offset < count) {
                        val next = minOf(offset + STEP, count)
                        channel.writeFully(bytes, offset, next)
                        channel.flush()
                        bytesServed.addAndGet((next - offset).toLong())
                        sent += next - offset
                        offset = next
                    }
                }
                AppLog.info("HTTP response complete: start=$start sent=$sent")
            } catch (e: Throwable) {
                // The Chromecast closes the connection at each seek. This is a normal event.
                AppLog.info("HTTP response ended early: start=$start sent=$sent cause=${e.javaClass.simpleName}: ${e.message}")
                throw e
            }
        }
    }

    private companion object {
        const val STEP = 64 * 1024
        val MP4 = ContentType.Video.MP4
    }
}
