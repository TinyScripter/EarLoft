package de.kleinabersmart.earloft.core.data.backup

import de.kleinabersmart.earloft.core.data.repository.pushCollectionFavoriteToServers
import de.kleinabersmart.earloft.core.data.repository.pushFavoriteToServers
import de.kleinabersmart.earloft.core.data.repository.setCollectionFavorite
import de.kleinabersmart.earloft.core.database.dao.BackupDao
import de.kleinabersmart.earloft.core.database.dao.CollectionFavoriteState
import de.kleinabersmart.earloft.core.database.dao.KeyedCollectionFavorite
import de.kleinabersmart.earloft.core.database.dao.KeyedDownloadExclusion
import de.kleinabersmart.earloft.core.database.dao.KeyedFavorite
import de.kleinabersmart.earloft.core.database.dao.KeyedPlayEvent
import de.kleinabersmart.earloft.core.database.dao.KeyedPlaylistEntry
import de.kleinabersmart.earloft.core.database.dao.PlaylistDao
import de.kleinabersmart.earloft.core.database.dao.SmartPlaylistDao
import de.kleinabersmart.earloft.core.database.dao.SyncDao
import de.kleinabersmart.earloft.core.database.entity.DownloadExclusionEntity
import de.kleinabersmart.earloft.core.database.entity.PlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.PlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.PlaylistEntryEntity
import de.kleinabersmart.earloft.core.database.entity.SmartPlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.UserCollectionFavoriteEntity
import de.kleinabersmart.earloft.core.database.entity.UserDownloadExclusionEntity
import de.kleinabersmart.earloft.core.database.entity.UserFavoriteEntity
import de.kleinabersmart.earloft.core.database.entity.UserPlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.UserPlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.UserSmartPlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.UserSongKey
import de.kleinabersmart.earloft.core.database.entity.UserWearSelectionEntity
import de.kleinabersmart.earloft.core.database.entity.WearSelectionEntity
import de.kleinabersmart.earloft.core.model.FavoriteKind
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import java.util.UUID
import javax.inject.Inject

/**
 * The music user data of the backup (review K9, stage 3): local playlists, favorites of songs, albums and artists without a
 * server, listening history, the selection for the watch, the songs whose download the user removed and the smart playlists.
 * Everything but the smart playlists depends on songs and albums that only exist again on a new device after scan or sync; they are
 * found via their metadata ([UserSongKey]). Calls run in the transaction of [UserDataBackup].
 */
