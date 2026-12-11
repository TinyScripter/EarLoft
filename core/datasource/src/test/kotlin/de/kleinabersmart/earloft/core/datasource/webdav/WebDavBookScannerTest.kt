package de.kleinabersmart.earloft.core.datasource.webdav

import de.kleinabersmart.earloft.core.datasource.LongScan
import de.kleinabersmart.earloft.core.datasource.LongScanNeededException
import de.kleinabersmart.earloft.core.datasource.local.SpokenTags
import de.kleinabersmart.earloft.core.datasource.tags.FileTags
import de.kleinabersmart.earloft.core.datasource.tags.RemoteFileTags
import de.kleinabersmart.earloft.core.datasource.tags.TagRead
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.webdav.DavEntry
import de.kleinabersmart.earloft.core.network.webdav.DavRange
import de.kleinabersmart.earloft.core.network.webdav.WebDavServer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Audiobooks of a WebDAV share (`datasource_webdav_plex.md` 5.3), against a share in memory. */
@RunWith(RobolectricTestRunner::class)
class WebDavBookScannerTest {

    private val share = FakeShare()
    private val scanner = WebDavBookScanner(share)

    @Test
    fun `a book with disc folders and companion files is one unit and one book`() = runBlocking {
        val book = "Anna/Reihe/1 – Erstes {Bernd}"
        share.file("$book/CD 1/01.mp3", tags = tags("Teil 1", album = "Erstes", track = 1, disc = 1))
        share.file("$book/CD 2/01.mp3", tags = tags("Teil 2", album = "Erstes", track = 1, disc = 2))
        share.file("$book/cover.jpg")
        share.file("$book/desc.txt", text = "Eine Beschreibung")
        share.file("$book/reader.txt", text = "Clara Sprecherin\n")

        val (result, units) = scanAll()

        assertTrue(result.complete)
        assertEquals(listOf("$book/"), units.map { it.key })
        val details = units.single().books!!.single().also { assertEquals("$book/", it.key) }.details!!
        assertEquals("Erstes", details.title)
        assertEquals("Anna", details.author)
        assertEquals("Clara Sprecherin", details.narrator)
        assertEquals("Eine Beschreibung", details.description)
        assertEquals(share.url("$book/cover.jpg"), details.coverUri)
        assertEquals(listOf(share.url("$book/CD 1/01.mp3"), share.url("$book/CD 2/01.mp3")), details.tracks.map { it.uri })
        assertEquals(listOf(0L, MINUTE), details.tracks.map { it.startMs })
        assertEquals(2 * MINUTE, details.durationMs)
        assertEquals(listOf("Teil 1", "Teil 2"), details.chapters.map { it.title })
    }

    @Test
    fun `folders named like the made-up root keep their names`() = runBlocking {
        share.file("Audiobooks/Anna/Buch/01.mp3", tags = tags("Eins", album = "Buch"))
        share.file("Audiobooks-Kids/Otto/Kinderbuch/01.mp3", tags = tags("Eins", album = "Kinderbuch"))
        share.file("Audiobooks 2020.m4b", tags = tags("Ein Jahr", durationMs = 30_000))

        val (result, units) = scanAll()

        assertTrue(result.complete)
        assertEquals(
            listOf("Audiobooks 2020.m4b", "Audiobooks-Kids/Otto/Kinderbuch/", "Audiobooks/Anna/Buch/"),
            units.map { it.key }.sorted(),
        )
        val kids = units.single { it.key.startsWith("Audiobooks-Kids") }.books!!.single().details!!
        assertEquals(listOf(share.url("Audiobooks-Kids/Otto/Kinderbuch/01.mp3")), kids.tracks.map { it.uri })
    }

    @Test
    fun `metadata opf comes before tags, narrator file and folder names`() = runBlocking {
        share.file("Otto/Ordnername/01.mp3", tags = tags("Eins", album = "Tag-Album", composer = "Komponist"))
        share.file("Otto/Ordnername/02.mp3", tags = tags("Zwei", album = "Tag-Album", composer = "Komponist"))
        share.file("Otto/Ordnername/reader.txt", text = "Leser")
        share.file("Otto/Ordnername/metadata.opf", text = opf(title = "OPF-Titel", author = "Otto Opf", narrator = "Nina Nrt"))

        val details = scanAll().second.single().books!!.single().details!!

        assertEquals("OPF-Titel", details.title)
        assertEquals("Otto Opf", details.author)
        assertEquals("Nina Nrt", details.narrator)
    }

