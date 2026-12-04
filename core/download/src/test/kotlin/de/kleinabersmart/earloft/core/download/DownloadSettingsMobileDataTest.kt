package de.kleinabersmart.earloft.core.download

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Music downloads: without a modem a metered network (hotspot) counts as Wi-Fi; the stored "Wi-Fi only" stays (user, 2026-12-04). */
@RunWith(RobolectricTestRunner::class)
class DownloadSettingsMobileDataTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = DownloadSettings(context)

    private fun modem(present: Boolean) {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, present)
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY_DATA, present)
    }

    @After
    fun tearDown() = runTest {
        modem(true)
        settings.setWifiOnly(true)
    }

    @Test
    fun `without a modem music downloads also run over a metered network`() = runTest {
        settings.setWifiOnly(true)
        modem(true)
        assertTrue(settings.wifiOnly.first())

        modem(false)
        assertFalse(settings.wifiOnly.first())

        modem(true)
        assertTrue("the stored value is unchanged", settings.wifiOnly.first())
    }
}