class MusicBackup @Inject constructor(
    private val backupDao: BackupDao,
    private val playlistDao: PlaylistDao,
    private val syncDao: SyncDao,
    private val smartPlaylistDao: SmartPlaylistDao,
) {
    /** What of it belongs in the backup; local playlists without a `backupKey` get one in the process. */
    suspend fun read(): MusicData {
        backupDao.localPlaylists().filter { it.backupKey == null }.forEach { backupDao.setBackupKey(it.playlistId, UUID.randomUUID().toString()) }
        return MusicData(
            playlists = backupDao.localPlaylists(),
            playlistEntries = backupDao.localPlaylistEntries(),
            favorites = backupDao.localFavorites(),
            playEvents = backupDao.playEvents(),
            wearSelections = wearSelections(),
            collectionFavorites = backupDao.localCollectionFavorites(),
            downloadExclusions = backupDao.downloadExclusions(),
            smartPlaylists = smartPlaylistDao.getAll(),
        )
    }

    /** The listening history added after the event [afterId] (see [BackupDao.playEventsAfter]). */
    suspend fun playEventsAfter(afterId: Long): List<KeyedPlayEvent> = backupDao.playEventsAfter(afterId)

    /** The keys of the whole listening history here; what is in it needs no applying. */
    suspend fun playKeys(): Set<PlayKey> = backupDao.playEvents().mapTo(HashSet()) { PlayKey(it.song.key, it.playedAt) }

    private suspend fun wearSelections(): List<UserWearSelectionEntity> {
        val selections = backupDao.wearSelections()
        val albums = selections.filter { it.kind == WearSelectionKind.ALBUM }.mapNotNull { it.refId }
            .chunked(MAX_ARGS).flatMap { backupDao.albumKeys(it) }.associateBy { it.albumId }
        val playlists = selections.filter { it.kind == WearSelectionKind.PLAYLIST }.mapNotNull { it.refId }
            .chunked(MAX_ARGS).flatMap { backupDao.playlists(it) }.associateBy { it.playlistId }
        return selections.mapNotNull { selection ->
            when (selection.kind) {
                WearSelectionKind.ALBUM -> albums[selection.refId]?.let { album ->
                    val year = album.year ?: 0
                    UserWearSelectionEntity(albumKey(album.albumArtist, album.album, year), selection.kind, album.albumArtist, album.album, null, selection.addedAt, year)
                }
                WearSelectionKind.PLAYLIST -> playlists[selection.refId]?.playlistRef()?.let { ref ->
                    UserWearSelectionEntity("playlist:$ref", selection.kind, null, null, ref, selection.addedAt)
                }
                WearSelectionKind.FAVORITES -> UserWearSelectionEntity("favorites", selection.kind, null, null, null, selection.addedAt)
            }
        }
    }

    /** The `songId`s of the songs that exist here; missing keys are missing from the result. */
    suspend fun resolve(keys: Collection<UserSongKey>): Map<UserSongKey, Long> =
        keys.groupBy { it.albumArtist to it.album }.flatMap { (album, wanted) ->
            val songs = backupDao.songsOfAlbum(album.first, album.second)
            val albums = songs.groupBy { it.albumId }
            wanted.mapNotNull { key ->
                val albumId = pickAlbum(albums.keys, key.year) { albums.getValue(it).first().year } ?: return@mapNotNull null
                albums.getValue(albumId).firstOrNull { it.disc == key.disc && it.track == key.track && it.title == key.title }?.let { key to it.songId }
            }
        }.toMap()

    /** Whether the selection's target exists here; otherwise it waits in the backup. */
    suspend fun wearTarget(selection: UserWearSelectionEntity): Long? = when (selection.kind) {
        WearSelectionKind.ALBUM -> pickAlbum(backupDao.albumsNamed(selection.albumArtist.orEmpty(), selection.album.orEmpty()), selection.year) { it.year }?.albumId
        WearSelectionKind.PLAYLIST -> selection.playlistRef?.let { playlistId(it) }
        WearSelectionKind.FAVORITES -> 0
    }

    /** Creates the backed-up playlists empty; their entries follow with [applyPlaylists]. */
    suspend fun restorePlaylists(saved: Collection<UserPlaylistEntity>) {
        saved.forEach {
            if (backupDao.playlistByBackupKey(it.playlistKey) == null) {
                playlistDao.insertPlaylist(PlaylistEntity(name = it.name, updatedAt = it.updatedAt, backupKey = it.playlistKey))
            }
        }
    }

    /** How many of the backed-up playlists [keys] don't exist here yet. */
    suspend fun missingPlaylists(keys: Collection<String>): Int = keys.count { backupDao.playlistByBackupKey(it) == null }

    /**
     * Creates the backed-up smart playlists that don't exist here, complete at once: their rules need no songs. One that exists
     * here stays as it is.
     */
    suspend fun restoreSmartPlaylists(saved: Collection<UserSmartPlaylistEntity>) {
        saved.forEach {
            if (smartPlaylistDao.getByBackupKey(it.playlistKey) == null) {
                smartPlaylistDao.insert(
                    SmartPlaylistEntity(
                        name = it.name,
                        specJson = it.specJson,
                        updatedAt = it.updatedAt,
                        backupKey = it.playlistKey,
                        keepDownloaded = it.keepDownloaded,
                    ),
                )
            }
        }
    }

    /** How many of the backed-up smart playlists [keys] don't exist here yet. */
    suspend fun missingSmartPlaylists(keys: Collection<String>): Int = keys.count { smartPlaylistDao.getByBackupKey(it) == null }

    /**
     * Fills the playlists that haven't been changed since restoring with the backed-up entries whose songs
     * exist. Returns the keys of the playlists that are still missing songs.
     */
    suspend fun applyPlaylists(saved: UserDataSnapshot, keys: Collection<String>): List<String> = keys.filter { key ->
        val playlist = saved.playlists[key] ?: return@filter false
        val local = backupDao.playlistByBackupKey(key) ?: return@filter false
        // Changed here: this version applies and is backed up.
        if (local.updatedAt != playlist.updatedAt || local.name != playlist.name) return@filter false
        val entries = saved.entriesOf(key)
        val songIds = resolve(entries.toSet()).let { resolved -> entries.mapNotNull { resolved[it] } }
        val current = playlistDao.getSongIds(local.playlistId)
        // The backup only adds what is missing here: a song whose tags changed since the backup (its key no longer resolves)
        // must not leave the playlist (review4 T2).
        val target = mergedPlaylistSongs(current, songIds)
        if (current != target) {
            playlistDao.deleteEntries(local.playlistId)
            playlistDao.insertEntries(target.mapIndexed { position, songId -> PlaylistEntryEntity(playlistId = local.playlistId, songId = songId, position = position) })
        }
        songIds.size < entries.size
    }

    /** Sets favorites that are older here or missing; returns those whose song is (still) missing. */
    suspend fun applyFavorites(saved: Collection<UserFavoriteEntity>): List<UserFavoriteEntity> {
        val resolved = resolve(saved.map { it.song })
        val states = resolved.values.chunked(MAX_ARGS).flatMap { backupDao.favoriteStates(it) }.associateBy { it.songId }
        saved.forEach { favorite ->
            val songId = resolved[favorite.song] ?: return@forEach
            val state = states[songId] ?: return@forEach
            if (!state.isFavorite && state.favoriteChangedAt < favorite.changedAt) {
                syncDao.setSongFavorite(songId, true, favorite.changedAt)
                syncDao.pushFavoriteToServers(songId, favorite = true)
            }
        }
        return saved.filter { it.song !in resolved }
    }

    /**
     * Excludes the songs whose download the user removed from the automations again; an exclusion here keeps its time. Returns
     * those whose song is (still) missing.
     */
    suspend fun applyDownloadExclusions(saved: Collection<UserDownloadExclusionEntity>): List<UserDownloadExclusionEntity> {
        if (saved.isEmpty()) return emptyList()
        val resolved = resolve(saved.map { it.song }.toSet())
        val exclusions = saved.mapNotNull { row -> resolved[row.song]?.let { DownloadExclusionEntity(it, row.excludedAt) } }
        exclusions.chunked(MAX_ARGS).forEach { backupDao.insertDownloadExclusions(it) }
        return saved.filter { it.song !in resolved }
    }

    /** The album or artist that exists here; otherwise the favorite waits in the backup. */
    suspend fun collectionState(favorite: UserCollectionFavoriteEntity): CollectionFavoriteState? = when (favorite.kind) {
        FavoriteKind.ALBUM -> pickAlbum(backupDao.albumFavoriteStates(favorite.artist, favorite.title), favorite.year) { it.year }
        FavoriteKind.ARTIST -> backupDao.artistFavoriteState(favorite.artist)
        FavoriteKind.SONG -> null
    }

    /** Like [applyFavorites] for albums and artists; returns those whose album or artist is (still) missing. */
    suspend fun applyCollectionFavorites(saved: Collection<UserCollectionFavoriteEntity>): List<UserCollectionFavoriteEntity> =
        saved.filter { favorite ->
            val state = collectionState(favorite) ?: return@filter true
            if (!state.isFavorite && state.favoriteChangedAt < favorite.changedAt) {
                syncDao.setCollectionFavorite(favorite.kind, state.id, true, favorite.changedAt)
                syncDao.pushCollectionFavoriteToServers(favorite.kind, state.id, favorite = true)
            }
            false
        }

    /**
     * Adds missing entries of the listening history; returns those whose song is (still) missing. Plays of another device keep it
     * ([PlayEventEntity.deviceId]); those of this installation ([ownDeviceId]) and of backups that don't name one are its own.
     */
    suspend fun applyPlayEvents(saved: Collection<UserPlayEventEntity>, ownDeviceId: String): List<UserPlayEventEntity> {
        val resolved = resolve(saved.map { it.song }.toSet())
        val missing = saved.groupBy { resolved[it.song] }.flatMap { (songId, events) ->
            if (songId == null) return@flatMap emptyList()
            val known = backupDao.playedAt(songId).toSet()
            events.filter { it.playedAt !in known }.map {
                PlayEventEntity(songId = songId, playedAt = it.playedAt, listenedMs = it.listenedMs, deviceId = it.deviceId.takeIf { d -> d.isNotEmpty() && d != ownDeviceId })
            }
        }
        if (missing.isNotEmpty()) backupDao.insertPlayEvents(missing)
        return saved.filter { it.song !in resolved }
    }

    /** Creates missing selections for the watch; returns those whose album or playlist is (still) missing. */
    suspend fun applyWearSelections(saved: Collection<UserWearSelectionEntity>): List<UserWearSelectionEntity> = saved.filter { selection ->
        val target = wearTarget(selection) ?: return@filter true
        val refId = target.takeIf { selection.kind != WearSelectionKind.FAVORITES }
        backupDao.insertWearSelection(WearSelectionEntity(selection.kind.key(refId), selection.kind, refId, selection.addedAt))
        false
    }

    private suspend fun playlistId(ref: String): Long? {
        val parts = ref.split(REF_SEPARATOR)
        return when {
            parts.size == 2 && parts[0] == LOCAL -> backupDao.playlistByBackupKey(parts[1])?.playlistId
            parts.size == 3 && parts[0] == SERVER -> backupDao.serverPlaylistId(parts[1], parts[2])
            else -> null
        }
    }

    private fun PlaylistEntity.playlistRef(): String? = when {
        boundSourceId == null -> backupKey?.let { LOCAL + REF_SEPARATOR + it }
        else -> remotePlaylistId?.let { SERVER + REF_SEPARATOR + boundSourceId + REF_SEPARATOR + it }
    }

    private companion object {
        const val MAX_ARGS = 500

        /** Without a known year as before version 20 of `user.db`, so that selections of such albums keep their key. */
        fun albumKey(albumArtist: String, album: String, year: Int) =
            "album:$albumArtist$REF_SEPARATOR$album" + if (year != 0) "$REF_SEPARATOR$year" else ""
    }
}

