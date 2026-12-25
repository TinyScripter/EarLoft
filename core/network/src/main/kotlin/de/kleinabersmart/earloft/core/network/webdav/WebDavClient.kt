package de.kleinabersmart.earloft.core.network.webdav

import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.UnexpectedResponseException
import de.kleinabersmart.earloft.core.network.acceptsCredentialsOf
import de.kleinabersmart.earloft.core.network.await
import de.kleinabersmart.earloft.core.network.notStored
import de.kleinabersmart.earloft.core.network.podcast.rejectingEntityDeclarations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.InputStream
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

/** The address answers, but not as a WebDAV folder (a web page, a file, a server without WebDAV). */
class NotWebDavException(message: String, cause: Throwable? = null) : UnexpectedResponseException(message, cause)

/**
 * One entry of a folder listing. [path] is relative to the share's folder, decoded exactly as the server names it (a file's
 * `remoteId`), segments separated by `/`, without a closing `/`; `""` is the share's folder itself.
 */
data class DavEntry(
    val path: String,
    val isFolder: Boolean,
    val size: Long? = null,
    /** `getlastmodified` in ms. */
    val lastModified: Long? = null,
    val etag: String? = null,
    val contentType: String? = null,
    /** `creationdate` in ms; many servers (copyparty, Apache) don't send it. */
    val createdAt: Long? = null,
    /** Nextcloud and ownCloud: `oc:fileid`, stable across renames. */
    val fileId: String? = null,
) {
    val name: String get() = path.substringAfterLast('/')
}

/**
 * What the connection test learned: the server's name and version for the form, whether it is a Nextcloud or ownCloud, and the
 * folder's address as the share answered – after a redirect on the same host (to HTTPS, or a path with a closing slash) the one it
 * was redirected to, which is what gets stored ([WebDavServer.owns] takes no leeway).
 */
data class DavProbe(val product: String, val version: String?, val nextcloud: Boolean, val baseUrl: HttpUrl)

/** A part of a file ([WebDavClient.range]); [ranged] `false`: the server ignored the range and sent the file from its start. */
class DavRange(val bytes: ByteArray, val ranged: Boolean)

/**
 * WebDAV listings with `PROPFIND` (`datasource_webdav_plex.md` 3.2, 3.3). Always `Depth: 1` and folder by folder: many servers
 * (Apache `mod_dav`, nginx, copyparty, NAS) refuse `Depth: infinity`. Errors as [HttpStatusException] (401 = credentials,
 * 404 = folder gone) or [NotWebDavException]. Listings don't go into the HTTP cache ([notStored]).
 */
@Singleton
class WebDavClient @Inject constructor(private val client: OkHttpClient) {

    /** `Depth: 0` on the share's folder: it must answer as a WebDAV collection. */
    suspend fun probe(server: WebDavServer): DavProbe {
        val (entries, serverHeader, baseUrl) = propfind(server, server.baseUrl, depth = 0, adoptRedirect = true)
        val self = entries.firstOrNull { it.path.isEmpty() }
            ?: throw NotWebDavException("No entry for the folder itself at ${server.baseUrl.host}")
        if (!self.isFolder) throw NotWebDavException("${server.baseUrl.host}: the address is a file, not a folder")
        val nextcloud = self.fileId != null
        val product = serverHeader?.substringBefore(' ')?.trim()?.takeIf { it.isNotEmpty() }
        return DavProbe(
            product = if (nextcloud) NEXTCLOUD else product?.substringBefore('/') ?: WEBDAV,
            version = if (nextcloud) null else product?.substringAfter('/', "")?.takeIf { it.isNotEmpty() },
            nextcloud = nextcloud,
            baseUrl = baseUrl,
        )
    }

    /** The entries directly in [folderPath] (`""` = the share's folder), without the folder itself. */
    suspend fun list(server: WebDavServer, folderPath: String): List<DavEntry> {
        val url = if (folderPath.isEmpty()) server.baseUrl else server.fileUrl(folderPath).newBuilder().addPathSegment("").build()
        return propfind(server, url, depth = 1).entries.filter { it.path != folderPath && it.path.isNotEmpty() }
    }

