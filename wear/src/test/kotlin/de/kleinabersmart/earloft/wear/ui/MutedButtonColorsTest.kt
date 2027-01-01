package de.kleinabersmart.earloft.wear.ui

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.wear.compose.material3.ButtonColors
import androidx.wear.compose.material3.MaterialTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Entries that are not loaded yet look muted, but can be tapped: their text has to stay readable outdoors (R13-8). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w227dp-h227dp-round-xhdpi")
class MutedButtonColorsTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `text and icon have the contrast of normal text`() {
        lateinit var colors: ButtonColors
        compose.setContent { MaterialTheme { colors = mutedButtonColors() } }
        compose.waitForIdle()
        val background = colors.containerColor.compositeOver(Color.Black)
        for (color in listOf(colors.contentColor, colors.secondaryContentColor, colors.iconColor)) {
            val contrast = (color.compositeOver(background).luminance() + 0.05f) / (background.luminance() + 0.05f)
            assertTrue("contrast $contrast", contrast >= 4.5f)
        }
    }
}
