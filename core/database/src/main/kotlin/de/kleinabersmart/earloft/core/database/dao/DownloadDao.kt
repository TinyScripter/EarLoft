package de.kleinabersmart.earloft.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadExclusionEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.model.AlbumDownloadRow
import de.kleinabersmart.earloft.core.database.model.AlbumDownloadSummaryRow
import de.kleinabersmart.earloft.core.database.model.DownloadFailureCount
import de.kleinabersmart.earloft.core.database.model.DownloadTotalsRow
import de.kleinabersmart.earloft.core.database.model.SongOfflineRow
import de.kleinabersmart.earloft.core.model.DownloadFailure
import de.kleinabersmart.earloft.core.model.DownloadState
import kotlinx.coroutines.flow.Flow

/**
 * The song (alias `s`) is wanted by the favorites automation: a favorite itself, from a favorited album or – with
 * `:withArtists` – by a favorited artist (all of their albums and the songs they sing or play on other albums,
 * as on the artist page).
 */
private const val FAVORITE_WANTED = """(
    s.isFavorite = 1
    OR EXISTS (SELECT 1 FROM albums fal WHERE fal.albumId = s.albumId AND fal.isFavorite = 1)
    OR (:withArtists AND (
        EXISTS (SELECT 1 FROM album_artists faa JOIN artists far ON far.artistId = faa.artistId
                WHERE faa.albumId = s.albumId AND far.isFavorite = 1)
        OR EXISTS (SELECT 1 FROM song_artists fsa JOIN artists fsr ON fsr.artistId = fsa.artistId
                   WHERE fsa.songId = s.songId AND fsr.isFavorite = 1)
    ))
)"""

/**
 * A song for a download limit (the car's shared one, the phone's music limit): [sizeBytes] and [bitRate] (bit/s) of its largest
 * source, if the server said.
 */
data class FavoriteSizeRow(val songId: Long, val durationMs: Long, val sizeBytes: Long?, val bitRate: Int?)

/**
 * A download with what it takes, for the phone's music limit: [bytesTotal] once known (a finished one exactly), otherwise
 * [durationMs], [sizeBytes] and [bitRate] of its source for an estimate. [sourceEnabled] is false for a disabled server.
 */
data class DownloadSizeRow(
    val sourceUid: String,
    val songId: Long,
    val pinnedBy: String?,
    val state: DownloadState,
    val bytesTotal: Long?,
    val durationMs: Long,
    val sizeBytes: Long?,
    val bitRate: Int?,
    val sourceEnabled: Boolean,
)

/** A song a smart playlist keeps downloaded (`smart_playlist_selection`). */
data class KeptSongRow(val songId: Long, val smartPlaylistId: Long)

/** Changes when downloads come or go ([count]) or the finished downloads no automation holds change ([fixedBytes]). */
data class MusicLimitTriggerRow(val count: Int, val fixedBytes: Long)

/** Size columns of a song (alias `s`) for [FavoriteSizeRow]: those of its largest source. */
private const val SONG_SIZE_COLUMNS = """
    s.songId AS songId, s.durationMs AS durationMs,
    (SELECT MAX(zss.sizeBytes) FROM song_sources zss WHERE zss.songId = s.songId) AS sizeBytes,
    (SELECT MAX(zss.bitRate) FROM song_sources zss WHERE zss.songId = s.songId) AS bitRate
"""

/**
 * Access to the `downloads` table (concept 5.3).
 *
 * Downloads are always linked to songs via `song_sources`, not via the stored
 * `songId`: a sync can assign a source to a different song.
 */
@Dao
interface DownloadDao {

    /** Existing entries (including failed ones) stay unchanged. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(downloads: List<DownloadEntity>)

    @Query("SELECT * FROM downloads WHERE sourceUid = :sourceUid")
    suspend fun get(sourceUid: String): DownloadEntity?

    @Query("SELECT * FROM song_sources WHERE uid = :uid")
    suspend fun getSongSource(uid: String): SongSourceEntity?

    @Query("SELECT s.title FROM songs s JOIN song_sources o ON o.songId = s.songId WHERE o.uid = :uid")
    suspend fun songTitle(uid: String): String?

    /** Songs among [songIds] that already have a download (in whatever state). */
    @Query(
        """
        SELECT DISTINCT ss.songId FROM downloads d JOIN song_sources ss ON ss.uid = d.sourceUid
        WHERE ss.songId IN (:songIds)
        """,
    )
    suspend fun getSongIdsWithDownload(songIds: List<Long>): List<Long>

