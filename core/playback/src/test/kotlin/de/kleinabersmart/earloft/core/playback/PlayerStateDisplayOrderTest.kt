package de.kleinabersmart.earloft.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PlayerStateDisplayOrderTest {

    private val queue = List(5) { QueueEntry(songId = it.toLong(), title = "Title $it", artist = "Band", albumId = null) }

    @Test
    fun `with shuffle the queue shows the played titles, the current one and the ones to come in playback order`() {
        val state = PlayerState(queue = queue, currentIndex = 2, shuffle = true, earlierIndices = listOf(4, 0), laterIndices = listOf(3, 1))

        assertEquals(listOf(4, 0, 2, 3, 1), state.displayOrder)
    }

    @Test
    fun `without shuffle the list order`() {
        val state = PlayerState(queue = queue, currentIndex = 2, earlierIndices = listOf(0, 1), laterIndices = listOf(3, 4))

        assertEquals(listOf(0, 1, 2, 3, 4), state.displayOrder)
    }

    @Test
    fun `while casting the list order, which the receiver plays`() {
        val state = PlayerState(
            queue = queue, currentIndex = 2, shuffle = true, isRemote = true, earlierIndices = listOf(0, 1), laterIndices = listOf(3, 4),
        )

        assertFalse(state.showsPlayOrder)
        assertEquals(listOf(0, 1, 2, 3, 4), state.displayOrder)
    }

    @Test
    fun `a playback order that doesn't cover the queue falls back to the list order`() {
        // Not yet updated after a title was added.
        val state = PlayerState(queue = queue, currentIndex = 2, shuffle = true, earlierIndices = listOf(0), laterIndices = listOf(3, 1))

        assertEquals(listOf(0, 1, 2, 3, 4), state.displayOrder)
    }
}
