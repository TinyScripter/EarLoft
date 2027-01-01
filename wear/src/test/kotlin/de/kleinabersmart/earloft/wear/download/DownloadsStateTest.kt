package de.kleinabersmart.earloft.wear.download

import de.kleinabersmart.earloft.core.model.DownloadOverview
import de.kleinabersmart.earloft.core.wearsync.WearDownloadError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsStateTest {

    private fun state(pending: Int, requireCharging: Boolean, charging: Boolean, noWifi: Boolean = false, jobOnCharger: Boolean = false) =
        DownloadsState(
            overview = DownloadOverview(0, pending, 0, 0, 0, null),
            requireCharging = requireCharging,
            charging = charging,
            noWifi = noWifi,
            jobOnCharger = jobOnCharger,
        )

    @Test
    fun `waits for the charger when something is pending and the watch is not charging`() {
        assertTrue(state(pending = 3, requireCharging = true, charging = false).waitingForCharger)
    }

    @Test
    fun `does not wait when the watch is charging`() {
        assertFalse(state(pending = 3, requireCharging = true, charging = true).waitingForCharger)
    }

    @Test
    fun `does not wait when the phone does not require the charger`() {
        assertFalse(state(pending = 3, requireCharging = false, charging = false).waitingForCharger)
    }

    @Test
    fun `waits for Wi-Fi when something is pending and the last run got no Wi-Fi`() {
        assertTrue(state(pending = 3, requireCharging = false, charging = false, noWifi = true).waitingForWifi)
    }

    @Test
    fun `does not wait for Wi-Fi when nothing is pending`() {
        assertFalse(state(pending = 0, requireCharging = false, charging = true, noWifi = true).waitingForWifi)
    }

    @Test
    fun `waits for the charger first, not for Wi-Fi`() {
        assertFalse(state(pending = 3, requireCharging = true, charging = false, noWifi = true).waitingForWifi)
    }

    @Test
    fun `does not wait when nothing is pending`() {
        assertFalse(state(pending = 0, requireCharging = true, charging = false).waitingForCharger)
    }

    @Test
    fun `a job that only runs on the charger after repeated attempts asks for the charger, not for Wi-Fi`() {
        // review4 T58: turning on Wi-Fi changes nothing until the watch is on power.
        val waiting = state(pending = 3, requireCharging = false, charging = false, noWifi = true, jobOnCharger = true)
        assertTrue(waiting.waitingForCharger)
        assertFalse(waiting.waitingForWifi)
    }

    @Test
    fun `a job on the charger waits for nothing once the watch is charging`() {
        val charging = state(pending = 3, requireCharging = false, charging = true, noWifi = true, jobOnCharger = true)
        assertFalse(charging.waitingForCharger)
    }

    @Test
    fun `load now is offered for what charger, Wi-Fi or phone hold back`() {
        assertTrue(state(pending = 3, requireCharging = true, charging = false).canLoadNow)
        assertTrue(state(pending = 3, requireCharging = false, charging = false, noWifi = true).canLoadNow)
        assertTrue(
            state(pending = 3, requireCharging = false, charging = false)
                .copy(lastError = WatchError(WearDownloadError.PHONE_UNREACHABLE)).canLoadNow,
        )
        assertFalse("nothing holds them back", state(pending = 3, requireCharging = false, charging = false).canLoadNow)
        assertFalse("nothing waits", state(pending = 0, requireCharging = true, charging = false).canLoadNow)
    }

    @Test
    fun `load now is not offered while the home network is not allowed`() {
        val denied = state(pending = 3, requireCharging = true, charging = false).copy(lastError = WatchError(WearDownloadError.LOCAL_NETWORK_DENIED))
        assertTrue(denied.waitingForHomeNetwork)
        assertFalse("the tap would change nothing", denied.canLoadNow)
        assertFalse("nothing waits", denied.copy(overview = null).waitingForHomeNetwork)
    }

    @Test
    fun `load now is not offered on low battery`() {
        val low = state(pending = 3, requireCharging = true, charging = false).copy(batteryLow = true)
        assertTrue(low.waitingForBattery)
        assertFalse(low.canLoadNow)
        assertFalse(low.copy(overview = null).waitingForBattery)
    }

    @Test
    fun `load now lifts the setting of the phone`() {
        assertTrue(WearDownloadScheduler.needsCharger(setting = true, loadNow = false))
        assertFalse(WearDownloadScheduler.needsCharger(setting = true, loadNow = true))
        assertFalse(WearDownloadScheduler.needsCharger(setting = false, loadNow = false))
    }
}