    /** Like [getSongIdsWithDownload], only downloads that can be played: one of a disabled server's source is hidden with it (watch). */
    @Query(
        """
        SELECT DISTINCT ss.songId FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN sources src ON src.sourceId = ss.sourceId
        WHERE ss.songId IN (:songIds) AND src.enabled = 1
        """,
    )
    suspend fun getSongIdsWithEnabledDownload(songIds: List<Long>): List<Long>

    /**
     * Watch: forgets what is waiting for or failed on servers switched off on the phone, so nothing is asked of them (or of the phone
     * in their place) and nothing counts as failed; the planner queues it again once the server is back on. Finished files stay, a
     * running one finishes.
     */
    @Query(
        """
        DELETE FROM downloads WHERE state IN ('QUEUED', 'FAILED') AND sourceUid IN (
            SELECT ss.uid FROM song_sources ss JOIN sources src ON src.sourceId = ss.sourceId WHERE src.enabled = 0
        )
        """,
    )
    suspend fun forgetOpenOfDisabledServers(): Int

    /** Oldest waiting download (order of queuing), without those of the servers [skippedSources] (left waiting in this run). */
    @Query(
        """
        SELECT * FROM downloads
        WHERE state = 'QUEUED' AND substr(sourceUid, 1, instr(sourceUid, ':') - 1) NOT IN (:skippedSources)
        ORDER BY rowid LIMIT 1
        """,
    )
    suspend fun nextQueued(skippedSources: List<String>): DownloadEntity?

    /** Like [nextQueued], but only sources of type `PHONE` (watch: songs only the phone can send). */
    @Query(
        """
        SELECT d.* FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN sources src ON src.sourceId = ss.sourceId
        WHERE d.state = 'QUEUED' AND src.type = 'PHONE'
        ORDER BY d.rowid LIMIT 1
        """,
    )
    suspend fun nextQueuedFromPhone(): DownloadEntity?

    /** The waiting downloads from [sourceId]. */
    @Query(
        """
        SELECT d.sourceUid FROM downloads d JOIN song_sources ss ON ss.uid = d.sourceUid
        WHERE d.state = 'QUEUED' AND ss.sourceId = :sourceId
        """,
    )
    suspend fun queuedUidsOfSource(sourceId: String): List<String>

    /** Like [nextQueued], but without sources of type `PHONE` and without [skipped] (left out in this run). */
    @Query(
        """
        SELECT d.* FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN sources src ON src.sourceId = ss.sourceId
        WHERE d.state = 'QUEUED' AND src.type != 'PHONE' AND d.sourceUid NOT IN (:skipped)
        ORDER BY d.rowid LIMIT 1
        """,
    )
    suspend fun nextQueuedFromServers(skipped: List<String>): DownloadEntity?

    @Query("UPDATE downloads SET state = 'RUNNING', bytesDone = 0 WHERE sourceUid = :sourceUid AND state = 'QUEUED'")
    suspend fun markRunning(sourceUid: String): Int

    /** @return 0 if the download has been removed in the meantime – then abort. */
    @Query(
        """
        UPDATE downloads SET bytesDone = :bytesDone, bytesTotal = :bytesTotal
        WHERE sourceUid = :sourceUid AND state = 'RUNNING'
        """,
    )
    suspend fun updateProgress(sourceUid: String, bytesDone: Long, bytesTotal: Long?): Int

    /** @return 0 if the download has been removed in the meantime – then delete the file. */
    @Query(
        """
        UPDATE downloads SET state = 'DONE', filePath = :filePath, bytesDone = :sizeBytes, bytesTotal = :sizeBytes
        WHERE sourceUid = :sourceUid AND state = 'RUNNING'
        """,
    )
    suspend fun markDone(sourceUid: String, filePath: String, sizeBytes: Long): Int

