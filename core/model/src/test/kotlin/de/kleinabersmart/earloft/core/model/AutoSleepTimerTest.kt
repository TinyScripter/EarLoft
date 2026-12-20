package de.kleinabersmart.earloft.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSleepTimerTest {

    private fun at(hour: Int, minute: Int = 0) = hour * 60 + minute

    @Test
    fun `a window past midnight covers the late evening and the early morning`() {
        val timer = AutoSleepTimer(enabled = true, fromMinute = at(22), untilMinute = at(6))

        assertTrue(timer.covers(at(22)))
        assertTrue(timer.covers(at(23, 59)))
        assertTrue(timer.covers(at(0)))
        assertTrue(timer.covers(at(5, 59)))
        assertFalse(timer.covers(at(6)))
        assertFalse(timer.covers(at(12)))
        assertFalse(timer.covers(at(21, 59)))
    }

    @Test
    fun `a window within one day covers only its hours`() {
        val timer = AutoSleepTimer(enabled = true, fromMinute = at(13), untilMinute = at(15, 30))

        assertTrue(timer.covers(at(13)))
        assertTrue(timer.covers(at(15, 29)))
        assertFalse(timer.covers(at(15, 30)))
        assertFalse(timer.covers(at(12, 59)))
        assertFalse(timer.covers(at(23)))
    }

    @Test
    fun `the same start and end cover the whole day`() {
        val timer = AutoSleepTimer(enabled = true, fromMinute = at(20), untilMinute = at(20))

        assertTrue(timer.covers(at(0)))
        assertTrue(timer.covers(at(12)))
        assertTrue(timer.covers(at(20)))
    }
}
