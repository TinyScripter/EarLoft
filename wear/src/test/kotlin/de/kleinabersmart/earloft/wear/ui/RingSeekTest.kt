package de.kleinabersmart.earloft.wear.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RingSeekTest {

    @Test
    fun `start and end of the ring`() {
        assertEquals(0f, ringProgress(295f), 0.001f)
        assertEquals(1f, ringProgress(245f), 0.001f)
    }

    @Test
    fun `the phone's ring with its wider gap has its own start and end`() {
        assertEquals(0f, ringProgress(305f, arc = RingArc.PHONE), 0.001f)
        assertEquals(1f, ringProgress(235f, arc = RingArc.PHONE), 0.001f)
        assertEquals(0.5f, ringProgress(90f, arc = RingArc.PHONE), 0.001f) // six o'clock
        assertEquals(1f, ringProgress(240f, previous = 0.9f, arc = RingArc.PHONE), 0.001f)
        assertEquals(0f, ringProgress(300f, previous = 0.1f, arc = RingArc.PHONE), 0.001f)
    }

    @Test
    fun `points on the ring clockwise`() {
        assertEquals(0.2097f, ringProgress(0f), 0.001f) // three o'clock
        assertEquals(0.5f, ringProgress(90f), 0.001f) // six o'clock
        assertEquals(0.7903f, ringProgress(180f), 0.001f) // nine o'clock
    }

    @Test
    fun `without a previous value the gap at the top belongs to the nearer side`() {
        assertEquals(1f, ringProgress(255f), 0.001f)
        assertEquals(0f, ringProgress(285f), 0.001f)
    }

    @Test
    fun `in the gap dragging stays on the side it came from`() {
        assertEquals(1f, ringProgress(270f, previous = 0.9f), 0.001f)
        assertEquals(0f, ringProgress(270f, previous = 0.1f), 0.001f)
    }

    @Test
    fun `a jump across the gap does not become a jump in the song`() {
        // The finger drags from 95 % to just past the gap (2 %): stay at the end instead of jumping to the start.
        assertEquals(1f, ringProgress(301.2f, previous = 0.95f), 0.001f)
        assertEquals(0f, ringProgress(240f, previous = 0.05f), 0.001f)
    }

    @Test
    fun `normal movement follows the finger`() {
        assertEquals(0.5f, ringProgress(90f, previous = 0.45f), 0.001f)
    }

    @Test
    fun `a mostly rightward movement in the upper half is the back swipe, never seeking`() {
        val top = Offset(0f, -90f)
        assertTrue(isBackSwipe(Offset(30f, 0f), top))
        assertTrue(isBackSwipe(Offset(30f, -20f), top))
        assertTrue(isBackSwipe(Offset(30f, 0f), from = Offset(-90f, 0f)))
        assertFalse(isBackSwipe(Offset(20f, 30f), top))
        assertFalse(isBackSwipe(Offset(-30f, 0f), top))
    }

    @Test
    fun `at the bottom of the ring a rightward movement rewinds instead of going back`() {
        // review4 8.6 Y31: along the bottom of the ring, backwards is to the right.
        assertFalse(isBackSwipe(Offset(30f, 0f), from = Offset(-20f, 90f)))
    }

    @Test
    fun `time is formatted as minutes and seconds`() {
        assertEquals("0:00", formatPosition(0))
        assertEquals("1:05", formatPosition(65_000))
        assertEquals("1:02:05", formatPosition(3_725_000))
        assertEquals("0:00", formatPosition(-5_000))
    }

    @Test
    fun `a step of the screen reader counts from the real position`() {
        // 180 s song at 0:29, still told as 0:00: a step forward (9 s) led back to 0:09.
        assertEquals(38_000, spokenStepTarget(9_000, spokenMs = 0, positionMs = 29_000, durationMs = 180_000))
        assertEquals(49_000, spokenStepTarget(21_000, spokenMs = 30_000, positionMs = 58_000, durationMs = 180_000))
        assertEquals("not past the end", 180_000, spokenStepTarget(159_000, spokenMs = 150_000, positionMs = 178_000, durationMs = 180_000))
        assertEquals("a position of its own", 90_000, spokenStepTarget(90_000, spokenMs = 0, positionMs = 29_000, durationMs = 180_000))
    }
}
