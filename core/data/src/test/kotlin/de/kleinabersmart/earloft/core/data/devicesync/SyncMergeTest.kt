package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncMergeTest {

    private fun local(changedAt: Long, origin: String = "b", deleted: Boolean = false, payload: String? = "{\"a\":1}") =
        SyncRecordEntity("FEED", "k", changedAt, deleted, origin, payload, seq = 1)

    private fun remote(changedAt: Long, origin: String = "c", deleted: Boolean = false, payload: String? = "{\"a\":2}") =
        SyncRecord(SyncKind.FEED, "k", changedAt, deleted, origin, payload)

    @Test
    fun `the newer state wins`() {
        assertTrue(SyncMerge.wins(local(10), remote(11), applyDeletions = true))
        assertFalse(SyncMerge.wins(local(10), remote(9), applyDeletions = true))
    }

    @Test
    fun `at the same time the larger origin wins on every device`() {
        assertTrue(SyncMerge.wins(local(10, origin = "b"), remote(10, origin = "c"), applyDeletions = true))
        assertFalse(SyncMerge.wins(local(10, origin = "c"), remote(10, origin = "b"), applyDeletions = true))
    }

    @Test
    fun `an unknown state is adopted`() {
        assertTrue(SyncMerge.wins(null, remote(1), applyDeletions = false))
    }

    @Test
    fun `tombstones only count after the first exchange`() {
        val tombstone = remote(20, deleted = true, payload = null)
        assertFalse(SyncMerge.wins(local(10), tombstone, applyDeletions = false))
        assertFalse(SyncMerge.wins(null, tombstone, applyDeletions = false))
        assertTrue(SyncMerge.wins(local(10), tombstone, applyDeletions = true))
        assertTrue(SyncMerge.wins(null, tombstone, applyDeletions = true))
    }

    @Test
    fun `a newer state brings a removed thing back`() {
        assertTrue(SyncMerge.wins(local(10, deleted = true, payload = null), remote(11), applyDeletions = true))
        assertFalse(SyncMerge.wins(local(12, deleted = true, payload = null), remote(11), applyDeletions = true))
    }

    @Test
    fun `the same state is not adopted again`() {
        assertFalse(SyncMerge.wins(local(10, payload = "{\"a\":2}"), remote(11, payload = "{\"a\":2}"), applyDeletions = true))
    }
}
