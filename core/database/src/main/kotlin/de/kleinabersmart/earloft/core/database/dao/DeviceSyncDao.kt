package de.kleinabersmart.earloft.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import de.kleinabersmart.earloft.core.database.entity.SyncCursorEntity
import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity
import kotlinx.coroutines.flow.Flow

/** The sync ledger and the channels' progress (`sync_konzept.md` 2). */
@Dao
abstract class DeviceSyncDao {

    @Query("SELECT * FROM sync_records")
    abstract suspend fun records(): List<SyncRecordEntity>

    @Query("SELECT * FROM sync_records WHERE kind = :kind")
    abstract suspend fun recordsOf(kind: String): List<SyncRecordEntity>

    @Query("SELECT * FROM sync_records WHERE kind = :kind AND `key` = :key")
    abstract suspend fun record(kind: String, key: String): SyncRecordEntity?

    /** Written after [seq], oldest write first. */
    @Query("SELECT * FROM sync_records WHERE seq > :seq ORDER BY seq")
    abstract suspend fun recordsAfter(seq: Long): List<SyncRecordEntity>

    @Query("SELECT * FROM sync_records WHERE pending = 1")
    abstract suspend fun pendingRecords(): List<SyncRecordEntity>

    @Query("SELECT COALESCE(MAX(seq), 0) FROM sync_records")
    abstract suspend fun maxSeq(): Long

    @Upsert
    protected abstract suspend fun upsertAll(records: List<SyncRecordEntity>)

    /** Writes [records] with new sequence numbers in their order. */
    @Transaction
    open suspend fun write(records: List<SyncRecordEntity>) {
        if (records.isEmpty()) return
        var seq = maxSeq()
        upsertAll(records.map { it.copy(seq = ++seq) })
    }

    /** Only the pending state; the sequence number stays, since nothing changed that a channel would have to send. */
    @Query("UPDATE sync_records SET pending = :pending, pendingSince = :pendingSince WHERE kind = :kind AND `key` = :key")
    abstract suspend fun setPending(kind: String, key: String, pending: Boolean, pendingSince: Long?)

    @Query("DELETE FROM sync_records WHERE kind = :kind AND `key` = :key")
    abstract suspend fun delete(kind: String, key: String)

    /** Tombstones older than [before] (`sync_konzept.md` 2.3). */
    @Query("DELETE FROM sync_records WHERE deleted = 1 AND changedAt < :before")
    abstract suspend fun deleteTombstonesBefore(before: Long): Int

    /**
     * Tombstones this device wrote itself ([origin]) that every channel other than [channel] has already sent. A channel being
     * connected for the first time must not carry them: they would end the subscriptions on the devices that sync with it.
     */
    @Query(
        "DELETE FROM sync_records WHERE deleted = 1 AND origin = :origin AND seq <= " +
            "COALESCE((SELECT MIN(pushedSeq) FROM sync_cursors WHERE channel != :channel), 9223372036854775807)",
    )
    abstract suspend fun deleteOwnTombstonesSentElsewhere(origin: String, channel: String): Int

    /** Adopted states whose subscription or episode never turned up. */
    @Query("DELETE FROM sync_records WHERE pending = 1 AND pendingSince < :before")
    abstract suspend fun deletePendingBefore(before: Long): Int

    @Query("DELETE FROM sync_records")
    abstract suspend fun clearRecords()

    @Query("SELECT * FROM sync_cursors WHERE channel = :channel")
    abstract suspend fun cursor(channel: String): SyncCursorEntity?

    @Query("SELECT * FROM sync_cursors WHERE channel = :channel")
    abstract fun observeCursor(channel: String): Flow<SyncCursorEntity?>

    @Upsert
    abstract suspend fun upsertCursor(cursor: SyncCursorEntity)

    @Query("DELETE FROM sync_cursors WHERE channel = :channel")
    abstract suspend fun deleteCursor(channel: String)
}
