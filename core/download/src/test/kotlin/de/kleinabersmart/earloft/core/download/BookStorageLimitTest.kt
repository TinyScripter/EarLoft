package de.kleinabersmart.earloft.core.download

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.TrackDownload
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** [BookStorageLimit] with the real database and files; removing a download is [BookDao.markBookDownloadRemoved] plus the files. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BookStorageLimitTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
    private val dao = db.bookDao()
    private val dir = File(context.cacheDir, "books").apply { mkdirs() }

    private val day = 24 * 60 * 60 * 1000L
    private val now = 100 * day
    private var limitBytes: Long? = 1_000L
    private var loaded: Long? = null
    private val removed = mutableListOf<Long>()

    private val limit = BookStorageLimit(
        dao,
        limitBytes = { limitBytes },
        loadedBookId = { loaded },
        remove = { bookId ->
            removed += bookId
            val paths = dao.tracks(bookId).mapNotNull { it.filePath }
            dao.markBookDownloadRemoved(bookId)
            paths.forEach { File(it).delete() }
        },
        now = { now },
    )

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `an automatic book claims its first file and an estimate for the rest, finished books make room`() = runTest {
        val finishedLongAgo = downloaded(sizes = listOf(200, 200), finishedDaysAgo = 9)
        val finishedRecently = downloaded(sizes = listOf(100), finishedDaysAgo = 1)
        val unfinished = downloaded(sizes = listOf(100))
        val next = queued(files = 3, automatic = true)

        // 3 files of equal length: 150 for the first, 300 for the other two. 400 + 100 + 100 + 450 > 1000 without the oldest.
        assertTrue(admit(next, trackIndex = 0, fileBytes = 150))

        assertEquals(listOf(finishedLongAgo), removed)
        assertEquals(listOf(TrackDownload.DONE), states(finishedRecently))
        assertEquals(listOf(TrackDownload.DONE), states(unfinished))
        assertEquals(List(3) { TrackDownload.QUEUED }, states(next))
    }

    @Test
    fun `a book that doesn't fit isn't started and is dropped again without a request until it fits`() = runTest {
        downloaded(sizes = listOf(600))
        val next = queued(files = 2, automatic = true)

        assertFalse(admit(next, trackIndex = 0, fileBytes = 300))
        assertEquals(emptyList<Long>(), removed)
        assertEquals(List(2) { TrackDownload.NONE }, states(next))
        // The refused size doesn't show as downloaded.
        assertEquals(0L, dao.observeBookDownloads().first().single { it.bookId == next }.bytes)

        // The automation queues it again: still too large for 600 + 600.
        assertEquals(2, dao.queueBookDownloadAutomatic(next))
        assertEquals(1, limit.dropStillRefused())
        assertEquals(List(2) { TrackDownload.NONE }, states(next))

        limitBytes = 1_200
        assertEquals(2, dao.queueBookDownloadAutomatic(next))
        assertEquals(0, limit.dropStillRefused())
        assertEquals(List(2) { TrackDownload.QUEUED }, states(next))
        // Starting the file forgets the refused size.
        assertTrue(admit(next, trackIndex = 0, fileBytes = null))
        assertEquals(1, dao.markBookTrackRunning(next, 0))
        assertEquals(null, dao.refusedBookBytes(next))
    }

    @Test
    fun `a manual book always loads`() = runTest {
        downloaded(sizes = listOf(900))
        val next = queued(files = 2, automatic = false)

        assertTrue(admit(next, trackIndex = 0, fileBytes = 500))
        assertEquals(List(2) { TrackDownload.QUEUED }, states(next))
    }

    @Test
    fun `a finished file of the running book counts once, not again in its claim`() = runTest {
        val finished = downloaded(sizes = listOf(300), finishedDaysAgo = 9)
        val next = queued(files = 2, automatic = true)
        assertTrue(admit(next, trackIndex = 0, fileBytes = 300))

        dao.markBookTrackRunning(next, 0)
        dao.markBookTrackDone(next, 0, File(dir, "$next-0.mp3").apply { writeBytes(ByteArray(300)) }.absolutePath, 300)

        // 300 finished book + 300 first file + 300 still claimed for the second file = 900: nothing to delete.
        assertEquals(0, limit.enforce())
        assertEquals(listOf(TrackDownload.DONE), states(finished))
    }

    @Test
    fun `the rest of a book is estimated from the bytes per second of the requested file`() {
        fun file(index: Int, minutes: Long, state: TrackDownload) = BookTrackEntity(
            bookId = 1, trackIndex = index, remoteFileId = "$index", startMs = 0, durationMs = minutes * 60_000, downloadState = state,
        )
        val files = listOf(
            file(0, 10, TrackDownload.DONE),
            file(1, 20, TrackDownload.RUNNING),
            file(2, 40, TrackDownload.QUEUED),
            file(3, 10, TrackDownload.NONE),
        )

        // Only the files still to download count: 20 min = 100 bytes, so 40 min = 200 more.
        assertEquals(300L, neededFor(files[1], 100, files))
        assertEquals(100L, neededFor(files[1].copy(durationMs = 0), 100, files))
    }

    @Test
    fun `a short first file with cover art doesn't inflate the rest of the book`() {
        val files = listOf(
            BookTrackEntity(bookId = 1, trackIndex = 0, remoteFileId = "0", startMs = 0, durationMs = 30_000, downloadState = TrackDownload.RUNNING),
            BookTrackEntity(bookId = 1, trackIndex = 1, remoteFileId = "1", startMs = 0, durationMs = 36_000_000, downloadState = TrackDownload.QUEUED),
        )
        // 30 s at 64 kbit/s (240 kB) with 500 kB of cover art: counted at most at 128 kbit/s, 10 h then 576 MB instead of 888 MB.
        assertEquals(740_000L + 576_000_000L, neededFor(files[0], 740_000, files))
        // A file of 5 minutes or more keeps its own rate, also above 128 kbit/s: 10 min at 320 kbit/s.
        val long = files[0].copy(trackIndex = 2, durationMs = 600_000)
        assertEquals(24_000_000L + 40L * (30_000 + 36_000_000), neededFor(long, 24_000_000, files))
    }

    private suspend fun admit(bookId: Long, trackIndex: Int, fileBytes: Long?): Boolean {
        val track = dao.tracks(bookId).single { it.trackIndex == trackIndex }
        return limit.admit(bookId, track.autoDownload, fileBytes?.let { neededFor(track, it, dao.tracks(bookId)) })
    }

    private var nextId = 0

    private suspend fun book(tracks: (Long) -> List<BookTrackEntity>): Long {
        nextId++
        val bookId = dao.insertBook(
            BookEntity(
                serverId = "local",
                kind = BookKind.BOOK,
                remoteId = "book-$nextId",
                title = "Book $nextId",
                normTitle = "book $nextId",
                author = "Author",
                durationMs = 3_600_000,
                addedAt = nextId.toLong(),
            ),
        )
        dao.insertTracks(tracks(bookId))
        return bookId
    }

    /** A downloaded book with files of [sizes] bytes; finished [finishedDaysAgo] days ago, or not finished. */
    private suspend fun downloaded(sizes: List<Int>, finishedDaysAgo: Long? = null): Long {
        val bookId = book { id ->
            sizes.mapIndexed { index, size ->
                val file = File(dir, "$id-$index.mp3").apply {
                    writeBytes(ByteArray(size))
                    setLastModified(1_000)
                }
                track(id, index, TrackDownload.DONE, automatic = true).copy(filePath = file.absolutePath, fileSize = size.toLong())
            }
        }
        if (finishedDaysAgo != null) {
            val at = now - finishedDaysAgo * day
            dao.upsertProgress(
                BookProgressEntity(bookId, positionMs = 3_600_000, durationMs = 3_600_000, finished = true, updatedAt = at, finishedAt = at),
            )
        }
        return bookId
    }

    private suspend fun queued(files: Int, automatic: Boolean): Long =
        book { id -> List(files) { track(id, it, TrackDownload.QUEUED, automatic) } }

    private fun track(bookId: Long, index: Int, state: TrackDownload, automatic: Boolean) = BookTrackEntity(
        bookId = bookId,
        trackIndex = index,
        remoteFileId = "file-$index",
        startMs = index * 600_000L,
        durationMs = 600_000,
        mimeType = "audio/mpeg",
        downloadState = state,
        autoDownload = automatic,
    )

    private suspend fun states(bookId: Long) = dao.tracks(bookId).sortedBy { it.trackIndex }.map { it.downloadState }
}
