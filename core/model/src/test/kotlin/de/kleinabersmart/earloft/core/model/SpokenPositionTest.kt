package de.kleinabersmart.earloft.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenPositionTest {
    private val position = SpokenPosition()

    private fun playing(positionMs: Long) = position.next(positionMs, playing = true, dragging = false)

    @Test
    fun `while playing the spoken position only follows every thirty seconds`() {
        val spoken = (0L..65_000L step 1_000).map(::playing).distinct()

        assertEquals(listOf(0L, 30_000L, 60_000L), spoken)
    }

    @Test
    fun `a seek forward or back is spoken at once`() {
        playing(20_000)
        playing(21_000)

        assertEquals(31_000, playing(31_000))
        assertEquals(21_000, playing(21_000))
    }

    @Test
    fun `dragging is exact and playing goes on from there`() {
        playing(20_000)

        assertEquals(22_000, position.next(22_000, playing = true, dragging = true))
        assertEquals(22_000, playing(23_000))
    }

    @Test
    fun `pausing makes the position exact`() {
        playing(20_000)
        playing(24_000)

        assertEquals(24_000, position.next(24_000, playing = false, dragging = false))
    }
}
