package de.kleinabersmart.earloft.cast

import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream

/**
 * A server's stream that the phone relays to a cast receiver (WebDAV concept 3.6, E4): the receiver can't send the
 * credentials a WebDAV share needs, the app's [client] adds them. [open] fetches the file from an offset on with `Range`;
 * nothing goes into the HTTP cache (whole songs would push out the covers).
 */
internal class RelayResource(
    private val client: OkHttpClient,
    private val url: String,
    override val mimeType: String,
    override val length: Long,
) : HttpFileServer.Resource {

    override fun open(offset: Long): InputStream {
        val response = client.newCall(request(url, "bytes=$offset-")).execute()
        try {
            when (response.code) {
                HTTP_PARTIAL -> {
                    val start = contentRange(response)?.first
                    if (start != offset) throw IOException("Server answered the range from $start instead of $offset")
                    return response.body.byteStream()
                }
                // Without range support the server sends the whole file; the part before the offset is skipped.
                HTTP_OK -> return response.body.byteStream().also { skipFully(it, offset) }
                else -> throw IOException("Server answered ${response.code}")
            }
        } catch (e: IOException) {
            response.close()
            throw e
        }
    }

    companion object {
        private const val HTTP_OK = 200
        private const val HTTP_PARTIAL = 206
        private val NOT_CACHED = CacheControl.Builder().noCache().noStore().build()

        /** The size of the file at [url], from a one-byte range (servers often omit it for `HEAD`); `null` if unknown. */
        fun probeLength(client: OkHttpClient, url: String): Long? =
            client.newCall(request(url, "bytes=0-0")).execute().use { response ->
                when (response.code) {
                    HTTP_PARTIAL -> contentRange(response)?.second
                    HTTP_OK -> response.body.contentLength().takeIf { it >= 0 }
                    else -> null
                }
            }

        private fun request(url: String, range: String) =
            Request.Builder().url(url).cacheControl(NOT_CACHED).header("Range", range).build()

        /** Start and total size from `Content-Range: bytes <start>-<end>/<total>`; total `null` for `*`. */
        private fun contentRange(response: Response): Pair<Long, Long?>? {
            val value = response.header("Content-Range")?.trim()?.takeIf { it.startsWith("bytes ", ignoreCase = true) } ?: return null
            val range = value.substring(6).trim()
            val start = range.substringBefore('-').trim().toLongOrNull() ?: return null
            return start to range.substringAfter('/', "").trim().toLongOrNull()
        }

        private fun skipFully(input: InputStream, count: Long) {
            var left = count
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped > 0) {
                    left -= skipped
                } else {
                    if (input.read() < 0) throw IOException("File shorter than the offset")
                    left--
                }
            }
        }
    }
}
