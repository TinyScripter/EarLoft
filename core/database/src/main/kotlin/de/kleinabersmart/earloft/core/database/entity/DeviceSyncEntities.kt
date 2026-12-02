package de.kleinabersmart.earloft.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * The sync ledger (v50, `sync_konzept.md` 2.1): the last known state of everything that syncs between devices, by a
 * key that is the same on every device. A row is either this device's own state (`origin` = its device ID) or a state adopted
 * from another device or a sync channel.
 *
 * - [changedAt]: when the state was changed, in ms, corrected by the estimated clock offset; the newer state wins.
 * - [deleted]: tombstone; [payload] is then the last state before (if known), which a channel may need to name what was removed.
 * - [seq]: increases with every write on this device; channels remember up to which [seq] they have sent.
 * - [pending]: adopted, but not applied here yet (its subscription or episode is missing); retried, dropped after a while.
 */
@Entity(tableName = "sync_records", primaryKeys = ["kind", "key"], indices = [Index("seq")])
data class SyncRecordEntity(
    val kind: String,
    val key: String,
    val changedAt: Long,
    val deleted: Boolean,
    val origin: String,
    val payload: String?,
    val seq: Long,
    @ColumnInfo(defaultValue = "0") val pending: Boolean = false,
    /** When the record became [pending]; `null` otherwise; [PENDING_GIVEN_UP] once it is no longer retried. */
    val pendingSince: Long? = null,
) {
    /**
     * Waited long enough ([pending], no longer retried). The row stays as what is known of the key: a file of another device that
     * still carries the same state doesn't bring it back, only a newer one does (review6 X23).
     */
    val givenUp: Boolean get() = pending && pendingSince == PENDING_GIVEN_UP
}

/** [SyncRecordEntity.pendingSince] of a state that is no longer retried. */
const val PENDING_GIVEN_UP = -1L

/**
 * Progress of a sync channel (v50): up to which [SyncRecordEntity.seq] it has sent, its own resume state (e.g. `since`
 * timestamps of a server, checksums of files already read) and whether its first exchange has finished (until then, no
 * deletions are applied or sent, `sync_konzept.md` 2.3).
 */
@Entity(tableName = "sync_cursors")
data class SyncCursorEntity(
    @PrimaryKey val channel: String,
    val pushedSeq: Long = 0,
    val state: String = "",
    val firstSyncDone: Boolean = false,
    val lastSuccessAt: Long = 0,
    val lastError: String? = null,
    val lastErrorAt: Long = 0,
)
