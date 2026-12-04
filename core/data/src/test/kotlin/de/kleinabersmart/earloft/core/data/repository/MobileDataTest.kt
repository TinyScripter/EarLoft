package de.kleinabersmart.earloft.core.data.repository

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import de.kleinabersmart.earloft.core.data.podcast.PodcastSettings
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Without a modem metered networks count as Wi-Fi; the stored switches stay for a phone (user, 2026-12-04). */
@RunWith(RobolectricTestRunner::class)
class MobileDataTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val podcasts = PodcastSettings(context)
    private val spoken = SpokenSettings(context)

    private fun modem(present: Boolean) {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, present)
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY_DATA, present)
    }

    private suspend fun storeWifiOnlyAndAsk() {
        podcasts.setUseMobileData(false)
        spoken.setBookMobileData(false)
        spoken.setAskBeforeMobileStreaming(true)
    }

    @After
    fun tearDown() = runTest {
        modem(true)
        podcasts.setUseMobileData(false)
        spoken.setBookMobileData(false)
        spoken.setAskBeforeMobileStreaming(false)
    }

    @Test
    fun `with a modem the switches apply as stored`() = runTest {
        modem(true)
        storeWifiOnlyAndAsk()

        assertFalse(podcasts.useMobileData.first())
        assertFalse(spoken.bookMobileData.first())
        assertTrue(spoken.askBeforeMobileStreaming.first())
    }

    @Test
    fun `without a modem metered networks count as Wi-Fi, and the stored values stay`() = runTest {
        storeWifiOnlyAndAsk()
        modem(false)

        assertTrue(context.hasMobileData().not())
        assertTrue("episodes and refreshes over a hotspot", podcasts.useMobileData.first())
        assertTrue("books over a hotspot", spoken.bookMobileData.first())
        assertFalse("nothing asked before streaming", spoken.askBeforeMobileStreaming.first())
        assertFalse("streams stay original", MobileStreaming(context, LibrarySettings(context)).isMetered())

        // A backup restored on a phone brings the stored values back into effect.
        modem(true)
        assertFalse(podcasts.useMobileData.first())
        assertFalse(spoken.bookMobileData.first())
        assertTrue(spoken.askBeforeMobileStreaming.first())
    }

    @Test
    fun `background work waiting for Wi-Fi runs on any connection without a modem`() {
        modem(true)
        assertEquals(NetworkType.UNMETERED, context.wifiWorkNetwork())
        modem(false)
        assertEquals(NetworkType.CONNECTED, context.wifiWorkNetwork())
    }

    @Test
    fun `a phone updated to Android 13 without the telephony subfeatures keeps its mobile data settings`() = runTest {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY_DATA, false)
        storeWifiOnlyAndAsk()

        assertTrue(context.hasMobileData())
        assertFalse(podcasts.useMobileData.first())
        assertTrue(spoken.askBeforeMobileStreaming.first())
    }
}
