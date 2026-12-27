package de.kleinabersmart.earloft.core.data.stats

import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.DayListeningRow
import de.kleinabersmart.earloft.core.database.dao.StatsDao
import de.kleinabersmart.earloft.core.database.entity.ListeningDayEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.BookPersonEntry
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.model.BookYearReview
import de.kleinabersmart.earloft.core.model.FinishedBook
import de.kleinabersmart.earloft.core.model.MonthListening
import de.kleinabersmart.earloft.core.model.SpeedEntry
import de.kleinabersmart.earloft.core.model.bookAuthors
import de.kleinabersmart.earloft.core.model.parsePeople
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The year review of the audiobooks (concept 12.2 "Statistics", year review): the books finished in a year, their authors and
 * narrators, and the year's listening time. Read once when the page opens, like the reviews of music and podcasts.
 */
@Singleton
class BookYearReviews @Inject constructor(
    private val books: BookRepository,
    private val bookDao: BookDao,
    private val statsDao: StatsDao,
    private val serverStats: ServerStatsRepository,
) {
    /**
     * The review of [year]; `null` if nothing was finished or heard in it. Fetches the statistics of the enabled Audiobookshelf
     * servers first if they are older than a few minutes (as the statistics page does), all at once and for at most
     * [REFRESH_TIMEOUT_MS]: everything else is stored already. A server out of reach or too slow adds its last state. Without
     * [refresh] only from what is stored, e.g. to see whether there is enough for a review.
     */
    suspend fun review(
        year: Int,
        zone: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = LocalDate.now(zone),
        refresh: Boolean = true,
    ): BookYearReview? {
        val servers = bookDao.servers()
        val enabled = servers.filter { it.enabled }.map { it.serverId }
        if (refresh) withTimeoutOrNull(REFRESH_TIMEOUT_MS) {
            coroutineScope { enabled.map { id -> async { refreshOrKeep(id) } }.awaitAll() }
        }
        val serverDays = enabled.mapNotNull { id -> serverStats.cachedDays(id)?.let { id to it } }.toMap()
        val all = books.books().first()
        val deviceDays = statsDao.daysOf(BookKind.BOOK)
        val serverIds = servers.mapTo(HashSet()) { it.serverId }
        bookDao.webDavServers().mapTo(serverIds) { it.serverId }
        return withContext(Dispatchers.Default) { build(year, all, deviceDays, serverDays, serverIds, zone, today) }
    }

    /** Whatever goes wrong while fetching: the review is built from the last state instead of failing as a whole. */
    private suspend fun refreshOrKeep(serverId: String) {
        try {
            serverStats.refresh(serverId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Statistics of a server not refreshed for the review", e)
        }
    }

    internal companion object {
        private const val TAG = "BookYearReviews"

        /** How long the review waits for the servers' statistics before it shows their last state. */
        const val REFRESH_TIMEOUT_MS = 4_000L

        /** Authors and narrators of the year: the winner and its runners-up. */
        const val REVIEW_TOP = 5

        /**
         * The review of [year] from all books [all] (with their progress), the days this app counted ([deviceDays]) and those of
         * the Audiobookshelf servers ([serverDays], by server). Days of an Audiobookshelf server that the app counted itself
         * only count if the server's own days are missing: the server's include this app's sessions. Those of a server
         * ([serverIds]: Audiobookshelf and WebDAV) without shown books, i.e. a switched-off one, don't count at all, as its books
         * aren't shown either. The statistics page counts the same way (`StatsDao`, `SHOWN_BOOK_GROUP`).
         */
        fun build(
            year: Int,
            all: List<BookWithProgress>,
            deviceDays: List<ListeningDayEntity>,
            serverDays: Map<String, List<DayListeningRow>>,
            serverIds: Set<String>,
            zone: ZoneId,
            today: LocalDate,
        ): BookYearReview? {
            val shownServers = all.mapTo(HashSet()) { it.book.serverId }
            val shownDays = deviceDays.filter { it.groupKey !in serverIds || it.groupKey in shownServers }
            val ownDays = shownDays.filter { it.groupKey !in serverDays }
            val days = (ownDays.map { DayListeningRow(it.day, it.listenedMs, it.savedMs) } + serverDays.values.flatten())
                .groupBy { it.day }
                .map { (day, rows) -> DayListeningRow(day, rows.sumOf { it.listenedMs }, rows.sumOf { it.savedMs }) }
            val firstDay = LocalDate.of(year, 1, 1).toEpochDay()
            val lastDay = LocalDate.of(year, 12, 31).toEpochDay()
            val inYear = days.filter { it.day in firstDay..lastDay && it.listenedMs > 0 }

            val finishedAll = all.mapNotNull { item ->
                val progress = item.progress?.takeIf { it.finished } ?: return@mapNotNull null
                val at = progress.finishedAt ?: progress.updatedAt
                FinishedBook(
                    bookId = item.book.id,
                    title = item.book.title,
                    authors = bookAuthors(item.book.author),
                    narrators = parsePeople(item.book.narrator),
                    durationMs = item.book.durationMs.takeIf { it > 0 } ?: progress.durationMs,
                    finishedAt = at,
                )
            }
            val finished = finishedAll
                .filter { Instant.ofEpochMilli(it.finishedAt).atZone(zone).year == year }
                .sortedWith(compareBy<FinishedBook> { it.finishedAt }.thenBy { it.bookId })
            if (finished.isEmpty() && inYear.isEmpty()) return null

            val yearStartMs = LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
            val before = finishedAll.filter { it.finishedAt < yearStartMs }
            val knownAuthors = before.flatMapTo(HashSet()) { it.authors }
            val topAuthors = people(finished) { it.authors }
            val newAuthors = topAuthors.filter { it.name !in knownAuthors }
            val addedAt = all.associate { it.book.id to it.book.addedAt }
            // Added in the year as well: a server's library from years ago says nothing about how soon something new is heard.
            val finishedAfter = finished.mapNotNull { book ->
                addedAt[book.bookId]?.takeIf { it in yearStartMs..book.finishedAt }
                    ?.let { SpeedEntry(book.bookId, book.title, book.authors.firstOrNull(), imageUrl = null, tookMs = book.finishedAt - it) }
            }
            val historyBeforeYear = before.isNotEmpty()
            // On a tie the earlier day or month: the one reached first.
            val topDay = inYear.maxWithOrNull(compareBy<DayListeningRow> { it.listenedMs }.thenByDescending { it.day })
            val months = StatsRepository.monthsOfYear(inYear, year)
            val previousYear = LocalDate.of(year - 1, 1, 1).toEpochDay() until firstDay
            return BookYearReview(
                year = year,
                complete = today.year > year,
                totalMs = inYear.sumOf { it.listenedMs },
                // Only this app trims silence: what it saved, also with books whose time comes from the server.
                silenceSavedMs = shownDays.filter { it.day in firstDay..lastDay }.sumOf { it.savedMs },
                previousYearMs = days.filter { it.day in previousYear }.sumOf { it.listenedMs }.takeIf { it > 0 },
                finishedBooks = finished,
                authors = topAuthors.size,
                topAuthors = topAuthors.take(REVIEW_TOP),
                topNarrators = people(finished) { it.narrators }.take(REVIEW_TOP),
                historyBeforeYear = historyBeforeYear,
                newAuthors = newAuthors.size,
                discovery = newAuthors.firstOrNull()?.takeIf { historyBeforeYear },
                // Not the first one again: the page would name the same book twice.
                longestFinished = finished.filter { it.durationMs > 0 }
                    .maxWithOrNull(compareBy<FinishedBook> { it.durationMs }.thenByDescending { it.finishedAt })
                    ?.takeIf { it.bookId != finished.first().bookId },
                topMonth = months.filter { it.listenedMs > 0 }.maxWithOrNull(compareBy<MonthListening> { it.listenedMs }.thenByDescending { it.month }),
                topDay = topDay?.day,
                topDayMs = topDay?.listenedMs ?: 0,
                longestStreak = MusicStatsRepository.longestStreak(inYear.map { it.day }),
                months = months,
                speed = YearHabits.speed(finishedAfter, YearHabits.BOOK_LIMITS, YearHabits.MIN_BOOKS),
            )
        }

        /**
         * The people [of] the [finished] books, most books first, then most content, then by name; the picture is the cover of their
         * most recently finished book.
         */
        private fun people(finished: List<FinishedBook>, of: (FinishedBook) -> List<String>): List<BookPersonEntry> =
            finished.flatMap { book -> of(book).map { it to book } }
                .groupBy({ it.first }, { it.second })
                .map { (name, books) -> BookPersonEntry(name, books.size, books.sumOf { it.durationMs }, books.last().bookId) }
                .sortedWith(compareByDescending<BookPersonEntry> { it.books }.thenByDescending { it.durationMs }.thenBy { it.name.lowercase() })
    }
}
