package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.database.dao.EpisodeAudio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpisodeMatcherTest {

    @Test
    fun `an address matches without scheme and query, and by its file name`() {
        val matcher = EpisodeMatcher(listOf(EpisodeAudio("a", "https://cdn.example/a.mp3?ref=feed"), EpisodeAudio("b", "https://cdn.example/b.mp3")))

        assertEquals("a", matcher.match(null, "http://cdn.example/a.mp3?token=1"))
        assertEquals("b", matcher.match(null, "https://tracker.example/x/b.mp3"))
        assertEquals("b", matcher.match("b", "https://cdn.example/a.mp3"))
        assertNull(matcher.match(null, "https://cdn.example/c.mp3"))
    }

    @Test
    fun `episodes that differ only in the query are matched by the whole address or not at all`() {
        val matcher = EpisodeMatcher(listOf(EpisodeAudio("a", "https://cdn.example/play?id=1"), EpisodeAudio("b", "https://cdn.example/play?id=2")))

        assertEquals("a", matcher.match(null, "https://cdn.example/play?id=1"))
        // Once the progress of another episode ended up at the last one.
        assertNull(matcher.match(null, "https://cdn.example/play?id=3"))
        assertNull(matcher.match(null, "https://cdn.example/play?id=1&token=x"))
    }
}
