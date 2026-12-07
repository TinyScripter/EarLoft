package de.kleinabersmart.earloft

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.kleinabersmart.earloft.ui.components.FastScrollLazyColumn
import de.kleinabersmart.earloft.ui.components.lastFirstIndex
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The fast scroller after its height changed while the thumb is held (mini player appears, header collapses): the bottom of the
 * track is still the end of the list (review5 P55).
 */
@RunWith(AndroidJUnit4::class)
class FastScrollerHeightTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun theBottomOfAShorterTrackIsStillTheEndOfTheList() {
        val state = LazyListState()
        var height by mutableStateOf(600.dp)
        rule.setContent {
            MaterialTheme {
                Box(Modifier.width(360.dp).height(height).testTag("frame")) {
                    FastScrollLazyColumn(Modifier.fillMaxSize(), state) {
                        items(200) { Text("Row $it", Modifier.height(40.dp)) }
                    }
                }
            }
        }
        // The thumb hides 1.5 s after scrolling: the clock only moves on here.
        rule.mainClock.autoAdvance = false
        val frame = rule.onNodeWithTag("frame")

        // Scrolling shows the thumb; holding it keeps it.
        frame.performTouchInput { swipeUp(startY = centerY, endY = centerY - 200f, durationMillis = 100) }
        rule.mainClock.advanceTimeBy(100)
        frame.performTouchInput { down(Offset(width - 20.dp.toPx(), 40.dp.toPx())) }
        rule.mainClock.advanceTimeBy(50)

        // The frame gets shorter while the finger is on the thumb.
        height = 300.dp
        rule.mainClock.advanceTimeBy(50)

        frame.performTouchInput {
            moveTo(Offset(width - 20.dp.toPx(), 150.dp.toPx()))
            moveTo(Offset(width - 20.dp.toPx(), 296.dp.toPx()))
        }
        rule.mainClock.advanceTimeBy(100)
        frame.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100)

        val last = lastFirstIndex(200, state.layoutInfo.visibleItemsInfo.size)
        assertEquals(last, state.firstVisibleItemIndex)
    }
}
