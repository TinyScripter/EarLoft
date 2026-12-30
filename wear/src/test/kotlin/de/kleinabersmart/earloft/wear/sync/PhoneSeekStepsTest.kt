package de.kleinabersmart.earloft.wear.sync

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.spoken.SeekSteps
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.wearsync.WearSettingsDto
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PhoneSeekStepsTest {

    private val spokenSettings = SpokenSettings(ApplicationProvider.getApplicationContext<Context>())
    private var redraws = 0

    private suspend fun receive(vararg settings: WearSettingsDto) =
        spokenSettings.followPhoneSeekSteps(flowOf(*settings)) { redraws++ }

    @Test
    fun `only changed skip intervals draw the tile anew`() = runTest {
        // The store outlives a single test, so start from known values.
        spokenSettings.setBookSeek(SeekSteps.DEFAULT)
        spokenSettings.setPodcastSeek(SeekSteps.DEFAULT)

        val changed = WearSettingsDto(bookSeekBackSeconds = 15, podcastSeekForwardSeconds = 60)
        receive(changed)
        assertEquals(1, redraws)
        assertEquals(SeekSteps(15, SeekSteps.DEFAULT_FORWARD_S), spokenSettings.bookSeek.first())
        assertEquals(SeekSteps(SeekSteps.DEFAULT_BACK_S, 60), spokenSettings.podcastSeek.first())

        // A new process gets the same settings again; another setting changes.
        receive(changed, changed.copy(bookSpeed = 1.5f))
        assertEquals(1, redraws)

        receive(changed, changed.copy(bookSeekForwardSeconds = 45))
        assertEquals(2, redraws)
        assertEquals(SeekSteps(15, 45), spokenSettings.bookSeek.first())
    }
}
