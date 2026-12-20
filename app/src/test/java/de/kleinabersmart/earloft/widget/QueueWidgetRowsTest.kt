package de.kleinabersmart.earloft.widget

import de.kleinabersmart.earloft.core.model.Book
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.BookProgress
import de.kleinabersmart.earloft.core.model.BookWithProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueWidgetRowsTest {

    private fun episode(id: Long, durationMs: Long = 3_600_000, positionMs: Long? = null, finished: Boolean = false) = BookWithProgress(
        Book(id = id, serverId = "feed", kind = BookKind.EPISODE, title = "Episode $id", author = "Podcast", durationMs = durationMs, remoteId = "$id"),
        positionMs?.let { BookProgress(positionMs = it, durationMs = durationMs, finished = finished, updatedAt = 1) },
    )

    @Test
    fun `rows show title, podcast and the time left rounded up to the minute`() {
        val rows = queueWidgetRows(listOf(episode(1, positionMs = 600_500), episode(2)), playingId = 1)

        assertEquals(2, rows.total)
        val started = rows.rows[0]
        assertEquals("Episode 1", started.title)
        assertEquals("Podcast", started.podcast)
        assertEquals(3_000_000L, started.remainingMs)
        assertTrue(started.started)
        assertTrue(started.playing)
        val fresh = rows.rows[1]
        assertEquals(3_600_000L, fresh.remainingMs)
        assertFalse(fresh.started)
        assertFalse(fresh.playing)
    }

    @Test
    fun `a finished episode counts as unstarted, one without a duration has no time`() {
        val rows = queueWidgetRows(listOf(episode(1, positionMs = 3_600_000, finished = true), episode(2, durationMs = 0)), playingId = null)

        assertEquals(3_600_000L, rows.rows[0].remainingMs)
        assertFalse(rows.rows[0].started)
        assertNull(rows.rows[1].remainingMs)
    }

    @Test
    fun `only the first rows are shown, the count names all`() {
        val rows = queueWidgetRows((1L..30L).map { episode(it) }, playingId = null)

        assertEquals(QueueWidgetUpdater.MAX_ROWS, rows.rows.size)
        assertEquals(30, rows.total)
    }

    @Test
    fun `progress within the same minute changes nothing`() {
        val before = queueWidgetRows(listOf(episode(1, positionMs = 60_000)), playingId = 1)
        val after = queueWidgetRows(listOf(episode(1, positionMs = 75_000)), playingId = 1)

        assertEquals(before, after)
    }

    @Test
    fun `the next minute only differs in the times, a new order or a pause does not`() {
        val playing = queueWidgetRows(listOf(episode(1, positionMs = 60_000), episode(2)), playingId = 1)

        assertTrue(queueWidgetRows(listOf(episode(1, positionMs = 125_000), episode(2)), playingId = 1).differsOnlyInTimes(playing))
        assertFalse(queueWidgetRows(listOf(episode(2), episode(1, positionMs = 60_000)), playingId = 1).differsOnlyInTimes(playing))
        assertFalse(queueWidgetRows(listOf(episode(1, positionMs = 60_000), episode(2)), playingId = null).differsOnlyInTimes(playing))
        assertFalse(queueWidgetRows(listOf(episode(1, positionMs = 60_000)), playingId = 1).differsOnlyInTimes(playing))
    }
}