    /** [failure] is shown with the error (downloads overview). */
    @Query("UPDATE downloads SET state = 'FAILED', failure = :failure WHERE sourceUid = :sourceUid AND state = 'RUNNING'")
    suspend fun markFailed(sourceUid: String, failure: DownloadFailure)

    /** Back into the queue, e.g. when the network is gone or the worker was cancelled. */
    @Query("UPDATE downloads SET state = 'QUEUED', bytesDone = 0 WHERE sourceUid = :sourceUid AND state = 'RUNNING'")
    suspend fun requeue(sourceUid: String)

    /** Requeues downloads that got stuck after process death. */
    @Query("UPDATE downloads SET state = 'QUEUED', bytesDone = 0 WHERE state = 'RUNNING'")
    suspend fun requeueRunning()

    @Query("UPDATE downloads SET state = 'QUEUED', bytesDone = 0, failure = NULL WHERE state = 'FAILED'")
    suspend fun retryFailed(): Int

    @Query("UPDATE downloads SET state = 'QUEUED', bytesDone = 0, failure = NULL WHERE state = 'FAILED' AND sourceUid IN (:sourceUids)")
    suspend fun retryFailed(sourceUids: List<String>): Int

    /** Rejected credentials: all waiting downloads of the server at once, instead of requesting each one individually. */
    @Query("UPDATE downloads SET state = 'FAILED', failure = 'DENIED' WHERE state = 'QUEUED' AND sourceUid LIKE :sourceId || ':%'")
    suspend fun failQueuedOfSource(sourceId: String): Int

    /** After new credentials: requeues the server's failed downloads. */
    @Query("UPDATE downloads SET state = 'QUEUED', bytesDone = 0, failure = NULL WHERE state = 'FAILED' AND sourceUid LIKE :sourceId || ':%'")
    suspend fun retryFailedOfSource(sourceId: String): Int

    /** Why the failed downloads failed, most frequent first (`null`: unknown, failed before v52); for the overview. */
    @Query("SELECT failure, COUNT(*) AS count FROM downloads WHERE state = 'FAILED' GROUP BY failure ORDER BY count DESC")
    fun observeFailureCounts(): Flow<List<DownloadFailureCount>>

    @Query("SELECT COUNT(*) FROM downloads WHERE state IN ('QUEUED', 'RUNNING')")
    suspend fun countPending(): Int

    // --- Removal ---

    @Query("SELECT * FROM downloads WHERE sourceUid IN (SELECT uid FROM song_sources WHERE songId IN (:songIds))")
    suspend fun getForSongs(songIds: List<Long>): List<DownloadEntity>

    @Query(
        """
        SELECT * FROM downloads WHERE sourceUid IN (
            SELECT ss.uid FROM song_sources ss JOIN songs s ON s.songId = ss.songId WHERE s.albumId = :albumId
        )
        """,
    )
    suspend fun getForAlbum(albumId: Long): List<DownloadEntity>

    @Query("SELECT * FROM downloads")
    suspend fun getAll(): List<DownloadEntity>

    @Query("DELETE FROM downloads WHERE sourceUid IN (:sourceUids)")
    suspend fun delete(sourceUids: List<String>)

    @Query("DELETE FROM downloads")
    suspend fun deleteAll()

    // --- Removed by the user (the automations leave these songs alone) ---

    /** The songs the [sourceUids] currently belong to. */
    @Query("SELECT DISTINCT songId FROM song_sources WHERE uid IN (:sourceUids)")
    suspend fun getSongIdsOfSources(sourceUids: List<String>): List<Long>

    /** Songs of all downloads ("Remove all"). */
    @Query("SELECT DISTINCT ss.songId FROM downloads d JOIN song_sources ss ON ss.uid = d.sourceUid")
    suspend fun getSongIdsOfAllDownloads(): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun exclude(exclusions: List<DownloadExclusionEntity>)

    /** The user downloads these songs again: the automations may keep them up to date as before. */
    @Query("DELETE FROM download_exclusions WHERE songId IN (:songIds)")
    suspend fun unexclude(songIds: List<Long>)

    /** Those of [songIds] whose download the user removed. */
    @Query("SELECT songId FROM download_exclusions WHERE songId IN (:songIds)")
    suspend fun getExcluded(songIds: List<Long>): List<Long>

