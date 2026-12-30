package de.kleinabersmart.earloft.wear.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Placement of the small buttons below play/pause, in dp, with the real button sizes ([playerButtonSizes]): small round watch 192 dp (like a
 * 41 mm Pixel Watch), large round watch 227 dp. Ring and gap 7 dp, page indicator 14 dp, touch areas 48 dp.
 */
class SecondaryButtonsTest {

    private fun geometry(screen: Dp, pageIndicator: Boolean = true): SecondaryGeometry {
        val sizes = playerButtonSizes(screen)
        val radius = screen.value / 2
        return SecondaryGeometry(
            ringRadius = radius - 7f,
            bottom = radius - if (pageIndicator) 14f else 0f,
            playHalf = sizes.play.value / 2,
            skipCenterX = sizes.skipCenterX.value,
            skipHalfWidth = sizes.skip.width.value / 2,
            skipHalfHeight = sizes.skip.height.value / 2,
            width = sizes.pill.width.value,
            height = sizes.pill.height.value,
            touchSize = 48f,
            arcDrop = 10f,
        )
    }

    /** From the smallest Pixel Watch to large watches, among them both sides of the limit for the compact sizes. */
    private val screens = listOf(192.dp, 199.dp, 200.dp, 205.dp, 213.dp, 227.dp, 240.dp)

    @Test
    fun `three buttons get a place on every watch, inside the ring and with touch areas apart`() {
        screens.forEach { screen ->
            listOf(true, false).forEach { pageIndicator ->
                val g = geometry(screen, pageIndicator)
                (1..3).forEach { count ->
                    val centers = placeSecondaryButtons(count, g)
                    assertEquals("$screen", count, centers.size)
                    assertInside(centers, g)
                    assertSymmetric(centers)
                    assertTouchApart(centers, g)
                }
            }
        }
    }

    @Test
    fun `the middle button stands lower than the outer ones, following the round edge`() {
        listOf(192.dp, 227.dp).forEach { screen ->
            val (left, middle, right) = placeSecondaryButtons(3, geometry(screen))
            assertEquals(10f, middle.y - left.y, 0.01f)
            assertEquals(left.y, right.y, 0.01f)
        }
    }

    @Test
    fun `where not all fit, fewer get a place`() {
        val centers = placeSecondaryButtons(3, geometry(180.dp))
        assertEquals(2, centers.size)
        assertInside(centers, geometry(180.dp))
        assertTouchApart(centers, geometry(180.dp))
    }

    @Test
    fun `previous, play and next stay inside the ring too`() {
        screens.forEach { screen ->
            val sizes = playerButtonSizes(screen)
            val cap = sizes.skip.width.value / 2
            val reach = hypot(sizes.skipCenterX.value, sizes.skip.height.value / 2 - cap) + cap
            assertTrue("$screen: $reach", reach <= screen.value / 2 - 7f)
        }
    }

    @Test
    fun `without room for all, the sleep timer keeps its place and the order stays`() {
        val buttons = listOf("shuffle", "repeat", "sleep")
        assertEquals(listOf("shuffle", "sleep"), shownButtons(buttons, 2) { it == "sleep" })
        assertEquals(listOf("sleep", "bookmark"), shownButtons(listOf("sleep", "bookmark", "chapters"), 2) { it == "sleep" })
        assertEquals(buttons, shownButtons(buttons, 3) { it == "sleep" })
    }

    /** 48 dp squares around the small buttons vs. each other and the bounds of play/pause and the skip buttons (W6). */
    private fun assertTouchApart(centers: List<Offset>, g: SecondaryGeometry) {
        val half = g.touchSize / 2
        fun overlap(a: Offset, b: Offset, bHalfWidth: Float, bHalfHeight: Float) =
            abs(a.x - b.x) < half + bHalfWidth - 0.5f && abs(a.y - b.y) < half + bHalfHeight - 0.5f
        centers.forEach { c ->
            assertFalse("$c overlaps play/pause", overlap(c, Offset.Zero, g.playHalf, g.playHalf))
            listOf(-g.skipCenterX, g.skipCenterX).forEach { x ->
                assertFalse("$c overlaps a skip button", overlap(c, Offset(x, 0f), g.skipHalfWidth, g.skipHalfHeight))
            }
        }
        centers.zipWithNext().forEach { (a, b) -> assertFalse("$a overlaps $b", overlap(a, b, half, half)) }
    }

    /** The round ends stay inside the ring, the lower edge above the page indicator. */
    private fun assertInside(centers: List<Offset>, g: SecondaryGeometry) = centers.forEach { c ->
        val cap = g.height / 2
        assertTrue("$c reaches into the ring", hypot(abs(c.x) + g.width / 2 - cap, c.y) + cap <= g.ringRadius + 0.5f)
        assertTrue("$c covers the page indicator", c.y + cap <= g.bottom + 0.5f)
    }

    private fun assertSymmetric(centers: List<Offset>) = centers.indices.forEach { i ->
        val mirror = centers[centers.size - 1 - i]
        assertEquals(-mirror.x, centers[i].x, 0.01f)
        assertEquals(mirror.y, centers[i].y, 0.01f)
    }
}
