package de.kleinabersmart.earloft.core.data.sync

import android.os.SystemClock
import android.util.Log
import androidx.room.withTransaction
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.dao.LibraryDao
import de.kleinabersmart.earloft.core.database.dao.MergeDao
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.dao.SyncDao
import de.kleinabersmart.earloft.core.data.repository.mergeCollectionStars
import de.kleinabersmart.earloft.core.data.source.ServerAddressRecovery
import de.kleinabersmart.earloft.core.datasource.LongScan
import de.kleinabersmart.earloft.core.datasource.LongScanNeededException
import de.kleinabersmart.earloft.core.datasource.RemoteStarred
import de.kleinabersmart.earloft.core.model.FavoriteKind
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.RemoteLibraryActions
import de.kleinabersmart.earloft.core.datasource.RemoteQuickSync
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Full sync of a source with mark-and-sweep (concept 6.3): each run increments the generation;
 * song sources that still carry an older generation afterwards no longer exist.
 */
@Singleton
class LibrarySyncer @Inject constructor(
    private val database: EarLoftDatabase,
    private val sourceDao: SourceDao,
    private val mergeDao: MergeDao,
    private val libraryDao: LibraryDao,
    private val mergeResolver: MergeResolver,
    private val changeListeners: Set<@JvmSuppressWildcards LibraryChangeListener>,
    private val syncQueue: SyncQueueStarter,
    private val playlistSyncer: PlaylistSyncer,
    private val syncDao: SyncDao,
    private val sweepGuard: SweepGuard,
    private val addressRecovery: ServerAddressRecovery = ServerAddressRecovery.None,
    private val syncActivity: SyncActivity = SyncActivity(),
    private val longScans: LongScanScheduler = LongScanScheduler.None,
) {
    /**
     * One lock per source (decision E7 of `datasource_webdav_plex.md`): a first scan of a file share that takes an hour must not
     * hold up the other sources or their intermediate syncs. Syncs of different sources may run side by side: [MergeResolver]
     * keeps no state between calls and works per batch in a Room transaction, Room writes one transaction at a time, and the
     * sweep only removes what its own source left behind plus orphans, which a committed batch never produces.
     */
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val failedSyncs = MutableStateFlow<Map<String, SyncFailure>>(emptyMap())

    /** Only in memory: after a restart `lastFullSyncAt` suffices as the boundary. Written under the source's lock. */
    private val lastQuickSyncAt = ConcurrentHashMap<String, Long>()

    private fun lockOf(sourceId: String): Mutex = locks.getOrPut(sourceId) { Mutex() }

    /** Number of running syncs; > 0 means "library is being updated". */
    val activeSyncs: StateFlow<Int> = syncActivity.count

    private val longSyncs = MutableStateFlow(0)

    /**
     * Running syncs without the long scans of the [LibraryScanWorker]: what someone pulling to refresh waits for, and what the
     * progress bars of Home and Settings show (a long scan shows in its server row and notification instead). A long scan is
     * counted here before it counts as running and after it stopped, so it never shows up for a moment as a short one.
     */
    val shortSyncs: Flow<Int> = combine(activeSyncs, longSyncs) { all, long -> (all - long).coerceAtLeast(0) }

    /** Error of the respective last sync per `sourceId`; a successful sync removes the entry. */
    val failures: StateFlow<Map<String, SyncFailure>> = failedSyncs.asStateFlow()

    /**
     * Like [sync], but catches errors and remembers them in [failures]. @return `true` on success; `false` also if the sweep
     * was postponed (then the scan has to run again, review G6 and P2). A server that doesn't answer at its address is tried once
     * more at a new one ([ServerAddressRecovery], Plex away from home); back home it returns to the earlier one first. A scan that
     * would read many files goes to the [LibraryScanWorker] ([LongScan]); that counts as success, like a sync skipped because the
     * worker already has the source.
     */
    suspend fun syncSafely(source: MusicDataSource, background: Boolean = false): Boolean {
        // The scan worker has this source (waiting for Wi-Fi or reading): another sync would list the share again, or wait an hour
        // for the lock.
        if (currentCoroutineContext()[LongScan] == null && longScans.isPending(source.sourceId)) {
            Log.i(TAG, "Sync of ${source.sourceId} skipped, the scan worker has it")
            return true
        }
        var current = addressRecovery.returnHome(source) ?: source
        var recovered = false
        while (true) {
            try {
                val complete = sync(current, background)
                failedSyncs.update { it - current.sourceId }
                return complete
            } catch (e: CancellationException) {
                throw e
            } catch (e: LongScanNeededException) {
                // Nothing was read or changed yet; the worker does it on Wi-Fi with a notification (decision E6).
                Log.i(TAG, "Sync of ${current.sourceId} would read ${e.files} files, handed to the scan worker")
                longScans.schedule(current.sourceId)
                failedSyncs.update { it - current.sourceId }
                return true
            } catch (e: Exception) {
                val moved = if (e is IOException && !recovered) addressRecovery.recover(current) else null
                if (moved != null) {
                    Log.i(TAG, "Sync of ${current.sourceId} failed (${e.message}), trying again at the new address")
                    current = moved
                    recovered = true
                    continue
                }
                Log.w(TAG, "Sync of ${current.sourceId} failed", e)
                failedSyncs.update { it + (current.sourceId to SyncFailure.of(e)) }
                return false
            }
        }
    }

    /**
     * Cheap intermediate sync of a server (only [RemoteQuickSync] sources that have been fully synced
     * at least once): new albums, favorites and playlists. Never deletes anything and leaves the generation unchanged.
     * Skipped if a sync of the same source is currently running. Errors are only logged – an intermediate sync is optional.
     * @return `true` if it ran.
     */
    suspend fun quickSync(source: MusicDataSource, recovered: Boolean = false): Boolean {
        if (source !is RemoteQuickSync) return false
        if (!recovered) addressRecovery.returnHome(source)?.let { return quickSync(it, recovered = false) }
        val mutex = lockOf(source.sourceId)
        if (!mutex.tryLock()) return false
        val unreachable: Boolean
        try {
            val entity = sourceDao.get(source.sourceId)
            if (entity == null || entity.lastFullSyncAt == 0L) return false
            try {
                // With a margin for clocks that differ; merge already recognizes what's known.
                val since = maxOf(entity.lastFullSyncAt, lastQuickSyncAt[source.sourceId] ?: 0L) - CLOCK_SLACK_MS
                val added = source.tracksAddedSince(since)
                val starred = source.starred()
                val applyStars = starsCredible(source.sourceId, starred)
                database.withTransaction {
                    added.forEach { mergeResolver.merge(source.sourceId, it, entity.syncGeneration, syncsFavorites = source.type.hasUserData) }
                    if (applyStars) {
                        mergeResolver.mergeStarred(source.sourceId, starred.songs)
                        applyCollectionStars(source.sourceId, starred)
                    }
                }
                if (source is RemoteLibraryActions) syncPlaylists(source, afterFullSync = false)
                syncQueue.startIfPending()
                if (added.isNotEmpty()) changeListeners.forEach { it.onSyncFinished() }
                lastQuickSyncAt[source.sourceId] = System.currentTimeMillis()
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Intermediate sync of ${source.sourceId} failed", e)
                unreachable = e is IOException
            }
        } finally {
            mutex.unlock()
        }
        // Outside the lock: looking for a new address can take up to 15 s (the relay), a full sync of the source must not wait for
        // it (and the lock isn't reentrant).
        if (!unreachable || recovered) return false
        val moved = addressRecovery.recover(source) ?: return false
        return quickSync(moved, recovered = true)
    }

    /**
     * @return `false` if the sweep was postponed ([SweepGuard], review G6 and P2). [background]: the periodic sync nobody started;
     * it does not confirm a drop to nothing (review6 XN12).
     */
    suspend fun sync(source: MusicDataSource, background: Boolean = false): Boolean = lockOf(source.sourceId).withLock {
        val long = currentCoroutineContext()[LongScan] != null
        if (long) longSyncs.update { it + 1 }
        syncActivity.started()
        try {
            if (source.type.isServer) {
                // Removed while waiting for the lock: don't bring it back as a server without address along with its library.
                if (sourceDao.get(source.sourceId) == null) return@withLock true
            } else {
                sourceDao.insertIfAbsent(SourceEntity(sourceId = source.sourceId, type = source.type, name = source.displayName))
            }
            val generation = (sourceDao.get(source.sourceId)?.syncGeneration ?: 0) + 1
            // A file share (WebDAV) has no favorites of its own: its songs keep the app's favorite, nothing is sent to it.
            val syncsFavorites = source.type.hasUserData

            val isUnchanged: suspend (String, Long) -> Boolean = { remoteId, lastModified ->
                mergeDao.getSongSource("${source.sourceId}:$remoteId")?.lastModified == lastModified
            }
            val known = if (source.isWholeLibrary) mergeDao.countSongSources(source.sourceId) else 0
            val started = SystemClock.elapsedRealtime()
            var complete = true
            var listed = 0
            source.fullScan(isUnchanged).collect { batch ->
                if (!batch.complete) complete = false
                listed += batch.tracks.size
                database.withTransaction {
                    batch.tracks.forEach { mergeResolver.merge(source.sourceId, it, generation, syncsFavorites) }
                }
            }
            // An ejected SD card or a media index being rebuilt (review G6), a server whose share is not mounted or whose music
            // library is hidden from the account (P2) delivers a successful but incomplete list. Then nothing is removed; the
            // songs seen are already updated.
            val maxGap = SweepGuard.SERVER_MAX_GAP_MS.takeIf { source.type.isServer }
            if (source.isWholeLibrary && !(complete && sweepGuard.allows(sweepArea(source), known, listed, maxGapMs = maxGap, background = background))) {
                Log.w(TAG, "Sweep of ${source.sourceId} postponed ($listed of $known songs seen, complete: $complete)")
                // The generation still moves on, so the next scan compares against what this one saw. The time of the last full
                // sync does not: it decides when the next one is due, and the confirmation would only come after the whole
                // interval, up to a week with removed songs still in the library (review5 8.16 D2).
                sourceDao.setSyncGeneration(source.sourceId, generation, sourceDao.get(source.sourceId)?.lastFullSyncAt ?: 0L)
                changeListeners.forEach { it.onSyncFinished() }
                return@withLock false
            }

            val scanned = SystemClock.elapsedRealtime()
            // Only clean up after a complete scan – an aborted scan must not delete anything.
            val removed = database.withTransaction {
                mergeResolver.adoptChangedIds(source.sourceId, generation)
                val removed = mergeDao.deleteStaleSongSources(source.sourceId, generation)
                mergeDao.deleteStaleAlbumSources(source.sourceId, generation)
                mergeDao.deleteStaleArtistSources(source.sourceId, generation)
                mergeDao.alignDownloadSongs()
                libraryDao.cleanupOrphans()
                // The first import: after restoring a backup the smart playlists chose from a library that was still empty.
                if (sourceDao.get(source.sourceId)?.lastFullSyncAt == 0L) sourceDao.resetSmartSelections()
                sourceDao.setSyncGeneration(source.sourceId, generation, System.currentTimeMillis())
                removed
            }
            val swept = SystemClock.elapsedRealtime()
            if (removed > 0) changeListeners.forEach { it.onSongSourcesRemoved() }
            // The songs' stars came with the songs; those of albums and artists are only in the server's list.
            if (source is RemoteQuickSync) syncCollectionStars(source)
            // Playlists only now: their entries refer to the songs just synced.
            if (source is RemoteLibraryActions) syncPlaylists(source)
            // How long a large library takes (Spike S3); once per full sync, so it may stay.
            Log.i(
                TAG,
                "Full sync of ${source.sourceId}: $listed songs (before: $known, removed: $removed); scan and merge " +
                    "${scanned - started} ms, sweep ${swept - scanned} ms, stars and playlists " +
                    "${SystemClock.elapsedRealtime() - swept} ms",
            )
            // The sync may have enqueued favorites for new server sources.
            syncQueue.startIfPending()
            changeListeners.forEach { it.onSyncFinished() }
            true
        } finally {
            syncActivity.finished()
            if (long) longSyncs.update { it - 1 }
        }
    }

    /**
     * Whether the favorites list of a server may be adopted by the intermediate sync. A list that suddenly is empty or has lost more than
     * half, from a server whose music library is hidden from the account without an error (review P2), would unstar everything here
     * and on the other servers. It then waits for the same second opinion as the sweep ([SweepGuard]); as long as the server's
     * sweep is postponed, the list is not trusted either (review6 X12). Songs, albums and artists count together: such a server
     * empties all three, and an account with starred albums or artists only was not protected (XN6); one star removed beside
     * others is no drop.
     */
    private suspend fun starsCredible(sourceId: String, starred: RemoteStarred): Boolean {
        if (sweepGuard.isPending(SweepGuard.serverArea(sourceId))) return false
        val known = syncDao.getStarStates(sourceId).count { it.starredAt != null } +
            syncDao.getAlbumStarStates(sourceId).count { it.starredAt != null } +
            syncDao.getArtistStarStates(sourceId).count { it.starredAt != null }
        val listed = starred.songs.size + starred.albums.size + starred.artists.size
        return sweepGuard.allows(STARS_AREA_PREFIX + sourceId, known, listed, maxGapMs = SweepGuard.SERVER_MAX_GAP_MS)
    }

    /** Optional like the intermediate sync: if it fails, the next one catches up. */
    private suspend fun syncCollectionStars(source: RemoteQuickSync) {
        val starred = try {
            source.starred()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Album/artist favorites not loaded", e)
            return
        }
        database.withTransaction { applyCollectionStars((source as MusicDataSource).sourceId, starred) }
    }

    /**
     * Optional as well: the songs are synced at this point. A failure here (an account without access to playlists) used to turn the
     * finished sync into a failed one: the server stood as failing, the automations didn't run, and the job scanned everything again
     * (review5 P24).
     */
    private suspend fun syncPlaylists(source: RemoteLibraryActions, afterFullSync: Boolean = true) {
        val sourceId = (source as MusicDataSource).sourceId
        try {
            playlistSyncer.sync(sourceId, source, afterFullSync)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Playlists of $sourceId not synced", e)
        }
    }

    private suspend fun applyCollectionStars(sourceId: String, starred: RemoteStarred) {
        syncDao.mergeCollectionStars(FavoriteKind.ALBUM, sourceId, starred.albums)
        syncDao.mergeCollectionStars(FavoriteKind.ARTIST, sourceId, starred.artists)
    }

    /**
     * Removes everything [sourceId] has delivered (local music turned off). Songs with other sources
     * stay. Deliberately does **not** wait for the source's lock: a long server sync shouldn't delay turning it
     * off. The caller must ensure that no sync of this source is running or starting anymore
     * (see [LibraryRefresher.start]); each batch transaction of another sync is atomic on its own.
     */
    suspend fun removeSource(sourceId: String) {
        if (sourceDao.get(sourceId) == null) return
        database.withTransaction {
            sourceDao.delete(sourceId)
            libraryDao.cleanupOrphans()
        }
        failedSyncs.update { it - sourceId }
        changeListeners.forEach { it.onSongSourcesRemoved() }
    }

    private fun sweepArea(source: MusicDataSource): String =
        if (source.type == SourceType.LOCAL) LOCAL_MUSIC_AREA else SweepGuard.serverArea(source.sourceId)

    private companion object {
        const val TAG = "LibrarySyncer"
        const val LOCAL_MUSIC_AREA = "music"
        const val STARS_AREA_PREFIX = "stars:"
        const val CLOCK_SLACK_MS = 60 * 60 * 1000L
    }
}
