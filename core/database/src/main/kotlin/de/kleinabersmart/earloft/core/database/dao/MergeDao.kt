package de.kleinabersmart.earloft.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import de.kleinabersmart.earloft.core.database.entity.AlbumArtistCrossRef
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.AlbumSourceEntity
import de.kleinabersmart.earloft.core.database.entity.ArtistEntity
import de.kleinabersmart.earloft.core.database.entity.ArtistSourceEntity
import de.kleinabersmart.earloft.core.database.entity.LyricsEntity
import de.kleinabersmart.earloft.core.database.entity.SongArtistCrossRef
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongGenreEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity

/** Lookups and writes for deduplication during the library sync. */
@Dao
interface MergeDao {

    // --- Artists ---

    @Query("SELECT * FROM artists WHERE mbid = :mbid LIMIT 1")
    suspend fun findArtistByMbid(mbid: String): ArtistEntity?

    @Query("SELECT * FROM artists WHERE normName = :normName ORDER BY artistId LIMIT 1")
    suspend fun findArtistByNormName(normName: String): ArtistEntity?

    @Insert
    suspend fun insertArtist(artist: ArtistEntity): Long

    @Update
    suspend fun updateArtist(artist: ArtistEntity)

    // --- Albums ---

    @Query("SELECT * FROM albums WHERE mbid = :mbid LIMIT 1")
    suspend fun findAlbumByMbid(mbid: String): AlbumEntity?

    @Query("SELECT * FROM albums WHERE normAlbumArtist = :normAlbumArtist AND normTitle = :normTitle")
    suspend fun findAlbums(normAlbumArtist: String, normTitle: String): List<AlbumEntity>

    @Insert
    suspend fun insertAlbum(album: AlbumEntity): Long

    @Update
    suspend fun updateAlbum(album: AlbumEntity)

