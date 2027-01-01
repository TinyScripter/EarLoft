package de.kleinabersmart.earloft.wear.ui

import de.kleinabersmart.earloft.core.model.DownloadOverview
import de.kleinabersmart.earloft.core.model.SongOfflineState
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.core.wearsync.WearDownloadError
import de.kleinabersmart.earloft.wear.R
import de.kleinabersmart.earloft.wear.download.DownloadsState
import de.kleinabersmart.earloft.wear.download.WatchError
import de.kleinabersmart.earloft.wear.download.textRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a tap on a grayed-out entry explains, and the button it offers (U4, U5). */
class LoadHoldTest {

    private val waiting = NotLoadedItem("Night Train", NotLoaded.WAITING)
    private val pending = DownloadsState(overview = DownloadOverview(0, 3, 0, 0, 0, null), charging = false)

    @Test
    fun `a loaded entry needs no explanation`() {
        assertNull(SongOfflineState.DOWNLOADED.notLoaded())
        assertNull(TrackDownload.DONE.notLoaded())
        assertEquals(NotLoaded.NOT_QUEUED, (null as TrackDownload?).notLoaded())
    }

    @Test
    fun `a waiting entry names the charger, Wi-Fi or phone and offers to load now`() {
        assertEquals(LoadHold(R.string.storage_waiting_charger, LoadAction.LOAD_NOW), loadHold(waiting, pending.copy(requireCharging = true)))
        assertEquals(LoadHold(R.string.storage_waiting_wifi, LoadAction.LOAD_NOW), loadHold(waiting, pending.copy(noWifi = true)))
        assertEquals(
            LoadHold(R.string.download_error_phone_unreachable, LoadAction.LOAD_NOW),
            loadHold(waiting, pending.copy(lastError = WatchError(WearDownloadError.PHONE_UNREACHABLE))),
        )
    }

    @Test
    fun `where the watch can't help there is no button`() {
        assertEquals(LoadHold(R.string.storage_waiting_battery), loadHold(waiting, pending.copy(requireCharging = true, batteryLow = true)))
        assertEquals(LoadHold(R.string.not_loaded_next), loadHold(waiting, pending))
        assertEquals(LoadHold(R.string.remote_downloading), loadHold(waiting.copy(state = NotLoaded.LOADING), pending))
        assertEquals(
            LoadHold(R.string.download_error_storage_full),
            loadHold(waiting.copy(state = NotLoaded.NOT_QUEUED), pending.copy(missingForStorage = 2)),
        )
    }

    @Test
    fun `a failed entry shows the last error only if it was about this title`() {
        val failed = waiting.copy(state = NotLoaded.FAILED)
        val error = WatchError(WearDownloadError.PHONE_NO_COPY, "Night Train", 1)
        assertEquals(LoadHold(error.error.textRes, LoadAction.RETRY), loadHold(failed, pending.copy(lastError = error)))
        assertEquals(
            LoadHold(R.string.remote_download_failed, LoadAction.RETRY),
            loadHold(failed, pending.copy(lastError = error.copy(title = "Another song"))),
        )
    }
}
