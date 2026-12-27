package de.kleinabersmart.earloft.core.data.stats

import de.kleinabersmart.earloft.core.data.podcast.ChapterImages
import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import de.kleinabersmart.earloft.core.data.podcast.testFeedCredentials
import androidx.room.Room
import de.kleinabersmart.earloft.core.datasource.local.AudioFileChapters
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.podcast.PodcastSettings
import de.kleinabersmart.earloft.core.data.podcast.SubscribeResult
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.dao.DayListeningRow
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningDayEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningStatEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.Pace
import de.kleinabersmart.earloft.core.model.QueueStyle
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ArdSoundsApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class StatsRepositoryTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var stats: StatsRepository
    private lateinit var queue: EpisodeQueue
    private lateinit var feedId: String

    private val today = LocalDate.of(2026, 11, 2)
    private val noon = Instant.parse("2026-11-02T12:00:00Z").toEpochMilli()

    @Before
    fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(FEED.toResponseBody("application/rss+xml".toMediaType()))
                    .build()
            }
            .build()
        feedId = (PodcastRepository(db, db.podcastDao(), db.bookDao(), PodcastFeedApi(client), ArdSoundsApi(client), PodcastSettings(ApplicationProvider.getApplicationContext()), AudioFileChapters(ApplicationProvider.getApplicationContext()), ChapterImages(ApplicationProvider.getApplicationContext(), db.bookDao(), PodcastFeedApi(OkHttpClient())), { error("no source switch in tests") }, testFeedCredentials(db), EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())).subscribe(FEED_URL) as SubscribeResult.Added).feedId
        queue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())
        stats = StatsRepository(db.statsDao(), db.bookDao(), db.podcastDao(), queue)
    }

    @After
    fun tearDown() = db.close()

    private suspend fun bookId(guid: String) = db.bookDao().booksOf(feedId).single { it.remoteId == guid }.bookId

    @Test
    fun `listening adds up per episode and per day`() = runTest {
        val a = bookId("guid-A")

        stats.recordEpisodeListening(a, 60_000, now = noon, zone = ZoneOffset.UTC)
        stats.recordEpisodeListening(a, 30_000, now = noon + 1_000, zone = ZoneOffset.UTC)
        stats.recordEpisodeListening(bookId("guid-B"), 10_000, now = noon, zone = ZoneOffset.UTC)

        val rows = db.statsDao().all()
        assertEquals(setOf("guid-A" to 90_000L, "guid-B" to 10_000L), rows.map { it.itemKey to it.listenedMs }.toSet())
        assertEquals(setOf(ListeningStatEntity.SOURCE_APP), rows.map { it.source }.toSet())
        val days = db.statsDao().allDays()
        assertEquals(1, days.size)
        assertEquals(today.toEpochDay(), days.single().day)
        assertEquals(100_000, days.single().listenedMs)
    }

    @Test
    fun `nothing is counted for zero time or for unknown episodes`() = runTest {
        stats.recordEpisodeListening(bookId("guid-A"), 0)
        stats.recordEpisodeListening(9_999, 5_000)

        assertTrue(db.statsDao().all().isEmpty())
        assertTrue(db.statsDao().allDays().isEmpty())
    }

    @Test
    fun `episodes of a podcast that is only previewed are not counted`() = runTest {
        db.podcastDao().setSubscribed(feedId, false)

        stats.recordEpisodeListening(bookId("guid-A"), 60_000, now = noon, zone = ZoneOffset.UTC)

        assertTrue(db.statsDao().all().isEmpty())
        assertTrue(db.statsDao().allDays().isEmpty())
    }

    @Test
    fun `statistics combine counted and imported time per podcast`() = runTest {
        stats.recordEpisodeListening(bookId("guid-A"), 3_600_000, now = noon, zone = ZoneOffset.UTC)
        db.statsDao().upsertAll(
            listOf(
                ListeningStatEntity(source = ListeningStatEntity.SOURCE_IMPORTED, kind = BookKind.EPISODE, groupKey = FEED_URL, groupTitle = "Test", itemKey = "guid-A", itemTitle = "A", listenedMs = 3_600_000, lastListenedAt = 1),
                ListeningStatEntity(source = ListeningStatEntity.SOURCE_IMPORTED, kind = BookKind.EPISODE, groupKey = OLD_URL, groupTitle = "Old subscription", itemKey = "x", itemTitle = "X", listenedMs = 10_800_000, lastListenedAt = 1),
            ),
        )
        db.bookDao().upsertProgress(BookProgressEntity(bookId("guid-B"), 600_000, 600_000, finished = true, updatedAt = 1))

        val result = stats.podcastStats { today }.first()

        assertEquals(5L * 3_600_000, result.totalMs)
        assertEquals(1, result.finishedEpisodes)
        assertEquals(1, result.subscriptions)
        assertEquals(listOf("Old subscription", "Test-Podcast"), result.podcasts.map { it.title })
        assertNull(result.podcasts[0].feedId)
        assertEquals(feedId, result.podcasts[1].feedId)
        // "guid-A" counts once, even if both a counted and an imported row exist.
        assertEquals(1, result.podcasts[1].episodes)
        assertTrue(result.hasHistory)
        assertEquals(3_600_000, result.months.last().listenedMs)
        assertEquals(12, result.months.size)
    }

    @Test
    fun `an archived podcast keeps its time and finished episodes and is marked as archived`() = runTest {
        stats.recordEpisodeListening(bookId("guid-A"), 3_600_000, now = noon, zone = ZoneOffset.UTC)
        db.bookDao().upsertProgress(BookProgressEntity(bookId("guid-B"), 600_000, 600_000, finished = true, updatedAt = 1))

        db.podcastDao().setArchived(feedId, true)
        val result = stats.podcastStats { today }.first()

        assertEquals(3_600_000L, result.totalMs)
        assertEquals(1, result.finishedEpisodes)
        assertEquals(0, result.subscriptions)
        val podcast = result.podcasts.single()
        assertNull(podcast.feedId)
        assertTrue(podcast.archived)
    }

    @Test
    fun `a year counts only the days of that year`() = runTest {
        val a = bookId("guid-A")
        stats.recordEpisodeListening(a, 60_000, now = noon, zone = ZoneOffset.UTC)
        stats.recordEpisodeListening(a, 30_000, now = Instant.parse("2025-03-10T12:00:00Z").toEpochMilli(), zone = ZoneOffset.UTC)
        db.statsDao().upsertAll(
            listOf(ListeningStatEntity(source = ListeningStatEntity.SOURCE_IMPORTED, kind = BookKind.EPISODE, groupKey = FEED_URL, groupTitle = "Test", itemKey = "x", itemTitle = "X", listenedMs = 5_000, lastListenedAt = 1)),
        )

        val all = stats.podcastStats(zone = ZoneOffset.UTC) { today }.first()
        val y2025 = stats.podcastStats(2025, ZoneOffset.UTC) { today }.first()

        assertEquals(listOf(2026, 2025), all.years)
        assertEquals(95_000, all.totalMs)
        assertEquals(30_000, y2025.totalMs)
        assertEquals(listOf(30_000L), y2025.podcasts.map { it.listenedMs })
        assertEquals("Test-Podcast", y2025.podcasts.single().title)
        assertEquals(12, y2025.months.size)
        assertEquals(30_000, y2025.months[2].listenedMs)
    }

    @Test
    fun `the last days read today once, finished episodes of a later day stay out like its listening`() = runTest {
        val a = bookId("guid-A")
        val tomorrow = today.plusDays(1)
        // Midnight passes while the page is open: listened and finished on the new day.
        val tomorrowNoon = tomorrow.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        stats.recordEpisodeListening(a, 60_000, now = tomorrowNoon, zone = ZoneOffset.UTC)
        db.bookDao().upsertProgress(BookProgressEntity(a, 600_000, 600_000, finished = true, updatedAt = tomorrowNoon, finishedAt = tomorrowNoon))
        var reads = 0

        val week = stats.podcastStats(zone = ZoneOffset.UTC, recentDays = 7, today = { if (reads++ == 0) today else tomorrow }).first()

        assertEquals(7, week.days.size)
        assertEquals(today, LocalDate.ofEpochDay(week.days.last().epochDay))
        assertEquals(0, week.totalMs)
        assertEquals(0, week.finishedEpisodes)
    }

    @Test
    fun `the last days count only those days up to today, each day on its own`() = runTest {
        val a = bookId("guid-A")
        fun at(date: String) = Instant.parse("${date}T12:00:00Z").toEpochMilli()
        stats.recordEpisodeListening(a, 60_000, now = noon, zone = ZoneOffset.UTC, savedMs = 3_000)
        stats.recordEpisodeListening(a, 20_000, now = at("2026-10-27"), zone = ZoneOffset.UTC, savedMs = 1_000)
        // Day 8 back: in 30 days, not in 7.
        stats.recordEpisodeListening(a, 40_000, now = at("2026-10-26"), zone = ZoneOffset.UTC)
        // Day 31 back: in neither.
        stats.recordEpisodeListening(a, 50_000, now = at("2026-10-03"), zone = ZoneOffset.UTC)
        db.statsDao().upsertAll(
            listOf(ListeningStatEntity(source = ListeningStatEntity.SOURCE_IMPORTED, kind = BookKind.EPISODE, groupKey = FEED_URL, groupTitle = "Test", itemKey = "x", itemTitle = "X", listenedMs = 5_000, lastListenedAt = 1)),
        )
        // Finished today and before the week.
        db.bookDao().upsertProgress(BookProgressEntity(a, 600_000, 600_000, finished = true, updatedAt = noon, finishedAt = noon))
        db.bookDao().upsertProgress(
            BookProgressEntity(bookId("guid-B"), 600_000, 600_000, finished = true, updatedAt = at("2026-10-20"), finishedAt = at("2026-10-20")),
        )

        val week = stats.podcastStats(zone = ZoneOffset.UTC, today = { today }, recentDays = 7).first()
        val month = stats.podcastStats(zone = ZoneOffset.UTC, today = { today }, recentDays = 30).first()

        assertEquals(7, week.recentDays)
        assertNull(week.year)
        assertTrue(week.isPeriod)
        assertEquals(80_000, week.totalMs)
        assertEquals(4_000, week.silenceSavedMs)
        assertEquals(1, week.finishedEpisodes)
        assertEquals(listOf(80_000L), week.podcasts.map { it.listenedMs })
        assertEquals(0, week.podcasts.single().episodes)
        assertTrue(week.months.isEmpty())
        assertEquals((0L..6L).map { today.minusDays(6 - it).toEpochDay() }, week.days.map { it.epochDay })
        assertEquals(listOf(20_000L, 0, 0, 0, 0, 0, 60_000), week.days.map { it.listenedMs })
        assertTrue(week.hasHistory)
        assertEquals(listOf(2026), week.years)

        assertEquals(120_000, month.totalMs)
        assertEquals(2, month.finishedEpisodes)
        assertEquals(30, month.days.size)
        assertEquals(today, LocalDate.ofEpochDay(month.days.last().epochDay))
        assertEquals(40_000, month.days.single { it.epochDay == LocalDate.of(2026, 10, 26).toEpochDay() }.listenedMs)
    }

    @Test
    fun `the last days without listening are empty but keep the years`() = runTest {
        stats.recordEpisodeListening(bookId("guid-A"), 60_000, now = Instant.parse("2025-03-10T12:00:00Z").toEpochMilli(), zone = ZoneOffset.UTC)

        val week = stats.podcastStats(zone = ZoneOffset.UTC, today = { today }, recentDays = 7).first()

        assertEquals(0, week.totalMs)
        assertFalse(week.hasHistory)
        assertTrue(week.podcasts.isEmpty())
        assertEquals(listOf(2025), week.years)
    }

    @Test
    fun `time saved by shortening silence adds up per day and year`() = runTest {
        val a = bookId("guid-A")
        stats.recordEpisodeListening(a, 60_000, now = noon, zone = ZoneOffset.UTC, savedMs = 4_000)
        stats.recordEpisodeListening(a, 30_000, now = noon + 1_000, zone = ZoneOffset.UTC, savedMs = 2_000)
        stats.recordEpisodeListening(a, 30_000, now = Instant.parse("2025-03-10T12:00:00Z").toEpochMilli(), zone = ZoneOffset.UTC, savedMs = 1_000)

        assertEquals(7_000, stats.podcastStats(zone = ZoneOffset.UTC) { today }.first().silenceSavedMs)
        assertEquals(1_000, stats.podcastStats(2025, ZoneOffset.UTC) { today }.first().silenceSavedMs)
        // The saved time doesn't count toward the listened time.
        assertEquals(120_000, stats.podcastStats(zone = ZoneOffset.UTC) { today }.first().totalMs)
    }

    @Test
    fun `reset deletes counted and imported statistics but keeps progress`() = runTest {
        val a = bookId("guid-A")
        stats.recordEpisodeListening(a, 60_000, now = noon, zone = ZoneOffset.UTC)
        db.bookDao().upsertProgress(BookProgressEntity(a, 1_000, 600_000, finished = false, updatedAt = 1))

        stats.resetPodcastStats()

        assertTrue(db.statsDao().all().isEmpty())
        assertTrue(db.statsDao().allDays().isEmpty())
        assertFalse(stats.podcastStats { today }.first().hasHistory)
        assertEquals(1_000, db.bookDao().progress(a)!!.positionMs)
    }

    private fun day(date: String, groupKey: String, ms: Long, source: String = ListeningStatEntity.SOURCE_APP, savedMs: Long = 0) =
        ListeningDayEntity(LocalDate.parse(date).toEpochDay(), BookKind.EPISODE, groupKey, ms, savedMs, source)

    private fun utcNoon(date: String) = Instant.parse("${date}T12:00:00Z").toEpochMilli()

    @Test
    fun `the year review ranks the podcasts of the year from every device and finds the new ones`() = runTest {
        db.statsDao().upsertAll(
            listOf(
                ListeningStatEntity(source = ListeningStatEntity.SOURCE_IMPORTED, kind = BookKind.EPISODE, groupKey = OLD_URL, groupTitle = "Old subscription", itemKey = "x", itemTitle = "X", listenedMs = 1, lastListenedAt = 1),
            ),
        )
        db.statsDao().mergeDays(
            listOf(
                // The year before: only the subscribed podcast.
                day("2025-06-01", FEED_URL, 7_200_000),
                day("2026-03-02", FEED_URL, 3_600_000, savedMs = 60_000),
                day("2026-03-03", FEED_URL, 1_800_000),
                // Another device's share counts too.
                day("2026-03-03", FEED_URL, 1_800_000, source = ListeningStatEntity.deviceSource("tablet")),
                day("2026-03-04", OLD_URL, 600_000),
                day("2026-07-10", OLD_URL, 7_200_000),
                // Next year: not in this review.
                day("2027-01-01", OLD_URL, 9_999_000),
            ),
        )

        val review = stats.podcastYearReview(2026, ZoneOffset.UTC, today)!!

        assertEquals(2026, review.year)
        assertFalse(review.complete)
        assertEquals(15_000_000L, review.totalMs)
        assertEquals(60_000L, review.silenceSavedMs)
        assertEquals(7_200_000L, review.previousYearMs)
        assertEquals(2, review.podcasts)
        assertEquals(listOf("Old subscription", "Test-Podcast"), review.topPodcasts.map { it.title })
        assertEquals(listOf(7_800_000L, 7_200_000L), review.topPodcasts.map { it.listenedMs })
        assertEquals(listOf(2, 2), review.topPodcasts.map { it.days })
        assertNull(review.topPodcasts[0].feedId)
        assertEquals(feedId, review.topPodcasts[1].feedId)
        assertTrue(review.historyBeforeYear)
        assertEquals(1, review.newPodcasts)
        assertEquals(OLD_URL, review.discovery?.key)
        assertEquals(3, review.longestStreak)
        assertEquals(LocalDate.of(2026, 7, 10).toEpochDay(), review.topDay)
        assertEquals(7_200_000L, review.topDayMs)
        assertEquals(3, review.topMonth.month)
        assertEquals(12, review.months.size)
        assertEquals(7_800_000L, review.months[2].listenedMs)
        assertTrue(stats.podcastYearReview(2025, ZoneOffset.UTC, today)!!.complete)
    }

    @Test
    fun `the year review names the first and the longest episode finished in the year`() = runTest {
        stats.recordEpisodeListening(bookId("guid-A"), 60_000, now = utcNoon("2026-02-01"), zone = ZoneOffset.UTC)
        val a = bookId("guid-A")
        val b = bookId("guid-B")
        db.bookDao().upsertProgress(BookProgressEntity(a, 600_000, 600_000, finished = true, updatedAt = utcNoon("2026-05-01"), finishedAt = utcNoon("2026-05-01")))
        db.bookDao().upsertProgress(BookProgressEntity(b, 5_400_000, 5_400_000, finished = true, updatedAt = utcNoon("2026-09-01"), finishedAt = utcNoon("2026-09-01")))

        val review = stats.podcastYearReview(2026, ZoneOffset.UTC, today)!!

        assertEquals(2, review.finishedEpisodes)
        assertEquals(a, review.firstFinished?.bookId)
        assertEquals("Test-Podcast", review.firstFinished?.podcast)
        assertEquals(b, review.longestFinished?.bookId)
        assertEquals(5_400_000L, review.longestFinished?.durationMs)
        // In the first year of the history everything is new: no discoveries.
        assertFalse(review.historyBeforeYear)
        assertNull(review.discovery)
        assertNull(review.previousYearMs)
        // The longest one is left out when it is the first: the page would name it twice.
        db.bookDao().upsertProgress(BookProgressEntity(b, 5_400_000, 5_400_000, finished = true, updatedAt = utcNoon("2026-01-01"), finishedAt = utcNoon("2026-01-01")))
        val again = stats.podcastYearReview(2026, ZoneOffset.UTC, today)!!
        assertEquals(b, again.firstFinished?.bookId)
        assertNull(again.longestFinished)
        // A finished episode alone doesn't make a review.
        db.bookDao().upsertProgress(BookProgressEntity(a, 600_000, 600_000, finished = true, updatedAt = utcNoon("2024-05-01"), finishedAt = utcNoon("2024-05-01")))
        assertNull(stats.podcastYearReview(2024, ZoneOffset.UTC, today))
    }

    @Test
    fun `the year review judges speed and queue by the episodes published in the year`() = runTest {
        suspend fun episode(guid: String, published: String, heardOn: String?, listenedMs: Long = 600_000): Long {
            val id = db.bookDao().insertBook(
                BookEntity(serverId = feedId, kind = BookKind.EPISODE, remoteId = guid, title = guid, normTitle = guid, author = "Test-Podcast", durationMs = 600_000, addedAt = utcNoon(published)),
            )
            if (heardOn != null) {
                stats.recordEpisodeListening(id, listenedMs, now = utcNoon(heardOn), zone = ZoneOffset.UTC)
                db.bookDao().upsertProgress(BookProgressEntity(id, 600_000, 600_000, finished = true, updatedAt = utcNoon(heardOn), finishedAt = utcNoon(heardOn)))
            }
            return id
        }
        episode("back catalog", "2026-01-10", heardOn = "2026-03-01")
        episode("one", "2026-03-02", heardOn = "2026-03-03")
        episode("two", "2026-03-04", heardOn = "2026-03-06")
        episode("three", "2026-03-08", heardOn = "2026-03-11")
        episode("ticked off", "2026-03-09", heardOn = "2026-03-09", listenedMs = 1_000)
        episode("waiting", "2026-03-10", heardOn = null)
        queue.remove(episode("removed", "2026-03-10", heardOn = null))

        val review = stats.podcastYearReview(2026, ZoneOffset.UTC, today)!!

        assertEquals(3, review.speed?.items)
        assertEquals(2 * 86_400_000L, review.speed?.medianMs)
        assertEquals(Pace.QUICK, review.speed?.pace)
        assertEquals("one", review.speed?.fastest?.title)
        assertEquals(listOf(3, 1, 1), review.queue?.let { listOf(it.heard, it.tickedOff, it.removed) })
        assertEquals(QueueStyle.SELECTIVE, review.queue?.style)
    }

    @Test
    fun `months are the last twelve in order and fill gaps with zero`() {
        val days = listOf(
            DayListeningRow(LocalDate.of(2026, 11, 1).toEpochDay(), 1_000),
            DayListeningRow(LocalDate.of(2026, 11, 2).toEpochDay(), 2_000),
            DayListeningRow(LocalDate.of(2026, 1, 15).toEpochDay(), 500),
        )

        val months = StatsRepository.monthsOf(days, today)

        assertEquals(12, months.size)
        assertEquals(2025 to 12, months.first().year to months.first().month)
        assertEquals(2026 to 11, months.last().year to months.last().month)
        assertEquals(3_000, months.last().listenedMs)
        assertEquals(500, months.single { it.month == 1 }.listenedMs)
        assertEquals(0, months.single { it.month == 6 }.listenedMs)
    }

    private companion object {
        const val FEED_URL = "https://example.com/feed.xml"
        const val OLD_URL = "https://old.example.com/feed.xml"
        val FEED = """<rss version="2.0"><channel><title>Test-Podcast</title>
            <item><title>A</title><guid>guid-A</guid><enclosure url="https://example.com/A.mp3" type="audio/mpeg"/></item>
            <item><title>B</title><guid>guid-B</guid><enclosure url="https://example.com/B.mp3" type="audio/mpeg"/></item>
            </channel></rss>"""
    }
}
