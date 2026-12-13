package de.kleinabersmart.earloft.cast

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A small HTTP/1.1 server for a cast receiver (Chromecast stage 2): only GET and HEAD, one byte range per request
 * (`Range: bytes=…`, for seeking), keep-alive. What lives under a path is decided by [resolve] (without query); everything else
 * is 404. One thread per connection, at most [MAX_CONNECTIONS].
 */
internal class HttpFileServer(private val resolve: (path: String) -> Resource?) {

    /** [length] bytes of type [mimeType]; [open] delivers them starting at [offset]. */
    interface Resource {
        val mimeType: String
        val length: Long
        fun open(offset: Long): InputStream
    }

    /** A byte array, e.g. a cover. */
    class BytesResource(override val mimeType: String, private val bytes: ByteArray) : Resource {
        override val length: Long get() = bytes.size.toLong()
        override fun open(offset: Long): InputStream = bytes.inputStream(offset.toInt(), bytes.size - offset.toInt())
    }

    private var socket: ServerSocket? = null
    private var executor: ThreadPoolExecutor? = null

    /** Accepted connections; [stop] closes them, otherwise a running transfer would continue after the stop. */
    private val clients = ConcurrentHashMap.newKeySet<Socket>()

    /**
     * Called while a published resource is being delivered: at the start of the response and at most every
     * [ACTIVITY_INTERVAL_MS] during the transfer (a receiver streams a long file through a single request for hours).
     * Not for requests without a resource (404), so a scanner on the network doesn't keep the device awake.
     */
    var onActivity: () -> Unit = {}

    /** The port the server is listening on; `null` while it isn't running. */
    @get:Synchronized
    val port: Int?
        get() = socket?.takeUnless { it.isClosed }?.localPort

    /** Starts on [preferredPort] if it is free, otherwise on a free port. If already running, nothing changes. */
    @Synchronized
    fun start(preferredPort: Int): Int {
        port?.let { return it }
        // All IPv4 interfaces (E18: no binding to the LAN address), but not IPv6: a globally reachable IPv6 address would
        // expose the server beyond the home network, and the Chromecast only uses IPv4 (review2 Z19).
        val server = try {
            ServerSocket(preferredPort, BACKLOG, IPV4_ANY)
        } catch (e: IOException) {
            Log.i(TAG, "Port $preferredPort in use, taking a free one", e)
            ServerSocket(0, BACKLOG, IPV4_ANY)
        }
        val pool = ThreadPoolExecutor(0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, SynchronousQueue()) { runnable ->
            Thread(runnable, "cast-http").apply { isDaemon = true }
        }
        socket = server
        executor = pool
        Thread({ acceptLoop(server, pool) }, "cast-http-accept").apply { isDaemon = true }.start()
        return server.localPort
    }

    @Synchronized
    fun stop() {
        val _ = runCatching { socket?.close() }
        executor?.shutdownNow()
        // shutdownNow doesn't interrupt blocking socket I/O; closing the sockets ends the transfers.
        clients.forEach { client -> val _ = runCatching { client.close() } }
        clients.clear()
        socket = null
        executor = null
    }