    /** All songs whose download the user removed. */
    @Query("SELECT songId FROM download_exclusions")
    suspend fun getAllExcluded(): List<Long>

    /**
     * Downloads an automation ([pins], or a `pinnedBy` starting with [serverPrefix] or [smartPrefix]) holds for songs the user excluded. Normally
     * there are none, as the automations skip excluded songs; after a device change the backed-up exclusion can arrive just
     * after the sync brought the song and an automation queued it.
     */
    @Query(
        """
        SELECT d.* FROM downloads d JOIN download_exclusions e ON e.songId = d.songId
        WHERE d.pinnedBy IN (:pins) OR d.pinnedBy LIKE :serverPrefix || '%' OR d.pinnedBy LIKE :smartPrefix || '%'
        """,
    )
    suspend fun getAutomaticOfExcluded(pins: List<String>, serverPrefix: String, smartPrefix: String): List<DownloadEntity>

    // --- Favorite downloads (smart downloads) ---

    /** Songs the favorites automation should download (see [FAVORITE_WANTED]). */
    @Query("SELECT s.songId FROM songs s WHERE $FAVORITE_WANTED")
    suspend fun getFavoriteSongIds(withArtists: Boolean): List<Long>

    @Query("SELECT s.songId FROM songs s WHERE $FAVORITE_WANTED")
    fun observeFavoriteSongIds(withArtists: Boolean): Flow<List<Long>>

    /**
     * Shared download limit (car): favorited songs and the songs of favorited albums with what their download will roughly take,
     * the most recently favorited first; an album's songs in their order.
     */
    @Query(
        """
        SELECT s.songId AS songId, s.durationMs AS durationMs,
            (SELECT MAX(ss.sizeBytes) FROM song_sources ss WHERE ss.songId = s.songId) AS sizeBytes,
            (SELECT MAX(ss.bitRate) FROM song_sources ss WHERE ss.songId = s.songId) AS bitRate
        FROM songs s JOIN albums a ON a.albumId = s.albumId
        WHERE s.isFavorite = 1 OR a.isFavorite = 1
        ORDER BY MAX(CASE WHEN s.isFavorite = 1 THEN s.favoriteChangedAt ELSE 0 END,
                     CASE WHEN a.isFavorite = 1 THEN a.favoriteChangedAt ELSE 0 END) DESC,
            s.albumId, s.discNumber, s.trackNumber, s.songId
        """,
    )
    fun observeFavoritesNewestFirst(): Flow<List<FavoriteSizeRow>>

    /**
     * Music limit: what the favorites automation wants ([FAVORITE_WANTED]) that can play and has no file on the device, the most recently
     * favorited first (the song, its album or – with [withArtists] – one of its artists); an album's songs in their order.
     */
    @Query(
        """
        SELECT $SONG_SIZE_COLUMNS FROM songs s
        WHERE $FAVORITE_WANTED AND $SONG_VISIBLE AND NOT $SONG_LOCAL
        ORDER BY MAX(
            CASE WHEN s.isFavorite = 1 THEN s.favoriteChangedAt ELSE 0 END,
            COALESCE((SELECT oal.favoriteChangedAt FROM albums oal WHERE oal.albumId = s.albumId AND oal.isFavorite = 1), 0),
            CASE WHEN :withArtists THEN COALESCE((SELECT MAX(oar.favoriteChangedAt) FROM album_artists oaa
                JOIN artists oar ON oar.artistId = oaa.artistId WHERE oaa.albumId = s.albumId AND oar.isFavorite = 1), 0) ELSE 0 END,
            CASE WHEN :withArtists THEN COALESCE((SELECT MAX(osr.favoriteChangedAt) FROM song_artists osa
                JOIN artists osr ON osr.artistId = osa.artistId WHERE osa.songId = s.songId AND osr.isFavorite = 1), 0) ELSE 0 END
        ) DESC, s.albumId, s.discNumber, s.trackNumber, s.songId
        """,
    )
    suspend fun getFavoritesForLimit(withArtists: Boolean): List<FavoriteSizeRow>

