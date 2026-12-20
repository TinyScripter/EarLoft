package de.kleinabersmart.earloft.clip

import de.kleinabersmart.earloft.core.data.share.SharePosition
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipRangeTest {

    private val hour = 3_600_000L

    @Test
    fun `a clip starts at the position and lasts 30 seconds, near the end it reaches back`() {
        assertEquals(ClipRange(60_000, 90_000, hour), ClipRange.from(60_000, hour))
        assertEquals(ClipRange(hour - 30_000, hour, hour), ClipRange.from(hour - 10_000, hour))
        assertEquals(ClipRange(0, 20_000, 20_000), ClipRange.from(5_000, 20_000))
    }

    @Test
    fun `moving one end past the other or beyond the longest clip moves the other along`() {
        val clip = ClipRange.from(60_000, hour)

        assertEquals(ClipRange(95_000, 96_000, hour), clip.withStart(95_000))
        assertEquals(ClipRange(49_000, 50_000, hour), clip.withEnd(50_000))
        assertEquals(ClipRange(hour - ClipRange.MAX_MS, hour, hour), clip.withEnd(hour))
        assertEquals(ClipRange(0, 90_000, hour), clip.withStart(-5_000))
        assertEquals(ClipRange(hour - ClipRange.MIN_MS, hour, hour), clip.withStart(hour))
        assertEquals(ClipRange(hour - ClipRange.MAX_MS, hour, hour), clip.withStart(hour - ClipRange.MAX_MS).withEnd(hour + 5_000))
    }

    @Test
    fun `the link of a clip carries both ends in whole seconds`() {
        assertEquals("754", SharePosition(754_400, "from 12:34").timeFragment())
        assertEquals("754,785", SharePosition(754_400, "clip", endMs = 784_200).timeFragment())
    }
}