    private fun acceptLoop(server: ServerSocket, pool: ThreadPoolExecutor) {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (e: IOException) {
                if (!server.isClosed) Log.w(TAG, "accept", e)
                return
            }
            clients += client
            try {
                pool.execute { serve(client) }
            } catch (e: RejectedExecutionException) {
                clients -= client
                val _ = runCatching { client.close() }
            }
        }
    }

    private fun serve(client: Socket) {
        try {
            client.soTimeout = IDLE_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream())
            val output = BufferedOutputStream(client.getOutputStream(), BUFFER_SIZE)
            while (true) {
                val request = readRequest(input) ?: break
                val keepAlive = respond(request, output)
                output.flush()
                if (!keepAlive) break
            }
        } catch (e: SocketException) {
            // The receiver closed the connection (seeking, next title).
        } catch (e: IOException) {
            Log.d(TAG, "Connection ended: ${e.message}")
        } catch (e: RuntimeException) {
            // E.g. a SecurityException from the content resolver: uncaught on a pool thread it would end the process.
            Log.w(TAG, "Request failed", e)
        } finally {
            clients -= client
            val _ = runCatching { client.close() }
        }
    }

    /** @return whether the connection stays open. */
    private fun respond(request: Request, output: OutputStream): Boolean {
        val keepAlive = request.keepAlive
        if (request.method == "OPTIONS") {
            writeHead(output, "204 No Content", keepAlive, listOf("Access-Control-Allow-Headers" to "Range", "Content-Length" to "0"))
            return keepAlive
        }
        if (request.method != "GET" && request.method != "HEAD") {
            writeHead(output, "405 Method Not Allowed", false, listOf("Allow" to "GET, HEAD, OPTIONS", "Content-Length" to "0"))
            return false
        }
        val resource = try {
            resolve(request.path)
        } catch (e: Exception) {
            Log.w(TAG, "Not readable", e)
            null
        }
        if (resource == null) {
            writeHead(output, "404 Not Found", keepAlive, listOf("Content-Length" to "0"))
            return keepAlive
        }
        onActivity()
        val length = resource.length
        val common = listOf("Content-Type" to resource.mimeType, "Accept-Ranges" to "bytes", "Cache-Control" to "no-store")
        val (status, start, count, extra) = when (val range = parseByteRange(request.headers["range"], length)) {
            ByteRange.Whole -> Head("200 OK", 0, length, emptyList())
            is ByteRange.Partial -> Head(
                "206 Partial Content", range.start, range.endInclusive - range.start + 1,
                listOf("Content-Range" to "bytes ${range.start}-${range.endInclusive}/$length"),
            )
            ByteRange.Unsatisfiable -> {
                writeHead(output, "416 Range Not Satisfiable", keepAlive, listOf("Content-Range" to "bytes */$length", "Content-Length" to "0"))
                return keepAlive
            }
        }
        // Opened before the head: a relayed stream whose server fails is reported as such instead of being cut off.
        val body = if (request.method == "GET" && count > 0) {
            try {
                resource.open(start)
            } catch (e: IOException) {
                Log.w(TAG, "Not readable: ${e.message}")
                writeHead(output, "502 Bad Gateway", false, listOf("Content-Length" to "0"))
                return false
            }
        } else {
            null
        }
        body.use {
            writeHead(output, status, keepAlive, common + extra + ("Content-Length" to count.toString()))
            if (it != null) copy(it, output, count)
        }
        return keepAlive
    }

    private data class Head(val status: String, val start: Long, val count: Long, val headers: List<Pair<String, String>>)

    private fun writeHead(output: OutputStream, status: String, keepAlive: Boolean, headers: List<Pair<String, String>>) {
        val text = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            headers.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n\r\n")
        }
        output.write(text.toByteArray(Charsets.ISO_8859_1))
    }

    private fun copy(input: InputStream, output: OutputStream, count: Long) {
        val buffer = ByteArray(BUFFER_SIZE)
        var left = count
        var lastActivity = System.nanoTime()
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (read < 0) throw IOException("File shorter than stated")
            output.write(buffer, 0, read)
            left -= read
            val now = System.nanoTime()
            if (now - lastActivity >= ACTIVITY_INTERVAL_MS * 1_000_000) {
                lastActivity = now
                onActivity()
            }
        }
    }

    private class Request(val method: String, val path: String, val headers: Map<String, String>, val keepAlive: Boolean)

    /**
     * Reads a request up to the blank line; `null` at the end of the connection. Once the request line is there, the rest of the
     * head must follow within [HEADER_DEADLINE_MS] (the idle timeout applies per read only, a byte every few seconds would
     * otherwise hold a connection for days).
     */
    private fun readRequest(input: InputStream): Request? {
        // Waiting for the next request of a kept-alive connection is idle time; the deadline starts with its first byte.
        val first = input.read()
        if (first < 0) return null
        val deadline = System.nanoTime() + HEADER_DEADLINE_MS * 1_000_000
        val requestLine = readLine(input, deadline, first) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 3) throw IOException("Invalid request")
        val headers = HashMap<String, String>()
        var size = requestLine.length
        while (true) {
            val line = readLine(input, deadline) ?: return null
            if (line.isEmpty()) break
            size += line.length
            if (size > MAX_HEADER_BYTES) throw IOException("Header too large")
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val http11 = parts[2] == "HTTP/1.1"
        val connection = headers["connection"]?.lowercase()
        val keepAlive = if (http11) connection != "close" else connection == "keep-alive"
        return Request(parts[0], parts[1].substringBefore('?'), headers, keepAlive)
    }

    /** [first]: a byte of the line that was already read, or -1. */
    private fun readLine(input: InputStream, deadline: Long, first: Int = -1): String? {
        val line = StringBuilder()
        var pending = first
        while (true) {
            if (System.nanoTime() > deadline) throw IOException("Header too slow")
            val byte = if (pending >= 0) pending.also { pending = -1 } else input.read()
            if (byte < 0) return if (line.isEmpty()) null else line.toString()
            if (byte == '\n'.code) return line.toString().trimEnd('\r')
            line.append(byte.toChar())
            if (line.length > MAX_HEADER_BYTES) throw IOException("Line too long")
        }
    }

    private companion object {
        const val TAG = "HttpFileServer"
        const val BACKLOG = 50
        val IPV4_ANY: InetAddress = InetAddress.getByName("0.0.0.0")
        const val MAX_CONNECTIONS = 8
        const val IDLE_TIMEOUT_MS = 30_000
        const val BUFFER_SIZE = 64 * 1024
        const val MAX_HEADER_BYTES = 16 * 1024
        const val HEADER_DEADLINE_MS = 10_000L
        const val ACTIVITY_INTERVAL_MS = 60_000L
    }
}

/** What a `Range` header requests from a file of [length] bytes (RFC 9110, single range only). */
internal sealed interface ByteRange {
    data object Whole : ByteRange
    data class Partial(val start: Long, val endInclusive: Long) : ByteRange
    data object Unsatisfiable : ByteRange
}

/** Multiple ranges or an unintelligible value yield the whole file (the standard allows that). */
internal fun parseByteRange(header: String?, length: Long): ByteRange {
    val spec = header?.trim()?.takeIf { it.startsWith("bytes=", ignoreCase = true) }?.substring(6)?.trim() ?: return ByteRange.Whole
    if (',' in spec) return ByteRange.Whole
    val dash = spec.indexOf('-')
    if (dash < 0) return ByteRange.Whole
    val first = spec.substring(0, dash).trim()
    val last = spec.substring(dash + 1).trim()
    if (first.isEmpty()) {
        // The last n bytes.
        val suffix = last.toLongOrNull() ?: return ByteRange.Whole
        if (suffix <= 0 || length == 0L) return ByteRange.Unsatisfiable
        return ByteRange.Partial(maxOf(0, length - suffix), length - 1)
    }
    val start = first.toLongOrNull() ?: return ByteRange.Whole
    val end = if (last.isEmpty()) length - 1 else last.toLongOrNull()?.coerceAtMost(length - 1) ?: return ByteRange.Whole
    if (start >= length) return ByteRange.Unsatisfiable
    if (end < start) return ByteRange.Whole
    return ByteRange.Partial(start, end)
}
