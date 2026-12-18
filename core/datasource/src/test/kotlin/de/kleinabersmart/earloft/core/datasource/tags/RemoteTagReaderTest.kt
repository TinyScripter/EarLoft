package de.kleinabersmart.earloft.core.datasource.tags

import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.model.ReplayGain
import kotlinx.coroutines.Dispatchers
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Reads the samples in `resources/tags` (made by `make_tag_samples.sh`) over HTTP with range requests, as from a WebDAV share
 * (`datasource_webdav_plex.md` 2.4): one file per format, among them an M4A whose `moov` atom sits at the end.
 */
@RunWith(RobolectricTestRunner::class)
class RemoteTagReaderTest {

    private val server = MockWebServer()
    private val ranges = CopyOnWriteArrayList<String?>()
    private val cacheControls = CopyOnWriteArrayList<String?>()

    /** File name → status the server answers with instead of the file. */
    private val statuses = ConcurrentHashMap<String, Int>()

    /** File name → content made by the test, offered next to the samples. */
    private val generated = ConcurrentHashMap<String, ByteArray>()
    private lateinit var reader: RemoteTagReader

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.url.pathSegments.last()
                statuses[name]?.let { return MockResponse.Builder().code(it).build() }
                val bytes = generated[name] ?: sample(name) ?: return MockResponse.Builder().code(404).build()
                val range = request.headers["Range"]
                ranges += range
                cacheControls += request.headers["Cache-Control"]
                return ranged(bytes, range)
            }
        }
        server.start()
        ticker.start()
        reader = RemoteTagReader(ApplicationProvider.getApplicationContext(), OkHttpClient())
    }

    /**
     * Media3 looks for load errors with delayed messages, which Robolectric's clock never reaches on its own: without the ticker
     * every error would look like the timeout.
     */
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
        server.close()
    }

    private fun read(name: String) = runBlocking { withContext(Dispatchers.IO) { reader.read(server.url("/music/$name")) } }

    @Test
    fun `mp3 with id3 v2_3, picture and replay gain`() {
        val result = read("id3v23.mp3")!!
        // Never from or into the HTTP cache: a retagged file would come back with its old tags (and lyrics) for minutes.
        assertTrue(cacheControls.all { it != null && "no-cache" in it && "no-store" in it })
        val tags = result.tags

        assertEquals("Mondlicht", tags.title)
        assertEquals(listOf("Testband"), tags.artists)
        assertEquals("Nachtstücke", tags.album)
        assertEquals(listOf("Testband"), tags.albumArtists)
        assertEquals(3, tags.trackNumber)
        assertEquals(2, tags.discNumber)
        assertEquals(2016, tags.year)
        assertEquals(listOf("Rock"), tags.genres)
        assertEquals(ReplayGain(trackGainDb = -6.5f), tags.replayGain)
        assertEquals("11111111-2222-3333-4444-555555555555", tags.recordingMbid)
        assertTrue(tags.hasPicture)
        assertDuration(result)
    }

    @Test
    fun `mp3 with id3 v2_4 as part of a compilation`() {
        val result = read("id3v24.mp3")!!

        assertEquals("Lied 1", result.tags.title)
        assertEquals(listOf("Testband Alpha"), result.tags.artists)
        assertTrue(result.tags.albumArtists.isEmpty())
        assertEquals(2025, result.tags.year)
        assertTrue(result.tags.isCompilation)
        assertFalse(result.tags.hasPicture)
        assertDuration(result)
    }

    @Test
    fun `flac with vorbis comments`() {
        val result = read("vorbis.flac")!!
        val tags = result.tags

        assertEquals("Duett", tags.title)
        assertEquals(listOf("Anna"), tags.artists)
        assertEquals(listOf("Anna & Bernd"), tags.albumArtists)
        assertEquals(7, tags.trackNumber)
        assertEquals(2001, tags.year)
        assertEquals(listOf("Jazz"), tags.genres)
        assertFalse(tags.isCompilation)
        assertEquals("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", tags.releaseMbid)
        assertEquals(ReplayGain(albumGainDb = 1.5f), tags.replayGain)
        assertTrue(tags.hasPicture)
        assertDuration(result)
    }

    @Test
    fun `ogg opus`() {
        val result = read("opus.opus")!!

        assertEquals("Opus Eins", result.tags.title)
        assertEquals(listOf("Testband Opus"), result.tags.artists)
        assertEquals("Ogg", result.tags.album)
        assertEquals(1, result.tags.trackNumber)
        assertEquals(1999, result.tags.year)
        assertDuration(result)
    }

    @Test
    fun `m4a with the moov atom at the end is read with a range request near the end`() {
        // Media3 reads through a gap of less than 256 KiB instead of asking anew, and the sample's audio is only 8 KB: whether a
        // range request came then depended on timing (seeking back to the audio after the tags were read, CI of v1.1.0-rc.2). A
        // padding atom in front of moov makes it jump; the audio stays where it was, so its offsets in moov stay valid.
        val sample = sample("moov_at_end.m4a")!!
        val moovAt = atomOffset(sample, "moov")
        val padding = ByteBuffer.allocate(PADDING_BYTES).putInt(PADDING_BYTES).put("free".toByteArray()).array()
        generated["moov_far_at_end.m4a"] = sample.copyOfRange(0, moovAt) + padding + sample.copyOfRange(moovAt, sample.size)

        val result = read("moov_far_at_end.m4a")!!
        val tags = result.tags

        assertEquals("Moov hinten", tags.title)
        assertEquals(listOf("Testband M4A"), tags.artists)
        assertEquals("M4A Test", tags.album)
        assertEquals(listOf("Testband M4A"), tags.albumArtists)
        assertEquals(2, tags.trackNumber)
        assertEquals(1, tags.discNumber)
        assertEquals(2020, tags.year)
        assertEquals(listOf("Electronic"), tags.genres)
        assertTrue(tags.isCompilation)
        assertDuration(result)
        val starts = ranges.mapNotNull { range -> range?.let(RANGE::matchEntire)?.groupValues?.get(1)?.toIntOrNull() }
        assertTrue("jumps over the padding to moov: $ranges", (moovAt + PADDING_BYTES) in starts)
    }

    @Test
    fun `embedded picture`() {
        val picture = runBlocking { withContext(Dispatchers.IO) { reader.readPicture(server.url("/music/vorbis.flac")) } }

        assertNotNull(picture)
        // JPEG start of image.
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), picture!!.copyOfRange(0, 2))
    }

    @Test
    fun `missing, refused and broken files give null`() {
        assertNull(read("missing.mp3"))
        assertNull(runBlocking { withContext(Dispatchers.IO) { reader.read(server.url("/music/../tags/make_tag_samples.sh")) } })
    }

    @Test
    fun `a file failing in three scans an hour apart while the share answers is given up on, a read forgets it`() = runBlocking {
        val url = server.url("/music/stuck.m4a")
        val other = server.url("/music/other.m4a")
        val failed = mapOf("stuck" to TagRead.Failed)
        val hour = 60 * 60 * 1000L
        fun settle(at: Long, reachable: Boolean = true, results: Map<String, TagRead> = failed) =
            runBlocking { reader.settle(results, reachable, nowMs = at) { if (it == "stuck") url else other } }

        assertEquals(TagRead.Failed, settle(hour).getValue("stuck"))
        // Scans in quick succession and scans of a share that is off don't count.
        assertEquals(TagRead.Failed, settle(hour + 1_000).getValue("stuck"))
        assertEquals(TagRead.Failed, settle(5 * hour, reachable = false).getValue("stuck"))
        assertEquals(TagRead.Failed, settle(2 * hour).getValue("stuck"))
        assertEquals(TagRead.Unreadable, settle(3 * hour).getValue("stuck"))

        // Once it comes through, it starts over.
        settle(4 * hour, results = mapOf("stuck" to TagRead.Unreadable))
        assertEquals(TagRead.Failed, settle(5 * hour).getValue("stuck"))
    }

    @Test
    fun `for a scan, a file that is gone, refused or no audio is unreadable`() {
        statuses["refused.mp3"] = 403
        statuses["deleted.mp3"] = 410

        assertEquals(TagRead.Unreadable, readForScan(server.url("/music/missing.mp3")))
        assertEquals(TagRead.Unreadable, readForScan(server.url("/music/refused.mp3")))
        assertEquals(TagRead.Unreadable, readForScan(server.url("/music/deleted.mp3")))
        assertEquals(TagRead.Unreadable, readForScan(server.url("/music/../tags/make_tag_samples.sh")))
        assertTrue(readForScan(server.url("/music/opus.opus")) is TagRead.Read)
    }

    @Test
    fun `for a scan, a server error, refused credentials or no connection failed on the way`() {
        statuses["busy.mp3"] = 503
        statuses["signed_out.mp3"] = 401
        val gone = MockWebServer().apply { start() }
        val unreachable = gone.url("/music/opus.opus")
        gone.close()

        assertEquals(TagRead.Failed, readForScan(server.url("/music/busy.mp3")))
        assertEquals(TagRead.Failed, readForScan(server.url("/music/signed_out.mp3")))
        assertEquals(TagRead.Failed, readForScan(unreachable))
    }

    private fun readForScan(url: HttpUrl) = runBlocking { withContext(Dispatchers.IO) { reader.readForScan(url) } }

    private fun assertDuration(result: RemoteFileTags) {
        val duration = result.durationMs
        assertNotNull(duration)
        assertTrue("about 2 s: $duration", duration!! in 1_900L..2_200L)
    }

    private fun sample(name: String): ByteArray? = javaClass.getResourceAsStream("/tags/$name")?.use { it.readBytes() }

    /** Offset of the top-level atom [type] in an MP4 file. */
    private fun atomOffset(file: ByteArray, type: String): Int {
        var offset = 0
        while (offset + 8 <= file.size) {
            val size = ByteBuffer.wrap(file, offset, 8).int
            if (String(file, offset + 4, 4, Charsets.US_ASCII) == type) return offset
            if (size < 8) break
            offset += size
        }
        error("No $type atom")
    }

    private companion object {
        const val TICK_MS = 50L

        /** Well over the 256 KiB from which Media3's MP4 extractor jumps instead of reading through. */
        const val PADDING_BYTES = 512 * 1024
        private val RANGE = Regex("""bytes=(\d*)-(\d*)""")

        /** Answers `Range` like a WebDAV server (206 with `Content-Range`), the whole file without it. */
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
