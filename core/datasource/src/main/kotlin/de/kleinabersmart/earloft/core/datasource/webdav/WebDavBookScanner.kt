package de.kleinabersmart.earloft.core.datasource.webdav

import android.os.SystemClock
import android.util.Log
import de.kleinabersmart.earloft.core.datasource.LongScan
import de.kleinabersmart.earloft.core.datasource.LongScanNeededException
import de.kleinabersmart.earloft.core.datasource.local.AudioFileRow
import de.kleinabersmart.earloft.core.datasource.local.BookDetailsRanking
import de.kleinabersmart.earloft.core.datasource.local.BookSidecars
import de.kleinabersmart.earloft.core.datasource.local.LocalBook
import de.kleinabersmart.earloft.core.datasource.local.LocalBookChapter
import de.kleinabersmart.earloft.core.datasource.local.LocalBookFiles
import de.kleinabersmart.earloft.core.datasource.local.LocalBookLayout
import de.kleinabersmart.earloft.core.datasource.local.LocalBookTrack
import de.kleinabersmart.earloft.core.datasource.local.Mp4ChapterMark
import de.kleinabersmart.earloft.core.datasource.local.Mp4Chapters
import de.kleinabersmart.earloft.core.datasource.local.RandomAccessSource
import de.kleinabersmart.earloft.core.datasource.local.SideFile
import de.kleinabersmart.earloft.core.datasource.local.isMp4
import de.kleinabersmart.earloft.core.datasource.tags.RemoteFileTags
import de.kleinabersmart.earloft.core.datasource.tags.RemoteTagReader
import de.kleinabersmart.earloft.core.datasource.tags.TagRead
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.webdav.DavEntry
import de.kleinabersmart.earloft.core.network.webdav.DavRange
import de.kleinabersmart.earloft.core.network.webdav.WebDavClient
import de.kleinabersmart.earloft.core.network.webdav.WebDavServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Books of a share that are read together ([WebDavBookScanner.unitOf]): a book folder with its disc folders, or a file in the share's
 * folder itself. [books] is `null` if the caller knew the unit with this [fingerprint] already, and then nothing was read; empty if
 * none of its files could be played. [givenUp]: a file whose way kept failing was left out ([RemoteTagReader.settle]), not because
 * it can't be played; [books] lack it, so the caller keeps what it knows of the unit and reads it again next time.
 */
data class DavBookUnit(val key: String, val fingerprint: Long, val books: List<LocalBook>?, val givenUp: Boolean = false)

/** How a scan went: [complete] `false` if units were left out because a file couldn't be reached ([TagRead.Failed]). */
data class DavBookScanResult(val complete: Boolean, val units: Int)

/** What the scanner needs from a share; tests fake it. */
internal interface DavBookShare {
    val server: WebDavServer

    suspend fun list(path: String): List<DavEntry>

    suspend fun read(path: String): TagRead

    /** [RemoteTagReader.settle] for the reads of one unit. */
    suspend fun settle(results: Map<String, TagRead>, reachable: Boolean): Map<String, TagRead>

    /** A small file (`desc.txt` …), `null` if it is gone, refused or too large; `IOException` if the way failed. */
    suspend fun text(path: String): ByteArray?

    /** Blocking, for [Mp4Chapters]; `IOException` on any error. */
    fun range(path: String, position: Long, length: Int): DavRange

    fun url(path: String): String
}

/**
 * Reads the audiobooks of a WebDAV share (`datasource_webdav_plex.md` 5.3): laid out like the "Audiobooks" folder on the device
 * (`Autor/Serie/1 – Titel {Sprecher}/…`, disc folders, `metadata.opf`, `desc.txt`, `reader.txt`, cover), the same rules
 * ([LocalBookLayout], [BookDetailsRanking]). The listing (one `PROPFIND` per folder) tells which units changed; only their files are
 * read, a few at a time: the tags of every file (length, order, chapters), the texts next to them, and the chapters of an m4b from its
 * atoms with range requests.
 *
 * More than [LongScan.MAX_READS_ELSEWHERE] files to read outside the scan worker stop the scan before the first one
 * ([LongScanNeededException]). A unit with a file whose way failed is left out (the scan is then incomplete, nothing is removed, and
 * the next one reads it again); a scan in which not one of at least [ABORT_AFTER_FAILED] reads got through is aborted.
 */
