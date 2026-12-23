package de.kleinabersmart.earloft

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.kleinabersmart.earloft.core.playback.waveform.SeekBarStyle
import de.kleinabersmart.earloft.ui.player.SeekBar
import de.kleinabersmart.earloft.ui.player.SeekBarLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The seek bar changes its look while a finger drags it (another song starts, its waveform is there): the drag still ends in a seek. */
@RunWith(AndroidJUnit4::class)
class SeekBarLookChangeTest {

    @get:Rule
    val rule = createComposeRule()

    private val bars = SeekBarLook.Loudness(SeekBarStyle.BARS, waveform = null)

    @Test
    fun fromPlainToBars() = dragWhileChanging(SeekBarLook.Plain, bars)

    @Test
    fun fromBarsToPlain() = dragWhileChanging(bars, SeekBarLook.Plain)

    private fun dragWhileChanging(before: SeekBarLook, after: SeekBarLook) {
        var look by mutableStateOf(before)
        var position by mutableLongStateOf(10_000L)
        val seeks = mutableListOf<Long>()
        rule.setContent {
            MaterialTheme { SeekBar(durationMs = 200_000, positionMs = { position }, look = look, onSeek = { seeks += it }) }
        }
        val slider = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
        fun shown() = slider.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

        slider.performTouchInput {
            down(Offset(width * 0.1f, centerY))
            moveTo(Offset(width * 0.4f, centerY))
        }
        rule.runOnIdle { look = after }
        rule.waitForIdle()
        // Goes on after the change.
        slider.performTouchInput {
            moveTo(Offset(width * 0.7f, centerY))
            up()
        }
        rule.waitForIdle()

        assertEquals(1, seeks.size)
        assertTrue("sought to ${seeks.single()}", seeks.single() in 125_000L..155_000L)
        // The bar follows the playback again.
        rule.runOnIdle { position = 20_000 }
        rule.waitForIdle()
        assertTrue(shown(), shown().contains("0:20"))
    }
}
