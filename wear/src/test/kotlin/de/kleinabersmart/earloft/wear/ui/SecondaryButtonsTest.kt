package de.kleinabersmart.earloft.wear.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Placement of the small buttons below play/pause, in pixels at density 2 as on the emulators: small round watch 384 px (192 dp, like a
 * 41 mm Pixel Watch), large round watch 454 px. Sizes as in [NowPlayingScreen]: play/pause 64 dp, skip buttons 52 dp, small buttons 40 dp,
 * touch areas 48 dp.
 */
class SecondaryButtonsTest {

    private fun geometry(screenPx: Float, pageIndicator: Boolean = false) = SecondaryGeometry(
        coverRadius = screenPx / 2 - 28f,
        badgeRadius = screenPx / 2 - 10f - 4f,
        badgeBottom = screenPx / 2 - if (pageIndicator) 28f else 0f,
        playHalf = 64f,
        skipCenterX = 64f + 4f + 52f,
        skipHalf = 52f,
        rowGap = 20f,
        spacing = 16f,
        clearance = 8f,
        maxSize = 80f,
        minSize = 64f,
        sizeStep = 4f,
        touchSize = 96f,
    )

    private val small = geometry(384f)
    private val large = geometry(454f)

    @Test
    fun `on a large watch three buttons stay a straight row of full size`() {
        val placement = placeSecondaryButtons(3, large)

        assertEquals(80f, placement.size)
        assertEquals(listOf(-96f, 0f, 96f), placement.centers.map { it.x })
        assertTrue(placement.centers.all { it.y == 124f })
        assertInside(placement, large)
    }

    @Test
    fun `on a small watch only two of three buttons get a place, so that no touch areas overlap`() {
        val placement = placeSecondaryButtons(3, small)

        assertEquals(2, placement.centers.size)
        assertEquals(80f, placement.size)
        assertInside(placement, small)
        assertSymmetric(placement)
        assertClear(placement, small)
        assertTouchApart(placement, small)
    }

    @Test
    fun `on a large watch the touch areas of the row overlap nothing either`() {
        assertTouchApart(placeSecondaryButtons(3, large), large)
        assertTouchApart(placeSecondaryButtons(2, large), large)
    }

    @Test
    fun `without room for all, the sleep timer keeps its place and the order stays`() {
        val buttons = listOf("shuffle", "repeat", "sleep")
        assertEquals(listOf("shuffle", "sleep"), shownButtons(buttons, 2) { it == "sleep" })
        assertEquals(listOf("sleep", "bookmark"), shownButtons(listOf("sleep", "bookmark", "chapters"), 2) { it == "sleep" })
        assertEquals(buttons, shownButtons(buttons, 3) { it == "sleep" })
    }

    @Test
    fun `on a small watch two buttons keep their full size on the arc`() {
        val placement = placeSecondaryButtons(2, small)

        assertEquals(2, placement.centers.size)
        assertEquals(80f, placement.size)
        assertInside(placement, small)
        assertSymmetric(placement)
        assertClear(placement, small)
        assertTouchApart(placement, small)
    }

    @Test
    fun `the remaining time stands below the buttons where it fits inside the ring, otherwise not`() {
        assertTrue(placeSecondaryButtons(3, large, badgeHeight = 32f, badgeWidth = 70f).badgeBelow)
        assertFalse(placeSecondaryButtons(3, small, badgeHeight = 32f, badgeWidth = 70f).badgeBelow)
    }

    @Test
    fun `the remaining time stays above the page indicator`() {
        val withDots = geometry(454f, pageIndicator = true)
        // Normal font (16 dp high) fits above the dots; with font size 1.24 (20 dp) only without them.
        assertTrue(placeSecondaryButtons(3, withDots, badgeHeight = 32f, badgeWidth = 80f).badgeBelow)
        assertFalse(placeSecondaryButtons(3, withDots, badgeHeight = 40f, badgeWidth = 100f).badgeBelow)
        assertTrue(placeSecondaryButtons(3, large, badgeHeight = 40f, badgeWidth = 100f).badgeBelow)
    }

    /** 48 dp squares around the small buttons vs. each other and the bounds of play/pause and the skip buttons (W6). */
    private fun assertTouchApart(placement: SecondaryPlacement, g: SecondaryGeometry) {
        val half = maxOf(placement.size, g.touchSize) / 2
        fun overlap(a: Offset, aHalf: Float, b: Offset, bHalf: Float) =
            abs(a.x - b.x) < aHalf + bHalf - 0.5f && abs(a.y - b.y) < aHalf + bHalf - 0.5f
        placement.centers.forEach { c ->
            assertFalse("$c overlaps play/pause", overlap(c, half, Offset.Zero, g.playHalf))
            listOf(-g.skipCenterX, g.skipCenterX).forEach { x ->
                assertFalse("$c overlaps a skip button", overlap(c, half, Offset(x, 0f), g.skipHalf))
            }
        }
        placement.centers.zipWithNext().forEach { (a, b) -> assertFalse("$a overlaps $b", overlap(a, half, b, half)) }
    }

    private fun assertInside(placement: SecondaryPlacement, g: SecondaryGeometry) {
        placement.centers.forEach { assertTrue("$it outside the cover", it.getDistance() + placement.size / 2 <= g.coverRadius + 0.5f) }
    }

    private fun assertSymmetric(placement: SecondaryPlacement) {
        val centers = placement.centers
        centers.indices.forEach { i ->
            val mirror = centers[centers.size - 1 - i]
            assertEquals(-mirror.x, centers[i].x, 0.01f)
            assertEquals(mirror.y, centers[i].y, 0.01f)
        }
    }

    private fun assertClear(placement: SecondaryPlacement, g: SecondaryGeometry) {
        val half = placement.size / 2
        placement.centers.forEach { center ->
            assertTrue(center.getDistance() >= g.playHalf + half + g.clearance)
            listOf(-g.skipCenterX, g.skipCenterX).forEach { x ->
                assertTrue("$center touches a skip button", (center - Offset(x, 0f)).getDistance() >= g.skipHalf + half + g.clearance)
            }
        }
        placement.centers.zipWithNext().forEach { (a, b) -> assertTrue((a - b).getDistance() >= placement.size + g.spacing - 0.5f) }
    }
}