    @Test
    fun `narrator falls back to the composer tag`() = runBlocking {
        share.file("Nur Tags.mp3", tags = tags("Nur Tags", composer = "Sprecher aus Tag"))

        val details = scanAll().second.single().books!!.single().details!!

        assertEquals("Sprecher aus Tag", details.narrator)
    }

    @Test
    fun `an m4b in the share's folder is a book with its chapters read by range`() = runBlocking {
        val m4b = m4bWithChapters(0L to "Anfang", 10_000L to "Mitte", 20_000L to "Ende")
        share.file("Kapitelbuch.m4b", tags = tags("Kapitelbuch", durationMs = 30_000), bytes = m4b)

        val (_, units) = scanAll()

        assertEquals("Kapitelbuch.m4b", units.single().key)
        val details = units.single().books!!.single().details!!
        assertEquals("audio/mp4", details.tracks.single().mimeType)
        assertEquals(listOf("Anfang", "Mitte", "Ende"), details.chapters.map { it.title })
        assertEquals(listOf(0L, 10_000L, 20_000L), details.chapters.map { it.startMs })
        assertTrue(share.ranges.isNotEmpty())
    }

    @Test
    fun `a server without ranges sends the chapters at the end of an m4b with one more request, not one per block`() = runBlocking {
        // moov behind the audio data and larger than a block: by 64 KB blocks a second download of the file just for its rest.
        val m4b = box("ftyp", "M4B ".toByteArray() + u32(0)) + box("mdat", ByteArray(300_000)) +
            moovWithChapters(0L to "Anfang", 10_000L to "Ende", padding = 200_000)
        share.file("Kapitelbuch.m4b", tags = tags("Kapitelbuch", durationMs = 30_000), bytes = m4b)
        share.ignoreRanges = true

        val (_, units) = scanAll()

        assertEquals(listOf("Anfang", "Ende"), units.single().books!!.single().details!!.chapters.map { it.title })
        assertEquals(share.ranges.toString(), 2, share.ranges.size)
    }

    @Test
    fun `a server without ranges gives up on chapters that would cost the file again and again`() = runBlocking {
        // Every atom header lies farther than a large block from the one before it: each costs the file up to there again.
        val far = (1..5).fold(box("ftyp", "M4B ".toByteArray() + u32(0))) { acc, _ -> acc + box("free", ByteArray(4_500_000)) }
        val m4b = far + moovWithChapters(0L to "Anfang", 10_000L to "Ende")
        share.file("Kapitelbuch.m4b", tags = tags("Kapitelbuch", durationMs = 30_000), bytes = m4b)
        share.ignoreRanges = true

        val (result, units) = scanAll()

        assertTrue(result.complete)
        assertTrue(units.single().books!!.single().details!!.chapters.isEmpty())
        assertEquals(share.ranges.toString(), 4, share.ranges.size)

        // The same file from a server with ranges has its chapters.
        share.ignoreRanges = false
        share.ranges.clear()
        share.file("Kapitelbuch.m4b", tags = tags("Kapitelbuch", durationMs = 30_000), bytes = m4b, etag = "e2")
        val (_, again) = scanAll()
        assertEquals(listOf("Anfang", "Ende"), again.single().books!!.single().details!!.chapters.map { it.title })
    }

    @Test
    fun `a refused chapter range leaves the book without chapters`() = runBlocking {
        share.file("Kapitelbuch.m4b", tags = tags("Kapitelbuch", durationMs = 30_000), bytes = ByteArray(100))
        share.refuseRanges = 416

        val (result, units) = scanAll()

        assertTrue(result.complete)
        assertTrue(units.single().books!!.single().details!!.chapters.isEmpty())
    }

    @Test
    fun `a failing chapter range leaves the unit for the next scan`() = runBlocking {
        share.file("Kapitelbuch.m4b", tags = tags("Kapitelbuch", durationMs = 30_000), bytes = ByteArray(100))
        share.refuseRanges = 503

        val (result, units) = scanAll()

        assertFalse(result.complete)
        assertTrue(units.isEmpty())
    }