    @Query("UPDATE albums SET coverSourceUid = :uid WHERE albumId = :albumId AND coverSourceUid IS NULL")
    suspend fun setAlbumCoverIfMissing(albumId: Long, uid: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlbumArtist(crossRef: AlbumArtistCrossRef)

    // --- Songs ---

    @Query("SELECT * FROM songs WHERE songId = :songId")
    suspend fun getSong(songId: Long): SongEntity?

    @Query("SELECT * FROM songs WHERE albumId = :albumId AND mbid = :mbid LIMIT 1")
    suspend fun findSongByMbid(albumId: Long, mbid: String): SongEntity?

    @Query("SELECT * FROM songs WHERE albumId = :albumId AND normTitle = :normTitle ORDER BY songId")
    suspend fun findSongsByTitle(albumId: Long, normTitle: String): List<SongEntity>

    /** A song whose last source moved to another song; what belongs to it has moved along before. */
    @Query("DELETE FROM songs WHERE songId = :songId AND NOT EXISTS (SELECT 1 FROM song_sources WHERE songId = :songId)")
    suspend fun deleteSongWithoutSources(songId: Long)

    @Insert
    suspend fun insertSong(song: SongEntity): Long

    @Update
    suspend fun updateSong(song: SongEntity)

    @Query("DELETE FROM song_artists WHERE songId = :songId")
    suspend fun deleteSongArtists(songId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongArtist(crossRef: SongArtistCrossRef)

    @Query("DELETE FROM song_genres WHERE songId = :songId")
    suspend fun deleteSongGenres(songId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongGenres(genres: List<SongGenreEntity>)

    // --- Song sources ---

    @Query("SELECT * FROM song_sources WHERE uid = :uid")
    suspend fun getSongSource(uid: String): SongSourceEntity?

    @Query("SELECT COUNT(*) FROM song_sources WHERE songId = :songId")
    suspend fun countSourcesOfSong(songId: Long): Int

    @Query("SELECT * FROM song_sources WHERE songId = :songId")
    suspend fun getSourcesOfSong(songId: Long): List<SongSourceEntity>

    /** The song already has a source from [sourceId] other than [exceptUid]. */
    @Query("SELECT EXISTS (SELECT 1 FROM song_sources WHERE songId = :songId AND sourceId = :sourceId AND uid != :exceptUid)")
    suspend fun hasOtherSourceFrom(songId: Long, sourceId: String, exceptUid: String): Boolean

    @Insert
    suspend fun insertSongSource(songSource: SongSourceEntity)

    @Update
    suspend fun updateSongSource(songSource: SongSourceEntity)

    /**
     * The file on the server has changed: re-download the finished download. Until then it is
     * streamed; the old file is replaced on completion.
     */
    @Query("UPDATE downloads SET state = 'QUEUED', bytesDone = 0 WHERE sourceUid = :uid AND state = 'DONE'")
    suspend fun requeueDownload(uid: String)

    /**
     * Marks the stored lyrics (also "none") of [songIds] as stale ([LyricsEntity.STALE]): they are looked up again the next time they
     * are shown, and kept for when no source answers (offline).
     */
    @Query("UPDATE lyrics SET fetchedAt = ${LyricsEntity.STALE} WHERE songId IN (:songIds)")
    suspend fun markLyricsStale(songIds: List<Long>)

    @Query("UPDATE song_sources SET seenInGeneration = :generation WHERE uid = :uid")
    suspend fun markSeen(uid: String, generation: Long)

    @Query("SELECT COUNT(*) FROM song_sources WHERE sourceId = :sourceId")
    suspend fun countSongSources(sourceId: String): Int

    /** Mark-and-sweep: sources that were no longer seen during the last full sync. */
    @Query("DELETE FROM song_sources WHERE sourceId = :sourceId AND seenInGeneration < :generation")
    suspend fun deleteStaleSongSources(sourceId: String, generation: Long): Int

    // --- Changed server IDs (review G1) ---

    /** The sources [deleteStaleSongSources] is about to remove. */
    @Query("SELECT * FROM song_sources WHERE sourceId = :sourceId AND seenInGeneration < :generation")
    suspend fun getStaleSongSources(sourceId: String, generation: Long): List<SongSourceEntity>

    /** The song still has a source from [sourceId] that the current full sync has seen. */
    @Query(
        "SELECT EXISTS (SELECT 1 FROM song_sources WHERE songId = :songId AND sourceId = :sourceId AND seenInGeneration >= :generation)",
    )
    suspend fun hasFreshSourceFrom(songId: Long, sourceId: String, generation: Long): Boolean

    @Query("SELECT COUNT(*) FROM song_sources WHERE songId = :songId AND NOT (sourceId = :sourceId AND seenInGeneration < :generation)")
    suspend fun countSurvivingSources(songId: Long, sourceId: String, generation: Long): Int

    /**
     * Songs of [albumId] other than [exceptSongId] whose only source is one of [sourceId] seen in the current full sync:
     * the candidates for a track the server now delivers under a new ID.
     */
    @Query(
        """
        SELECT ss.* FROM song_sources ss JOIN songs s ON s.songId = ss.songId
        WHERE s.albumId = :albumId AND s.songId != :exceptSongId
          AND ss.sourceId = :sourceId AND ss.seenInGeneration >= :generation
          AND (SELECT COUNT(*) FROM song_sources o WHERE o.songId = s.songId) = 1
        ORDER BY s.songId
        """,
    )
    suspend fun findSoleFreshSources(albumId: Long, exceptSongId: Long, sourceId: String, generation: Long): List<SongSourceEntity>

    @Query("UPDATE song_sources SET songId = :songId WHERE uid = :uid")
    suspend fun moveSongSource(uid: String, songId: Long)

    @Query("UPDATE play_events SET songId = :into WHERE songId = :from")
    suspend fun movePlayEvents(from: Long, into: Long)

    @Query("UPDATE playlist_entries SET songId = :into WHERE songId = :from")
    suspend fun movePlaylistEntries(from: Long, into: Long)

    @Query("UPDATE queue_items SET songId = :into WHERE songId = :from")
    suspend fun moveQueueItems(from: Long, into: Long)

    /** A smart playlist that already keeps [into] keeps it at its place. */
    @Query("UPDATE OR IGNORE smart_playlist_selection SET songId = :into WHERE songId = :from")
    suspend fun moveSmartSelection(from: Long, into: Long)

    /** Keeps the lyrics [into] already has. */
    @Query("UPDATE OR IGNORE lyrics SET songId = :into WHERE songId = :from")
    suspend fun moveLyrics(from: Long, into: Long)

    /** Keeps the exclusion [into] already has. */
    @Query("UPDATE OR IGNORE download_exclusions SET songId = :into WHERE songId = :from")
    suspend fun moveDownloadExclusions(from: Long, into: Long)

    /**
     * Removes the automatic downloads (any rule but `manual`) of [songId] if the user removed its download: an automation may have
     * fetched it under a new ID before the exclusion moved there (review5 8.16 D4). The files go with the janitor after the sync.
     */
    @Query(
        """
        DELETE FROM downloads WHERE pinnedBy != 'manual'
            AND sourceUid IN (SELECT uid FROM song_sources WHERE songId = :songId)
            AND EXISTS (SELECT 1 FROM download_exclusions WHERE songId = :songId)
        """,
    )
    suspend fun deleteAutomaticDownloadsIfExcluded(songId: Long): Int

    /** The source [uid] now belongs to the song [songId]; its download goes along. */
    @Query("UPDATE downloads SET songId = :songId WHERE sourceUid = :uid")
    suspend fun setDownloadSong(uid: String, songId: Long)

    /** Puts right downloads whose source moved to another song before [setDownloadSong] existed. */
    @Query(
        """
        UPDATE downloads SET songId = (SELECT ss.songId FROM song_sources ss WHERE ss.uid = downloads.sourceUid)
        WHERE songId != (SELECT ss.songId FROM song_sources ss WHERE ss.uid = downloads.sourceUid)
        """,
    )
    suspend fun alignDownloadSongs(): Int

    @Query("UPDATE downloads SET songId = :into WHERE songId = :from")
    suspend fun moveDownloadsOfSong(from: Long, into: Long)

    /** Hands the downloaded file of [fromUid] to [toUid] (same file under a new ID); keeps a download [toUid] already has. */
    @Query("UPDATE OR IGNORE downloads SET sourceUid = :toUid, songId = :songId WHERE sourceUid = :fromUid")
    suspend fun moveDownload(fromUid: String, toUid: String, songId: Long)

    /** Pending server actions (favorite, scrobble) follow the new ID. */
    @Query("UPDATE sync_actions SET targetKey = :toUid WHERE sourceId = :sourceId AND targetKey = :fromUid")
    suspend fun retargetSyncActions(sourceId: String, fromUid: String, toUid: String)

    // --- Album and artist sources ---

    @Query("SELECT * FROM album_sources WHERE sourceId = :sourceId AND remoteId = :remoteId")
    suspend fun getAlbumSource(sourceId: String, remoteId: String): AlbumSourceEntity?

    @Insert
    suspend fun insertAlbumSource(albumSource: AlbumSourceEntity)

    @Update
    suspend fun updateAlbumSource(albumSource: AlbumSourceEntity)

    @Query("DELETE FROM album_sources WHERE sourceId = :sourceId AND seenInGeneration < :generation")
    suspend fun deleteStaleAlbumSources(sourceId: String, generation: Long)

    @Query("SELECT * FROM artist_sources WHERE sourceId = :sourceId AND remoteId = :remoteId")
    suspend fun getArtistSource(sourceId: String, remoteId: String): ArtistSourceEntity?

    @Insert
    suspend fun insertArtistSource(artistSource: ArtistSourceEntity)

    @Update
    suspend fun updateArtistSource(artistSource: ArtistSourceEntity)

    @Query("DELETE FROM artist_sources WHERE sourceId = :sourceId AND seenInGeneration < :generation")
    suspend fun deleteStaleArtistSources(sourceId: String, generation: Long)

    /** Artists of the song and its album. */
    @Query(
        """
        SELECT * FROM artists
        WHERE artistId IN (SELECT artistId FROM song_artists WHERE songId = :songId)
           OR artistId IN (SELECT aa.artistId FROM album_artists aa JOIN songs s ON s.albumId = aa.albumId WHERE s.songId = :songId)
        """,
    )
    suspend fun getArtistsOfSong(songId: Long): List<ArtistEntity>
}
