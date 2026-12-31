package de.kleinabersmart.earloft.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteQuery
import de.kleinabersmart.earloft.core.database.entity.SmartPlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.SmartPlaylistSelectionEntity
import de.kleinabersmart.earloft.core.database.model.SmartPlaylistCandidateRow
import de.kleinabersmart.earloft.core.database.model.SmartPlaylistSummaryRow
import de.kleinabersmart.earloft.core.database.model.SongRow
import kotlinx.coroutines.flow.Flow

/**
 * Smart playlists (`music_additions.md` 1.3, 1.4) and their songs through [SmartPlaylistQueryBuilder]. The song queries don't
 * observe: the caller watches exactly the tables the query reads ([SmartPlaylistDao.tablesOf]), so that a play only re-runs
 * playlists using the listening history, and a running download only those restricted to what can play right now.
 */
@Dao
interface SmartPlaylistDao {

    @Query("SELECT * FROM smart_playlists ORDER BY name COLLATE NOCASE, smartPlaylistId")
    fun observeAll(): Flow<List<SmartPlaylistEntity>>

    @Query("SELECT * FROM smart_playlists WHERE smartPlaylistId = :id")
    fun observe(id: Long): Flow<SmartPlaylistEntity?>

    @Query("SELECT * FROM smart_playlists WHERE smartPlaylistId = :id")
    suspend fun get(id: Long): SmartPlaylistEntity?

    @Query("SELECT * FROM smart_playlists ORDER BY name COLLATE NOCASE, smartPlaylistId")
    suspend fun getAll(): List<SmartPlaylistEntity>

    @Query("SELECT * FROM smart_playlists WHERE backupKey = :backupKey")
    suspend fun getByBackupKey(backupKey: String): SmartPlaylistEntity?

    @Insert
    suspend fun insert(playlist: SmartPlaylistEntity): Long

    /** With other rules the songs to keep downloaded are chosen again. @return 0 if the playlist no longer exists. */
    @Query(
        """
        UPDATE smart_playlists SET name = :name, updatedAt = :updatedAt, specJson = :specJson,
            selectedAt = CASE WHEN specJson = :specJson THEN selectedAt ELSE 0 END
        WHERE smartPlaylistId = :id
        """,
    )
    suspend fun update(id: Long, name: String, specJson: String, updatedAt: Long): Int

    @Query("UPDATE smart_playlists SET name = :name, updatedAt = :updatedAt WHERE smartPlaylistId = :id")
    suspend fun rename(id: Long, name: String, updatedAt: Long): Int

    @Query("DELETE FROM smart_playlists WHERE smartPlaylistId = :id")
    suspend fun delete(id: Long)

    // --- Kept downloaded (`keepDownloaded`) ---

    @Query("UPDATE smart_playlists SET keepDownloaded = :keep, selectedAt = 0 WHERE smartPlaylistId = :id")
    suspend fun setKeepDownloaded(id: Long, keep: Boolean): Int

    /** The smart playlists whose songs are kept downloaded, in the order the music limit serves them. */
    @Query("SELECT * FROM smart_playlists WHERE keepDownloaded = 1 ORDER BY name COLLATE NOCASE, smartPlaylistId")
    suspend fun getKept(): List<SmartPlaylistEntity>

    /** The songs chosen to be kept for the smart playlist, in its order. */
    @Query("SELECT songId FROM smart_playlist_selection WHERE smartPlaylistId = :id ORDER BY position")
    suspend fun getSelection(id: Long): List<Long>

    /** Like [getSelection], without the songs whose download the user removed: those are not expected on the device. */
    @Query(
        """
        SELECT songId FROM smart_playlist_selection
        WHERE smartPlaylistId = :id AND songId NOT IN (SELECT songId FROM download_exclusions)
        ORDER BY position
        """,
    )
    fun observeSelection(id: Long): Flow<List<Long>>

    @Query("DELETE FROM smart_playlist_selection WHERE smartPlaylistId = :id")
    suspend fun clearSelection(id: Long)

    @Insert
    suspend fun insertSelection(songs: List<SmartPlaylistSelectionEntity>)

    @Query("UPDATE smart_playlists SET selectedAt = :selectedAt WHERE smartPlaylistId = :id")
    suspend fun setSelectedAt(id: Long, selectedAt: Long)

    /** Stores [songIds] as the songs to keep. In one transaction with choosing them: the songs have to exist. */
    @Transaction
    suspend fun replaceSelection(id: Long, songIds: List<Long>, selectedAt: Long) {
        clearSelection(id)
        insertSelection(songIds.distinct().mapIndexed { index, songId -> SmartPlaylistSelectionEntity(id, songId, index) })
        setSelectedAt(id, selectedAt)
    }

    // --- Songs (queries from SmartPlaylistQueryBuilder) ---

    @RawQuery
    suspend fun songs(query: SupportSQLiteQuery): List<SongRow>

    @RawQuery
    suspend fun candidates(query: SupportSQLiteQuery): List<SmartPlaylistCandidateRow>

    @RawQuery
    suspend fun summary(query: SupportSQLiteQuery): SmartPlaylistSummaryRow

    /** The rows of [songIds] (a shuffled selection; at most 900, below SQLite's limit of arguments), in no particular order. */
    @Query(
        """
        SELECT s.songId, s.title, s.artistDisplay, s.albumId, a.title AS albumTitle,
               s.durationMs, s.discNumber, s.trackNumber, s.isFavorite
        FROM songs s JOIN albums a ON a.albumId = s.albumId
        WHERE s.songId IN (:songIds)
        """,
    )
    suspend fun songRows(songIds: List<Long>): List<SongRow>

    companion object {
        /** The tables a smart playlist's songs depend on, to observe with Room's invalidation tracker. */
        fun tablesOf(usesHistory: Boolean, restricted: Boolean): Array<String> = buildList {
            addAll(LIBRARY_TABLES)
            if (usesHistory) add("play_events")
            if (restricted) add("downloads")
        }.toTypedArray()

        private val LIBRARY_TABLES = listOf(
            "songs", "albums", "artists", "song_genres", "song_artists", "album_artists", "song_sources", "sources",
        )
    }
}
