package de.kleinabersmart.earloft.core.data.stats

import de.kleinabersmart.earloft.core.database.dao.DayListeningRow
import de.kleinabersmart.earloft.core.database.entity.ListeningDayEntity
import de.kleinabersmart.earloft.core.model.ARD_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.Book
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.BookProgress
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.model.Pace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** The audiobook year review (concept 12.2 "Statistics"): finished books, people, listening time from the server and the app. */
class BookYearReviewsTest {

    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 20)
    private val hour = 3_600_000L

    private fun at(date: String) = LocalDate.parse(date).atStartOfDay(zone).toInstant().toEpochMilli() + hour
    private fun day(date: String) = LocalDate.parse(date).toEpochDay()

    private fun book(
        id: Long,
        author: String,
        finishedOn: String? = null,
        narrator: String = "",
        hours: Long = 10,
        serverId: String = "abs",
    ) = BookWithProgress(
        Book(id, serverId, BookKind.BOOK, "Book $id", author, narrator = narrator, durationMs = hours * hour, remoteId = "$id"),
        finishedOn?.let { BookProgress(hours * hour, hours * hour, finished = true, updatedAt = at(it) + 99, finishedAt = at(it)) },
    )

    private fun review(
        books: List<BookWithProgress>,
        deviceDays: List<ListeningDayEntity> = emptyList(),
        serverDays: Map<String, List<DayListeningRow>> = emptyMap(),
        absServers: Set<String> = setOf("abs"),
        year: Int = 2026,
    ) = BookYearReviews.build(year, books, deviceDays, serverDays, absServers, zone, today)

    @Test
    fun `nothing finished or heard in the year is no review`() {
        assertNull(review(listOf(book(1, "A", "2025-05-01"))))
    }

    @Test
    fun `the speed covers books added and finished in the year`() {
        fun added(book: BookWithProgress, on: String) = book.copy(book = book.book.copy(addedAt = at(on)))
        val books = listOf(
            added(book(1, "Anna", "2026-03-11"), "2026-03-01"),
            added(book(2, "Bert", "2026-05-21"), "2026-05-01"),
            added(book(3, "Carl", "2026-06-01"), "2020-01-01"), // an old library
            book(4, "Dora", "2026-06-02"), // no date
        )
        val speed = review(books)!!.speed!!
        assertEquals(2, speed.items)
        assertEquals(15 * 24 * hour, speed.medianMs)
        assertEquals(Pace.QUICK, speed.pace)
        assertEquals("Book 1", speed.fastest.title)
        assertNull(review(books.drop(1))!!.speed)
    }

    @Test
    fun `finished books in order, authors and narrators by books then length`() {
        val result = review(
            listOf(
                book(1, "Anna", "2026-03-01", narrator = "Nora", hours = 5),
                book(2, "Bert, Anna - translator", "2026-01-15", narrator = "Nora, Olaf", hours = 20),
                book(3, "Bert", "2026-07-01", narrator = "Olaf", hours = 8),
                book(4, "Carl", "2025-12-31"),
                book(5, "Carl"),
            ),
        )!!
        assertEquals(listOf(2L, 1L, 3L), result.finishedBooks.map { it.bookId })
        // The translator isn't an author of the book.
        assertEquals(listOf("Bert", "Anna"), result.topAuthors.map { it.name })
        assertEquals(2, result.topAuthors.first().books)
        assertEquals(28 * hour, result.topAuthors.first().durationMs)
        assertEquals(3L, result.topAuthors.first().bookId)
        assertEquals(2, result.authors)
        assertEquals(listOf("Olaf", "Nora"), result.topNarrators.map { it.name })
        // The longest is the first finished one: not named twice.
        assertNull(result.longestFinished)
        assertFalse(result.complete)
    }

    @Test
    fun `authors finished for the first time are discoveries once a book was finished before`() {
        val first = review(listOf(book(1, "Anna", "2026-02-01"), book(2, "Bert", "2026-03-01", hours = 30)))!!
        assertFalse(first.historyBeforeYear)
        assertNull(first.discovery)
        assertEquals(2L, first.longestFinished?.bookId)

        val later = review(
            listOf(book(1, "Anna", "2025-02-01"), book(2, "Anna", "2026-02-01"), book(3, "Bert", "2026-03-01")),
        )!!
        assertTrue(later.historyBeforeYear)
        assertEquals(1, later.newAuthors)
        assertEquals("Bert", later.discovery?.name)
    }

    @Test
    fun `listening time from the server for its books and from the app for the rest`() {
        val result = review(
            books = listOf(book(1, "Anna", serverId = "abs"), book(2, "Bert", serverId = ARD_BOOK_SERVER_ID)),
            deviceDays = listOf(
                // Counted here, but the server counts this app's sessions too.
                ListeningDayEntity(day("2026-03-02"), BookKind.BOOK, "abs", 5 * hour, savedMs = 60_000),
                ListeningDayEntity(day("2026-03-02"), BookKind.BOOK, ARD_BOOK_SERVER_ID, 1 * hour),
                ListeningDayEntity(day("2026-03-03"), BookKind.BOOK, ARD_BOOK_SERVER_ID, 2 * hour),
                // A switched-off server's books aren't shown, neither is its time.
                ListeningDayEntity(day("2026-03-03"), BookKind.BOOK, "off", 9 * hour),
            ),
            serverDays = mapOf(
                "abs" to listOf(
                    DayListeningRow(day("2026-03-02"), 6 * hour),
                    DayListeningRow(day("2026-05-10"), 4 * hour),
                    DayListeningRow(day("2025-08-01"), 3 * hour),
                ),
            ),
            absServers = setOf("abs", "off"),
        )!!
        assertEquals(13 * hour, result.totalMs)
        assertEquals(3 * hour, result.previousYearMs)
        assertEquals(60_000L, result.silenceSavedMs)
        assertEquals(day("2026-03-02"), result.topDay)
        assertEquals(7 * hour, result.topDayMs)
        assertEquals(3, result.topMonth?.month)
        assertEquals(2, result.longestStreak)
        assertTrue(result.finishedBooks.isEmpty())
    }

    @Test
    fun `without the server's statistics the app's own time of its books counts`() {
        val result = review(
            books = listOf(book(1, "Anna", serverId = "abs")),
            deviceDays = listOf(ListeningDayEntity(day("2026-03-02"), BookKind.BOOK, "abs", 5 * hour)),
        )!!
        assertEquals(5 * hour, result.totalMs)
        assertNull(result.previousYearMs)
    }

    @Test
    fun `finished books without listening time have no calendar moments`() {
        val result = review(listOf(book(1, "Anna", "2026-04-01")), year = 2026)!!
        assertEquals(0L, result.totalMs)
        assertNull(result.topMonth)
        assertNull(result.topDay)
        assertEquals(0, result.longestStreak)
    }
}
