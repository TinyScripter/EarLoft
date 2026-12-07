package de.kleinabersmart.earloft

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.kleinabersmart.earloft.ui.components.LazyGridFastScroller
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * While dragging the fast scroller of a grid, the bubble names the first item of the top row, also when the jump aimed at an item
 * further right in that row (review6 9.28: "G" above the row Ee/Ff/Gg).
 */
@RunWith(AndroidJUnit4::class)
class FastScrollerGridLabelTest {

    // Stays on the deprecated rule: under the v2 rule (StandardTestDispatcher) the jump that the scroller launches with
    // scope.launch { scrollToItem(…) } never reached the grid, not even after waitForIdle, another frame or 500 ms more.
    @Suppress("DEPRECATION")
    @get:Rule
    val rule = createComposeRule()

    private fun letter(index: Int) = ('A' + index).toString()

    /** The bubble: the only text of one character (the items read "Aa", "Bb", …). */
    private fun bubbleText(): String = rule.onAllNodes(
        SemanticsMatcher("single character") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text?.length == 1
        },
    ).fetchSemanticsNodes().single().config[SemanticsProperties.Text].single().text

    @Test
    fun theBubbleNamesTheFirstItemOfTheTopRow() {
        val state = LazyGridState()
        rule.setContent {
            MaterialTheme {
                Box(Modifier.width(360.dp).height(400.dp).testTag("frame")) {
                    LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize(), state) {
                        items(26) { Text(letter(it) + letter(it).lowercase(), Modifier.height(100.dp)) }
                    }
                    LazyGridFastScroller(state, Modifier.fillMaxSize(), labelAt = ::letter)
                }
            }
        }
        rule.mainClock.autoAdvance = false
        val frame = rule.onNodeWithTag("frame")
        // Scrolling shows the thumb, then it is held.
        frame.performTouchInput { swipeUp(startY = centerY, endY = centerY - 100f, durationMillis = 100) }
        rule.mainClock.advanceTimeBy(100)
        frame.performTouchInput { down(Offset(width - 20.dp.toPx(), 20.dp.toPx())) }
        rule.mainClock.advanceTimeBy(50)

        val seen = mutableSetOf<Int>()
        for (y in listOf(90, 130, 170, 210, 250, 290, 330)) {
            frame.performTouchInput { moveTo(Offset(width - 20.dp.toPx(), y.dp.toPx())) }
            rule.mainClock.advanceTimeBy(100)
            val top = state.firstVisibleItemIndex
            seen += top
            assertEquals("at y = $y dp", letter(top), bubbleText())
        }
        frame.performTouchInput { up() }
        // The positions reached several rows, so jumps aimed at items to the right of a row start were among them.
        assert(seen.size > 2) { "only rows $seen reached" }
    }
}
