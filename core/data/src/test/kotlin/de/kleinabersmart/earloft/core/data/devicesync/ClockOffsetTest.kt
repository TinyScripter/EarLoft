package de.kleinabersmart.earloft.core.data.devicesync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockOffsetTest {

    @Test
    fun `a clock within the tolerance counts as right`() {
        val clock = ClockOffset()
        clock.sample(serverTimeMs = 10_000, deviceTimeMs = 9_000)
        assertEquals(0, clock.offsetMs)
        assertEquals(5_000, clock.correct(5_000))
    }

    @Test
    fun `the median ignores a single outlier`() {
        val clock = ClockOffset()
        listOf(60_000L, 60_000L, 600_000L, 60_000L, 61_000L).forEach { clock.sample(serverTimeMs = it + 1_000_000, deviceTimeMs = 1_000_000) }
        assertEquals(60_500, clock.offsetMs)
        assertFalse(clock.isFarOff)
        assertEquals(160_500, clock.correct(100_000))
    }

    @Test
    fun `a clock far behind is reported`() {
        val clock = ClockOffset()
        clock.sample(serverTimeMs = 0, deviceTimeMs = 10 * 60_000)
        assertTrue(clock.isFarOff)
        assertEquals(-599_500, clock.offsetMs)
    }

    @Test
    fun `the offset of an earlier run counts until a server has answered`() {
        val clock = ClockOffset()
        clock.restore(-600_000)
        assertEquals(-600_000, clock.offsetMs)
        // It corrects the times, but the hint waits for a server: the clock may have been set right since (review6 9.3, X20).
        assertFalse(clock.isFarOff)
        assertEquals(400_000, clock.correct(1_000_000))

        clock.sample(serverTimeMs = 10_000, deviceTimeMs = 9_000)
        assertEquals(0, clock.offsetMs)
        assertFalse(clock.isFarOff)

        // Measured in this process: an old value no longer replaces it.
        clock.restore(-600_000)
        assertEquals(0, clock.offsetMs)
    }

    @Test
    fun `only the last samples count`() {
        val clock = ClockOffset()
        repeat(ClockOffset.WINDOW) { clock.sample(serverTimeMs = 100_000, deviceTimeMs = 0) }
        repeat(ClockOffset.WINDOW) { clock.sample(serverTimeMs = 0, deviceTimeMs = 0) }
        assertEquals(0, clock.offsetMs)
    }
}
