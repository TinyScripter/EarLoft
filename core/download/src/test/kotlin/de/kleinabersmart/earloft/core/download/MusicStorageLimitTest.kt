package de.kleinabersmart.earloft.core.download

import org.junit.Assert.assertEquals
import org.junit.Test

class MusicStorageLimitTest {

    private val strength = { pin: String ->
        when {
            pin.startsWith("server:") -> 2
            pin == "auto-albums" -> 1
            else -> 0
        }
    }

    private fun wish(pin: String, vararg songs: Pair<Long, Long>) = AutomationWish(pin, songs.map { (id, bytes) -> SizedSong(id, bytes) })

    @Test
    fun `takes the automations in their order up to the first song that does not fit`() {
        val plan = planMusicLimit(
            listOf(wish("favorites", 1L to 40, 2L to 40), wish("auto-albums", 3L to 30, 4L to 5), wish("server:home", 5L to 1)),
            fixed = emptySet(),
            budgetBytes = 100,
            strength = strength,
        )

        // Song 3 doesn't fit any more; the smaller ones after it don't fill the gap.
        assertEquals(listOf(1L, 2L), plan.keys.toList())
    }

    @Test
    fun `a song several automations want counts once and belongs to the strongest`() {
        val plan = planMusicLimit(
            listOf(wish("favorites", 1L to 50), wish("auto-albums", 1L to 50, 2L to 50), wish("server:home", 2L to 50)),
            fixed = emptySet(),
            budgetBytes = 100,
            strength = strength,
        )

        assertEquals(mapOf(1L to "auto-albums", 2L to "server:home"), plan)
        assertEquals(listOf(1L, 2L), plan.keys.toList())
    }

    @Test
    fun `fixed songs are left out and cost nothing`() {
        val plan = planMusicLimit(
            listOf(wish("favorites", 1L to 80, 2L to 80)),
            fixed = setOf(1L),
            budgetBytes = 100,
            strength = strength,
        )

        assertEquals(mapOf(2L to "favorites"), plan)
    }

    @Test
    fun `nothing when the user's own downloads already take the room`() {
        val plan = planMusicLimit(listOf(wish("favorites", 1L to 1)), fixed = emptySet(), budgetBytes = -5, strength = strength)

        assertEquals(emptyMap<Long, String>(), plan)
    }
}
