package de.kleinabersmart.earloft.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.dao.DayListeningRow
import de.kleinabersmart.earloft.core.database.dao.StatsDao
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.SpokenServerEntity
import kotlinx.coroutines.flow.first
import de.kleinabersmart.earloft.core.database.entity.ListeningDayEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningStatEntity
import de.kleinabersmart.earloft.core.model.BookKind
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Listening time per entry and per day: added up, cleared per kind and replaced per subscription. */
@RunWith(RobolectricTestRunner::class)
class StatsDaoTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var dao: StatsDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.statsDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun stat(kind: BookKind, group: String, item: String, ms: Long, at: Long, title: String = item) = ListeningStatEntity(
        source = ListeningStatEntity.SOURCE_APP, kind = kind, groupKey = group, groupTitle = group, itemKey = item, itemTitle = title,
        listenedMs = ms, lastListenedAt = at,
    )

    private suspend fun stats() = dao.listenedSince(ListeningStatEntity.SOURCE_APP, 0).associateBy { it.itemKey }

    private suspend fun days() = dao.allDays().associate { (it.day to it.groupKey) to (it.listenedMs to it.savedMs) }

    @Test
    fun `listening adds up per entry and per day, with the latest title and time`() = runTest {
        dao.addListening(stat(BookKind.EPISODE, "feed", "e1", ms = 60_000, at = 1_000), day = 100, savedMs = 5_000)
        dao.addListening(stat(BookKind.EPISODE, "feed", "e1", ms = 30_000, at = 2_000, title = "e1 (renamed)"), day = 100, savedMs = 1_000)
        dao.addListening(stat(BookKind.EPISODE, "feed", "e1", ms = 10_000, at = 3_000), day = 101)
        dao.addListening(stat(BookKind.EPISODE, "feed", "e2", ms = 20_000, at = 4_000), day = 101)

        val e1 = stats().getValue("e1")
        assertEquals(100_000L, e1.listenedMs)
        assertEquals(3_000L, e1.lastListenedAt)
        assertEquals(20_000L, stats().getValue("e2").listenedMs)
        assertEquals(
            mapOf((100L to "feed") to (90_000L to 6_000L), (101L to "feed") to (30_000L to 0L)),
            days(),
        )
    }

    @Test
    fun `deleting a source takes its stats and days and nothing else`() = runTest {
        val copy = ListeningStatEntity.deviceSource("me")
        dao.addListening(stat(BookKind.EPISODE, "feed", "e1", ms = 60_000, at = 1), day = 100)
        dao.addListening(stat(BookKind.EPISODE, "feed", "e1", ms = 60_000, at = 1).copy(source = copy), day = 100)

        dao.deleteSource(copy)

        assertEquals(setOf("e1"), stats().keys)
        assertEquals(listOf(ListeningStatEntity.SOURCE_APP), dao.all().map { it.source })
        assertEquals(listOf(ListeningStatEntity.SOURCE_APP), dao.allDays().map { it.source })
    }

    @Test
    fun `clearing one kind keeps the other`() = runTest {
        dao.addListening(stat(BookKind.EPISODE, "feed", "e1", ms = 60_000, at = 1), day = 100)
        dao.addListening(stat(BookKind.BOOK, "abs", "b1", ms = 30_000, at = 1), day = 100)

        dao.clear(BookKind.EPISODE)

        assertEquals(setOf("b1"), stats().keys)
        assertEquals(setOf(100L to "abs"), days().keys)
    }

    @Test
    fun `the numbers of the shown books leave out a switched-off server and a deselected library`() = runTest {
        val books = db.bookDao()
        books.upsertServer(SpokenServerEntity(serverId = "on", name = "On", baseUrl = "https://on.example", hiddenLibraries = "hidden"))
        books.upsertServer(SpokenServerEntity(serverId = "off", name = "Off", baseUrl = "https://off.example", enabled = false))
        suspend fun finishedBook(server: String, remoteId: String, library: String? = null): Long {
            val entity = BookEntity(serverId = server, remoteId = remoteId, title = remoteId, normTitle = remoteId, author = "", durationMs = 0)
            val id = books.upsertBook(entity.copy(libraryId = library))
            books.upsertProgress(BookProgressEntity(bookId = id, positionMs = 0, durationMs = 0, finished = true, updatedAt = 500, finishedAt = 500))
            return id
        }
        finishedBook("on", "shown", library = "lib")
        finishedBook("on", "deselected", library = "hidden")
        finishedBook("off", "switched-off")
        finishedBook("local-books", "device")
        dao.addListening(stat(BookKind.BOOK, "on", "shown", ms = 60_000, at = 1), day = 100, savedMs = 1_000)
        dao.addListening(stat(BookKind.BOOK, "off", "switched-off", ms = 30_000, at = 1), day = 100, savedMs = 2_000)
        dao.addListening(stat(BookKind.BOOK, "local-books", "device", ms = 10_000, at = 1), day = 101)
        dao.addListening(stat(BookKind.BOOK, "removed-server", "gone", ms = 5_000, at = 1), day = 101)

        assertEquals(2, dao.observeShownFinishedBooksBetween(0, 1_000).first())
        assertEquals(0, dao.observeShownFinishedBooksBetween(501, 1_000).first())
        assertEquals(4, dao.observeFinishedBetween(BookKind.BOOK, 0, 1_000).first())
        assertEquals(75_000L, dao.observeShownBookTotalMs().first())
        assertEquals(listOf("shown", "device", "gone"), dao.observeShownBookTopItems(10).first().map { it.itemKey })
        assertEquals(
            listOf(DayListeningRow(100, 60_000, 1_000), DayListeningRow(101, 15_000, 0)),
            dao.observeShownBookDays().first().sortedBy { it.day },
        )

        // Switched on again, its numbers are back.
        books.upsertServer(SpokenServerEntity(serverId = "off", name = "Off", baseUrl = "https://off.example"))
        assertEquals(3, dao.observeShownFinishedBooksBetween(0, 1_000).first())
        assertEquals(105_000L, dao.observeShownBookTotalMs().first())
    }

    @Test
    fun `switching a subscription's source replaces exactly its numbers`() = runTest {
        dao.addListening(stat(BookKind.EPISODE, "old-feed", "e1", ms = 60_000, at = 1), day = 100)
        dao.addListening(stat(BookKind.EPISODE, "other", "x1", ms = 10_000, at = 1), day = 100)

        dao.replaceGroups(
            listOf("old-feed"),
            listOf(stat(BookKind.EPISODE, "new-feed", "e1", ms = 60_000, at = 1)),
            listOf(ListeningDayEntity(100, BookKind.EPISODE, "new-feed", 60_000)),
        )

        assertEquals(setOf("new-feed", "other"), stats().values.mapTo(HashSet()) { it.groupKey })
        assertEquals(setOf(100L to "new-feed", 100L to "other"), days().keys)
        assertTrue(dao.statsOfGroups(listOf("old-feed")).isEmpty())
    }
}
