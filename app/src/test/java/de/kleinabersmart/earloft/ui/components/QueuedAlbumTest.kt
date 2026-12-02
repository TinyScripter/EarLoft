package de.kleinabersmart.earloft.ui.components

import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.QueueEntry
import de.kleinabersmart.earloft.core.playback.SpokenEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueuedAlbumTest {

    private fun entry(songId: Long, albumId: Long?) = QueueEntry(songId, "Song $songId", "Artist", albumId)

    private fun state(vararg entries: QueueEntry, current: Int = 0) =
        PlayerState(current = entries.getOrNull(current), queue = entries.toList(), currentIndex = current)

    @Test
    fun `a queue of only this album is the album`() {
        assertEquals(7L, state(entry(1, 7), entry(2, 7), entry(3, 7), current = 1).queuedAlbumId())
    }

    @Test
    fun `a playlist standing on a song of the album is not the album`() {
        assertNull(state(entry(1, 3), entry(2, 7), entry(3, 9), current = 1).queuedAlbumId())
    }

    @Test
    fun `the endless mix appended behind the album's last track keeps it the album`() {
        assertEquals(7L, state(entry(1, 7), entry(2, 7), entry(3, 3), entry(4, 9), current = 1).queuedAlbumId())
    }

    @Test
    fun `once the mix behind the album plays, the album is no longer loaded`() {
        assertNull(state(entry(1, 7), entry(2, 7), entry(3, 3), entry(4, 9), current = 2).queuedAlbumId())
    }

    @Test
    fun `a song of another album in between is no longer the album`() {
        assertNull(state(entry(1, 7), entry(2, 3), entry(3, 7), current = 0).queuedAlbumId())
    }

    @Test
    fun `a playlist that begins with some songs of the album does not hold the whole album`() {
        // review5 8.16 U4: it looks like the album with the mix behind it.
        val playlist = state(entry(1, 7), entry(2, 7), entry(5, 3), entry(6, 9), current = 0)
        assertEquals(7L, playlist.queuedAlbumId())
        assertFalse(playlist.holdsWholeAlbum(listOf(1L, 2L, 3L, 4L)))
        assertTrue(playlist.holdsWholeAlbum(listOf(1L, 2L)))
        assertTrue("cast with shuffle: in any order", state(entry(2, 7), entry(1, 7)).holdsWholeAlbum(listOf(1L, 2L)))
        assertFalse(PlayerState().holdsWholeAlbum(emptyList()))
    }

    @Test
    fun `songs without album, an empty queue and a loaded book count as no album`() {
        assertNull(state(entry(1, null), entry(2, null)).queuedAlbumId())
        assertNull(PlayerState().queuedAlbumId())
        assertNull(
            state(entry(1, 7)).copy(spoken = SpokenEntry(bookId = 4, trackIndex = 0, title = "Book", author = "Author"))
                .queuedAlbumId(),
        )
    }

    @Test
    fun `while casting a long album counts by the whole queue, not the receiver's window`() {
        // review6 X69: the receiver holds 50 of 60 titles, the rest waits on the phone.
        val album = (1L..60L).toList()
        val window = state(*album.take(50).map { entry(it, 7) }.toTypedArray())
        assertFalse("The window alone isn't the album", window.holdsWholeAlbum(album))
        assertTrue(holdsWholeAlbum(queueSongIds = album, albumSongIds = album, playable = album.toSet()))
        assertTrue("with the mix behind it", holdsWholeAlbum(album + listOf(100L, 101L), album, album.toSet()))
    }

    @Test
    fun `while casting a song that can't be cast is no gap in the album`() {
        val album = listOf(1L, 2L, 3L, 4L)
        val castable = setOf(1L, 2L, 4L)
        assertTrue(holdsWholeAlbum(queueSongIds = listOf(1L, 2L, 4L), albumSongIds = album, playable = castable))
        assertTrue("in any order (shuffle)", holdsWholeAlbum(listOf(4L, 1L, 2L), album, castable))
    }

    @Test
    fun `while casting a playlist that begins with some songs of the album is still not the album`() {
        val album = listOf(1L, 2L, 3L, 4L)
        assertFalse(holdsWholeAlbum(queueSongIds = listOf(1L, 2L, 50L, 51L), albumSongIds = album, playable = album.toSet()))
        assertFalse("a castable song is missing", holdsWholeAlbum(listOf(1L, 2L, 4L), album, setOf(1L, 2L, 3L, 4L)))
        assertFalse("nothing of the album can be cast", holdsWholeAlbum(emptyList(), album, emptySet()))
    }
}
