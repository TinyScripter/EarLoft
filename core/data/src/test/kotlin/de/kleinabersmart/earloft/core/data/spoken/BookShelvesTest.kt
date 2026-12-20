package de.kleinabersmart.earloft.core.data.spoken

import de.kleinabersmart.earloft.core.model.Book
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.BookProgress
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.model.LOCAL_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.TrackDownload
import org.junit.Assert.assertEquals
import org.junit.Test

/** Start shelves "Downloaded" and "Recently finished" of the books (concept 12.5). */
class BookShelvesTest {

    private fun book(id: Long, progress: BookProgress? = null, serverId: String = "abs", addedAt: Long = 0) =
        BookWithProgress(Book(id, serverId, BookKind.BOOK, "Book $id", "A", durationMs = 1_000, remoteId = "$id", addedAt = addedAt), progress)

    private fun finished(at: Long, finishedAt: Long? = at) = BookProgress(1_000, 1_000, finished = true, updatedAt = at, finishedAt = finishedAt)
    private fun started(at: Long) = BookProgress(300, 1_000, finished = false, updatedAt = at)

    @Test
    fun `recently finished by the time they were finished, else by the last change`() {
        val books = listOf(
            book(1, finished(at = 500, finishedAt = 100)),
            book(2, finished(at = 200, finishedAt = null)),
            book(3, started(900)),
            book(4),
            book(5, finished(at = 300)),
        )
        assertEquals(listOf(5L, 2L, 1L), books.recentlyFinished().map { it.book.id })
        assertEquals(listOf(5L), books.recentlyFinished(limit = 1).map { it.book.id })
    }

    @Test
    fun `downloaded shows complete and partly downloaded books, not books from the device`() {
        val books = listOf(
            book(1, addedAt = 10),
            book(2, finished(400)),
            book(3, started(300)),
            book(4, started(100)),
            book(5, addedAt = 20),
            book(6, serverId = LOCAL_BOOK_SERVER_ID),
            book(7, started(900)),
            book(8),
        )
        val downloads = mapOf(
            1L to BookDownload(TrackDownload.DONE, 1),
            2L to BookDownload(TrackDownload.DONE, 1),
            3L to BookDownload(TrackDownload.FAILED, 1, doneFiles = 1, totalFiles = 2),
            4L to BookDownload(TrackDownload.DONE, 1),
            5L to BookDownload(TrackDownload.DONE, 1),
            6L to BookDownload(TrackDownload.DONE, 1),
            7L to BookDownload(TrackDownload.RUNNING, 1, doneFiles = 1, totalFiles = 2),
            8L to BookDownload(TrackDownload.FAILED, 0, doneFiles = 0, totalFiles = 2),
        )
        // Unfinished first (most recently heard, then never started by when they were added), finished last.
        assertEquals(listOf(3L, 4L, 5L, 1L, 2L), books.downloadedShelf(downloads).map { it.book.id })
    }
}