class WebDavBookScanner internal constructor(private val share: DavBookShare) {

    private val serverId: String get() = share.server.sourceId

    /**
     * Lists the share and hands every unit to [onUnit] (one at a time), the unchanged ones ([isUnchanged]) without reading them. The
     * books of a unit come in [DavBookUnit.books] with [LocalBook.key] relative to the share's folder.
     */
    suspend fun scan(
        isUnchanged: suspend (unitKey: String, fingerprint: Long) -> Boolean,
        onUnit: suspend (DavBookUnit) -> Unit,
    ): DavBookScanResult = coroutineScope {
        val started = SystemClock.elapsedRealtime()
        val folders = WebDavTree.crawl(share::list, share.server).associateBy { it.path }
        val units = units(folders)
        val plans = units.map { unit -> unit to isUnchanged(unit.key, unit.fingerprint) }
        val toRead = plans.filter { !it.second }.sumOf { it.first.audio.size }
        val longScan = currentCoroutineContext()[LongScan]
        if (longScan == null && toRead > LongScan.MAX_READS_ELSEWHERE) throw LongScanNeededException(serverId, toRead)
        longScan?.onPlanned(toRead)
        val stats = Stats()
        val reads = Semaphore(PARALLEL_READS)
        val store = Mutex()
        val failedUnits = AtomicInteger()
        plans.filter { it.second }.forEach { (unit, _) -> onUnit(DavBookUnit(unit.key, unit.fingerprint, books = null)) }
        // A few units at a time, so that single-file books (one read each) don't wait for each other; [reads] bounds the files.
        val unitGate = Semaphore(PARALLEL_READS)
        plans.filter { !it.second }.map { (unit, _) ->
            async {
                unitGate.withPermit {
                    val read = read(unit, folders, reads, stats, longScan)
                    if (read == null) failedUnits.incrementAndGet()
                    else store.withLock { onUnit(DavBookUnit(unit.key, unit.fingerprint, read.books, read.givenUp)) }
                }
            }
        }.awaitAll()
        Log.i(
            TAG,
            "Book scan of $serverId: ${folders.size} folders, ${units.size} units, ${stats.read} files read " +
                "(${stats.unreadable} unreadable, ${stats.failed} failed, ${failedUnits.get()} units left for the next sync), " +
                "${SystemClock.elapsedRealtime() - started} ms",
        )
        DavBookScanResult(complete = failedUnits.get() == 0, units = units.size)
    }

    /** A unit before reading: its audio files and its fingerprint (over them and the companion files of its folders). */
    private class ScanUnit(val key: String, val audio: List<DavEntry>, val fingerprint: Long)

    /** The units as [LocalBookLayout] groups the files without tags (disc folders always with the book above them). */
    private fun units(folders: Map<String, DavFolder>): List<ScanUnit> {
        val audio = folders.values.flatMap { folder -> folder.entries.filter(WebDavTrackMapper::isBookAudio) }.associateBy { it.path }
        val rows = audio.values.map { row(it, read = null) }
        return LocalBookLayout.group(rows).map { group ->
            val entries = group.files.map { audio.getValue(davPath(it.path)) }
            val bookFolders = (group.files.map { davPath(it.path).substringBeforeLast('/', "") } +
                listOfNotNull(group.folderPath?.let(::davPath))).distinct().sorted()
            val sidecars = bookFolders.flatMap { folders[it]?.entries.orEmpty() }.filter { !it.isFolder && isSidecar(it.name) }
            ScanUnit(remoteKey(group.key), entries, fingerprint(entries, sidecars))
        }
    }

    /** The books read from a unit; [givenUp] as in [DavBookUnit]. */
    private class UnitRead(val books: List<LocalBook>, val givenUp: Boolean)

