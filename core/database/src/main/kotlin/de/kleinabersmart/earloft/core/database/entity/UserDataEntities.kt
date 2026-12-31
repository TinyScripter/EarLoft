package de.kleinabersmart.earloft.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import de.kleinabersmart.earloft.core.model.DownloadFailure
import de.kleinabersmart.earloft.core.model.DownloadState
import de.kleinabersmart.earloft.core.model.LyricsKind
import de.kleinabersmart.earloft.core.model.SyncActionType

/** Single source of truth for the download status (no parallel Media3 download index). */
@Entity(
    tableName = "downloads",
    foreignKeys = [
        ForeignKey(
            entity = SongSourceEntity::class,
            parentColumns = ["uid"],
            childColumns = ["sourceUid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("songId")],
)
data class DownloadEntity(
    @PrimaryKey val sourceUid: String,
    val songId: Long,
    val state: DownloadState,
    val filePath: String? = null,
    val bytesDone: Long = 0,
    val bytesTotal: Long? = null,
    /** Who triggered the download, e.g. "album:12", "playlist:3", "manual". */
    val pinnedBy: String? = null,
    /** Why the download failed (v52), as long as [state] is `FAILED`; `null` if unknown (failed before v52). */
    val failure: DownloadFailure? = null,
)

/**
 * A song whose download the user removed (v49): the automations (favorites, whole server, newest and most played albums)
 * leave it alone until the user downloads it again themselves. Goes with its song.
 */
@Entity(
    tableName = "download_exclusions",
    foreignKeys = [
        ForeignKey(entity = SongEntity::class, parentColumns = ["songId"], childColumns = ["songId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class DownloadExclusionEntity(
    @PrimaryKey val songId: Long,
    val excludedAt: Long,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val playlistId: Long = 0,
    val name: String,
    /** `null` = local only; otherwise synced with exactly one server. */
    val boundSourceId: String? = null,
    val remotePlaylistId: String? = null,
    val updatedAt: Long,
    val remoteUpdatedAt: Long? = null,
    /** ID of local playlists in the backup (`user.db`, review K9); a new device assigns a new `playlistId`. */
    @ColumnInfo(defaultValue = "NULL") val backupKey: String? = null,
    /**
     * Songs of the server playlist the library doesn't know (v46, review G15): they are missing here, and a change in the app
     * would remove them on the server, so the server's version wins until they are known.
     */
    @ColumnInfo(defaultValue = "0") val unknownSongs: Int = 0,
)

/**
 * A dynamic playlist (v56, `music_additions.md` 1): no entries, its songs follow from [specJson] (`SmartPlaylistSpecJson`)
 * whenever it is read. Only on this device; the backup (`user.db`) carries it by [backupKey].
 */
@Entity(tableName = "smart_playlists", indices = [Index("backupKey", unique = true)])
data class SmartPlaylistEntity(
    @PrimaryKey(autoGenerate = true) val smartPlaylistId: Long = 0,
    val name: String,
    val specJson: String,
    val updatedAt: Long,
    /** ID in the backup; a new device assigns a new [smartPlaylistId]. */
    val backupKey: String,
    /** Its songs are downloaded and kept up to date ([SmartPlaylistSelectionEntity], v63); the backup carries it. */
    @ColumnInfo(defaultValue = "0") val keepDownloaded: Boolean = false,
    /** When the songs to keep were last chosen (v63); 0 = choose again at the next opportunity (switched on, rules changed). */
    @ColumnInfo(defaultValue = "0") val selectedAt: Long = 0,
)

/**
 * The songs a smart playlist keeps downloaded ([SmartPlaylistEntity.keepDownloaded], v63), as chosen at
 * [SmartPlaylistEntity.selectedAt]. Stored, because the rules give other songs as soon as one is played: it would be deleted right
 * after listening, and every plan of the music limit would choose differently.
 */
@Entity(
    tableName = "smart_playlist_selection",
    primaryKeys = ["smartPlaylistId", "songId"],
    foreignKeys = [
        ForeignKey(
            entity = SmartPlaylistEntity::class,
            parentColumns = ["smartPlaylistId"],
            childColumns = ["smartPlaylistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["songId"],
            childColumns = ["songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("songId")],
)
data class SmartPlaylistSelectionEntity(
    val smartPlaylistId: Long,
    val songId: Long,
    /** Place in the playlist's order when it was chosen. */
    val position: Int,
)

@Entity(
    tableName = "playlist_entries",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["playlistId"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["songId"],
            childColumns = ["songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("playlistId", "position"), Index("songId")],
)
data class PlaylistEntryEntity(
    /** A separate ID allows duplicates in a playlist and reordering without PK conflicts. */
    @PrimaryKey(autoGenerate = true) val entryId: Long = 0,
    val playlistId: Long,
    val songId: Long,
    val position: Int,
)

@Entity(
    tableName = "lyrics",
    foreignKeys = [
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["songId"],
            childColumns = ["songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class LyricsEntity(
    @PrimaryKey val songId: Long,
    val kind: LyricsKind,
    val content: String,
    /** Where the lyrics come from, e.g. "embedded" or a sourceId. */
    val origin: String,
    /** When they were looked up; [STALE] once their song changed since. */
    val fetchedAt: Long,
) {
    companion object {
        /**
         * [fetchedAt] of lyrics whose song changed since (retagged file, new cover): looked up again the next time they are shown,
         * and still shown as long as no source answers.
         */
        const val STALE = 0L
    }
}

/** Persisted queue; index/position/shuffle/repeat live in the DataStore. */
@Entity(
    tableName = "queue_items",
    foreignKeys = [
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["songId"],
            childColumns = ["songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("songId")],
)
data class QueueItemEntity(
    @PrimaryKey val position: Int,
    val songId: Long,
)

@Entity(
    tableName = "play_events",
    foreignKeys = [
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["songId"],
            childColumns = ["songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("songId"), Index("playedAt")],
)
data class PlayEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val songId: Long,
    val playedAt: Long,
    val listenedMs: Long,
    /**
     * The device sync ID of the device the song was played on, from the device sync over Google Drive (schema v62); `null` for
     * this device, its watch included. Every feature counts all of them alike.
     */
    @ColumnInfo(defaultValue = "NULL") val deviceId: String? = null,
)

@Entity(
    tableName = "sync_actions",
    foreignKeys = [
        ForeignKey(
            entity = SourceEntity::class,
            parentColumns = ["sourceId"],
            childColumns = ["sourceId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sourceId", "actionType", "targetKey")],
)
data class SyncActionEntity(
    @PrimaryKey(autoGenerate = true) val actionId: Long = 0,
    val sourceId: String,
    val actionType: SyncActionType,
    /** Song source UID or local playlistId – a remote ID may not exist yet. */
    val targetKey: String,
    val payloadJson: String? = null,
    val createdAt: Long,
    val attempts: Int = 0,
)
