package de.kleinabersmart.earloft.wear.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Placement of the small buttons below play/pause, in pixels at density 2 as on the emulators: small round watch 384 px (192 dp, like a
 * 41 mm Pixel Watch), large round watch 454 px. Sizes as in [NowPlayingScreen]: play/pause 64 dp, skip buttons 52 dp, small buttons 40 dp.
 */
class SecondaryButtonsTest {

    private fun geometry(screenPx: Float) = SecondaryGeometry(
        coverRadius = screenPx / 2 - 28f,
        badgeRadius = screenPx / 2 - 10f - 4f,
        playHalf = 64f,
        skipCenterX = 64f + 4f + 52f,
        skipHalf = 52f,
        rowGap = 20f,
        spacing = 16f,
        clearance = 8f,
        maxSize = 80f,
        minSize = 64f,
        sizeStep = 4f,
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
    fun `on a small watch three buttons follow the cover's edge symmetrically and keep clear of the skip buttons`() {
        val placement = placeSecondaryButtons(3, small)

        assertInside(placement, small)
        assertSymmetric(placement)
        assertClear(placement, small)
        // The middle one is the lowest; the outer ones rise along the circle.
        assertTrue(placement.centers[1].y > placement.centers[0].y)
        // Smaller only as far as needed.
        assertTrue(placement.size in 64f..80f)
        assertTrue(placement.size < 80f)
    }

    @Test
    fun `on a small watch two buttons keep their full size on the arc`() {
        val placement = placeSecondaryButtons(2, small)

        assertEquals(80f, placement.size)
        assertInside(placement, small)
        assertSymmetric(placement)
        assertClear(placement, small)
    }

    @Test
    fun `the remaining time stands below the buttons where it fits inside the ring, otherwise not`() {
        assertTrue(placeSecondaryButtons(3, large, badgeHeight = 32f, badgeWidth = 70f).badgeBelow)
        assertFalse(placeSecondaryButtons(3, small, badgeHeight = 32f, badgeWidth = 70f).badgeBelow)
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
