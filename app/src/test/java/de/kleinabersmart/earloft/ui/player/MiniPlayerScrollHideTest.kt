package de.kleinabersmart.earloft.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerScrollHideTest {

    private val scrollHide = MiniPlayerScrollHide(showAfterPx = 40f)

    /** A list scrolled by [dy] (negative: towards its end), with [left] it couldn't take. */
    private fun scroll(dy: Float, left: Float = 0f) {
        scrollHide.onPostScroll(Offset(0f, dy), Offset(0f, left), NestedScrollSource.UserInput)
    }

    @Test
    fun `scrolling towards the end hides it`() {
        scroll(-5f)

        assertTrue(scrollHide.hidden)
    }

    @Test
    fun `scrolling back up a little brings it back, without reaching the top`() {
        scroll(-500f)
        scroll(25f)
        assertTrue(scrollHide.hidden)

        scroll(15f)

        assertFalse(scrollHide.hidden)
    }

    @Test
    fun `a wobble up while scrolling down keeps it hidden`() {
        scroll(-200f)
        scroll(30f)
        scroll(-10f)
        scroll(30f)

        assertTrue(scrollHide.hidden)
    }

    @Test
    fun `a list pushed against its start brings it back`() {
        scroll(-200f)

        scroll(0f, left = 3f)

        assertFalse(scrollHide.hidden)
    }

    @Test
    fun `a list too short to scroll keeps it`() {
        scroll(0f, left = -30f)

        assertFalse(scrollHide.hidden)
    }

    @Test
    fun `scrolling back before hiding doesn't count for the next time`() {
        scroll(35f)
        scroll(-100f)
        scroll(10f)

        assertTrue(scrollHide.hidden)
    }
}