    /** Music limit: the songs of [albumId] that can play and have no file on the device, in their order. */
    @Query(
        """
        SELECT $SONG_SIZE_COLUMNS FROM songs s
        WHERE s.albumId = :albumId AND $SONG_VISIBLE AND NOT $SONG_LOCAL
        ORDER BY s.discNumber, s.trackNumber, s.songId
        """,
    )
    suspend fun getAlbumSongsForLimit(albumId: Long): List<FavoriteSizeRow>

    /** Music limit: the songs of the server [sourceId] that can play and have no file on the device, the most recently added first. */
    @Query(
        """
        SELECT $SONG_SIZE_COLUMNS FROM songs s
        WHERE s.songId IN (SELECT songId FROM song_sources WHERE sourceId = :sourceId) AND $SONG_VISIBLE AND NOT $SONG_LOCAL
        ORDER BY s.dateAdded DESC, s.albumId, s.discNumber, s.trackNumber, s.songId
        """,
    )
    suspend fun getServerSongsForLimit(sourceId: String): List<FavoriteSizeRow>

    /**
     * Music limit: the songs the smart playlist [smartPlaylistId] keeps that can play and have no file on the device, in its order.
     */
    @Query(
        """
        SELECT $SONG_SIZE_COLUMNS FROM smart_playlist_selection sel JOIN songs s ON s.songId = sel.songId
        WHERE sel.smartPlaylistId = :smartPlaylistId AND $SONG_VISIBLE AND NOT $SONG_LOCAL
        ORDER BY sel.position
        """,
    )
    suspend fun getKeptSongsForLimit(smartPlaylistId: Long): List<FavoriteSizeRow>

    /** Those of [songIds] that have no file on the device, with what their download takes (at most 900 IDs). */
    @Query("SELECT $SONG_SIZE_COLUMNS FROM songs s WHERE s.songId IN (:songIds) AND $SONG_VISIBLE AND NOT $SONG_LOCAL")
    suspend fun getSizesOfSongs(songIds: List<Long>): List<FavoriteSizeRow>

    /** Music limit: the songs of the stored queue, whose finished downloads stay. */
    @Query("SELECT DISTINCT songId FROM queue_items")
    suspend fun getPlayQueueSongIds(): List<Long>

    /** Music limit: every download with what it takes. */
    @Query(
        """
        SELECT d.sourceUid, ss.songId, d.pinnedBy, d.state, d.bytesTotal, s.durationMs, ss.sizeBytes, ss.bitRate,
               src.enabled AS sourceEnabled
        FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN songs s ON s.songId = ss.songId
        JOIN sources src ON src.sourceId = ss.sourceId
        """,
    )
    suspend fun getDownloadSizes(): List<DownloadSizeRow>

    /**
     * Music limit: plan again when downloads come or go or the finished downloads change that no automation ([pins], a
     * `pinnedBy` starting with [serverPrefix] or [smartPrefix]) holds; those take room the automations no longer have.
     */
    @Query(
        """
        SELECT COUNT(*) AS count,
               COALESCE(SUM(CASE WHEN state = 'DONE' AND COALESCE(pinnedBy, '') NOT IN (:pins)
                   AND COALESCE(pinnedBy, '') NOT LIKE :serverPrefix || '%' AND COALESCE(pinnedBy, '') NOT LIKE :smartPrefix || '%'
                   THEN bytesTotal ELSE 0 END), 0) AS fixedBytes
        FROM downloads
        """,
    )
    fun observeMusicLimitTrigger(pins: List<String>, serverPrefix: String, smartPrefix: String): Flow<MusicLimitTriggerRow>

    /** Downloads made automatically (because of a favorite) whose song the automation no longer wants. */
    @Query(
        """
        SELECT d.* FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN songs s ON s.songId = ss.songId
        WHERE d.pinnedBy = :pinnedBy AND NOT $FAVORITE_WANTED
        """,
    )
    suspend fun getPinnedByWithoutFavorite(pinnedBy: String, withArtists: Boolean): List<DownloadEntity>

    /** A download the user has now requested themselves no longer belongs to the automation. */
    @Query(
        """
        UPDATE downloads SET pinnedBy = :to
        WHERE pinnedBy = :from AND sourceUid IN (SELECT uid FROM song_sources WHERE songId IN (:songIds))
        """,
    )
    suspend fun repinForSongs(from: String, to: String, songIds: List<Long>)

