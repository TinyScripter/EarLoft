package de.kleinabersmart.earloft.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.dao.BookFileTotalsRow
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.database.entity.WearBookEntity
import de.kleinabersmart.earloft.core.model.ARD_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.TrackDownload
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BookDaoTest {

    private lateinit var db: EarLoftDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `the next generation is never below one already stored`() = runTest {
        val dao = db.bookDao()
        val now = System.currentTimeMillis()
        assertTrue(dao.nextGeneration() >= now)

        // The clock was ahead: an entry carries a generation from the future.
        val future = now + 3_600_000
        dao.upsertBook(BookEntity(serverId = "local", remoteId = "a", title = "A", normTitle = "a", author = "", durationMs = 0, seenInGeneration = future))
        val next = dao.nextGeneration()
        assertEquals(future + 1, next)

        dao.deleteUnseen("local", next)
        assertEquals(null, dao.bookByRemote("local", "a"))
    }

    @Test
    fun `books from ARD Sounds and from the device go to the watch, those of a missing server not`() = runTest {
        val dao = db.bookDao()
        val ard = dao.upsertBook(BookEntity(serverId = ARD_BOOK_SERVER_ID, remoteId = "group:x", title = "A", normTitle = "a", author = "", durationMs = 0))
        val local = dao.upsertBook(BookEntity(serverId = "local-books", remoteId = "b", title = "B", normTitle = "b", author = "", durationMs = 0))
        val orphan = dao.upsertBook(BookEntity(serverId = "abs-gone", remoteId = "c", title = "C", normTitle = "c", author = "", durationMs = 0))
        listOf(ard, local, orphan).forEachIndexed { index, id -> db.wearDao().insertBook(WearBookEntity(id, addedAt = index.toLong())) }

        assertEquals(listOf(ard, local), db.wearDao().selectedSpokenIds())
    }

    @Test
    fun `the library has books exactly when the list of books has some`() = runTest {
        val dao = db.bookDao()
        assertEquals(false, dao.observeHasBooks().first())

        // An episode is in the same table, but not in the list of books.
        dao.upsertBook(BookEntity(serverId = "feed", kind = BookKind.EPISODE, remoteId = "e", title = "E", normTitle = "e", author = "", durationMs = 0))
        assertEquals(dao.observeBooks().first().isNotEmpty(), dao.observeHasBooks().first())

        dao.upsertBook(BookEntity(serverId = "local-books", remoteId = "b", title = "B", normTitle = "b", author = "", durationMs = 0))
        assertEquals(true, dao.observeHasBooks().first())
        assertEquals(true, dao.observeBooks().first().isNotEmpty())
    }

    @Test
    fun `the shared download limit queues removed files again, leaves failed ones and resets to never downloaded`() = runTest {
        val dao = db.bookDao()
        val book = dao.upsertBook(BookEntity(serverId = "abs", remoteId = "b", title = "B", normTitle = "b", author = "", durationMs = 4_000))
        val untouched = dao.upsertBook(BookEntity(serverId = "abs", remoteId = "c", title = "C", normTitle = "c", author = "", durationMs = 0))
        dao.insertTracks(
            listOf(
                BookTrackEntity(book, 0, "f0", 0, 1_000),
                BookTrackEntity(book, 1, "f1", 1_000, 1_000, downloadState = TrackDownload.REMOVED),
                BookTrackEntity(book, 2, "f2", 2_000, 1_000, downloadState = TrackDownload.FAILED),
                BookTrackEntity(book, 3, "f3", 3_000, 1_000, downloadState = TrackDownload.DONE, filePath = "/b3", fileSize = 500),
                BookTrackEntity(untouched, 0, "g0", 0, 1_000),
            ),
        )

        // The never downloaded and the removed file; a failed one would otherwise be requested on every change.
        assertEquals(2, dao.queueWanted(book))
        val queued = dao.tracks(book).associate { it.trackIndex to it.downloadState }
        assertEquals(
            mapOf(0 to TrackDownload.QUEUED, 1 to TrackDownload.QUEUED, 2 to TrackDownload.FAILED, 3 to TrackDownload.DONE),
            queued,
        )
        assertTrue(dao.tracks(book).filter { it.downloadState == TrackDownload.QUEUED }.all { it.autoDownload })
        assertEquals(listOf(book), dao.bookIdsWithDownload())
        assertEquals(BookFileTotalsRow(book, total = 4, done = 1, doneBytes = 500), dao.fileTotals(listOf(book, untouched)).single { it.bookId == book })

        dao.resetDownload(book)
        assertTrue(dao.tracks(book).all { it.downloadState == TrackDownload.NONE && it.filePath == null && it.fileSize == 0L && !it.autoDownload })
        assertEquals(emptyList<Long>(), dao.bookIdsWithDownload())
    }
}
