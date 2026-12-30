package de.kleinabersmart.earloft.wear.ui

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.wear.compose.material3.MaterialTheme
import de.kleinabersmart.earloft.wear.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The small buttons below play/pause (review6 9.19 R15). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w227dp-h227dp-round-xhdpi")
class SecondaryButtonsLayoutTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    private val buttons = listOf(
        SmallButton(R.drawable.ic_shuffle, R.string.player_shuffle, {}, toggle = true),
        SmallButton(R.drawable.ic_bedtime, R.string.sleep_timer_title, {}, active = true, sleepTimer = true),
    )

    private fun show(direction: LayoutDirection = LayoutDirection.Ltr) = compose.setContent {
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            MaterialTheme { SecondaryButtons(buttons, sleepTimerMinutes = 12, modifier = Modifier.fillMaxSize()) }
        }
    }

    @Test
    fun `the minutes of the sleep timer are read once, with its button`() {
        show()
        val badge = context.getString(R.string.sleep_timer_badge, 12)

        assertEquals(0, compose.onAllNodesWithText(badge, useUnmergedTree = true).fetchSemanticsNodes().size)
        val withState = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, badge)
        assertEquals(1, compose.onAllNodes(withState, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `every small button reacts to 48 dp although it is drawn smaller`() {
        show()
        buttons.forEach { button ->
            val touch = compose.onNodeWithContentDescription(context.getString(button.descriptionRes)).fetchSemanticsNode().touchBoundsInRoot
            assertTrue("${touch.size}", touch.width >= 96f && touch.height >= 96f)
        }
    }

    @Test
    fun `right to left the buttons are mirrored`() {
        show(LayoutDirection.Rtl)
        val center = compose.onRoot().getUnclippedBoundsInRoot().let { (it.left + it.right) / 2 }

        val shuffle = compose.onNodeWithContentDescription(context.getString(R.string.player_shuffle)).getUnclippedBoundsInRoot()
        // Left to right shuffle is the first button, on the left.
        assertTrue("shuffle at ${shuffle.left}, center $center", shuffle.left > center)
    }
}