private const val LOCAL = "local"
private const val SERVER = "server"
private const val REF_SEPARATOR = "\u001F"

/**
 * The selection of a server playlist with the local ID of its server ([ids]: backed-up → local, see `UserDataBackup.import`);
 * other selections unchanged.
 */
internal fun UserWearSelectionEntity.withLocalSourceIds(ids: Map<String, String>): UserWearSelectionEntity {
    val parts = playlistRef?.split(REF_SEPARATOR) ?: return this
    if (parts.size != 3 || parts[0] != SERVER) return this
    val local = ids[parts[1]] ?: return this
    val ref = SERVER + REF_SEPARATOR + local + REF_SEPARATOR + parts[2]
    return copy(key = "playlist:$ref", playlistRef = ref)
}

/**
 * The album a backed-up key with [year] (0 = unknown) means among the [candidates] with the same artist and title, by the rule of
 * the merge (`MergeResolver`): the one with the same year, otherwise the only one if one of the two years is unknown. Among several
 * albums of other years none: a favorite that waits is better than one on the wrong edition.
 */
internal fun <T> pickAlbum(candidates: Collection<T>, year: Int, yearOf: (T) -> Int?): T? =
    candidates.firstOrNull { (yearOf(it) ?: 0) == year }
        ?: candidates.singleOrNull()?.takeIf { yearOf(it) == null || year == 0 }

