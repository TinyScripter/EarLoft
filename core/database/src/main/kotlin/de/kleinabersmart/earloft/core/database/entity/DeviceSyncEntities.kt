package de.kleinabersmart.earloft.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * The sync ledger (v50, `ideas/sync_konzept.md` 2.1): the last known state of everything that syncs between devices, by a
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
    /** When the record became [pending]; `null` otherwise. */
    val pendingSince: Long? = null,
)

/**
 * Progress of a sync channel (v50): up to which [SyncRecordEntity.seq] it has sent, its own resume state (e.g. `since`
 * timestamps of a server, checksums of files already read) and whether its first exchange has finished (until then, no
 * deletions are applied or sent, `ideas/sync_konzept.md` 2.3).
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
