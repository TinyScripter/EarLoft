package de.kleinabersmart.earloft.core.data.repository

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkInfo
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
import org.robolectric.shadows.ShadowNetworkInfo
import java.util.Optional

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

    @Suppress("DEPRECATION")
    @Test
    fun `in the car a metered network counts as mobile data for streams, but not for background work`() = runTest {
        modem(false)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val car = MobileStreaming(context, LibrarySettings(context), Optional.of(StreamingNetwork.CAR))

        shadowOf(connectivity).setDefaultNetworkActive(true)
        shadowOf(connectivity).setActiveNetworkInfo(networkInfo(ConnectivityManager.TYPE_MOBILE))
        assertTrue("metered connection of the car", car.isMetered())
        assertEquals("background work keeps running over it", NetworkType.CONNECTED, context.wifiWorkNetwork())

        shadowOf(connectivity).setActiveNetworkInfo(networkInfo(ConnectivityManager.TYPE_WIFI))
        assertFalse("Wi-Fi in the car", car.isMetered())
    }

    @Suppress("DEPRECATION")
    private fun networkInfo(type: Int) =
        ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED)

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
