package de.kleinabersmart.earloft.wear.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackListStateTest {

    private fun list(songs: Int, loaded: Int?) = TrackListState.Ready("Mix", songs, loaded, items = emptyList())

    @Test
    fun `a phone list can be played if it has songs, a list of the watch if some are downloaded`() {
        assertTrue(list(songs = 3, loaded = null).canPlay)
        assertFalse(list(songs = 0, loaded = null).canPlay)
        assertTrue(list(songs = 3, loaded = 1).canPlay)
        assertFalse(list(songs = 3, loaded = 0).canPlay)
    }

    @Test
    fun `only a list of the phone counts as empty there`() {
        assertTrue(list(songs = 0, loaded = null).isEmptyOnPhone)
        assertFalse(list(songs = 0, loaded = 0).isEmptyOnPhone)
    }
}
