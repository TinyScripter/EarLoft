package de.kleinabersmart.earloft

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.kleinabersmart.earloft.ui.player.swipeToDismiss
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TalkBack can hide the paused mini player with an action instead of the swipe; while it plays (or casts) there is none. Injected
 * gestures and keys don't reach TalkBack on the emulator, so this is checked here (review6 9.28).
 */
@RunWith(AndroidJUnit4::class)
class MiniPlayerHideActionTest {

    @get:Rule
    val rule = createComposeRule()

    private fun miniPlayer(enabled: Boolean, onDismiss: () -> Unit) = rule.setContent {
        Box(Modifier.size(200.dp, 64.dp).swipeToDismiss(enabled, LABEL, onDismiss).testTag(TAG))
    }

    @Test
    fun thePausedMiniPlayerOffersTheHideAction() {
        var hidden = 0
        miniPlayer(enabled = true) { hidden++ }

        val actions = rule.onNodeWithTag(TAG).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf(LABEL), actions.map { it.label })
        rule.runOnIdle { actions.single().action() }
        assertEquals(1, hidden)
    }

    @Test
    fun whilePlayingThereIsNoHideAction() {
        miniPlayer(enabled = false) {}

        rule.onNodeWithTag(TAG).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.CustomActions))
    }

    private companion object {
        const val TAG = "mini-player"
        const val LABEL = "Hide mini player"
    }
}
