package de.kleinabersmart.earloft.core.data.spoken

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.dao.BookDownloadFailureRow
import de.kleinabersmart.earloft.core.database.dao.BookDownloadRow
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.DownloadFailure
import de.kleinabersmart.earloft.core.model.TrackDownload
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BookDownloadStateTest {

    private lateinit var db: EarLoftDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    private fun row(total: Int = 2, done: Int = 0, running: Int = 0, queued: Int = 0, failed: Int = 0, removed: Int = 0) =
        BookDownloadRow(1, total, done, running, queued, failed, removed, bytes = 0)

    private suspend fun addBook(kind: BookKind, remoteId: String, files: Int): Long {
        val id = db.bookDao().insertBook(
            BookEntity(serverId = "s", kind = kind, remoteId = remoteId, title = remoteId, normTitle = remoteId, author = "", durationMs = 1000),
        )
        db.bookDao().insertTracks((0 until files).map { BookTrackEntity(id, it, "file$it", it * 500L, 500) })
        return id
    }

    @Test
    fun `a book is done only when every file is done`() {
        assertEquals(TrackDownload.DONE, row(done = 2).state())
        assertEquals(TrackDownload.QUEUED, row(done = 1, queued = 1).state())
        assertEquals(TrackDownload.RUNNING, row(running = 1, queued = 1).state())
    }

    @Test
    fun `a failed file shows only once the rest has loaded and removed files count as removed`() {
        assertEquals(TrackDownload.FAILED, row(done = 1, failed = 1).state())
        assertEquals(TrackDownload.RUNNING, row(total = 3, done = 1, running = 1, failed = 1).state())
        assertTrue(row(done = 1, failed = 1).toDownload().partial)
        assertFalse(row(failed = 2).toDownload().partial)
        assertEquals(TrackDownload.REMOVED, row(removed = 2).state())
        assertEquals(TrackDownload.NONE, row().state())
    }

    @Test
    fun `the episode queue never picks up a book and the book queue never picks up an episode`() = runTest {
        val book = addBook(BookKind.BOOK, "b", files = 2)
        val episode = addBook(BookKind.EPISODE, "e", files = 1)

        assertEquals(2, db.bookDao().queueBookDownload(book))
        db.podcastDao().queueDownload(episode)

        assertEquals(episode, db.podcastDao().nextQueuedDownload()!!.bookId)
        assertEquals(1, db.podcastDao().countPendingDownloads())
        assertEquals(book, db.bookDao().nextQueuedBookTrack()!!.bookId)
        assertEquals(2, db.bookDao().countPendingBookDownloads())
        // The watch leaves those waiting for the home network out (review6 XN13).
        assertEquals(episode, db.podcastDao().nextQueuedDownload(emptyList())!!.bookId)
        assertNull(db.podcastDao().nextQueuedDownload(listOf(episode)))
        assertEquals(book, db.bookDao().nextQueuedBookTrack(listOf(episode))!!.bookId)
        assertNull(db.bookDao().nextQueuedBookTrack(listOf(book)))
    }

    @Test
    fun `files load one after the other and a failure stops the rest of the book`() = runTest {
        val book = addBook(BookKind.BOOK, "b", files = 3)
        db.bookDao().queueBookDownload(book)

        assertEquals(0, db.bookDao().nextQueuedBookTrack()!!.trackIndex)
        db.bookDao().markBookTrackRunning(book, 0)
        db.bookDao().markBookTrackDone(book, 0, "/x/book-$book-0.m4b", 400)
        assertEquals(1, db.bookDao().nextQueuedBookTrack()!!.trackIndex)

        db.bookDao().markBookTrackRunning(book, 1)
        db.bookDao().markBookDownloadFailed(book, DownloadFailure.DENIED)

        assertNull(db.bookDao().nextQueuedBookTrack())
        val state = db.bookDao().observeBookDownloads().first().single().state()
        assertEquals(TrackDownload.FAILED, state)
        assertEquals(listOf(BookDownloadFailureRow(book, DownloadFailure.DENIED)), db.bookDao().observeBookDownloadFailures().first())
        // The finished file stays, a new attempt only downloads the missing ones, and the reason is gone.
        assertEquals(2, db.bookDao().queueBookDownload(book))
        assertEquals(1, db.bookDao().nextQueuedBookTrack()!!.trackIndex)
        assertTrue(db.bookDao().observeBookDownloadFailures().first().isEmpty())
    }

    @Test
    fun `a failed file leaves the others of the book loading`() = runTest {
        val book = addBook(BookKind.BOOK, "b", files = 3)
        db.bookDao().queueBookDownload(book)

        db.bookDao().markBookTrackRunning(book, 0)
        db.bookDao().markBookTrackFailed(book, 0, DownloadFailure.NOT_FOUND)

        assertEquals(1, db.bookDao().nextQueuedBookTrack()!!.trackIndex)
        db.bookDao().markBookTrackRunning(book, 1)
        db.bookDao().markBookTrackDone(book, 1, "/x/book-$book-1.m4b", 400)
        db.bookDao().markBookTrackRunning(book, 2)
        db.bookDao().markBookTrackDone(book, 2, "/x/book-$book-2.m4b", 400)

        val download = db.bookDao().observeBookDownloads().first().single().toDownload()
        assertEquals(TrackDownload.FAILED, download.state)
        assertTrue(download.partial)
        assertEquals(2 to 3, download.doneFiles to download.totalFiles)
        // The book page and the downloads overview tell why (A3).
        assertEquals(listOf(BookDownloadFailureRow(book, DownloadFailure.NOT_FOUND)), db.bookDao().observeBookDownloadFailures().first())
        // "Download again" only takes the missing file.
        assertEquals(1, db.bookDao().queueBookDownload(book))
        assertEquals(0, db.bookDao().nextQueuedBookTrack()!!.trackIndex)
    }

    @Test
    fun `downloaded files the source no longer has are counted`() = runTest {
        val book = addBook(BookKind.BOOK, "b", files = 3)
        db.bookDao().queueBookDownload(book)
        repeat(3) { index ->
            db.bookDao().markBookTrackRunning(book, index)
            db.bookDao().markBookTrackDone(book, index, "/x/book-$book-$index.m4b", 400)
        }
        assertEquals(0, db.bookDao().observeBookDownloads().first().single().toDownload().onlyHereFiles)

        db.bookDao().setTrackUnavailable(book, 1, since = 5)

        // Deleted, it can't be played again (review6 XN14).
        assertEquals(1, db.bookDao().observeBookDownloads().first().single().toDownload().onlyHereFiles)
    }

    @Test
    fun `new details from the server keep the download of unchanged files`() = runTest {
        val book = addBook(BookKind.BOOK, "b", files = 2)
        db.bookDao().queueBookDownload(book)
        db.bookDao().markBookTrackRunning(book, 0)
        db.bookDao().markBookTrackDone(book, 0, "/x/book-$book-0.m4b", 400)
        db.bookDao().markBookTrackRunning(book, 1)
        db.bookDao().markBookTrackDone(book, 1, "/x/book-$book-1.m4b", 400)

        // Metadata changed: the same first file, the second one is replaced (different length).
        db.bookDao().replaceDetails(
            book,
            listOf(BookTrackEntity(book, 0, "file0", 0, 500), BookTrackEntity(book, 1, "file1", 500, 700)),
            emptyList(),
        )

        val tracks = db.bookDao().tracks(book)
        assertEquals(TrackDownload.DONE, tracks[0].downloadState)
        assertEquals("/x/book-$book-0.m4b", tracks[0].filePath)
        assertEquals(TrackDownload.NONE, tracks[1].downloadState)
        assertNull(tracks[1].filePath)
    }

    @Test
    fun `a file put in front on the server keeps its path and that path counts as taken for the new first file`() = runTest {
        val book = addBook(BookKind.BOOK, "b", files = 2)
        db.bookDao().queueBookDownload(book)
        db.bookDao().markBookTrackRunning(book, 0)
        db.bookDao().markBookTrackDone(book, 0, "/x/book-$book-0.m4b", 400)
        db.bookDao().markBookTrackRunning(book, 1)
        db.bookDao().markBookTrackDone(book, 1, "/x/book-$book-1.m4b", 400)

        // On the server a file comes before the two: the downloaded ones move to 1 and 2 and keep their files.
        db.bookDao().replaceDetails(
            book,
            listOf(BookTrackEntity(book, 0, "intro", 0, 100), BookTrackEntity(book, 1, "file0", 100, 500), BookTrackEntity(book, 2, "file1", 600, 500)),
            emptyList(),
        )

        assertEquals("/x/book-$book-0.m4b", db.bookDao().tracks(book)[1].filePath)
        assertEquals(setOf("/x/book-$book-0.m4b", "/x/book-$book-1.m4b"), db.bookDao().otherTrackFiles(book, 0).toSet())
        assertEquals(listOf("/x/book-$book-1.m4b"), db.bookDao().otherTrackFiles(book, 1))
    }

    @Test
    fun `removing a book resets its files and the heard cleanup of episodes ignores books`() = runTest {
        val book = addBook(BookKind.BOOK, "b", files = 1)
        db.bookDao().queueBookDownload(book)
        db.bookDao().markBookTrackRunning(book, 0)
        db.bookDao().markBookTrackDone(book, 0, "/x/book-$book-0.m4b", 400)
        db.bookDao().upsertProgress(
            de.kleinabersmart.earloft.core.database.entity.BookProgressEntity(book, 1000, 1000, finished = true, speed = 1f, updatedAt = 1),
        )

        assertEquals(emptyList<Any>(), db.podcastDao().observeFinishedDownloads().first())

        db.bookDao().markBookDownloadRemoved(book)
        assertEquals(TrackDownload.REMOVED, db.bookDao().observeBookDownloads().first().single().state())
        assertNull(db.bookDao().tracks(book).single().filePath)
    }

    @Test
    fun `files of the automatic download are not picked up by the download over mobile data`() = runTest {
        val automatic = addBook(BookKind.BOOK, "a", files = 2)
        val manual = addBook(BookKind.BOOK, "m", files = 1)
        assertEquals(2, db.bookDao().queueBookDownloadAutomatic(automatic))

        // Only the automation waits: a job over mobile data would have nothing to do, the job stays on Wi-Fi.
        assertEquals(0, db.bookDao().countPendingManualBookDownloads())
        assertNull(db.bookDao().nextQueuedManualBookTrack())
        assertEquals(automatic, db.bookDao().nextQueuedBookTrack()!!.bookId)

        db.bookDao().queueBookDownload(manual)
        assertEquals(1, db.bookDao().countPendingManualBookDownloads())
        assertEquals(manual, db.bookDao().nextQueuedManualBookTrack()!!.bookId)
        // On Wi-Fi what the user triggered themselves comes first, even though the automation's book was enqueued earlier.
        assertEquals(manual, db.bookDao().nextQueuedBookTrack()!!.bookId)
        assertEquals(3, db.bookDao().countPendingBookDownloads())
    }

    @Test
    fun `downloading by hand takes over the files the automatic download already queued`() = runTest {
        val book = addBook(BookKind.BOOK, "b", files = 3)
        db.bookDao().queueBookDownloadAutomatic(book)
        db.bookDao().markBookTrackRunning(book, 0)

        // The running and waiting files then count as manual and may download over mobile data.
        assertEquals(3, db.bookDao().queueBookDownload(book))
        val tracks = db.bookDao().tracks(book)
        assertEquals(listOf(TrackDownload.RUNNING, TrackDownload.QUEUED, TrackDownload.QUEUED), tracks.map { it.downloadState })
        assertTrue(tracks.none { it.autoDownload })
        assertEquals(3, db.bookDao().countPendingManualBookDownloads())
        // Nothing left to take over: no new job.
        assertEquals(0, db.bookDao().queueBookDownload(book))
    }
}