    /** `null` if a file couldn't be reached, or the companion files and chapters couldn't be read: the unit waits for the next scan. */
    private suspend fun read(
        unit: ScanUnit,
        folders: Map<String, DavFolder>,
        reads: Semaphore,
        stats: Stats,
        longScan: LongScan?,
    ): UnitRead? = coroutineScope {
        val raw = unit.audio.map { entry ->
            async {
                entry to reads.withPermit { share.read(entry.path) }.also { read ->
                    stats.read.incrementAndGet()
                    when (read) {
                        TagRead.Unreadable -> stats.unreadable.incrementAndGet()
                        TagRead.Failed -> stats.failed.incrementAndGet()
                        is TagRead.Read -> stats.succeeded.incrementAndGet()
                    }
                    longScan?.onRead()
                }
            }
        }.awaitAll()
        if (stats.succeeded.get() == 0 && stats.failed.get() >= ABORT_AFTER_FAILED) {
            throw IOException("No file of $serverId readable (${stats.failed.get()} tried), scan aborted")
        }
        // A file that keeps failing while the share answers is read as unreadable after a while ([RemoteTagReader.settle]).
        val settled = share.settle(raw.associate { (entry, read) -> entry.path to read }, stats.succeeded.get() + stats.unreadable.get() > 0)
        val results = raw.map { (entry, _) -> entry to settled.getValue(entry.path) }
        if (results.any { it.second == TagRead.Failed }) return@coroutineScope null
        val givenUp = raw.any { (_, read) -> read == TagRead.Failed }
        // A file no extractor understands can't be played either: it is no part of the book.
        val tagged = results.mapNotNull { (entry, read) -> (read as? TagRead.Read)?.let { entry to it.result } }
        val tags = tagged.associate { (entry, read) -> entry.path to read }
        try {
            UnitRead(LocalBookLayout.group(tagged.map { (entry, read) -> row(entry, read) }).map { book -> readBook(book, tags, folders) }, givenUp)
        } catch (e: IOException) {
            Log.w(TAG, "Companion files or chapters of a book of $serverId not readable: ${e.javaClass.simpleName} ${e.message}")
            null
        }
    }

    private suspend fun readBook(book: LocalBookFiles, tags: Map<String, RemoteFileTags>, folders: Map<String, DavFolder>): LocalBook {
        val first = tags.getValue(davPath(book.files.first().path))
        val multiFile = book.files.size > 1
        var start = 0L
        val tracks = mutableListOf<LocalBookTrack>()
        val chapters = mutableListOf<LocalBookChapter>()
        for (file in book.files) {
            val path = davPath(file.path)
            tracks += LocalBookTrack(share.url(path), start, file.durationMs, file.mimeType)
            val marks = if (isMp4(file.mimeType, file.fileName)) marks(path, file.sizeBytes) else emptyList()
            chapters += BookDetailsRanking.chaptersOf(file, marks, start, multiFile, first.spoken.chapters)
            start += file.durationMs
        }
        val sidecars = book.folderPath?.let { folderPath ->
            val picked = BookSidecars.pick(sideFiles(folders[davPath(folderPath)]))
            // With disc folders the cover may lie next to the first disc's files instead of above them.
            val discFolder = davPath(book.files.first().path).substringBeforeLast('/', "")
            if (picked.cover == null && discFolder != davPath(folderPath)) {
                picked.copy(cover = BookSidecars.pick(sideFiles(folders[discFolder])).cover)
            } else {
                picked
            }
        } ?: BookSidecars()
        val details = BookDetailsRanking.details(
            book = book,
            tracks = tracks,
            chapters = chapters,
            tags = first.spoken,
            composer = first.tags.composer,
            opf = sidecars.opf?.let { text(it) },
            description = sidecars.description?.let { text(it) },
            reader = sidecars.reader?.let { text(it) },
            coverUri = sidecars.cover?.uri,
        )
        val added = book.files.minOf { it.dateAddedSec } * MS_PER_SECOND
        return LocalBook(remoteKey(book.key), fingerprint = 0, addedAtMs = added, details = details)
    }