    @Test
    fun `unchanged units are not read and a changed file reads its unit again`() = runBlocking {
        share.file("A/Eins/01.mp3", tags = tags("Eins", album = "Eins"))
        share.file("A/Zwei/01.mp3", tags = tags("Zwei", album = "Zwei"))
        val known = scanAll().second.associate { it.key to it.fingerprint }
        share.reads.clear()

        val (_, again) = scanAll { key, fingerprint -> known[key] == fingerprint }
        assertTrue(share.reads.isEmpty())
        assertTrue(again.all { it.books == null })

        share.file("A/Zwei/01.mp3", tags = tags("Zwei", album = "Zwei"), etag = "changed")
        val (_, changed) = scanAll { key, fingerprint -> known[key] == fingerprint }
        assertEquals(listOf("A/Zwei/01.mp3"), share.reads)
        assertEquals(setOf("A/Zwei/"), changed.filter { it.books != null }.map { it.key }.toSet())
        assertNull(changed.single { it.key == "A/Eins/" }.books)
    }

    @Test
    fun `a new companion file reads the unit again`() = runBlocking {
        share.file("A/Eins/01.mp3", tags = tags("Eins", album = "Eins"))
        val known = scanAll().second.associate { it.key to it.fingerprint }

        share.file("A/Eins/desc.txt", text = "Neu")
        val (_, changed) = scanAll { key, fingerprint -> known[key] == fingerprint }

        assertEquals("Neu", changed.single().books!!.single().details!!.description)
    }

    @Test
    fun `an unreachable file leaves its unit out, an unreadable one only itself`() = runBlocking {
        share.file("A/Weg/01.mp3", read = TagRead.Failed)
        share.file("A/Halb/01.mp3", tags = tags("Eins", album = "Halb"))
        share.file("A/Halb/02.mp3", read = TagRead.Unreadable)

        val (result, units) = scanAll()

        assertFalse(result.complete)
        assertEquals(listOf("A/Halb/"), units.map { it.key })
        assertEquals(1, units.single().books!!.single().details!!.tracks.size)
        assertFalse("a file that can't be played is no file given up on", units.single().givenUp)
    }

    @Test
    fun `a file given up on no longer holds its unit back`() = runBlocking {
        share.file("Otto/Buch/01.mp3", tags = tags("Eins", album = "Buch"))
        share.file("Otto/Buch/02.mp3", read = TagRead.Failed)

        assertFalse(scanAll().first.complete)

        share.givenUp += "Otto/Buch/02.mp3"
        val (result, units) = scanAll()
        assertTrue(result.complete)
        assertEquals(listOf(share.url("Otto/Buch/01.mp3")), units.single().books!!.single().details!!.tracks.map { it.uri })
        assertTrue("the caller learns that the unit lacks a file", units.single().givenUp)
    }

    @Test
    fun `a share whose files all fail aborts the scan`() = runBlocking {
        repeat(8) { share.file("Buch $it.mp3", read = TagRead.Failed) }

        try {
            scanAll()
            fail("expected IOException")
        } catch (_: IOException) {
        }
    }

    @Test
    fun `many files to read go to the scan worker`() = runBlocking {
        repeat(LongScan.MAX_READS_ELSEWHERE + 1) { share.file("Buch $it.mp3", tags = tags("Buch $it")) }

        try {
            scanAll()
            fail("expected LongScanNeededException")
        } catch (e: LongScanNeededException) {
            assertEquals(LongScan.MAX_READS_ELSEWHERE + 1, e.files)
        }
        assertTrue(share.reads.isEmpty())

        var planned = 0
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val (result, units) = withContext(LongScan(onPlanned = { planned = it }, onRead = { reads.incrementAndGet() })) { scanAll() }
        assertTrue(result.complete)
        assertEquals(LongScan.MAX_READS_ELSEWHERE + 1, planned)
        assertEquals(LongScan.MAX_READS_ELSEWHERE + 1, reads.get())
        assertEquals(LongScan.MAX_READS_ELSEWHERE + 1, units.size)
    }

    @Test
    fun `stored disc books map to the unit of their book folder`() {
        assertEquals("A/T/", WebDavBookScanner.unitOf("A/T/CD 1/"))
        assertEquals("A/T/", WebDavBookScanner.unitOf("A/T/"))
        assertEquals("A/Disc/", WebDavBookScanner.unitOf("A/Disc/"))
        assertEquals("x.m4b", WebDavBookScanner.unitOf("x.m4b"))
    }

    private suspend fun scanAll(
        isUnchanged: suspend (String, Long) -> Boolean = { _, _ -> false },
    ): Pair<DavBookScanResult, List<DavBookUnit>> {
        val units = CopyOnWriteArrayList<DavBookUnit>()
        val result = scanner.scan(isUnchanged) { units += it }
        return result to units.sortedBy { it.key }
    }