    /** Like [repinForSongs], for all pins starting with [prefix]. */
    @Query(
        """
        UPDATE downloads SET pinnedBy = :to
        WHERE pinnedBy LIKE :prefix || '%' AND sourceUid IN (SELECT uid FROM song_sources WHERE songId IN (:songIds))
        """,
    )
    suspend fun repinPrefixForSongs(prefix: String, to: String, songIds: List<Long>)

    @Query("UPDATE downloads SET pinnedBy = :to WHERE pinnedBy = :from")
    suspend fun repinAll(from: String, to: String)

    @Query("SELECT * FROM downloads WHERE pinnedBy = :pinnedBy")
    suspend fun getPinnedBy(pinnedBy: String): List<DownloadEntity>

    /** Hands the downloads [sourceUids] to the rule [to], whoever had them before. */
    @Query("UPDATE downloads SET pinnedBy = :to WHERE sourceUid IN (:sourceUids)")
    suspend fun repin(sourceUids: List<String>, to: String)

    // --- Smart playlists kept downloaded ---

    /**
     * Downloads with [pinnedBy] whose song the smart playlist [smartPlaylistId] no longer keeps. Those of disabled servers are
     * missing (as in [getPinnedByOutsideAlbums]: their songs only drop out because they are hidden), and so are songs of the stored
     * queue: they may be playing without a network right now.
     */
    @Query(
        """
        SELECT d.* FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN sources src ON src.sourceId = ss.sourceId AND src.enabled = 1
        WHERE d.pinnedBy = :pinnedBy
            AND ss.songId NOT IN (SELECT songId FROM smart_playlist_selection WHERE smartPlaylistId = :smartPlaylistId)
            AND ss.songId NOT IN (SELECT songId FROM queue_items)
        """,
    )
    suspend fun getPinnedByOutsideSelection(pinnedBy: String, smartPlaylistId: Long): List<DownloadEntity>

    /** Those of [songIds] smart playlists keep downloaded right now, in the playlists' order; a song of several once for each. */
    @Query(
        """
        SELECT sel.songId, sel.smartPlaylistId FROM smart_playlist_selection sel
        JOIN smart_playlists p ON p.smartPlaylistId = sel.smartPlaylistId AND p.keepDownloaded = 1 AND p.selectedAt > 0
        WHERE sel.songId IN (:songIds)
        ORDER BY p.name COLLATE NOCASE, p.smartPlaylistId
        """,
    )
    suspend fun getKeptBySmartPlaylists(songIds: List<Long>): List<KeptSongRow>

    // --- Download an entire server ---

    @Query("SELECT DISTINCT songId FROM song_sources WHERE sourceId = :sourceId")
    suspend fun getSongIdsOfSource(sourceId: String): List<Long>

    /** All occurring `pinnedBy` values with this prefix, e.g. `server:`. */
    @Query("SELECT DISTINCT pinnedBy FROM downloads WHERE pinnedBy LIKE :prefix || '%'")
    suspend fun getPinnedByWithPrefix(prefix: String): List<String>

    // --- Automatically download newest and most played albums ---

    /** The most recently added visible albums with songs that have no file on the device (only those count when downloading). */
    @Query(
        """
        SELECT a.albumId FROM albums a
        JOIN songs s ON s.albumId = a.albumId AND $SONG_VISIBLE AND NOT $SONG_LOCAL
        GROUP BY a.albumId
        ORDER BY MAX(s.dateAdded) DESC, a.albumId DESC
        LIMIT :limit
        """,
    )
    fun observeNewestServerAlbumIds(limit: Int): Flow<List<Long>>

    /**
     * Like the "Most played" shelf: the albums played most often since [since] with at least [minPlays] plays, on a
     * tie the most recently played first; only songs without a file on the device are counted.
     */
    @Query(
        """
        SELECT a.albumId FROM albums a
        JOIN songs s ON s.albumId = a.albumId AND $SONG_VISIBLE AND NOT $SONG_LOCAL
        JOIN play_events pe ON pe.songId = s.songId AND pe.playedAt >= :since
        GROUP BY a.albumId
        HAVING COUNT(*) >= :minPlays
        ORDER BY COUNT(*) DESC, MAX(pe.playedAt) DESC
        LIMIT :limit
        """,
    )
    fun observeMostPlayedServerAlbumIds(since: Long, minPlays: Int, limit: Int): Flow<List<Long>>

