package de.kleinabersmart.earloft.ui.home

import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.QueueEntry
import de.kleinabersmart.earloft.core.playback.SavedMusicQueue
import de.kleinabersmart.earloft.core.playback.SpokenEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpNextTest {

    private fun entry(id: Long) = QueueEntry(songId = id, title = "Title $id", artist = "Band", albumId = null)

    private val queue = List(30) { entry(it.toLong()) }

    @Test
    fun `starts with the current song and keeps the queue positions`() {
        val rows = upNext(PlayerState(current = queue[5], queue = queue, currentIndex = 5))

        assertEquals(5, rows.first().index)
        assertEquals(queue[5], rows.first().entry)
        assertEquals((5 until 25).toList(), rows.map { it.index })
    }

    @Test
    fun `with shuffle the row follows the playback order`() {
        val five = queue.take(5)
        val state = PlayerState(
            current = five[2], queue = five, currentIndex = 2, shuffle = true, earlierIndices = listOf(4), laterIndices = listOf(0, 3, 1),
        )

        assertEquals(listOf(2, 0, 3, 1), upNext(state).map { it.index })
    }

    @Test
    fun `the saved music queue follows its saved shuffle order`() {
        val rows = upNext(SavedMusicQueue(queue.take(4), index = 1, order = listOf(3, 1, 0, 2)))

        assertEquals(listOf(1, 0, 2), rows.map { it.index })
    }

    @Test
    fun `the same song twice gets two rows`() {
        val twice = listOf(entry(1), entry(1))
        val rows = upNext(PlayerState(current = twice[0], queue = twice, currentIndex = 0))

        assertEquals(listOf(0, 1), rows.map { it.index })
    }

    @Test
    fun `nothing while no music plays`() {
        assertTrue(upNext(PlayerState()).isEmpty())
        assertTrue(upNext(PlayerState(spoken = SpokenEntry(1, 0, "Book", "Author"), queue = queue, currentIndex = 0)).isEmpty())
    }

    @Test
    fun `the saved music queue starts with its saved song and keeps the positions`() {
        val rows = upNext(SavedMusicQueue(queue, index = 27))

        assertEquals(listOf(27, 28, 29), rows.map { it.index })
        assertEquals(queue[27], rows.first().entry)
    }
}
