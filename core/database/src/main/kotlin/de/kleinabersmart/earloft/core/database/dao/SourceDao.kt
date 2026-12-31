package de.kleinabersmart.earloft.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.flow.Flow

/**
 * SQL list of source types that are not a server (`SourceType.isServer == false`). Queries for
 * "any server" filter with `type NOT IN` – so new server types need no adjustment.
 */
internal const val NOT_SERVER_TYPES = "('LOCAL', 'PHONE')"

/**
 * SQL list of source types without user data of their own (`SourceType.hasUserData == false`): favorites, plays and playlists of
 * their songs live only in the app. Queries for "a source that keeps favorites" filter with `type NOT IN`.
 */
internal const val NO_USER_DATA_TYPES = "('LOCAL', 'WEBDAV', 'PHONE')"

@Dao
interface SourceDao {
    @Upsert
    suspend fun upsert(source: SourceEntity)

    /** Inserts the source without overwriting the sync state of an existing source. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(source: SourceEntity)

    @Query("SELECT * FROM sources ORDER BY priority DESC, name")
    fun observeAll(): Flow<List<SourceEntity>>

    @Query("SELECT * FROM sources WHERE sourceId = :sourceId")
    suspend fun get(sourceId: String): SourceEntity?

    /** All music servers of whatever type ([SourceType.isServer], see [NOT_SERVER_TYPES]). */
    @Query("SELECT * FROM sources WHERE type NOT IN $NOT_SERVER_TYPES")
    suspend fun getServers(): List<SourceEntity>

    @Query("SELECT * FROM sources WHERE type NOT IN $NOT_SERVER_TYPES ORDER BY priority DESC, name")
    fun observeServers(): Flow<List<SourceEntity>>

    /** Only the address and what belongs to it, without touching the sync state a running sync may be writing. */
    @Query("UPDATE sources SET baseUrl = :baseUrl, serverCapabilities = :serverCapabilities WHERE sourceId = :sourceId")
    suspend fun setAddress(sourceId: String, baseUrl: String, serverCapabilities: String?)

    @Query("UPDATE sources SET syncGeneration = :generation, lastFullSyncAt = :syncedAt WHERE sourceId = :sourceId")
    suspend fun setSyncGeneration(sourceId: String, generation: Long, syncedAt: Long)

    /**
     * Turned on again its songs match smart playlists again: those kept downloaded choose anew. Their choice may have been made while
     * the source was off, and would delete its downloads now.
     */
    @Transaction
    suspend fun setEnabled(sourceId: String, enabled: Boolean) {
        updateEnabled(sourceId, enabled)
        if (enabled) resetSmartSelections()
    }

    @Query("UPDATE sources SET enabled = :enabled WHERE sourceId = :sourceId")
    suspend fun updateEnabled(sourceId: String, enabled: Boolean)

    /** The smart playlists kept downloaded choose their songs at the next reconcile, because a source brought a whole library at once. */
    @Query("UPDATE smart_playlists SET selectedAt = 0 WHERE keepDownloaded = 1")
    suspend fun resetSmartSelections()

    /** Also removes all `song_sources` via CASCADE; call [LibraryDao.cleanupOrphans] afterwards. */
    @Query("DELETE FROM sources WHERE sourceId = :sourceId")
    suspend fun delete(sourceId: String)
}