/**
 * The albums that [current] holds rows with a known year for. A row of the same kind without a year (0, from before version 20 of
 * `user.db`) for such an album is obsolete (review3 Q13): it matches no edition if several are in the library, and would stay
 * next to the new rows for good, waiting at every start, and match again on a device with a single edition.
 */
internal class AlbumsWithYear(current: UserDataSnapshot) {
    private val favorites = current.favorites.keys.filter { it.year != 0 }.mapTo(HashSet()) { it.albumArtist to it.album }
    private val playEvents = current.playEvents.values.map { it.song }.filter { it.year != 0 }.mapTo(HashSet()) { it.albumArtist to it.album }
    private val collectionFavorites = current.collectionFavorites.values
        .filter { it.kind == FavoriteKind.ALBUM && it.year != 0 }.mapTo(HashSet()) { it.artist to it.title }
    private val wearSelections = current.wearSelections.values
        .filter { it.kind == WearSelectionKind.ALBUM && it.year != 0 }.mapTo(HashSet()) { it.albumArtist.orEmpty() to it.album.orEmpty() }

    fun supersedes(favorite: UserFavoriteEntity) = favorite.song.year == 0 && (favorite.song.albumArtist to favorite.song.album) in favorites

    fun supersedes(event: UserPlayEventEntity) = event.song.year == 0 && (event.song.albumArtist to event.song.album) in playEvents

