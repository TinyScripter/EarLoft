package de.kleinabersmart.earloft.core.download

import android.util.Log
import androidx.room.withTransaction
import de.kleinabersmart.earloft.core.data.repository.CoverFiles
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.repository.SourcePreference
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistRepository
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.dao.DownloadDao
import de.kleinabersmart.earloft.core.database.dao.FavoriteSizeRow
import de.kleinabersmart.earloft.core.database.dao.LibraryDao
import de.kleinabersmart.earloft.core.database.dao.PlaylistDao
import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadExclusionEntity
import de.kleinabersmart.earloft.core.database.model.SongOfflineRow
import de.kleinabersmart.earloft.core.model.Album
import de.kleinabersmart.earloft.core.model.AlbumDownloadSummary
import de.kleinabersmart.earloft.core.model.AlbumOfflineStatus
import de.kleinabersmart.earloft.core.model.DownloadOverview
import de.kleinabersmart.earloft.core.model.DownloadPins
import de.kleinabersmart.earloft.core.model.DownloadState
import de.kleinabersmart.earloft.core.model.DownloadedAlbum
import de.kleinabersmart.earloft.core.model.OfflineMark
import de.kleinabersmart.earloft.core.model.SmartPlaylist
import de.kleinabersmart.earloft.core.model.SongOfflineLookup
import de.kleinabersmart.earloft.core.model.SongOfflineState
import de.kleinabersmart.earloft.core.model.SongOfflineStatus
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** Songs without a file on the device and roughly what downloading them takes. */
data class DownloadEstimate(val songCount: Int, val bytes: Long)

