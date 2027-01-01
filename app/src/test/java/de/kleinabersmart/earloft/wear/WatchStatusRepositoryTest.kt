package de.kleinabersmart.earloft.wear

import de.kleinabersmart.earloft.core.wearsync.WearCodec
import de.kleinabersmart.earloft.core.wearsync.WearStatusDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchStatusRepositoryTest {

    @Test
    fun `the newest report counts, not that of a watch used earlier`() {
        val old = WearCodec.encode(WearStatusDto(usedBytes = 1, updatedAt = 10))
        val current = WearCodec.encode(WearStatusDto(usedBytes = 2, updatedAt = 20))
        assertEquals(2L, WatchStatusRepository.latestStatus(listOf(old, current))?.usedBytes)
        assertEquals(2L, WatchStatusRepository.latestStatus(listOf(current, old))?.usedBytes)
        assertNull(WatchStatusRepository.latestStatus(emptyList()))
    }
}
