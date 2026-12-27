package de.kleinabersmart.earloft.core.data.stats

import de.kleinabersmart.earloft.core.database.dao.YearEpisodeRow
import de.kleinabersmart.earloft.core.model.Pace
import de.kleinabersmart.earloft.core.model.QueueOrder
import de.kleinabersmart.earloft.core.model.QueueStyle
import de.kleinabersmart.earloft.core.model.SpeedEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The habits of the year reviews: how soon something new is heard, and what becomes of the podcast queue. */
class YearHabitsTest {

    private val hour = 3_600_000L
    private val day = 24 * hour
    private val yearEnd = 365 * day
    private val sinceStart = mapOf(FEED to 0L)

    private fun entry(took: Long) = SpeedEntry(took, "T$took", null, null, took)

    /** Published on day [on], finished [after] later with [listened] of its hour. */
    private fun heard(id: Long, on: Long, after: Long, listened: Long = hour, feed: String = FEED) = YearEpisodeRow(
        id, feed, "E$id", "Podcast", null, publishedAt = on * day, durationMs = hour,
        finished = true, finishedAt = on * day + after, positionMs = hour, listenedMs = listened,
    )

    private fun open(id: Long, on: Long, position: Long = 0) = YearEpisodeRow(
        id, FEED, "E$id", "Podcast", null, publishedAt = on * day, durationMs = hour,
        finished = false, finishedAt = 0, positionMs = position, listenedMs = position,
    )

    @Test
    fun `the median decides the pace, not one forgotten album`() {
        val speed = YearHabits.speed(listOf(entry(2 * day), entry(300 * day), entry(3 * day)), YearHabits.MUSIC_LIMITS)!!
        assertEquals(3 * day, speed.medianMs)
        assertEquals(Pace.QUICK, speed.pace)
        assertEquals(3, speed.items)
        assertEquals(2 * day, speed.fastest.tookMs)
    }

    @Test
    fun `an even number takes the middle of both, the limits belong to the faster pace`() {
        assertEquals(3 * hour, YearHabits.speed(listOf(entry(hour), entry(2 * hour), entry(4 * hour), entry(9 * day)), YearHabits.PODCAST_LIMITS)!!.medianMs)
        fun pace(ms: Long) = YearHabits.speed(List(3) { entry(ms) }, YearHabits.PODCAST_LIMITS)!!.pace
        assertEquals(Pace.INSTANT, pace(day))
        assertEquals(Pace.QUICK, pace(3 * day))
        assertEquals(Pace.RELAXED, pace(14 * day))
        assertEquals(Pace.SLOW, pace(14 * day + 1))
    }

    @Test
    fun `too few items are no speed`() {
        assertNull(YearHabits.speed(listOf(entry(day), entry(day)), YearHabits.MUSIC_LIMITS))
        assertNull(YearHabits.speed(emptyList(), YearHabits.BOOK_LIMITS, minItems = 0))
        assertEquals(2, YearHabits.speed(listOf(entry(day), entry(day)), YearHabits.BOOK_LIMITS, YearHabits.MIN_BOOKS)!!.items)
    }

    @Test
    fun `the podcast speed leaves out ticked off episodes, the back catalog and unknown podcasts`() {
        val episodes = listOf(
            heard(1, on = 20, after = 2 * hour),
            heard(2, on = 21, after = 4 * hour),
            heard(3, on = 22, after = 6 * hour),
            heard(4, on = 23, after = hour, listened = 60_000), // marked as played after a minute
            heard(5, on = 5, after = 100 * day), // published before the podcast was first heard
            heard(6, on = 24, after = 50 * day, feed = "other"),
            heard(7, on = 360, after = 10 * day), // finished after the year
        )
        val speed = YearHabits.podcastSpeed(episodes, mapOf(FEED to 10 * day), yearEnd)!!
        assertEquals(3, speed.items)
        assertEquals(4 * hour, speed.medianMs)
        assertEquals(Pace.INSTANT, speed.pace)
        assertEquals("Podcast", speed.fastest.subtitle)
    }

    @Test
    fun `hearing everything in order`() {
        val episodes = (1L..9).map { heard(it, on = it, after = day) } + open(10, on = 10) + open(11, on = 11, position = 60_000)
        val queue = YearHabits.queue(episodes, sinceStart, removed = emptySet(), yearEnd)!!
        assertEquals(9, queue.heard)
        assertEquals(0, queue.skipped)
        // One is waiting and doesn't count, one is started.
        assertEquals(1, queue.started)
        assertEquals(QueueStyle.COMPLETIST, queue.style)
        assertEquals(QueueOrder.IN_ORDER, queue.order)
    }

    @Test
    fun `ticked off and removed episodes are skipped`() {
        val episodes = (1L..3).map { heard(it, on = it, after = day) } +
            (4L..5).map { heard(it, on = it, after = day, listened = 0) } +
            open(6, on = 6) + open(7, on = 7, position = 60_000)
        val queue = YearHabits.queue(episodes, sinceStart, removed = setOf(1, 6, 7), yearEnd)!!
        // The first was removed at some point but heard after all.
        assertEquals(3, queue.heard)
        assertEquals(2, queue.tickedOff)
        assertEquals(2, queue.removed)
        assertEquals(0, queue.started)
        assertEquals(QueueStyle.SKIPPER, queue.style)
        // Three heard episodes say nothing about their order.
        assertNull(queue.order)
        assertEquals(QueueStyle.SELECTIVE, YearHabits.queue(episodes, sinceStart, removed = emptySet(), yearEnd)!!.style)
    }

    @Test
    fun `the newest first and too few episodes`() {
        // Published on days 1 to 7, finished backwards from day 20 on.
        val episodes = (1L..7).map { heard(it, on = it, after = (30 - 2 * it) * day) }
        assertEquals(QueueOrder.NEWEST_FIRST, YearHabits.queue(episodes, sinceStart, emptySet(), yearEnd)!!.order)
        assertNull(YearHabits.queue(episodes.take(4), sinceStart, emptySet(), yearEnd))
    }

    private companion object {
        const val FEED = "https://example.com/feed.xml"
    }
}
