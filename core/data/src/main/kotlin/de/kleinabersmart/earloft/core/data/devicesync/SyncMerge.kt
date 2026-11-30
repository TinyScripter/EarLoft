package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity

/** The rule for two states of the same key (`ideas/sync_konzept.md` 2.3). */
object SyncMerge {

    /** Tombstones are forgotten after this; a device offline for longer brings removed things back. */
    const val TOMBSTONE_TTL_MS = 180L * 24 * 60 * 60_000

    /** States that never found their subscription or episode are dropped after this. */
    const val PENDING_TTL_MS = 60L * 24 * 60 * 60_000

    /**
     * Whether [remote] replaces [local]: the newer `changedAt` wins; at the same time the larger `origin`, so every device decides
     * alike. A tombstone only counts with [applyDeletions] (not during the first exchange of a channel). An identical state is
     * not adopted again.
     */
    fun wins(local: SyncRecordEntity?, remote: SyncRecord, applyDeletions: Boolean): Boolean {
        if (remote.deleted && !applyDeletions) return false
        if (local == null) return true
        if (local.deleted == remote.deleted && local.payload == remote.payload) return false
        return when {
            remote.changedAt != local.changedAt -> remote.changedAt > local.changedAt
            else -> remote.origin > local.origin
        }
    }
}