    /**
     * Downloads with [pinnedBy] whose song belongs to none of the [albumIds]. Downloads of disabled servers are missing: their
     * albums only drop out of the selection because they are hidden, and while disabled everything is kept.
     */
    @Query(
        """
        SELECT d.* FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN sources src ON src.sourceId = ss.sourceId AND src.enabled = 1
        JOIN songs s ON s.songId = ss.songId
        WHERE d.pinnedBy = :pinnedBy AND s.albumId NOT IN (:albumIds)
        """,
    )
    suspend fun getPinnedByOutsideAlbums(pinnedBy: String, albumIds: List<Long>): List<DownloadEntity>

    /** Like [getPinnedByOutsideAlbums], but only what the favorites automation wants; that is handed over to [to]. */
    @Query(
        """
        UPDATE downloads SET pinnedBy = :to
        WHERE pinnedBy = :from AND sourceUid IN (
            SELECT ss.uid FROM song_sources ss JOIN songs s ON s.songId = ss.songId
            WHERE $FAVORITE_WANTED AND s.albumId NOT IN (:albumIds)
        )
        """,
    )
    suspend fun repinFavoritesOutsideAlbums(from: String, to: String, albumIds: List<Long>, withArtists: Boolean)

    // --- Playback ---

    /** Fully downloaded files of a song (usually at most one). */
    @Query(
        """
        SELECT d.filePath FROM downloads d JOIN song_sources ss ON ss.uid = d.sourceUid
        WHERE ss.songId = :songId AND d.state = 'DONE' AND d.filePath IS NOT NULL
        """,
    )
    suspend fun getDoneFilePaths(songId: Long): List<String>

    /** All songs with a finished file of an enabled source (watch: "Shuffle all"). */
    @Query(
        """
        SELECT DISTINCT ss.songId FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN sources src ON src.sourceId = ss.sourceId
        WHERE d.state = 'DONE' AND d.filePath IS NOT NULL AND src.enabled = 1
        """,
    )
    suspend fun getDoneSongIds(): List<Long>

    /** Albums of which at least one song is fully downloaded (watch cover files). */
    @Query(
        """
        SELECT DISTINCT s.albumId FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN songs s ON s.songId = ss.songId
        WHERE d.state = 'DONE'
        """,
    )
    suspend fun getAlbumIdsWithDoneDownload(): List<Long>

    /** The `sourceUid` of one fully downloaded song of [albumId] (watch: asks the phone for the album cover with it). */
    @Query(
        """
        SELECT d.sourceUid FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN songs s ON s.songId = ss.songId
        WHERE d.state = 'DONE' AND s.albumId = :albumId
        LIMIT 1
        """,
    )
    suspend fun getDoneSourceUidOfAlbum(albumId: Long): String?

    // --- Display ---

    /**
     * Offline state of all songs of an album: whether there is a local source and, if any, the download.
     * If a song has several downloads (rare), one of them is returned.
     */
    @Query(
        """
        SELECT s.songId,
               EXISTS(
                   SELECT 1 FROM song_sources ls JOIN sources src ON src.sourceId = ls.sourceId
                   WHERE ls.songId = s.songId AND src.type = 'LOCAL'
               ) AS isLocal,
               d.state, d.bytesDone, d.bytesTotal
        FROM songs s
        LEFT JOIN song_sources ss ON ss.songId = s.songId AND ss.uid IN (SELECT sourceUid FROM downloads)
        LEFT JOIN downloads d ON d.sourceUid = ss.uid
        WHERE s.albumId = :albumId
        GROUP BY s.songId
        """,
    )
    fun observeOfflineRowsOfAlbum(albumId: Long): Flow<List<SongOfflineRow>>

