package de.kleinabersmart.earloft.ui.settings

import android.content.ComponentName
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The line under "Music" and "Audiobooks" in the settings names only what is used, and never "0 servers". */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class SourcesStatusTest {

    @Before
    fun registerActivity() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        shadowOf(context.packageManager).addActivityIfNotPresent(ComponentName(context, ComponentActivity::class.java))
    }

    private fun textOf(status: @Composable () -> String): String {
        var text = ""
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.setup().get()
            activity.setContent { text = status() }
            shadowOf(Looper.getMainLooper()).idle()
        }
        return text
    }

    @Test
    fun `without any source it says so`() {
        assertEquals("No source set up yet", textOf { musicSourcesStatus(SettingsUiState()) })
        assertEquals("No source set up yet", textOf { bookSourcesStatus(SettingsUiState()) })
    }

    @Test
    fun `only music on the device shows no server count`() {
        assertEquals("Local music", textOf { musicSourcesStatus(SettingsUiState(useLocalMedia = true)) })
    }

    @Test
    fun `book servers are joined with the other sources`() {
        assertEquals("1 server", textOf { bookSourcesStatus(SettingsUiState(audiobookServerCount = 1)) })
        assertEquals("2 servers · ARD Sounds", textOf { bookSourcesStatus(SettingsUiState(audiobookServerCount = 2, ardSoundsBooks = true)) })
    }
}