    /** The companion files of a folder; their [SideFile.uri] is the file's address, [SideFile.name] its path in the share. */
    private fun sideFiles(folder: DavFolder?): List<SideFile> = folder?.entries.orEmpty()
        .filter { !it.isFolder && isSidecar(it.name) }
        .map { entry -> SideFile(entry.name, share.url(entry.path), entry.size ?: 0, entry.lastModified ?: 0).also { sidecarPaths[it.uri] = entry.path } }

    /** The path in the share of each companion file's address ([sideFiles]). */
    private val sidecarPaths = ConcurrentHashMap<String, String>()

    private suspend fun text(file: SideFile): String? {
        val path = sidecarPaths[file.uri] ?: return null
        return share.text(path)?.let(BookDetailsRanking::decodeText)
    }

    /** Embedded MP4 chapters; a file the server refuses has none, a way that fails is an `IOException`. */
    private suspend fun marks(path: String, size: Long): List<Mp4ChapterMark> {
        if (size <= 0) return emptyList()
        return withContext(Dispatchers.IO) {
            try {
                Mp4Chapters.read(RangeSource(path, size))
            } catch (e: HttpStatusException) {
                if (e.status in REFUSED) emptyList() else throw e
            }
        }
    }

    /**
     * Range requests of at least [BLOCK_BYTES], the last block kept: the atoms are read in many small steps. A server that ignores
     * ranges sends the file from its start each time, so every further block costs the file up to there again: from then on the
     * blocks are [UNRANGED_BLOCK_BYTES] (the whole `moov` in one), and after [MAX_UNRANGED_READS] such reads the file stays without
     * chapters ([TooManyFullReads]) instead of being downloaded once per chapter of a text track.
     */
    private inner class RangeSource(private val path: String, override val length: Long) : RandomAccessSource {
        private var blockStart = -1L
        private var block = ByteArray(0)
        private var unrangedReads = 0

        override fun read(position: Long, length: Int): ByteArray {
            if (position >= this.length || length <= 0) return ByteArray(0)
            val end = minOf(position + length, this.length)
            if (blockStart < 0 || position < blockStart || end > blockStart + block.size) {
                if (unrangedReads >= MAX_UNRANGED_READS) throw TooManyFullReads()
                val least = if (unrangedReads > 0) UNRANGED_BLOCK_BYTES else BLOCK_BYTES
                val size = maxOf(length.toLong(), least).coerceAtMost(this.length - position).toInt()
                val part = share.range(path, position, size)
                if (!part.ranged) {
                    if (unrangedReads == 0) Log.i(TAG, "A share of ${share.server.baseUrl.host} ignores ranges, reading larger blocks")
                    unrangedReads++
                }
                block = part.bytes
                blockStart = position
            }
            val from = (position - blockStart).toInt()
            return block.copyOfRange(from, minOf(from + (end - position).toInt(), block.size))
        }
    }

    /**
     * A server without ranges would have to send the file once more. A [RuntimeException], so that [Mp4Chapters] ends with no
     * chapters as for a garbled file; the unit is complete all the same, and the next change of the file tries again.
     */
    private class TooManyFullReads : RuntimeException("The server ignores ranges, chapters left out")

    /** A row like the ones MediaStore gives the device's scan; the path below a made-up "Audiobooks" folder. */
    private fun row(entry: DavEntry, read: RemoteFileTags?): AudioFileRow {
        val tags = read?.tags
        val added = entry.createdAt ?: entry.lastModified ?: 0
        return AudioFileRow(
            id = idOf(entry.path),
            path = "${LocalBookLayout.ROOT}/${entry.path}",
            title = tags?.title,
            artist = tags?.artists?.joinToString(", ")?.ifEmpty { null },
            albumArtist = tags?.albumArtists?.joinToString(", ")?.ifEmpty { null },
            album = tags?.album,
            durationMs = read?.durationMs ?: 0,
            // MediaStore's encoding: disc * 1000 + track.
            track = (tags?.trackNumber ?: 0).let { track -> if (track > 0) (tags?.discNumber ?: 0) * 1000 + track else 0 },
            mimeType = WebDavTrackMapper.mimeType(entry),
            sizeBytes = entry.size ?: 0,
            dateAddedSec = added / MS_PER_SECOND,
            dateModifiedSec = (entry.lastModified ?: 0) / MS_PER_SECOND,
        )
    }

