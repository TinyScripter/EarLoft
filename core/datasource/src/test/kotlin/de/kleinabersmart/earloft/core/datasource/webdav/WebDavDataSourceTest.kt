package de.kleinabersmart.earloft.core.datasource.webdav

import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.datasource.LongScan
import de.kleinabersmart.earloft.core.datasource.LongScanNeededException
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.datasource.RawTrack
import de.kleinabersmart.earloft.core.datasource.SourceBatch
import de.kleinabersmart.earloft.core.datasource.local.FallbackNames
import de.kleinabersmart.earloft.core.datasource.tags.RemoteTagReader
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.webdav.WebDavClient
import de.kleinabersmart.earloft.core.network.webdav.WebDavServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * A share served by [MockWebServer] like copyparty (no ETag, no creation date): PROPFIND listings are built from [files], the audio
 * files are the tag samples from `resources/tags`.
 */
@RunWith(RobolectricTestRunner::class)
class WebDavDataSourceTest {

    private val mockServer = MockWebServer()
    private val requests = CopyOnWriteArrayList<String>()

    /** Path below the share → content. Folders follow from the paths. */
    private val files = ConcurrentHashMap<String, ByteArray>()

    /** Folders that answer with this status instead of a listing. */
    private val refused = ConcurrentHashMap<String, Int>()

    /** Files that answer with this status instead of their content (key `*`: all of them). */
    private val failing = ConcurrentHashMap<String, Int>()

    private lateinit var source: WebDavDataSource
    private lateinit var share: HttpUrl