/** Downloading, removing and displaying downloads (concept 2, "Offline"). */
@Singleton
class DownloadRepository @Inject constructor(
    private val database: EarLoftDatabase,
    private val downloadDao: DownloadDao,
    private val libraryDao: LibraryDao,
    private val playlistDao: PlaylistDao,
    private val smartPlaylists: SmartPlaylistRepository,
    private val storage: DownloadStorage,
    private val scheduler: DownloadScheduler,
    private val coverFiles: CoverFiles,
    private val settings: DownloadSettings,
) {
    private val requests = AtomicLong()

    /** Per song the [requests] count of the last manual download request that covered it (song, album, artist, playlist). */
    private val requestedAt = ConcurrentHashMap<Long, Long>()

    /** Taken when a removal starts waiting for its "Undo" snackbar; see [removeSongsNotRequestedSince]. */
    fun requestStamp(): Long = requests.get()

    /**
     * The removal of [songIds] that waited since [stamp] for its "Undo" snackbar: songs downloaded again in the meantime as part of
     * an album, artist or playlist stay (review5 8.12); otherwise the expired snackbar would delete them and lock them out.
     */
    suspend fun removeSongsNotRequestedSince(songIds: List<Long>, stamp: Long) =
        removeSongs(songIds.filter { (requestedAt[it] ?: 0) <= stamp })

    suspend fun downloadAlbum(albumId: Long): Int =
        enqueue(libraryDao.getSongIdsOfAlbum(albumId), pinnedBy = "album:$albumId")

    suspend fun downloadSongs(songIds: List<Long>): Int = enqueue(songIds, pinnedBy = PINNED_MANUAL)

    /** Downloads all albums whose album artist is [artistId] – album by album, as if manually (downloads overview per album). */
    suspend fun downloadArtist(artistId: Long): Int = downloadDao.getAlbumIdsOfArtist(artistId).sumOf { downloadAlbum(it) }

    suspend fun downloadPlaylist(playlistId: Long): Int =
        enqueue(playlistDao.getSongIds(playlistId), pinnedBy = "playlist:$playlistId")

    /**
     * Downloads the songs matching the smart playlist right now, all of them regardless of what can play at the moment (decision E6:
     * a snapshot). Songs that drop out later stay until the download is removed; new matches only come with downloading again.
     * Nothing for a random order ([de.kleinabersmart.earloft.core.model.SmartPlaylistSpec.canDownload]). One that is kept up to date
     * ([reconcileSmartPlaylists]) stays so: what the user removed or what failed of its songs is fetched again.
     */
    suspend fun downloadSmartPlaylist(smartPlaylistId: Long): Int {
        if (smartPlaylists.get(smartPlaylistId)?.keepDownloaded == true) return downloadKeptSongs(smartPlaylistId)
        val songIds = smartPlaylists.songIdsToDownload(smartPlaylistId) ?: return 0
        return enqueue(songIds, pinnedBy = DownloadPins.smartPlaylist(smartPlaylistId))
    }

    private suspend fun downloadKeptSongs(smartPlaylistId: Long): Int {
        val chunks = smartPlaylists.getSelection(smartPlaylistId).chunked(SQLITE_MAX_VARIABLES)
        chunks.forEach { downloadDao.unexclude(it) }
        if (!applyMusicLimit()) return enqueue(chunks.flatten(), DownloadPins.smartPlaylistKept(smartPlaylistId))
        val failed = chunks.flatMap { downloadDao.getForSongs(it) }.filter { it.state == DownloadState.FAILED }.map { it.sourceUid }
        val retried = failed.chunked(SQLITE_MAX_VARIABLES).sumOf { downloadDao.retryFailed(it) }
        if (retried > 0) scheduler.enqueueNow()
        return retried
    }

    /**
     * What an automation downloading [songIds] roughly fetches: without those that have a file on the device (local or already
     * downloaded) and those whose download the user removed.
     */
    suspend fun estimate(songIds: List<Long>): DownloadEstimate {
        val left = downloadDao.getDownloadSizes().filter { it.state == DownloadState.DONE }.mapTo(HashSet()) { it.songId } + downloadDao.getAllExcluded()
        val rows = songIds.distinct().filter { it !in left }.chunked(SQLITE_MAX_VARIABLES).flatMap { downloadDao.getSizesOfSongs(it) }
        return DownloadEstimate(rows.size, rows.sumOf { plannedSongBytes(it) })
    }

    /**
     * Enqueues the best server source for each song. Songs with a local file or an existing
     * download are skipped; failed downloads of these songs are retried. An automation ([isAutomatic]) skips songs whose
     * download the user removed; a manual download takes them back (concept 5.3 "Removed by the user").
     * [retryFailed]: the user asked for it just now, so it doesn't wait behind a backoff either; the automations pass `false`.
     * @return number of newly enqueued or retried songs.
     */
    private suspend fun enqueue(songIds: List<Long>, pinnedBy: String, retryFailed: Boolean = true): Int {
        if (songIds.isEmpty()) return 0
        val count = database.withTransaction {
            val wanted = songIds.distinct().chunked(SQLITE_MAX_VARIABLES)
            val chunks = if (isAutomatic(pinnedBy)) {
                val excluded = wanted.flatMapTo(HashSet()) { downloadDao.getExcluded(it) }
                wanted.flatten().filter { it !in excluded }.chunked(SQLITE_MAX_VARIABLES)
            } else {
                val request = requests.incrementAndGet()
                wanted.forEach { chunk -> chunk.forEach { requestedAt[it] = request } }
                wanted.forEach { downloadDao.unexclude(it) }
                wanted
            }
            // A download belongs to the strongest rule that wants it (manual > whole server > smart playlists kept up to date >
            // newest/most played albums > favorites): whoever requests an automatically downloaded song themselves keeps it even
            // without a favorite.
            weakerPins(pinnedBy).forEach { weaker -> chunks.forEach { downloadDao.repinForSongs(weaker, pinnedBy, it) } }
            if (takesOverKeptSmartPlaylists(pinnedBy)) {
                chunks.forEach { downloadDao.repinPrefixForSongs(DownloadPins.SMART_PLAYLIST_KEPT_PREFIX, pinnedBy, it) }
            }
            // A request of the user (by hand, album, playlist, another smart playlist) also takes over what a smart playlist fetched:
            // removing that smart playlist's download no longer takes them away (before, whoever came first kept the download). The
            // smart playlist gets back what it still matches when the newer one goes ([smartPlaylistsWanting]).
            if (!isAutomatic(pinnedBy)) {
                chunks.forEach { chunk ->
                    val fetchedBySmart = downloadDao.getForSongs(chunk)
                        .filter { it.pinnedBy != pinnedBy && DownloadPins.smartPlaylistId(it.pinnedBy) != null }
                    if (fetchedBySmart.isNotEmpty()) downloadDao.repin(fetchedBySmart.map { it.sourceUid }, pinnedBy)
                }
            }
            val sourcesBySong = chunks.flatMap { libraryDao.getPlayableSourcesOfSongs(it) }.groupBy { it.songId }
            val alreadyDownloaded = chunks.flatMapTo(HashSet()) { downloadDao.getSongIdsWithDownload(it) }

            val newDownloads = sourcesBySong
                .filter { (songId, sources) ->
                    songId !in alreadyDownloaded && sources.none { it.sourceType == SourceType.LOCAL }
                }
                .map { (songId, sources) ->
                    DownloadEntity(
                        sourceUid = sources.sortedWith(SourcePreference).first().uid,
                        songId = songId,
                        state = DownloadState.QUEUED,
                        pinnedBy = pinnedBy,
                    )
                }
            downloadDao.insertIfAbsent(newDownloads)
            val failed = if (retryFailed) {
                chunks.flatMap { downloadDao.getForSongs(it) }.filter { it.state == DownloadState.FAILED }.map { it.sourceUid }
            } else {
                emptyList()
            }
            val retried = failed.chunked(SQLITE_MAX_VARIABLES).sumOf { downloadDao.retryFailed(it) }
            newDownloads.size + retried
        }
        if (count > 0) {
            if (retryFailed) scheduler.enqueueNow() else scheduler.enqueue()
        }
        return count
    }

    /** The user removes downloads (including waiting ones): the automations no longer download these songs ([removeByUser]). */
    suspend fun removeAlbum(albumId: Long) = removeByUser(downloadDao.getForAlbum(albumId))

    suspend fun removeArtist(artistId: Long) = downloadDao.getAlbumIdsOfArtist(artistId).forEach { removeAlbum(it) }

    suspend fun removeSongs(songIds: List<Long>) =
        removeByUser(songIds.distinct().chunked(SQLITE_MAX_VARIABLES).flatMap { downloadDao.getForSongs(it) })

    /**
     * Removes the playlist's downloads without excluding its songs from automations: playlists often contain
     * favorites or automatic albums, so removing a playlist download must not lock them out (review5 P34). A song an automation
     * wants right now isn't deleted either but goes back to it, so it needn't be downloaded again (review5 8.12).
     */
    suspend fun removePlaylist(playlistId: Long) {
        val songIds = playlistDao.getSongIds(playlistId).distinct()
        val downloads = songIds.chunked(SQLITE_MAX_VARIABLES).flatMap { downloadDao.getForSongs(it) }
        val wanted = automationsWanting(songIds) + smartPlaylistsWanting(songIds)
        val (kept, removed) = downloads.partition { it.songId in wanted }
        database.withTransaction {
            kept.filter { it.pinnedBy != wanted.getValue(it.songId) }
                .groupBy { wanted.getValue(it.songId) }
                .forEach { (pin, list) -> list.map { it.sourceUid }.chunked(SQLITE_MAX_VARIABLES).forEach { downloadDao.repin(it, pin) } }
        }
        remove(removed)
    }

    /**
     * Removes what the smart playlist's download fetched, also songs that no longer match; songs that came with an album, a playlist
     * or by hand stay (those take a smart playlist's download over, [enqueue]). As with [removePlaylist], nothing is excluded from the
     * automations, and a song one of them or another downloaded smart playlist wants goes back to it. One that is kept up to date no
     * longer is: otherwise its songs would come back.
     */
    suspend fun removeSmartPlaylist(smartPlaylistId: Long) = smartLock.withLock {
        smartPlaylists.setKeepDownloaded(smartPlaylistId, false)
        val pin = DownloadPins.smartPlaylist(smartPlaylistId)
        handBackOrRemove(downloadDao.getPinnedBy(pin), except = pin)
    }

    /**
     * [downloads] a smart playlist no longer wants: those an automation or another downloaded smart playlist (other than [except])
     * wants go to it, the rest is deleted without being excluded.
     */
    private suspend fun handBackOrRemove(downloads: List<DownloadEntity>, except: String) {
        if (downloads.isEmpty()) return
        val songIds = downloads.map { it.songId }.distinct()
        val wanted = automationsWanting(songIds) + smartPlaylistsWanting(songIds, except = except)
        val (kept, removed) = downloads.partition { it.songId in wanted }
        database.withTransaction {
            kept.groupBy { wanted.getValue(it.songId) }
                .forEach { (pin, list) -> list.map { it.sourceUid }.chunked(SQLITE_MAX_VARIABLES).forEach { downloadDao.repin(it, pin) } }
        }
        remove(removed)
    }

    /** The rules the automations last reconciled with ([AutoDownloads]); `null` before the first reconcile. */
    @Volatile private var favoritesRule: Boolean? = null

    @Volatile private var favoriteArtistsRule = false

    @Volatile private var serverRule: Set<String>? = null

    @Volatile private var autoAlbumsRule: List<Long>? = null

    /** Whether [autoAlbumsRule] was set; there `null` also means that both album rules are off. */
    @Volatile private var autoAlbumsReconciled = false

    /**
     * Of [songIds], those an automation wants right now, with its pin; the strongest wins as in [enqueue] (whole server > smart
     * playlists kept up to date > newest and most played albums > favorites). Songs the user removed are left out, as the automations
     * skip them. A rule that hasn't reconciled since the app started comes from the settings: at startup the smart playlists may
     * reconcile first, and would delete what another automation is about to want.
     */
    private suspend fun automationsWanting(songIds: List<Long>): Map<Long, String> {
        val wanted = HashMap<Long, String>()
        val reconciledFavorites = favoritesRule
        if (reconciledFavorites ?: settings.autoDownloadFavorites.first()) {
            val withArtists = if (reconciledFavorites != null) favoriteArtistsRule else settings.autoDownloadFavoriteArtists.first()
            val favorites = downloadDao.getFavoriteSongIds(withArtists).toHashSet()
            songIds.filter { it in favorites }.forEach { wanted[it] = PINNED_FAVORITES }
        }
        val autoAlbums = if (autoAlbumsReconciled) {
            autoAlbumsRule
        } else {
            autoAlbumIds(settings.autoDownloadNewestAlbums.first(), settings.autoDownloadMostPlayedAlbums.first()).first()
        }
        autoAlbums?.let { albumIds ->
            val songs = albumIds.flatMapTo(HashSet()) { libraryDao.getSongIdsOfAlbum(it) }
            songIds.filter { it in songs }.forEach { wanted[it] = PINNED_AUTO_ALBUMS }
        }
        val keptBy = HashMap<Long, String>()
        songIds.chunked(SQLITE_MAX_VARIABLES).flatMap { downloadDao.getKeptBySmartPlaylists(it) }
            .forEach { keptBy.putIfAbsent(it.songId, DownloadPins.smartPlaylistKept(it.smartPlaylistId)) }
        wanted += keptBy
        val servers = serverRule ?: settings.autoDownloadServers.first()
        if (servers.isNotEmpty()) {
            songIds.chunked(SQLITE_MAX_VARIABLES).flatMap { libraryDao.getPlayableSourcesOfSongs(it) }
                .filter { it.sourceId in servers }
                .forEach { wanted[it.songId] = PINNED_SERVER_PREFIX + it.sourceId }
        }
        if (wanted.isEmpty()) return wanted
        val excluded = wanted.keys.toList().chunked(SQLITE_MAX_VARIABLES).flatMapTo(HashSet()) { downloadDao.getExcluded(it) }
        return wanted - excluded
    }

    /**
     * Of [songIds], those another downloaded smart playlist (one that holds a download, other than [except]) matches right now, with
     * its pin. Its download is a snapshot, so this asks its rules again; what no longer matches it isn't kept. A smart playlist's
     * download is stronger than the automations ([enqueue] takes theirs over), so this wins over [automationsWanting].
     */
    private suspend fun smartPlaylistsWanting(songIds: List<Long>, except: String? = null): Map<Long, String> {
        if (songIds.isEmpty()) return emptyMap()
        val pins = downloadDao.getPinnedByWithPrefix(DownloadPins.SMART_PLAYLIST_PREFIX) - setOfNotNull(except)
        if (pins.isEmpty()) return emptyMap()
        val asked = songIds.toHashSet()
        val wanted = HashMap<Long, String>()
        for (pin in pins.sorted()) {
            val id = DownloadPins.smartPlaylistId(pin) ?: continue
            smartPlaylists.songIdsToDownload(id)?.forEach { songId -> if (songId in asked) wanted.putIfAbsent(songId, pin) }
        }
        return wanted
    }

    /**
     * Removed by the user: the songs are remembered so that no automation brings them back on its next reconcile (previously a
     * removed favorite came back right away). Downloading them manually releases them again. Removals by the automations
     * themselves ([remove]) remember nothing.
     */
    private suspend fun removeByUser(downloads: List<DownloadEntity>) {
        if (downloads.isEmpty()) return
        exclude(downloads.map { it.sourceUid }.chunked(SQLITE_MAX_VARIABLES).flatMap { downloadDao.getSongIdsOfSources(it) })
        remove(downloads)
    }

    /**
     * Drops what an automation queued or downloaded for a song the user excluded. The automations skip excluded songs, but the
     * exclusions of a backup are applied while the sync brings the songs, not atomically with a reconcile: a song can be queued
     * just before its exclusion arrives, and no later reconcile would remove it (it is still a favorite or on the server).
     */
    private suspend fun dropExcludedAutomatic() {
        remove(
            downloadDao.getAutomaticOfExcluded(
                listOf(PINNED_FAVORITES, PINNED_AUTO_ALBUMS),
                serverPrefix = PINNED_SERVER_PREFIX,
                smartPrefix = DownloadPins.SMART_PLAYLIST_KEPT_PREFIX,
            ),
        )
    }

    private suspend fun exclude(songIds: List<Long>) {
        val now = System.currentTimeMillis()
        songIds.distinct().chunked(SQLITE_MAX_VARIABLES).forEach { chunk ->
            downloadDao.exclude(chunk.map { DownloadExclusionEntity(it, now) })
        }
    }

    /**
     * Reconciles the automatic downloads with the favorites ([enabled] = setting): favorites and the songs of
     * favorited albums – with [withArtists] also those of favorited artists – are downloaded, what nobody wants anymore
     * is removed. If the automation is off, its downloads are kept (now as manual). A song whose download the user removed
     * stays removed until they download it themselves ([removeByUser]).
     */
    suspend fun reconcileFavoriteDownloads(enabled: Boolean, withArtists: Boolean = false) {
        favoritesRule = enabled
        favoriteArtistsRule = withArtists
        if (!enabled) {
            downloadDao.repinAll(PINNED_FAVORITES, PINNED_MANUAL)
            return
        }
        dropExcludedAutomatic()
        // Under the music limit the plan removes what nobody wants anymore, except songs of the stored queue.
        if (applyMusicLimit()) return
        remove(downloadDao.getPinnedByWithoutFavorite(PINNED_FAVORITES, withArtists))
        // Don't retry failed ones on every change: otherwise a broken song slows down every reconcile.
        enqueue(downloadDao.getFavoriteSongIds(withArtists), PINNED_FAVORITES, retryFailed = false)
    }

    /** Held around choosing, handing over and removing the songs of smart playlists; taken before [limitLock]. */
    private val smartLock = Mutex()

    /**
     * Reconciles the smart playlists kept up to date: about once a day, and at once when one is switched on or its rules change, their
     * songs are chosen anew ([SmartPlaylistRepository.refreshSelections]). New ones are enqueued; what dropped out goes to another
     * automation or playlist that wants it, otherwise it is deleted – except songs of the stored queue, which stay until a later
     * reconcile. Those of a playlist switched off or deleted are kept, as its snapshot or as manual ones.
     */
    suspend fun reconcileSmartPlaylists() = smartLock.withLock {
        val kept = smartPlaylists.refreshSelections()
        releaseSwitchedOff()
        if (kept.isEmpty()) return@withLock
        kept.forEach { id ->
            val pin = DownloadPins.smartPlaylistKept(id)
            handBackOrRemove(downloadDao.getPinnedByOutsideSelection(pin, id), except = pin)
        }
        dropExcludedAutomatic()
        if (applyMusicLimit()) return@withLock
        // As with favorites: don't retry failed ones on every reconcile.
        kept.forEach { enqueue(smartPlaylists.getSelection(it), DownloadPins.smartPlaylistKept(it), retryFailed = false) }
    }

    /** Normally there are none; a reconcile or plan running while the switch was turned off may have enqueued some more. */
    private suspend fun releaseSwitchedOff() {
        val pins = downloadDao.getPinnedByWithPrefix(DownloadPins.SMART_PLAYLIST_KEPT_PREFIX)
        if (pins.isEmpty()) return
        val playlists = smartPlaylists.getAll().associateBy { DownloadPins.smartPlaylistKept(it.id) }
        pins.forEach { pin ->
            val playlist = playlists[pin]
            when {
                playlist == null -> downloadDao.repinAll(pin, PINNED_MANUAL)
                !playlist.keepDownloaded -> downloadDao.repinAll(pin, DownloadPins.smartPlaylist(playlist.id))
            }
        }
    }

    /** The smart playlists [reconcileSmartPlaylists] looks after. */
    fun keptSmartPlaylists(): Flow<List<SmartPlaylist>> = smartPlaylists.observeKept()

    private val limitLock = Mutex()

    /**
     * The real size of downloads the music limit dropped, by song, for songs whose server gives no size (guarded by [limitLock]).
     * Their estimate may be too small: without this the next plan would fit such a song in again, download it, find it too big and
     * drop it, on every reconcile. Only kept while the app runs; after a restart [ESTIMATE_MARGIN_PERCENT] has to do.
     */
    private val droppedBytes = HashMap<Long, Long>()

    /**
     * The music limit ([DownloadSettings.musicLimitGb]): the automations download what [planMusicLimit] picks within the room the
     * user's own downloads leave, everything else they hold goes (without being excluded: it comes back once there is room). The
     * rules come from the settings, not from what the reconciles last saw, so every caller plans alike, also right after the app
     * starts. Downloads of a disabled server count but stay, as without a limit, and so do finished ones of the stored queue: they may
     * be playing without a network right now. Failed ones aren't retried here.
     * @return `false` without a limit: the caller enqueues as before.
     */
    suspend fun applyMusicLimit(): Boolean = limitLock.withLock {
        val limitGb = settings.musicLimitGb.first()
        if (limitGb <= 0) return@withLock false
        val favoritesOn = settings.autoDownloadFavorites.first()
        val albumIds = autoAlbumIds(settings.autoDownloadNewestAlbums.first(), settings.autoDownloadMostPlayedAlbums.first()).first()
        val servers = settings.autoDownloadServers.first()
        // Without those whose songs aren't chosen yet: what they hold is left alone until then.
        val keptPlaylists = smartPlaylists.keptWithSelection()
        val keptPins = keptPlaylists.mapTo(HashSet()) { DownloadPins.smartPlaylistKept(it) }
        // Only the downloads of a rule that is on are the automations' to plan. Those of a rule just switched off are kept: its
        // reconcile hands them over as manual, but may run after this plan (another rule's reconcile or the trigger came first).
        val ruleOn = { pin: String ->
            when {
                pin == PINNED_FAVORITES -> favoritesOn
                pin == PINNED_AUTO_ALBUMS -> albumIds != null
                pin.startsWith(PINNED_SERVER_PREFIX) -> pin.removePrefix(PINNED_SERVER_PREFIX) in servers
                else -> pin in keptPins
            }
        }
        val downloads = downloadDao.getDownloadSizes()
        val playQueue = downloadDao.getPlayQueueSongIds().toHashSet()
        val (automatic, fixed) = downloads.partition {
            it.sourceEnabled && it.pinnedBy?.let(ruleOn) == true && !(it.state == DownloadState.DONE && it.songId in playQueue)
        }
        val done = automatic.filter { it.state == DownloadState.DONE }.associate { it.songId to (it.bytesTotal ?: 0) }
        val sized = { row: FavoriteSizeRow -> SizedSong(row.songId, done[row.songId] ?: droppedBytes[row.songId] ?: plannedSongBytes(row)) }
        val wishes = buildList {
            if (favoritesOn) {
                val withArtists = settings.autoDownloadFavoriteArtists.first()
                add(AutomationWish(PINNED_FAVORITES, downloadDao.getFavoritesForLimit(withArtists).map(sized)))
            }
            keptPlaylists.forEach { id ->
                add(AutomationWish(DownloadPins.smartPlaylistKept(id), downloadDao.getKeptSongsForLimit(id).map(sized)))
            }
            if (albumIds != null) {
                // Album by album in the rule's order (newest, then most played); at most a few hundred.
                add(AutomationWish(PINNED_AUTO_ALBUMS, albumIds.flatMap { downloadDao.getAlbumSongsForLimit(it) }.map(sized)))
            }
            servers.sorted().forEach { sourceId ->
                add(AutomationWish(PINNED_SERVER_PREFIX + sourceId, downloadDao.getServerSongsForLimit(sourceId).map(sized)))
            }
        }
        val budget = limitGb * BYTES_PER_GB - fixed.sumOf { it.takenBytes() }
        val plan = planMusicLimit(wishes, fixed.mapTo(HashSet()) { it.songId } + downloadDao.getAllExcluded(), budget, ::pinStrength)
        val dropped = automatic.filter { it.songId !in plan }.mapTo(HashSet()) { it.sourceUid }
        automatic.forEach { row ->
            val bytes = row.bytesTotal ?: 0
            if (row.songId !in plan && row.state == DownloadState.DONE && bytes > 0 && (row.sizeBytes ?: 0) <= 0) droppedBytes[row.songId] = bytes
        }
        if (dropped.isNotEmpty()) remove(downloadDao.getAll().filter { it.sourceUid in dropped })
        // In the plan's order, so the worker (oldest queued first) loads the favorites before the rest.
        plan.entries.groupBy({ it.value }, { it.key }).forEach { (pin, songIds) -> enqueue(songIds, pin, retryFailed = false) }
        Log.i(TAG, "Music limit $limitGb GB: ${plan.size} songs planned, ${dropped.size} downloads dropped")
        true
    }

    /** Changes when the music limit has to plan again ([applyMusicLimit]): downloads came or went, or the user's own ones changed. */
    fun musicLimitTrigger(): Flow<Any> =
        downloadDao.observeMusicLimitTrigger(
            listOf(PINNED_FAVORITES, PINNED_AUTO_ALBUMS),
            serverPrefix = PINNED_SERVER_PREFIX,
            smartPrefix = DownloadPins.SMART_PLAYLIST_KEPT_PREFIX,
        ).distinctUntilChanged()

    /**
     * Shared download limit (car, [SharedDownloadLimit]): exactly [songIds] are downloaded, under the favorites' pin; every other song
     * download goes without being excluded (the car downloads nothing by hand). Failed ones aren't retried on every change.
     */
    suspend fun reconcileSelection(songIds: List<Long>) {
        val wanted = songIds.toHashSet()
        remove(downloadDao.getAll().filter { it.songId !in wanted })
        enqueue(songIds, PINNED_FAVORITES, retryFailed = false)
    }

    /** Shared download limit: deletes every song download without excluding it; the planner fetches again what it still wants. */
    suspend fun removeAllUnexcluded() = remove(downloadDao.getAll())

    /** Shared download limit: favorites with their estimated size, the most recently favorited first. */
    internal fun favoritesNewestFirst(): Flow<List<FavoriteSizeRow>> = downloadDao.observeFavoritesNewestFirst()

    /** Whether songs wait for or are in their download. */
    internal suspend fun hasPending(): Boolean = downloadDao.countPending() > 0

    /** What the favorites automation wants to download (see [reconcileFavoriteDownloads]). */
    fun favoriteSongIds(withArtists: Boolean): Flow<List<Long>> = downloadDao.observeFavoriteSongIds(withArtists)

    /**
     * Reconciles the servers from which everything should be downloaded ([sourceIds] = setting): their songs
     * are enqueued (including newly added ones), favorite downloads of these songs are transferred to the server rule.
     * For servers that were switched off the files are kept (now as manual), as with favorites. Whatever is no longer
     * on the server disappears with its song source anyway.
     */
    suspend fun reconcileServerDownloads(sourceIds: Set<String>) {
        serverRule = sourceIds
        downloadDao.getPinnedByWithPrefix(PINNED_SERVER_PREFIX)
            .filter { it.removePrefix(PINNED_SERVER_PREFIX) !in sourceIds }
            .forEach { downloadDao.repinAll(it, PINNED_MANUAL) }
        if (sourceIds.isNotEmpty()) dropExcludedAutomatic()
        if (applyMusicLimit()) return
        sourceIds.forEach { sourceId ->
            // As with favorites: don't retry failed ones on every reconcile.
            enqueue(downloadDao.getSongIdsOfSource(sourceId), PINNED_SERVER_PREFIX + sourceId, retryFailed = false)
        }
    }

    /**
     * The albums the automation should download as "newest" ([newest]) and "most played" ([mostPlayed], like the shelf on Home),
     * combined; `null` if both are off (0). The period for "most played" is recalculated hourly.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun autoAlbumIds(newest: Int, mostPlayed: Int): Flow<List<Long>?> {
        if (newest <= 0 && mostPlayed <= 0) return flowOf(null)
        val mostPlayedIds = LibraryRepository.windowStarts(LibraryRepository.MOST_PLAYED_PERIOD_MS).flatMapLatest { since ->
            downloadDao.observeMostPlayedServerAlbumIds(since, LibraryRepository.MOST_PLAYED_MIN_PLAYS, mostPlayed.coerceAtLeast(0))
        }
        return combine(
            downloadDao.observeNewestServerAlbumIds(newest.coerceAtLeast(0)),
            mostPlayedIds,
        ) { newestIds, mostPlayedIds -> (newestIds + mostPlayedIds).distinct() }
    }

    /**
     * Reconciles the automatically downloaded newest and most played albums ([albumIds] from [autoAlbumIds]): their songs
     * are enqueued, downloads of albums that dropped out are removed – favorites are handed over to the favorites automation
     * if it is on ([keepFavorites], with [favoriteArtists] as there). If both are off (`null`), their downloads are kept
     * (now as manual), only the favorites' ones still go to its automation.
     */
    suspend fun reconcileAlbumDownloads(albumIds: List<Long>?, keepFavorites: Boolean, favoriteArtists: Boolean = false) {
        autoAlbumsRule = albumIds
        autoAlbumsReconciled = true
        if (albumIds == null) {
            if (keepFavorites) downloadDao.repinFavoritesOutsideAlbums(PINNED_AUTO_ALBUMS, PINNED_FAVORITES, emptyList(), favoriteArtists)
            downloadDao.repinAll(PINNED_AUTO_ALBUMS, PINNED_MANUAL)
            return
        }
        if (keepFavorites) downloadDao.repinFavoritesOutsideAlbums(PINNED_AUTO_ALBUMS, PINNED_FAVORITES, albumIds, favoriteArtists)
        dropExcludedAutomatic()
        // As with favorites: under the music limit the plan removes the albums that dropped out.
        if (applyMusicLimit()) return
        remove(downloadDao.getPinnedByOutsideAlbums(PINNED_AUTO_ALBUMS, albumIds))
        // As with favorites: don't retry failed ones on every reconcile.
        enqueue(albumIds.flatMap { libraryDao.getSongIdsOfAlbum(it) }, PINNED_AUTO_ALBUMS, retryFailed = false)
    }

    /** Offline state of arbitrary songs, for all lists. */
    fun songStatuses(): Flow<SongOfflineLookup> =
        combine(downloadDao.observeDownloadRows(), downloadDao.observeLocalSongIds()) { rows, local ->
            SongOfflineLookup(rows.associate { it.songId to it.toStatus() }, local.toHashSet())
        }

    /** "Remove all": like [removeByUser], the automations leave the songs alone afterwards. */
    suspend fun removeAll() {
        val all = downloadDao.getAll()
        exclude(downloadDao.getSongIdsOfAllDownloads())
        downloadDao.deleteAll()
        withContext(Dispatchers.IO) { all.forEach(storage::delete) }
    }

    /** A running download notices the removal at its next progress update and aborts. */
    private suspend fun remove(downloads: List<DownloadEntity>) {
        if (downloads.isEmpty()) return
        downloads.map { it.sourceUid }.chunked(SQLITE_MAX_VARIABLES).forEach { downloadDao.delete(it) }
        withContext(Dispatchers.IO) { downloads.forEach(storage::delete) }
        // The cover stays: it belongs to the offline images as long as the album exists (`OfflineImages`).
    }

    /** [replace]: the job starts now instead of after a waiting one (e.g. one that only runs on the charger, review4 T62). */
    suspend fun retryFailed(replace: Boolean = false) {
        if (downloadDao.retryFailed() == 0) return
        if (replace) scheduler.enqueue(replace = true) else scheduler.enqueueNow()
    }

    /** After saving a server (e.g. new password): retry its failed downloads. */
    suspend fun retryFailedOf(sourceId: String) {
        if (downloadDao.retryFailedOfSource(sourceId) > 0) scheduler.enqueueNow()
    }

    /** After app start: resume waiting downloads in case WorkManager lost the job. */
    suspend fun resumePending() {
        // Even without waiting downloads: the job fetches missing covers of downloaded albums.
        val coversMissing = downloadDao.getAlbumIdsWithDoneDownload().any { !coverFiles.has(it) }
        if (downloadDao.countPending() > 0 || coversMissing) scheduler.resume()
    }

    /** When the user opens the app: what waits for an unreachable server tries again now, e.g. back home. */
    suspend fun resumeOnAppOpened() {
        if (downloadDao.countPending() > 0) scheduler.resumeNow()
    }

    /** After changing the Wi-Fi setting, replace the job with new constraints. */
    suspend fun rescheduleAfterSettingsChange() {
        if (downloadDao.countPending() > 0) scheduler.enqueue(replace = true)
    }

    fun albumStatus(albumId: Long): Flow<AlbumOfflineStatus> =
        downloadDao.observeOfflineRowsOfAlbum(albumId)
            .map { rows -> AlbumOfflineStatus(rows.associate { it.songId to it.toStatus() }) }
            .distinctUntilChanged()

    /** Combined download state of all albums of an artist (like [albumStatus]). */
    fun artistStatus(artistId: Long): Flow<AlbumOfflineStatus> =
        downloadDao.observeOfflineRowsOfArtist(artistId)
            .map { rows -> AlbumOfflineStatus(rows.associate { it.songId to it.toStatus() }) }
            .distinctUntilChanged()

    /** Marker per album with a download (tiles, rows); albums without a download are missing. */
    fun albumMarks(): Flow<Map<Long, OfflineMark>> =
        downloadDao.observeAlbumSummaries().map { rows ->
            buildMap {
                rows.forEach { row ->
                    val summary = AlbumDownloadSummary(row.songCount, row.localCount, row.doneCount, row.pendingCount, row.failedCount)
                    summary.mark?.let { put(row.albumId, it) }
                }
            }
        }.distinctUntilChanged()

    fun downloadedAlbums(): Flow<List<DownloadedAlbum>> =
        downloadDao.observeAlbumRows().map { rows ->
            rows.map {
                DownloadedAlbum(
                    album = Album(
                        id = it.albumId,
                        title = it.title,
                        artist = it.albumArtistDisplay,
                        year = it.year,
                        songCount = it.songCount,
                    ),
                    downloadedSongs = it.doneCount,
                    pendingSongs = it.pendingCount,
                    failedSongs = it.failedCount,
                    sizeBytes = it.doneBytes,
                )
            }
        }

    fun overview(): Flow<DownloadOverview> =
        combine(downloadDao.observeTotals(), downloadDao.observeFailureCounts()) { totals, failures ->
            DownloadOverview(
                failure = failures.firstOrNull { it.failure != null }?.failure,
                downloadedSongs = totals.doneCount,
                pendingSongs = totals.pendingCount,
                failedSongs = totals.failedCount,
                usedBytes = totals.doneBytes,
                freeBytes = storage.freeBytes(),
                currentProgress = totals.runningBytesTotal.takeIf { it > 0 }
                    ?.let { (totals.runningBytesDone.toFloat() / it).coerceIn(0f, 1f) },
            )
        }.flowOn(Dispatchers.IO)

    private fun SongOfflineRow.toStatus(): SongOfflineStatus = when {
        isLocal -> SongOfflineStatus(SongOfflineState.LOCAL)
        else -> when (state) {
            null -> SongOfflineStatus(SongOfflineState.NONE)
            DownloadState.DONE -> SongOfflineStatus(SongOfflineState.DOWNLOADED)
            DownloadState.QUEUED -> SongOfflineStatus(SongOfflineState.QUEUED)
            DownloadState.FAILED -> SongOfflineStatus(SongOfflineState.FAILED)
            DownloadState.RUNNING -> SongOfflineStatus(
                SongOfflineState.DOWNLOADING,
                progress = bytesTotal?.takeIf { it > 0 }?.let { ((bytesDone ?: 0).toFloat() / it).coerceIn(0f, 1f) },
            )
        }
    }

    private companion object {
        const val PINNED_MANUAL = DownloadPins.MANUAL
        const val PINNED_FAVORITES = "favorites"
        const val PINNED_AUTO_ALBUMS = "auto-albums"
        const val PINNED_SERVER_PREFIX = "server:"
        const val SQLITE_MAX_VARIABLES = 900
        const val TAG = "DownloadRepository"

        /**
         * Which automation a song's download belongs to when several want it: whole server > smart playlists kept up to date >
         * newest/most played albums > favorites. Smart playlists before the albums, whose reconcile deletes what drops out: they would
         * only fetch it again the next day.
         */
        fun pinStrength(pin: String): Int = when {
            pin.startsWith(PINNED_SERVER_PREFIX) -> 3
            pin.startsWith(DownloadPins.SMART_PLAYLIST_KEPT_PREFIX) -> 2
            pin == PINNED_AUTO_ALBUMS -> 1
            else -> 0
        }

        /** Downloads of an automation (not requested by the user): they skip songs the user removed. */
        fun isAutomatic(pinnedBy: String): Boolean =
            pinnedBy == PINNED_FAVORITES || pinnedBy == PINNED_AUTO_ALBUMS || pinnedBy.startsWith(PINNED_SERVER_PREFIX) ||
                pinnedBy.startsWith(DownloadPins.SMART_PLAYLIST_KEPT_PREFIX)

        /** Whether [pinnedBy] takes over the downloads of smart playlists kept up to date: the user's own requests and whole servers. */
        fun takesOverKeptSmartPlaylists(pinnedBy: String): Boolean = !isAutomatic(pinnedBy) || pinnedBy.startsWith(PINNED_SERVER_PREFIX)

        /** The automatic rules whose downloads [pinnedBy] takes over, besides those of [takesOverKeptSmartPlaylists]. */
        fun weakerPins(pinnedBy: String): List<String> = when (pinnedBy) {
            PINNED_FAVORITES -> emptyList()
            PINNED_AUTO_ALBUMS -> listOf(PINNED_FAVORITES)
            else -> listOf(PINNED_FAVORITES, PINNED_AUTO_ALBUMS)
        }
    }
}
