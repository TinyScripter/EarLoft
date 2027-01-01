package de.kleinabersmart.earloft.wear.ui

import de.kleinabersmart.earloft.core.wearsync.WearRemoteBookDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the lists say below a title, and when the player gets its second page. */
class ListDetailsTest {

    @Test
    fun `the artist of most songs stands for the album`() {
        assertEquals("Ana", sharedArtist(listOf("Ana", "Ana", "Ana feat. Ben")))
        assertNull("no artist has more than half", sharedArtist(listOf("Ana", "Ben")))
        assertNull(sharedArtist(listOf("", "")))
        assertNull(sharedArtist(emptyList()))
    }

    @Test
    fun `episodes of one podcast show date and duration, a mixed list the podcast`() {
        val episode = WearRemoteBookDto(1, "Episode", "Podcast", "s", "r", publishedAt = 10, durationMs = 20)
        val ofPodcast = episode.toEntry(ofOnePodcast = true)
        assertEquals(10L, ofPodcast.publishedAt)
        assertEquals(20L, ofPodcast.durationMs)
        val mixed = episode.toEntry()
        assertNull(mixed.publishedAt)
        assertEquals("Podcast", mixed.artist)
    }

    @Test
    fun `the second page only exists for what has no room on the first`() {
        assertFalse(hasSecondPage(buttons = 3, room = 3, canStartMix = false))
        assertTrue(hasSecondPage(buttons = 3, room = 2, canStartMix = false))
        assertTrue(hasSecondPage(buttons = 3, room = 3, canStartMix = true))
    }
}