    fun supersedes(favorite: UserCollectionFavoriteEntity) =
        favorite.kind == FavoriteKind.ALBUM && favorite.year == 0 && (favorite.artist to favorite.title) in collectionFavorites

    fun supersedes(selection: UserWearSelectionEntity) = selection.kind == WearSelectionKind.ALBUM && selection.year == 0 &&
        (selection.albumArtist.orEmpty() to selection.album.orEmpty()) in wearSelections
}

/** Music user data of the main database, already with keys (see [UserDataSnapshot.ofMain]). */
data class MusicData(
    val playlists: List<PlaylistEntity>,
    val playlistEntries: List<KeyedPlaylistEntry>,
    val favorites: List<KeyedFavorite>,
    val playEvents: List<KeyedPlayEvent>,
    val wearSelections: List<UserWearSelectionEntity>,
    val collectionFavorites: List<KeyedCollectionFavorite>,
    val downloadExclusions: List<KeyedDownloadExclusion>,
    val smartPlaylists: List<SmartPlaylistEntity>,
)

/**
 * The songs of a playlist after applying the backup: [wanted] (the resolved backed-up songs in their order) if every song
 * [current]ly in the playlist is in it. Otherwise (some songs here are unknown to the backup, e.g. because their tags
 * changed) the songs here stay and the missing ones from [wanted] are inserted after their predecessor in the backup.
 */
internal fun mergedPlaylistSongs(current: List<Long>, wanted: List<Long>): List<Long> {
    if (wanted.toSet().containsAll(current)) return wanted
    val result = current.toMutableList()
    val seen = HashMap<Long, Int>()
    var anchor = -1
    wanted.forEach { songId ->
        val occurrence = (seen[songId] ?: 0) + 1
        seen[songId] = occurrence
        val positions = result.indices.filter { result[it] == songId }
        if (positions.size >= occurrence) {
            anchor = positions[occurrence - 1]
        } else {
            anchor += 1
            result.add(anchor, songId)
        }
    }
    return result
}
