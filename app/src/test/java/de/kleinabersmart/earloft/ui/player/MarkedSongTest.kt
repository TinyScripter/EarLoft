package de.kleinabersmart.earloft.ui.player

import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.QueueEntry
import de.kleinabersmart.earloft.core.playback.SpokenEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarkedSongTest {

    private val song = QueueEntry(songId = 7, title = "Song", artist = "Artist", albumId = 1)

    @Test
    fun `the song in the player is marked, playing or paused`() {
        assertEquals(7L, PlayerState(current = song, isPlaying = true).markedSongId())
        assertEquals(7L, PlayerState(current = song, isPlaying = false).markedSongId())
    }

    @Test
    fun `nothing is marked without a song or while a book is loaded`() {
        assertNull(PlayerState().markedSongId())
        assertNull(PlayerState(current = song, spoken = SpokenEntry(bookId = 4, trackIndex = 0, title = "Book", author = "Author")).markedSongId())
    }
}
