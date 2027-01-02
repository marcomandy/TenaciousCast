package com.tenaciouscast.server

import com.tenaciouscast.core.Log
import com.tenaciouscast.core.MediaContent
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.options
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Serves published videos at `/v/<token>/<videoId>.<extension>`. Never write the [token] to a log.
 * [address] limits the access. With [LOCAL], only the phone itself can connect.
 */
class MediaServer(private val log: Log, val token: String = newToken(), private val address: String = ALL) {
    private class Video(val content: MediaContent, val extension: String) {
        val responses = ArrayDeque<Job>()
    }

    private val videos = ConcurrentHashMap<String, Video>()
    private val served = AtomicLong()
    private var server: EmbeddedServer<*, *>? = null

    @Volatile
    var port = 0
        private set

    /** The value of `System.nanoTime()` at the last byte served. It is null before the first byte. */
    @Volatile
    var lastServedNanos: Long? = null
        private set

    val bytesServed get() = served.get()

    /** Replaces the video that has the same [id]. */
    fun publish(id: String, extension: String, content: MediaContent) {
        require(SAFE.matches(id) && SAFE.matches(extension)) { "The video ID or the extension is not valid" }
        withdraw(id)
        videos[id] = Video(content, extension)
    }

    /** Also closes the responses of this video. */
    fun withdraw(id: String) {
        val video = videos.remove(id) ?: return
        synchronized(video) { video.responses.toList() }.forEach { it.cancel() }
    }

    /** Never write this URL to a log, because it contains the token. */
    fun url(host: String, id: String): String {
        val video = requireNotNull(videos[id]) { "The video is not published" }
        return "http://$host:$port/v/$token/$id.${video.extension}"
    }

    /** Returns false if the server does not accept a connection from the phone itself. */
    suspend fun isActive() = withContext(Dispatchers.IO) {
        try {
            Socket().use { it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2_000) }
            true
        } catch (e: IOException) {
            log.error("The HTTP server does not respond", e)
            false
        }
    }

    /** Tries each port in order. Port 0 selects a free port. */
    suspend fun start(ports: List<Int> = DEFAULT_PORTS) = withContext(Dispatchers.IO) {
        check(server == null) { "The server is already active" }
        for ((index, candidate) in ports.withIndex()) {
            val next = engine(candidate)
            try {
                next.startSuspend(wait = false)
                port = next.engine.resolvedConnectors().first().port
                server = next
                log.info("HTTP server started on port $port")
                return@withContext
            } catch (e: CancellationException) {
                next.stop(0, 0)
                throw e
            } catch (e: Exception) {
                log.error("HTTP server cannot use port $candidate", e)
                next.stop(0, 0)
                if (index == ports.lastIndex) throw IOException("No free HTTP port", e)
            }
        }
    }

    /**
     * Do not move this code into a coroutine block. There, Kotlin selects `CoroutineScope.embeddedServer`.
     * Then the server is a child of that block, and the block does not end while the server is active.
     */
    private fun engine(port: Int) = embeddedServer(CIO, port = port, host = address) {
        routing {
            get(ROUTE) { call.serve() }
            head(ROUTE) { call.serve() }
            options(ROUTE) { call.respond(Reply(HttpStatusCode.NoContent, headers(), null)) }
        }
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        videos.keys.toList().forEach(::withdraw)
        server?.stop(0, 500)
        server = null
    }

    private fun find(call: ApplicationCall): Video? {
        val sent = call.parameters["token"].orEmpty().toByteArray()
        if (!MessageDigest.isEqual(sent, token.toByteArray())) return null
        val file = call.parameters["file"].orEmpty()
        return videos[file.substringBeforeLast('.')]?.takeIf { it.extension == file.substringAfterLast('.', "") }
    }

    private suspend fun ApplicationCall.serve() {
        val video = find(this) ?: return respond(Reply(HttpStatusCode.NotFound, Headers.Empty, 0))
        val size = video.content.size
        val type = VideoType.of(video.extension)
        if (request.httpMethod == HttpMethod.Head) {
            // HTTP defines ranges only for GET.
            log.info("HTTP HEAD")
            return respond(Reply(HttpStatusCode.OK, headers(), size, type))
        }
        val header = request.headers[HttpHeaders.Range]
        val range = ByteRange.parse(header, size)
        log.info("HTTP GET range=${header?.take(100) ?: "none"} result=$range")
        when (range) {
            ByteRange.Unsatisfiable -> respond(
                Reply(
                    HttpStatusCode.RequestedRangeNotSatisfiable,
                    headers(HttpHeaders.ContentRange to "bytes */$size"),
                    0,
                ),
            )
            ByteRange.Full ->
                if (size == 0L) respond(Reply(HttpStatusCode.OK, headers(), 0, type))
                else respond(Body(video, HttpStatusCode.OK, headers(), type, 0, size - 1))
            is ByteRange.Partial -> respond(
                Body(
                    video,
                    HttpStatusCode.PartialContent,
                    headers(HttpHeaders.ContentRange to "bytes ${range.start}-${range.end}/$size"),
                    type,
                    range.start,
                    range.end,
                ),
            )
        }
    }

    private fun headers(vararg extra: Pair<String, String>) = Headers.build {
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
        private val video: Video,
        override val status: HttpStatusCode,
        override val headers: Headers,
        override val contentType: ContentType,
        private val start: Long,
        private val end: Long,
    ) : OutgoingContent.WriteChannelContent() {
        override val contentLength = end - start + 1

        override suspend fun writeTo(channel: ByteWriteChannel) {
            var sent = 0L
            try {
                coroutineScope {
                    val job = coroutineContext.job
                    video.accept(job)
                    try {
                        video.content.stream(start, end) { bytes -> sent += channel.send(bytes) }
                    } finally {
                        synchronized(video) { video.responses.remove(job) }
                    }
                }
                log.info("HTTP response complete: start=$start sent=$sent")
            } catch (e: Throwable) {
                // The Chromecast closes the connection at each seek. This is a normal event.
                log.info("HTTP response ended early: start=$start sent=$sent cause=${e.javaClass.simpleName}: ${e.message}")
                throw e
            }
        }

        /** Small steps keep the counters close to the real network progress. */
        private suspend fun ByteWriteChannel.send(bytes: ByteArray): Int {
            var offset = 0
            while (offset < bytes.size) {
                val next = minOf(offset + STEP, bytes.size)
                writeFully(bytes, offset, next)
                flush()
                served.addAndGet((next - offset).toLong())
                lastServedNanos = System.nanoTime()
                offset = next
            }
            return bytes.size
        }
    }

    /** Each response has a large read-ahead buffer. Thus a new response closes the oldest one. */
    private fun Video.accept(job: Job) {
        val oldest = synchronized(this) {
            responses.addLast(job)
            if (responses.size > MAXIMUM_RESPONSES) responses.removeFirst() else null
        }
        oldest?.cancel(CancellationException("A new request replaced this response"))
    }

    companion object {
        const val ALL = "0.0.0.0"
        const val LOCAL = "127.0.0.1"

        private fun newToken() = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

        val DEFAULT_PORTS = listOf(8899, 8900, 8901, 0)
        const val MAXIMUM_RESPONSES = 2
        private const val STEP = 64 * 1024
        private const val ROUTE = "/v/{token}/{file}"
        private val SAFE = Regex("[A-Za-z0-9_-]+")
    }
}
