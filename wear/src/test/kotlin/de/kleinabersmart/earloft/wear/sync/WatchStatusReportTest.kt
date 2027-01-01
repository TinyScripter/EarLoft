package de.kleinabersmart.earloft.wear.sync

import de.kleinabersmart.earloft.core.wearsync.WearSelectionStatusDto
import de.kleinabersmart.earloft.core.wearsync.WearStatusDto
import de.kleinabersmart.earloft.wear.sync.WatchStatusPublisher.Companion.FREE_BYTES_STEP
import de.kleinabersmart.earloft.wear.sync.WatchStatusPublisher.Companion.shouldSendStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which status reports the watch sends to the phone ([shouldSendStatus]). */
class WatchStatusReportTest {

    private val running = WearStatusDto(
        usedBytes = 100,
        freeBytes = 10 * FREE_BYTES_STEP,
        selections = listOf(WearSelectionStatusDto("album:1", done = 1, total = 2)),
        updatedAt = 1,
    )
    private val finished = running.copy(selections = listOf(WearSelectionStatusDto("album:1", done = 2, total = 2)), updatedAt = 2)

    @Test
    fun `the first report and a changed one go out`() {
        assertTrue(shouldSendStatus(null, previousUrgent = false, running, urgent = false))
        assertTrue(shouldSendStatus(running, previousUrgent = false, finished, urgent = false))
    }

    @Test
    fun `an unchanged throttled report stays home, also with a little less free space`() {
        val later = running.copy(freeBytes = running.freeBytes - FREE_BYTES_STEP / 2, updatedAt = 5)
        assertFalse(shouldSendStatus(running, previousUrgent = false, later, urgent = false))
        assertTrue(shouldSendStatus(running, previousUrgent = false, later.copy(freeBytes = running.freeBytes - FREE_BYTES_STEP), urgent = false))
    }

    @Test
    fun `the end of a run goes out as urgent even when the throttled report already sent that state`() {
        assertTrue(shouldSendStatus(finished, previousUrgent = false, finished.copy(updatedAt = 3), urgent = true))
    }

    @Test
    fun `an urgent report is not repeated for the same state`() {
        assertFalse(shouldSendStatus(finished, previousUrgent = true, finished.copy(updatedAt = 3), urgent = true))
        assertFalse(shouldSendStatus(finished, previousUrgent = true, finished.copy(updatedAt = 3), urgent = false))
    }

    @Test
    fun `the last error is settled once everything chosen is there`() {
        val done = WearSelectionStatusDto("album:1", done = 14, total = 14, failed = 0)
        assertTrue(WatchStatusPublisher.isErrorSettled(listOf(done), missingForStorage = 0, spokenOpen = 0, storageFull = false))
        assertTrue(WatchStatusPublisher.isErrorSettled(emptyList(), missingForStorage = 0, spokenOpen = 0, storageFull = false))
        assertFalse(WatchStatusPublisher.isErrorSettled(listOf(done), missingForStorage = 0, spokenOpen = 1, storageFull = false))
        assertFalse(WatchStatusPublisher.isErrorSettled(listOf(done), missingForStorage = 2, spokenOpen = 0, storageFull = false))
        assertFalse(WatchStatusPublisher.isErrorSettled(listOf(done.copy(done = 13, failed = 1)), missingForStorage = 0, spokenOpen = 0, storageFull = false))
    }

    @Test
    fun `a full storage is not settled when the only episode did not fit`() {
        // Its file is back to "not queued" and not counted as missing yet: the error vanished with the report at the end of the run.
        assertFalse(WatchStatusPublisher.isErrorSettled(emptyList(), missingForStorage = 0, spokenOpen = 0, storageFull = true))
    }
}