    /** Like [observeOfflineRowsOfAlbum], for all albums whose album artist is [artistId]. */
    @Query(
        """
        SELECT s.songId,
               EXISTS(
                   SELECT 1 FROM song_sources ls JOIN sources src ON src.sourceId = ls.sourceId
                   WHERE ls.songId = s.songId AND src.type = 'LOCAL'
               ) AS isLocal,
               d.state, d.bytesDone, d.bytesTotal
        FROM songs s
        LEFT JOIN song_sources ss ON ss.songId = s.songId AND ss.uid IN (SELECT sourceUid FROM downloads)
        LEFT JOIN downloads d ON d.sourceUid = ss.uid
        WHERE s.albumId IN (SELECT albumId FROM album_artists WHERE artistId = :artistId)
        GROUP BY s.songId
        """,
    )
    fun observeOfflineRowsOfArtist(artistId: Long): Flow<List<SongOfflineRow>>

    @Query("SELECT albumId FROM album_artists WHERE artistId = :artistId")
    suspend fun getAlbumIdsOfArtist(artistId: Long): List<Long>

    /**
     * Download state of all songs with a download (one per song); local songs come from [observeLocalSongIds].
     * Together this gives the offline state of every song without loading the whole library.
     */
    @Query(
        """
        SELECT ss.songId AS songId, 0 AS isLocal, d.state, d.bytesDone, d.bytesTotal
        FROM downloads d JOIN song_sources ss ON ss.uid = d.sourceUid
        GROUP BY ss.songId
        """,
    )
    fun observeDownloadRows(): Flow<List<SongOfflineRow>>

    @Query(
        """
        SELECT DISTINCT ss.songId FROM song_sources ss JOIN sources src ON src.sourceId = ss.sourceId
        WHERE src.type = 'LOCAL'
        """,
    )
    fun observeLocalSongIds(): Flow<List<Long>>

    /** Albums with at least one download; songs without a download are counted in `songCount` too. */
    @Query(
        """
        SELECT a.albumId, a.title, a.albumArtistDisplay, a.year,
               (SELECT COUNT(*) FROM songs WHERE albumId = a.albumId) AS songCount,
               SUM(d.state = 'DONE') AS doneCount,
               SUM(d.state IN ('QUEUED', 'RUNNING')) AS pendingCount,
               SUM(d.state = 'FAILED') AS failedCount,
               SUM(CASE WHEN d.state = 'DONE' THEN d.bytesTotal ELSE 0 END) AS doneBytes
        FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN songs s ON s.songId = ss.songId
        JOIN albums a ON a.albumId = s.albumId
        GROUP BY a.albumId
        ORDER BY a.sortTitle COLLATE NOCASE
        """,
    )
    fun observeAlbumRows(): Flow<List<AlbumDownloadRow>>

    /** Download state of all albums with at least one download, for the badge on tiles and rows. */
    @Query(
        """
        SELECT s.albumId,
               (SELECT COUNT(*) FROM songs WHERE albumId = s.albumId) AS songCount,
               (SELECT COUNT(DISTINCT ls.songId) FROM song_sources ls
                    JOIN sources src ON src.sourceId = ls.sourceId
                    JOIN songs ld ON ld.songId = ls.songId
                WHERE ld.albumId = s.albumId AND src.type = 'LOCAL') AS localCount,
               SUM(d.state = 'DONE') AS doneCount,
               SUM(d.state IN ('QUEUED', 'RUNNING')) AS pendingCount,
               SUM(d.state = 'FAILED') AS failedCount
        FROM downloads d
        JOIN song_sources ss ON ss.uid = d.sourceUid
        JOIN songs s ON s.songId = ss.songId
        GROUP BY s.albumId
        """,
    )
    fun observeAlbumSummaries(): Flow<List<AlbumDownloadSummaryRow>>

    @Query(
        """
        SELECT SUM(state = 'DONE') AS doneCount,
               SUM(state IN ('QUEUED', 'RUNNING')) AS pendingCount,
               SUM(state = 'FAILED') AS failedCount,
               COALESCE(SUM(CASE WHEN state = 'DONE' THEN bytesTotal ELSE 0 END), 0) AS doneBytes,
               COALESCE(SUM(CASE WHEN state = 'RUNNING' THEN bytesDone ELSE 0 END), 0) AS runningBytesDone,
               COALESCE(SUM(CASE WHEN state = 'RUNNING' THEN bytesTotal ELSE 0 END), 0) AS runningBytesTotal
        FROM downloads
        """,
    )
    fun observeTotals(): Flow<DownloadTotalsRow>
}