    private class Stats {
        val read = AtomicInteger()
        val succeeded = AtomicInteger()
        val unreadable = AtomicInteger()
        val failed = AtomicInteger()
    }

    companion object {
        private const val TAG = "WebDavBookScanner"
        private const val PARALLEL_READS = 4
        private const val ABORT_AFTER_FAILED = 2 * PARALLEL_READS
        private const val BLOCK_BYTES = 64L * 1024
        private const val UNRANGED_BLOCK_BYTES = 4L * 1024 * 1024

        /** Each up to a download of the whole file: the start, the jump to a `moov` at the end, and a little more. */
        private const val MAX_UNRANGED_READS = 4
        private const val MS_PER_SECOND = 1000L
        private val REFUSED = setOf(403, 404, 410, 416)
        private val SIDECAR = Regex("""(?i).+\.(jpe?g|png|webp|txt|opf)$""")

        /**
         * Version of the reading, in the fingerprint: whoever adopts more from the files or changes the rules increments it, and every
         * book is read once more. 2: years from dates without separators ("20160520").
         */
        private const val READ_VERSION = 2

        /**
         * The unit a stored book belongs to: a disc folder's book ("A/T/CD 1/", kept apart because its album names another book) is
         * read with the folder above it.
         */
        fun unitOf(remoteId: String): String {
            if (!remoteId.endsWith('/')) return remoteId
            val folder = remoteId.trimEnd('/')
            val parent = folder.substringBeforeLast('/', "")
            return if (parent.isNotEmpty() && LocalBookLayout.discNumber(folder.substringAfterLast('/')) != null) "$parent/" else remoteId
        }

        private fun isSidecar(name: String): Boolean = SIDECAR.matches(name)

        /**
         * The path in the share of a row's path ([row]): without the made-up root, exactly once. A folder of the share that is
         * itself named like the root ("Audiobooks", "Audiobooks-Kids") keeps its name.
         */
        private fun davPath(path: String): String = if (path == LocalBookLayout.ROOT) "" else path.removePrefix("${LocalBookLayout.ROOT}/")

        /** A book's key without the made-up root: "A/T/" for a folder, "x.m4b" for a file in the share's folder. */
        private fun remoteKey(key: String): String = davPath(key)

        /** A stable ID per path, as [LocalBookLayout] needs one per file. */
        private fun idOf(path: String): Long = hash(path)

        private fun fingerprint(audio: List<DavEntry>, sidecars: List<DavEntry>): Long {
            val text = (audio + sidecars).sortedBy { it.path }.joinToString("\u0001") { "${it.path}\u0000${it.etag ?: "${it.size}:${it.lastModified}"}" }
            return hash("$READ_VERSION\u0002$text")
        }

        private fun hash(text: String): Long =
            ByteBuffer.wrap(MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))).long
    }
}

/** The WebDAV share behind [WebDavBookScanner]. */
@Singleton
class WebDavBookScannerFactory @Inject constructor(
    private val client: WebDavClient,
    private val tagReader: RemoteTagReader,
) {
    fun create(server: WebDavServer): WebDavBookScanner = WebDavBookScanner(
        object : DavBookShare {
            override val server = server
            override suspend fun list(path: String) = client.list(server, path)
            override suspend fun read(path: String) = tagReader.readForScan(server.loadUrl(path))
            override suspend fun settle(results: Map<String, TagRead>, reachable: Boolean) =
                tagReader.settle(results, reachable) { server.loadUrl(it) }
            override suspend fun text(path: String) = client.bytes(server, path, MAX_TEXT_BYTES)
            override fun range(path: String, position: Long, length: Int) = client.range(server, path, position, length)
            override fun url(path: String) = server.fileUrl(path).toString()
        },
    )

    private companion object {
        const val MAX_TEXT_BYTES = 512L * 1024
    }
}