    /**
     * The bytes of a small file (an album's picture); `null` if it is gone, refused or larger than [maxBytes]. Other errors
     * (no connection) as `IOException`.
     */
    suspend fun bytes(server: WebDavServer, relativePath: String, maxBytes: Long = MAX_PICTURE_BYTES): ByteArray? =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(server.fileUrl(relativePath)).tag(WebDavServer::class.java, server).build()
            client.newCall(request).await().use { response ->
                if (!response.isSuccessful) return@use null
                val length = response.body.contentLength()
                if (length > maxBytes) return@use null
                val source = response.body.source()
                // Without a length: read at most one byte more than allowed to notice an oversized file.
                if (!source.request(maxBytes + 1)) source.buffer.readByteArray() else null
            }
        }

    /**
     * [length] bytes of the file at [relativePath] from [position] on (fewer at its end), blocking: for reading parts of a large
     * file, such as the MP4 atoms with an audiobook's chapters. A server without ranges sends the whole file; the part is cut out of
     * it, and [DavRange.ranged] tells the caller so, since every further part costs the file up to there again. `IOException` on
     * any error, including an answer that is no success.
     */
    fun range(server: WebDavServer, relativePath: String, position: Long, length: Int): DavRange {
        val request = Request.Builder()
            .url(server.fileUrl(relativePath))
            .header("Range", "bytes=$position-${position + length - 1}")
            .tag(WebDavServer::class.java, server)
            .build()
            .notStored()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code)
            val source = response.body.source()
            val ranged = response.code == PARTIAL_CONTENT
            if (!ranged) source.skip(position)
            val out = okio.Buffer()
            while (out.size < length) {
                if (source.read(out, length - out.size) == -1L) break
            }
            return DavRange(out.readByteArray(), ranged)
        }
    }

    /** A listing, the `Server` header, and the folder the entries are relative to. */
    private data class Listing(val entries: List<DavEntry>, val serverHeader: String?, val base: HttpUrl)

    /**
     * OkHttp follows redirects with `PROPFIND` and its body (301, 302, 307 and 308); the password goes along only on the same host,
     * HTTP → HTTPS allowed ([WebDavAuthInterceptor] with the request's tag). [adoptRedirect]: the entries are relative to the folder
     * the server answered at, if the password went there (the connection test, [DavProbe.baseUrl]); otherwise to the share's
     * stored folder.
     */
    private suspend fun propfind(server: WebDavServer, url: HttpUrl, depth: Int, adoptRedirect: Boolean = false): Listing =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML))
                .header("Depth", depth.toString())
                .tag(WebDavServer::class.java, server)
                .build()
                .notStored()
            client.newCall(request).await().use { response ->
                when (response.code) {
                    MULTI_STATUS -> Unit
                    // A plain web server or a proxy that doesn't pass the method on.
                    METHOD_NOT_ALLOWED, NOT_IMPLEMENTED -> throw NotWebDavException("${url.host} doesn't speak WebDAV (${response.code})")
                    else -> if (response.isSuccessful) {
                        throw NotWebDavException("${url.host} answered ${response.code} instead of a folder listing")
                    } else {
                        throw HttpStatusException(response.code)
                    }
                }
                // The request's own URL: OkHttp may have followed a redirect, and relative hrefs refer to where the answer came from.
                val answeredAt = response.request.url
                val base = answeredAt.takeIf { adoptRedirect && it.acceptsCredentialsOf(server.baseUrl) }
                    ?.let { WebDavServer.normalizeBaseUrl(it.toString()) }
                    ?: server.baseUrl
                Listing(parse(response.body.byteStream(), answeredAt, base), response.header("Server"), base)
            }
        }

    internal companion object {
        const val MULTI_STATUS = 207
        const val PARTIAL_CONTENT = 206
        const val METHOD_NOT_ALLOWED = 405
        const val NOT_IMPLEMENTED = 501
        const val NEXTCLOUD = "Nextcloud"
        const val WEBDAV = "WebDAV"
        const val MAX_PICTURE_BYTES = 20L * 1024 * 1024
        private const val TRUNCATED = "Listing is truncated"
        private const val DAV = "DAV:"
        private const val OC = "http://owncloud.org/ns"
        private val XML = "application/xml; charset=utf-8".toMediaType()
        private val PROPFIND_BODY = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:" xmlns:oc="$OC">
              <d:prop>
                <d:resourcetype/><d:getcontentlength/><d:getlastmodified/><d:getetag/><d:getcontenttype/><d:creationdate/><oc:fileid/>
              </d:prop>
            </d:propfind>
        """.trimIndent()

        /**
         * A `multistatus` answer. Properties only count from a `propstat` with status 200; the others list what the server doesn't
         * have. hrefs outside [base] are left out.
         */
        fun parse(input: InputStream, requestUrl: HttpUrl, base: HttpUrl): List<DavEntry> {
            val guarded = input.rejectingEntityDeclarations() ?: throw NotWebDavException("Listing with custom XML entities")
            val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
            return try {
                parser.setInput(guarded, null)
                readMultistatus(parser, requestUrl, base)
            } catch (e: XmlPullParserException) {
                if (parser.eventType == XmlPullParser.END_DOCUMENT) throw IOException(TRUNCATED, e)
                throw NotWebDavException("Listing not readable", e)
            }
        }

        private fun readMultistatus(parser: XmlPullParser, requestUrl: HttpUrl, base: HttpUrl): List<DavEntry> {
            val entries = mutableListOf<DavEntry>()
            var sawMultistatus = false
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG || parser.namespace != DAV) continue
                when (parser.name) {
                    "multistatus" -> sawMultistatus = true
                    "response" -> readResponse(parser, requestUrl, base)?.let(entries::add)
                }
            }
            if (!sawMultistatus) throw NotWebDavException("No multistatus in the answer")
            // The parsers are lenient: a listing that ends early looks like a complete one, only with elements left open.
            if (parser.depth != 0) throw IOException(TRUNCATED)
            return entries
        }

        /**
         * `next()` within an element. At the end of a truncated listing the parsers return `END_DOCUMENT` over and over, so waiting for
         * the closing tag would never end. An [IOException], as for a lost connection: the scan stops and removes nothing.
         */
        private fun XmlPullParser.nextInside(): Int =
            next().also { if (it == XmlPullParser.END_DOCUMENT) throw IOException(TRUNCATED) }

        private fun readResponse(parser: XmlPullParser, requestUrl: HttpUrl, base: HttpUrl): DavEntry? {
            val depth = parser.depth
            var href: String? = null
            var accepted: Props? = null
            while (!(parser.nextInside() == XmlPullParser.END_TAG && parser.depth == depth)) {
                if (parser.eventType != XmlPullParser.START_TAG || parser.namespace != DAV) continue
                when (parser.name) {
                    "href" -> href = parser.nextText().trim()
                    "propstat" -> readPropstat(parser)?.let { props -> accepted = accepted?.merge(props) ?: props }
                }
            }
            val url = href?.let(requestUrl::resolve) ?: return null
            val path = relativePath(url, base) ?: return null
            val props = accepted ?: Props()
            // Some servers leave `resourcetype` out for folders but end the href with a slash.
            val isFolder = props.collection || url.encodedPath.endsWith("/")
            return DavEntry(
                path = path,
                isFolder = isFolder,
                size = props.size,
                lastModified = props.lastModified,
                etag = props.etag,
                contentType = props.contentType,
                createdAt = props.createdAt,
                fileId = props.fileId,
            )
        }

        /** `null` for a `propstat` whose status isn't 200 (properties the server doesn't have). */
        private fun readPropstat(parser: XmlPullParser): Props? {
            val depth = parser.depth
            var props = Props()
            var status: String? = null
            while (!(parser.nextInside() == XmlPullParser.END_TAG && parser.depth == depth)) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                val ns = parser.namespace
                when {
                    ns == DAV && parser.name == "status" -> status = parser.nextText()
                    ns == DAV && parser.name == "resourcetype" -> props = props.copy(collection = readCollection(parser))
                    ns == DAV && parser.name == "getcontentlength" -> props = props.copy(size = parser.nextText().trim().toLongOrNull())
                    ns == DAV && parser.name == "getlastmodified" -> props = props.copy(lastModified = httpDate(parser.nextText()))
                    ns == DAV && parser.name == "getetag" -> props = props.copy(etag = parser.nextText().trim().ifEmpty { null })
                    ns == DAV && parser.name == "getcontenttype" -> props = props.copy(contentType = parser.nextText().trim().ifEmpty { null })
                    ns == DAV && parser.name == "creationdate" -> props = props.copy(createdAt = isoDate(parser.nextText()))
                    ns == OC && parser.name == "fileid" -> props = props.copy(fileId = parser.nextText().trim().ifEmpty { null })
                }
            }
            // Without a status line (rare): the properties as given.
            return props.takeIf { status == null || status.contains(" 200") }
        }

        private fun readCollection(parser: XmlPullParser): Boolean {
            val depth = parser.depth
            var collection = false
            while (!(parser.nextInside() == XmlPullParser.END_TAG && parser.depth == depth)) {
                if (parser.eventType == XmlPullParser.START_TAG && parser.namespace == DAV && parser.name == "collection") collection = true
            }
            return collection
        }

        /** Decoded segments below [base]; `null` outside of it. */
        private fun relativePath(url: HttpUrl, base: HttpUrl): String? {
            if (url.host != base.host || !url.encodedPath.startsWith(base.encodedPath)) {
                // Some servers encode differently than the address was typed (`%C3%BC` vs. `ü`, case of hex digits): compare decoded.
                val baseSegments = base.pathSegments.filter { it.isNotEmpty() }
                if (url.host != base.host || url.pathSegments.take(baseSegments.size) != baseSegments) return null
            }
            val baseDepth = base.pathSegments.count { it.isNotEmpty() }
            return url.pathSegments.drop(baseDepth).filter { it.isNotEmpty() }.joinToString("/")
        }

        private fun httpDate(text: String): Long? =
            try {
                ZonedDateTime.parse(text.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                null
            }

        private fun isoDate(text: String): Long? =
            try {
                OffsetDateTime.parse(text.trim()).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                httpDate(text)
            }
    }

    private data class Props(
        val collection: Boolean = false,
        val size: Long? = null,
        val lastModified: Long? = null,
        val etag: String? = null,
        val contentType: String? = null,
        val createdAt: Long? = null,
        val fileId: String? = null,
    ) {
        fun merge(other: Props) = Props(
            collection || other.collection,
            size ?: other.size,
            lastModified ?: other.lastModified,
            etag ?: other.etag,
            contentType ?: other.contentType,
            createdAt ?: other.createdAt,
            fileId ?: other.fileId,
        )
    }
}