    private fun tags(
        title: String,
        album: String? = null,
        track: Int? = null,
        disc: Int? = null,
        composer: String? = null,
        durationMs: Long = MINUTE,
    ) = TagRead.Read(
        RemoteFileTags(FileTags(title = title, album = album, trackNumber = track, discNumber = disc, composer = composer), durationMs, SpokenTags()),
    )

    private fun opf(title: String, author: String, narrator: String) =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
          <metadata>
            <dc:title>$title</dc:title>
            <dc:creator opf:role="aut">$author</dc:creator>
            <dc:creator opf:role="nrt">$narrator</dc:creator>
          </metadata>
        </package>
        """.trimIndent()

    /** A share in memory: folders follow from the files' paths. */
    private class FakeShare : DavBookShare {
        override val server = WebDavServer("dav:test", "https://dav.example/books/".toHttpUrl(), "user", "secret")
        private val files = ConcurrentHashMap<String, DavEntry>()
        private val reads_ = ConcurrentHashMap<String, TagRead>()
        private val contents = ConcurrentHashMap<String, ByteArray>()
        val reads = CopyOnWriteArrayList<String>()
        val ranges = CopyOnWriteArrayList<String>()
        var refuseRanges: Int? = null
        var ignoreRanges = false

        fun file(
            path: String,
            tags: TagRead.Read? = null,
            read: TagRead? = tags,
            text: String? = null,
            bytes: ByteArray? = text?.toByteArray(),
            etag: String = "e1",
        ) {
            files[path] = DavEntry(path, isFolder = false, size = bytes?.size?.toLong() ?: 1000, lastModified = 1_700_000_000_000, etag = "$path-$etag")
            read?.let { reads_[path] = it }
            bytes?.let { contents[path] = it }
        }

        override suspend fun list(path: String): List<DavEntry> {
            val prefix = if (path.isEmpty()) "" else "$path/"
            val below = files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
            val folders = below.filter { '/' in it }.map { it.substringBefore('/') }.distinct()
                .map { DavEntry(prefix + it, isFolder = true) }
            return folders + below.filter { '/' !in it }.map { files.getValue(prefix + it) }
        }

        override suspend fun read(path: String): TagRead {
            reads += path
            return reads_[path] ?: TagRead.Unreadable
        }

        /** Paths the scan has given up on ([RemoteTagReader.settle]). */
        val givenUp = ConcurrentHashMap.newKeySet<String>()

        override suspend fun settle(results: Map<String, TagRead>, reachable: Boolean) =
            results.mapValues { (path, read) -> if (read == TagRead.Failed && reachable && path in givenUp) TagRead.Unreadable else read }

        override suspend fun text(path: String): ByteArray? = contents[path]

        override fun range(path: String, position: Long, length: Int): DavRange {
            ranges += "$path@$position+$length"
            refuseRanges?.let { throw HttpStatusException(it) }
            val data = contents[path] ?: throw HttpStatusException(404)
            val from = position.toInt().coerceAtMost(data.size)
            return DavRange(data.copyOfRange(from, (from + length).coerceAtMost(data.size)), ranged = !ignoreRanges)
        }

        override fun url(path: String): String = server.fileUrl(path).toString()
    }

    private companion object {
        const val MINUTE = 60_000L

        fun m4bWithChapters(vararg chapters: Pair<Long, String>): ByteArray =
            box("ftyp", "M4B ".toByteArray() + u32(0)) + moovWithChapters(*chapters) + box("mdat", ByteArray(4096))

        /** A `moov` with only the chapter list, after a `free` atom of [padding] bytes if any. */
        fun moovWithChapters(vararg chapters: Pair<Long, String>, padding: Int = 0): ByteArray {
            val entries = chapters.fold(ByteArray(0)) { acc, (startMs, title) ->
                val utf8 = title.toByteArray()
                acc + ByteBuffer.allocate(8).putLong(startMs * 10_000).array() + byteArrayOf(utf8.size.toByte()) + utf8
            }
            val chpl = box("chpl", byteArrayOf(1, 0, 0, 0) + u32(0) + byteArrayOf(chapters.size.toByte()) + entries)
            val free = if (padding > 0) box("free", ByteArray(padding)) else ByteArray(0)
            return box("moov", free + box("udta", chpl))
        }

        fun u32(value: Long) = ByteBuffer.allocate(4).putInt(value.toInt()).array()

        fun box(type: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
            write(u32(8L + payload.size))
            write(type.toByteArray(Charsets.ISO_8859_1))
            write(payload)
        }.toByteArray()
    }
}