    @Before
    fun setUp() {
        mockServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.pathSegments.drop(1).filter { it.isNotEmpty() }.joinToString("/")
                requests += "${request.method} $path"
                return when (request.method) {
                    "PROPFIND" -> refused[path]?.let { MockResponse.Builder().code(it).build() } ?: listing(path)
                    "GET" -> (failing[path] ?: failing["*"])?.let { MockResponse.Builder().code(it).build() }
                        ?: files[path]?.let { ranged(it, request.headers["Range"]) }
                        ?: MockResponse.Builder().code(404).build()
                    else -> MockResponse.Builder().code(405).build()
                }
            }
        }
        mockServer.start()
        ticker.start()
        share = mockServer.url("/share/")
        val client = OkHttpClient()
        source = WebDavDataSource(
            server = WebDavServer("webdav:1", share, "claude", "secret"),
            displayName = "NAS",
            client = WebDavClient(client),
            tagReader = RemoteTagReader(ApplicationProvider.getApplicationContext(), client),
            names = FallbackNames("Unknown title", "Unknown artist", "Unknown album", "Various artists"),
        )

        put("Testband/Nachtstücke/03 Mondlicht.mp3", "id3v23.mp3")
        put("Testband/Nachtstücke/cover.jpg", bytes = byteArrayOf(1, 2, 3))
        put("Sampler/01 Lied.mp3", "id3v24.mp3")
        put("Sampler/02 Duett.flac", "vorbis.flac")
        put("Ohne Tags/CD1/05 Kaputt.mp3", bytes = ByteArray(2000) { 7 })
        put("Ohne Tags/folder.jpg", bytes = byteArrayOf(4))
        put("Testband/Nachtstücke/notes.txt", bytes = byteArrayOf(5))
        put("@eaDir/thumb.mp3", "id3v24.mp3")
        put(".versteckt/geheim.mp3", "id3v24.mp3")
    }

    /** Lets Media3 see load errors under Robolectric (see `RemoteTagReaderTest`); without it they only end with the timeout. */
    private val ticker = Thread {
        try {
            while (true) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(TICK_MS))
                Thread.sleep(TICK_MS / 10)
            }
        } catch (e: InterruptedException) {
            // Test over.
        }
    }.apply { isDaemon = true }

    @After
    fun tearDown() {
        ticker.interrupt()
        mockServer.close()
    }

    private fun put(path: String, sample: String? = null, bytes: ByteArray? = null) {
        files[path] = bytes ?: javaClass.getResourceAsStream("/tags/$sample")!!.readBytes()
    }

    private fun scan(isUnchanged: suspend (String, Long) -> Boolean = { _, _ -> false }): List<RawTrack> =
        scanBatches(isUnchanged).flatMap { it.tracks }

    private fun scanBatches(isUnchanged: suspend (String, Long) -> Boolean = { _, _ -> false }): List<SourceBatch> =
        runBlocking { withContext(Dispatchers.IO) { source.fullScan(isUnchanged).toList() } }

    @Test
    fun `the whole tree with tags, names for files without them, folder pictures`() {
        val tracks = scan().associateBy { it.remoteId }

        assertEquals(
            setOf("Testband/Nachtstücke/03 Mondlicht.mp3", "Sampler/01 Lied.mp3", "Sampler/02 Duett.flac", "Ohne Tags/CD1/05 Kaputt.mp3"),
            tracks.keys,
        )
        val mondlicht = tracks.getValue("Testband/Nachtstücke/03 Mondlicht.mp3")
        assertEquals("Mondlicht", mondlicht.title)
        assertEquals("Nachtstücke", mondlicht.albumTitle)
        assertEquals("Testband/Nachtstücke/cover.jpg", mondlicht.coverRemoteId)
        assertTrue(mondlicht.durationMs in 1_900L..2_200L)

        // Two albums in one folder: the compilation flag makes one a compilation, the other keeps its album artist tag.
        assertTrue(tracks.getValue("Sampler/01 Lied.mp3").isCompilation)
        assertEquals("Anna & Bernd", tracks.getValue("Sampler/02 Duett.flac").albumArtistDisplay)
        assertEquals("/Sampler/02 Duett.flac", tracks.getValue("Sampler/02 Duett.flac").coverRemoteId)

        val broken = tracks.getValue("Ohne Tags/CD1/05 Kaputt.mp3")
        assertEquals("Kaputt", broken.title)
        assertEquals("Ohne Tags", broken.albumTitle)
        assertEquals(5, broken.trackNumber)
        assertEquals("Ohne Tags/folder.jpg", broken.coverRemoteId)

        assertFalse("skipped folders aren't listed: $requests", requests.any { "eaDir" in it || "versteckt" in it })
    }

    @Test
    fun `a second scan reads no file of an unchanged share`() {
        val known = scan().associate { it.remoteId to it.lastModified!! }
        requests.clear()

        val again = scan { remoteId, lastModified -> known[remoteId] == lastModified }

        assertEquals(known, again.associate { it.remoteId to it.lastModified })
        assertTrue("only listings: $requests", requests.all { it.startsWith("PROPFIND") })
    }

    @Test
    fun `a changed file rereads its folder only`() {
        val known = scan().associate { it.remoteId to it.lastModified!! }
        put("Sampler/02 Duett.flac", bytes = javaClass.getResourceAsStream("/tags/vorbis.flac")!!.readBytes() + byteArrayOf(0))
        requests.clear()

        val again = scan { remoteId, lastModified -> known[remoteId] == lastModified }.associateBy { it.remoteId }

        val reads = requests.filter { it.startsWith("GET") }.map { it.substringAfter(' ').substringBeforeLast('/') }.toSet()
        assertEquals(setOf("Sampler"), reads)
        assertEquals("Lied 1", again.getValue("Sampler/01 Lied.mp3").title)
        assertEquals("Unknown title", again.getValue("Testband/Nachtstücke/03 Mondlicht.mp3").title)
    }

    @Test
    fun `a refused or vanished subfolder counts as empty, a refused share aborts`() {
        refused["Sampler"] = 403
        refused["Ohne Tags"] = 404
        // Apache's answer to a folder the account may not read, while the share's folder took the credentials.
        put("Testband/Gesperrt/01 Lied.mp3", "id3v23.mp3")
        refused["Testband/Gesperrt"] = 401

        assertEquals(listOf("Testband/Nachtstücke/03 Mondlicht.mp3"), scan().map { it.remoteId })

        refused[""] = 401
        try {
            scan()
            fail("expected an error")
        } catch (e: HttpStatusException) {
            assertEquals(401, e.status)
        }
    }

    @Test
    fun `a server error in a subfolder aborts the scan`() {
        refused["Sampler"] = 500

        try {
            scan()
            fail("expected an error")
        } catch (e: HttpStatusException) {
            assertEquals(500, e.status)
        }
    }

    @Test
    fun `a file the server fails to deliver leaves its folder for the next scan, which reads only that folder`() {
        failing["Sampler/02 Duett.flac"] = 503

        val first = scanBatches()

        assertFalse("incomplete, so nothing is swept", first.all { it.complete })
        val known = first.flatMap { it.tracks }.associate { it.remoteId to it.lastModified!! }
        // The whole folder stays out: its other file must not decide the album's artist on its own.
        assertEquals(setOf("Testband/Nachtstücke/03 Mondlicht.mp3", "Ohne Tags/CD1/05 Kaputt.mp3"), known.keys)

        failing.clear()
        requests.clear()
        val again = scanBatches { remoteId, lastModified -> known[remoteId] == lastModified }

        assertTrue(again.all { it.complete })
        val reads = requests.filter { it.startsWith("GET") }.map { it.substringAfter(' ').substringBeforeLast('/') }.toSet()
        assertEquals(setOf("Sampler"), reads)
        assertEquals("Duett", again.flatMap { it.tracks }.single { it.remoteId == "Sampler/02 Duett.flac" }.title)
    }

    @Test
    fun `a few files that always fail don't stop the scan, a share that delivers nothing at all does`() {
        failing["*"] = 503

        val stubborn = scanBatches()

        assertTrue(stubborn.flatMap { it.tracks }.isEmpty())
        assertFalse(stubborn.all { it.complete })

        repeat(WebDavDataSource.ABORT_AFTER_FAILED) { put("Viel/%02d Stück.mp3".format(it), "id3v24.mp3") }
        try {
            scanBatches()
            fail("expected the scan to be aborted")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("webdav:1"))
        }
    }

    @Test
    fun `more files to read than a sync may stops after listing, before reading or delivering anything`() {
        repeat(LongScan.MAX_READS_ELSEWHERE - 3) { put("Viel/%03d Stück.mp3".format(it), bytes = byteArrayOf(9)) }
        val delivered = mutableListOf<SourceBatch>()

        try {
            runBlocking { withContext(Dispatchers.IO) { source.fullScan { _, _ -> false }.toList(delivered) } }
            fail("expected the scan to be handed over")
        } catch (e: LongScanNeededException) {
            assertEquals(LongScan.MAX_READS_ELSEWHERE + 1, e.files)
            assertEquals("webdav:1", e.sourceId)
        }

        assertTrue(delivered.isEmpty())
        assertTrue("only listings: $requests", requests.all { it.startsWith("PROPFIND") })
    }

    @Test
    fun `in the scan worker the plan and every read are reported, a resumed scan only counts what is left`() {
        val known = scan().associate { it.remoteId to it.lastModified!! }
        put("Sampler/02 Duett.flac", bytes = javaClass.getResourceAsStream("/tags/vorbis.flac")!!.readBytes() + byteArrayOf(0))
        val planned = mutableListOf<Int>()
        val read = AtomicInteger()
        val longScan = LongScan(onPlanned = { planned += it }, onRead = { read.incrementAndGet() })

        runBlocking(longScan) {
            withContext(Dispatchers.IO) { source.fullScan { remoteId, lastModified -> known[remoteId] == lastModified }.toList() }
        }

        assertEquals(listOf(2), planned)
        assertEquals(2, read.get())
    }

    @Test
    fun `a song's own path is no cover and opens nothing`() {
        val bitmap = runBlocking { withContext(Dispatchers.IO) { source.loadArtwork("Sampler/01 Lied.mp3", 300) } }

        assertEquals(null, bitmap)
        assertTrue("no request: $requests", requests.isEmpty())
    }

    @Test
    fun `playback URL with encoded names`() {
        val location = runBlocking { source.resolvePlayback("Testband/Nachtstücke/03 Mondlicht.mp3") } as PlaybackLocation.Remote

        // The share's account goes along; our own client takes it out again before the request leaves (AccountInterceptor).
        assertEquals(share.toString() + "Testband/Nachtst%C3%BCcke/03%20Mondlicht.mp3?earloftSource=webdav%3A1", location.uri.toString())
        assertEquals("webdav:1:Testband/Nachtstücke/03 Mondlicht.mp3", location.cacheKey)
    }

    /** A `Depth: 1` listing of [folder] in the style of copyparty: hrefs encoded, folders with a slash. */
    private fun listing(folder: String): MockResponse {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        val known = files.keys.any { it.startsWith(prefix) }
        if (!known) return MockResponse.Builder().code(404).build()
        val children = files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix).substringBefore('/') }.toSortedSet()
        val xml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><D:multistatus xmlns:D="DAV:">""")
            append(response(folder, isFolder = true, size = null))
            children.forEach { name ->
                val path = prefix + name
                val content = files[path]
                append(response(path, isFolder = content == null, size = content?.size?.toLong()))
            }
            append("</D:multistatus>")
        }
        return MockResponse.Builder().code(207).headers(headersOf("Content-Type", "text/xml; charset=UTF-8")).body(xml).build()
    }

    private fun response(path: String, isFolder: Boolean, size: Long?): String {
        val url = share.newBuilder().apply { if (path.isNotEmpty()) path.split('/').forEach { addPathSegment(it) } }
            .apply { if (isFolder && path.isNotEmpty()) addPathSegment("") }.build()
        val type = if (isFolder) "<D:resourcetype><D:collection/></D:resourcetype>" else "<D:resourcetype/>"
        val length = size?.let { "<D:getcontentlength>$it</D:getcontentlength>" }.orEmpty()
        return "<D:response><D:href>${url.encodedPath}</D:href><D:propstat><D:prop>$type$length" +
            "<D:getlastmodified>$MODIFIED</D:getlastmodified></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
    }

    private companion object {
        const val TICK_MS = 50L
        val MODIFIED: String = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochSecond(1_765_000_000).atOffset(ZoneOffset.UTC))
        private val RANGE = Regex("""bytes=(\d*)-(\d*)""")

        fun ranged(bytes: ByteArray, range: String?): MockResponse {
            val match = range?.let(RANGE::matchEntire) ?: return MockResponse.Builder()
                .code(200)
                .headers(headersOf("Accept-Ranges", "bytes"))
                .body(Buffer().write(bytes))
                .build()
            val (from, to) = match.destructured
            val start = if (from.isEmpty()) bytes.size - to.toInt() else from.toInt()
            val end = if (from.isEmpty() || to.isEmpty()) bytes.size - 1 else minOf(to.toInt(), bytes.size - 1)
            return MockResponse.Builder()
                .code(206)
                .headers(headersOf("Accept-Ranges", "bytes", "Content-Range", "bytes $start-$end/${bytes.size}"))
                .body(Buffer().write(bytes.copyOfRange(start, end + 1)))
                .build()
        }
    }
}
