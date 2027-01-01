package de.kleinabersmart.earloft

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.kleinabersmart.earloft.core.ui.components.LocalLitRow
import de.kleinabersmart.earloft.core.ui.settings.LocalSettingsHighlight
import de.kleinabersmart.earloft.core.ui.settings.SettingsHighlight
import de.kleinabersmart.earloft.core.ui.settings.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A row opened from a hint on another settings page lights up briefly, even though the page before is still fading out (R13-3). */
@RunWith(AndroidJUnit4::class)
class SettingsHighlightTest {

    @get:Rule
    val rule = createComposeRule()

    private val highlight = SettingsHighlight()
    private var showOld by mutableStateOf(true)
    private var showNew by mutableStateOf(false)
    private var lit: Any? = null

    private fun open(row: String) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalSettingsHighlight provides highlight) {
                    if (showOld) SettingsPage("Old", onBack = {}) { item(key = "other") { Text("other") } }
                    if (showNew) {
                        SettingsPage("New", onBack = {}) {
                            item(key = "wifi") {
                                val current = LocalLitRow.current?.value
                                SideEffect { lit = current }
                                Text("wifi")
                            }
                        }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(100)
        rule.runOnUiThread {
            highlight.request(row)
            showNew = true
        }
        rule.mainClock.advanceTimeBy(300)
    }

    @Test
    fun theRowStaysLitWhileTheOldPageLeavesAndGoesOutAfterwards() {
        open("wifi")
        assertEquals("wifi", lit)

        rule.runOnUiThread { showOld = false }
        rule.mainClock.advanceTimeBy(300)
        assertEquals("wifi", lit)

        rule.mainClock.advanceTimeBy(2_000)
        assertNull(lit)
        assertNull(highlight.pending)
    }

    @Test
    fun aRowThePageDoesNotHaveIsSettledWhenThePageIsLeft() {
        open("missing")
        rule.runOnUiThread { showOld = false }
        rule.mainClock.advanceTimeBy(300)
        assertEquals("missing", highlight.pending)

        rule.runOnUiThread { showNew = false }
        rule.mainClock.advanceTimeBy(300)
        assertNull(highlight.pending)
    }
}
