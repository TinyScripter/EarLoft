package de.kleinabersmart.earloft.core.data.backup

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.room.withTransaction
import dagger.Lazy
import de.kleinabersmart.earloft.core.data.devicesync.DeviceIdentity
import de.kleinabersmart.earloft.core.data.devicesync.SyncKeys
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.spoken.ArdBooks
import de.kleinabersmart.earloft.core.data.spoken.WebDavBookServers
import de.kleinabersmart.earloft.core.data.spoken.DeviceScans
import de.kleinabersmart.earloft.core.data.spoken.decodeArdParts
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.dao.BackupRowCounts
import de.kleinabersmart.earloft.core.data.sync.SweepGuard
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.dao.StatsDao
import de.kleinabersmart.earloft.core.database.dao.UserDataDao
import de.kleinabersmart.earloft.core.database.entity.UserArdBookEntity
import de.kleinabersmart.earloft.core.database.entity.UserBookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.UserBookmarkEntity
import de.kleinabersmart.earloft.core.database.entity.UserEpisodeDownloadEntity
import de.kleinabersmart.earloft.core.database.entity.UserEpisodeStarEntity
import de.kleinabersmart.earloft.core.database.entity.UserCollectionFavoriteEntity
import de.kleinabersmart.earloft.core.database.entity.UserDownloadExclusionEntity
import de.kleinabersmart.earloft.core.database.entity.UserFavoriteEntity
import de.kleinabersmart.earloft.core.database.entity.UserPlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.UserPodcastEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.database.dao.RowChanges
import de.kleinabersmart.earloft.core.database.dao.UserDataChanges
import de.kleinabersmart.earloft.core.database.entity.UserWearBookEntity
import de.kleinabersmart.earloft.core.database.entity.UserWearSelectionEntity
import de.kleinabersmart.earloft.core.database.entity.WearBookEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import de.kleinabersmart.earloft.core.model.ARD_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.LOCAL_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.LOCAL_PODCAST_PREFIX
import de.kleinabersmart.earloft.core.model.SourceType
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps `user.db` ([de.kleinabersmart.earloft.core.database.UserDatabase]) in sync with the main database (review K9).
 *
 * - **Restore:** On the first start of this installation (flag in `noBackupFilesDir`, which is never backed up)
 *   the backed-up rows go into the main database, if they are missing there. After switching devices this is the
 *   only way back; after an update `user.db` is empty and nothing happens.
 * - **Progress** is tied to books that only exist again after a scan or sync. It is therefore applied on every start
 *   and afterwards whenever new books appear, and only if it is newer than the existing one.
 *   As long as its book is missing, it stays in `user.db`; it goes away with its subscription or server.
 * - **Bookmarks** likewise; they are added if their book has none at the same position yet.
 * - **Saved episodes** likewise; an already saved one keeps its timestamp.
 * - **Episodes and books selected for the watch** likewise; an already selected one keeps its timestamp.
 * - **Books from ARD Sounds** are not brought back by any scan or server: [restoreArdBooks] fetches them from ARD Sounds, with the
 *   original time they were added; without a connection on the next start. After that their progress and bookmarks behave like the rest.
 * - **Music** ([MusicBackup]) likewise, as soon as its songs, albums and playlists are back: local playlists (created empty
 *   on restore), favorites of songs without a server, listening history, the selection for the watch and the songs whose download
 *   the user removed (before each decision the music download automation applies what already fits, [applyWaiting]; otherwise it
 *   would download them again right after the sync brought them back).
 * - **Smart playlists** ([MusicBackup.restoreSmartPlaylists]) at once and complete: their rules hold no local IDs.
 * - **Episode downloads** likewise, after progress: what was downloaded on the old device comes back, as long as it
 *   has not been played; nothing more – for a restored subscription the automation skips all other episodes after the
 *   first sync and only downloads episodes published afterwards. Before each decision it applies what already fits
 *   ([applyWaiting]); otherwise it would download after syncing a restored subscription, before the progress is there.
 * - **Mirroring:** After that, every change to the affected tables transfers only the differences, at most once per
 *   [MIRROR_INTERVAL_MS]; after a removal sooner ([REMOVAL_MIRROR_DELAY_MS]), so it cannot come back. The backup runs rarely anyway (cloud roughly daily); this way no write path can be forgotten.
 *   Only the parts whose tables changed are read (while listening to a book, only progress and statistics every 15 s
 *   instead of all user data); every [FULL_READ_INTERVAL_MS] everything again, for changes through unobserved
 *   tables (e.g. renamed albums in the keys).
 */
@Singleton
class UserDataBackup @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val database: EarLoftDatabase,
    private val userDao: UserDataDao,
    private val sourceDao: SourceDao,
    private val bookDao: BookDao,
    private val podcastDao: PodcastDao,
    private val statsDao: StatsDao,
    private val music: MusicBackup,
    private val restoreNotice: RestoreNotice,
    /** Only needed once something has actually been restored. */
    private val registry: Lazy<DataSourceRegistry>,
    private val ardBooks: Lazy<ArdBooks>,
    /** Like [registry]: registers restored WebDAV shares with audiobooks. */
    private val webDavBooks: Lazy<WebDavBookServers>,
    @param:ApplicationScope private val scope: CoroutineScope,
    /** Names this device in the source of its own listening time ([backedUpSource]). */
    private val identity: DeviceIdentity,
) {
    private val started = AtomicBoolean(false)

    /** Completed once the restore at startup has run, even if it failed. */
    private val restoreFinished = CompletableDeferred<Unit>()

    /** Whether it succeeded; otherwise `user.db` still holds a backup that mirroring must not overwrite. */
    @Volatile
    private var restoreSucceeded = false

    /** The restore or reading `user.db` failed at startup: nothing is known about what the watch may keep ([watchHoldUntil]). */
    @Volatile
    internal var restoreFailed = false

    /** Completed once what already fits has been applied after startup (even if the restore failed). */
    private val firstApplied = CompletableDeferred<Unit>()

    /** Backed-up data still waiting for its book, song etc., along with the snapshot it came from; changes under [mutex]. */
    @Volatile
    private var waiting: Waiting? = null

    private class Waiting(val saved: UserDataSnapshot, val pending: Pending)

    /**
     * The backup applied at startup holds selections for the watch ([watchHoldUntil]). Those found here may still be far from
     * complete: "Favorites" and local playlists apply at once (the latter empty), an album with its first synced song.
     */
    @Volatile
    private var savedWearSelections = false

    private val _downloadsQueued = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Backed-up episode downloads are pending again; `EpisodeDownloads` then starts its job. */
    val downloadsQueued: Flow<Unit> = _downloadsQueued

    private val watchHold = MutableStateFlow(true)

    /**
     * `true` while the watch must not learn the phone's state yet (review5 P1): until the restore at startup and the first apply
     * have run, and afterwards as long as backed-up watch selections still wait for their songs, episodes or books – until every
     * server they may come from has been fully synced since the restore, at most [WATCH_HOLD_MS] (see [watchHoldUntil]). Otherwise
     * the freshly installed phone would tell the watch that everything is gone, and the watch would delete its downloads, and drop
     * listening history for songs not known here yet. If the restore fails, a fresh installation holds it for the same day.
     */
    val holdsWatch: StateFlow<Boolean> = watchHold.asStateFlow()

    /** Mirroring and applying read and write the same rows. */
    private val mutex = Mutex()

    /** The file of [GONE_BASELINES] ([missingConfirmed]). */
    private val baselinesLock = Mutex()

    /** Counts the applies that brought restored rows into the main database; they wake the mirroring ([awaitNextMirror]). */
    private val applyRounds = MutableStateFlow(0)

    /** The snapshot last written to `user.db`; saves re-reading `user.db` on every sync. */
    private var mirrored: UserDataSnapshot? = null

    /** When all parts were last read (`elapsedRealtime`). */
    private var fullReadAt = 0L

    /** The newest event of the listening history in [mirrored]; if only that changed, only newer events are read. */
    private var mirroredPlayEventId = 0L

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            try {
                try {
                    restoreOnce()
                    restoreSucceeded = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // No flag: it is retried on the next start. Mirroring still does not happen, so that a backup
                    // not yet restored is not overwritten by the empty state.
                    Log.e(TAG, "User data could not be restored", e)
                    restoreFailed = true
                    return@launch
                } finally {
                    restoreFinished.complete(Unit)
                }
                val saved = try {
                    readUser()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Without the backup nothing can be held back from mirroring: as with a failed restore, no mirroring.
                    Log.e(TAG, "User data could not be read", e)
                    restoreFailed = true
                    return@launch
                }
                applyFirst(saved)
            } finally {
                firstApplied.complete(Unit)
                launch { releaseWatchHold() }
            }
            launch { restoreArdBooks() }
            launch { applyWhenLibraryChanges() }
            // Changes accumulate here, even while mirroring or waiting is in progress (`conflate`).
            val changed = ConcurrentHashMap.newKeySet<String>()
            database.invalidationTracker.createFlow(*MIRRORED_TABLES)
                .onEach { changed += it }
                .conflate()
                .collect {
                    val tables = changed.toSet().also { changed.removeAll(it) }
                    // Before counting: an apply after this wakes the next mirroring, one before it is in the counts. The other way
                    // round, rows applied between counting and this were in neither, and removing them right away woke nothing
                    // (review6 9.13, seen as a flaky MusicBackupTest under load).
                    val applied = applyRounds.value
                    // Counted before mirroring: what is removed meanwhile is either in this mirror already or shrinks the count.
                    val counts = rowCountsOrNull()
                    try {
                        mutex.withLock { mirror(tables) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "User data could not be backed up", e)
                        mirrored = null
                    }
                    awaitNextMirror(counts, applied)
                }
        }
    }

    /**
     * The pause until the next mirroring: [MIRROR_INTERVAL_MS], unless something was removed meanwhile (fewer rows than
     * [counts]); that goes after [REMOVAL_MIRROR_DELAY_MS]. Otherwise a removed star, bookmark, watch selection, ARD book or
     * an undone "mark as played" would come back from `user.db` if the process ends within the interval (review4 T20).
     * Mere progress and statistics keep the interval.
     *
     * Restored rows applied meanwhile ([applyRounds] past [applied]) end the pause as well: the last mirroring did not see them,
     * so neither [mirrored] nor [counts] contain them. Removed before the next mirroring, they would stay in `user.db` and
     * come back with the next start (review6 X43, seen with "Remove everything from the watch" seconds after a restore).
     */
    private suspend fun awaitNextMirror(counts: BackupRowCounts?, applied: Int) {
        withTimeoutOrNull(MIRROR_INTERVAL_MS) {
            delay(REMOVAL_MIRROR_DELAY_MS)
            // Emits once right away: a removal or an apply during the mirroring or the delay counts as well. Counted at most about
            // every [COUNT_INTERVAL_MS]: during a large sync the tables change all the time, and each count runs through them; the
            // changes meanwhile come as one (review4 8.6 Y16).
            merge(database.invalidationTracker.createFlow(*MIRRORED_TABLES), applyRounds).conflate().first {
                applyRounds.value != applied ||
                    (counts != null && rowCountsOrNull()?.shrankSince(counts) == true).also { wake -> if (!wake) delay(COUNT_INTERVAL_MS) }
            }
        }
    }

    /** How often the rows were counted (tests). */
    internal val rowCountsRead = AtomicInteger()

    private suspend fun rowCountsOrNull(): BackupRowCounts? = try {
        rowCountsRead.incrementAndGet()
        database.backupDao().rowCounts()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Rows of the backup could not be counted", e)
        null
    }

    /**
     * Waits until backed-up servers and subscriptions are back in the main database (only noticeably slow on the first
     * start of an installation). Only then does the setup wizard decide whether there is content already.
     */
    suspend fun awaitRestore() = restoreFinished.await()

    /**
     * Like [awaitRestore], and until the backup was applied for the first time: only then are the restored subscriptions noted whose
     * first sync must not let the automation download their newest episodes ([pendingOf]).
     */
    suspend fun awaitFirstApply() = if (started.get()) firstApplied.await() else restoreFinished.await()

    /**
     * Applies what from the backup fits now. The download automation calls this before every decision: backed-up
     * progress and downloads should apply before it downloads the newest unplayed episodes – otherwise, after
     * syncing a restored subscription, it would download played episodes and those whose download was removed on the old device.
     */
    suspend fun applyWaiting() {
        // Without [start] (e.g. in tests) there is nothing to apply.
        if (!started.get()) return
        firstApplied.await()
        if (waiting == null) return
        mutex.withLock { waiting?.let { applyAndWait(it.saved, it.pending) } }
    }

    /**
     * "Remove everything from the watch" shortly after a restore (review6 X43): the selections that still wait for their album,
     * playlist, episode or book are dropped as well, here and in `user.db`. Otherwise they would be created once the target is there,
     * and the watch would load again what was just removed. [selections]: music (albums, playlists, favorites); [episodes] and
     * [books]: those chosen one by one.
     */
    suspend fun forgetWaitingWatchSelections(selections: Boolean, episodes: Boolean, books: Boolean) = mutex.withLock {
        val current = waiting ?: return@withLock
        val feedIds = current.pending.wearBooks.map { it.serverId }.distinct().filter {
            it.startsWith(LOCAL_PODCAST_PREFIX) || it in current.saved.podcasts || podcastDao.feed(it) != null
        }.toSet()
        val dropSelections = current.pending.wearSelections.filter { selections }.toSet()
        val dropBooks = current.pending.wearBooks.filter { if (it.serverId in feedIds) episodes else books }.toSet()
        if (dropSelections.isEmpty() && dropBooks.isEmpty()) return@withLock
        val pending = current.pending.copy(
            wearSelections = current.pending.wearSelections.filterNot { it in dropSelections },
            wearBooks = current.pending.wearBooks.filterNot { it in dropBooks },
        )
        val saved = current.saved.copy(
            wearSelections = current.saved.wearSelections.filterValues { it !in dropSelections },
            wearBooks = current.saved.wearBooks.filterValues { it !in dropBooks },
        )
        waiting = if (pending.isEmpty) null else Waiting(saved, pending)
        // What is waiting is not in the mirrored snapshot, so mirroring would never delete it from `user.db`.
        userDao.apply(UserDataChanges(wearSelections = RowChanges(deletes = dropSelections.toList()), wearBooks = RowChanges(deletes = dropBooks.toList())))
        Log.i(TAG, "Dropped waiting watch selections: ${dropSelections.size} music, ${dropBooks.size} episodes and books")
    }

    /**
     * Everything from [saved] as still to be applied; plus the subscriptions a restore created ([rememberRestoredFeeds]) that have
     * never been synced and have no episodes yet: after their first sync the automation only downloads there what was downloaded
     * on the old device. Only those: a subscription added here (OPML import offline) and not synced before a restart is no restored
     * one, and its automation works as usual (review4 T22). Without the listening history that is already here: otherwise every start
     * would look up each of its songs again.
     */
    internal suspend fun pendingOf(saved: UserDataSnapshot): Pending {
        val played = if (saved.playEvents.isEmpty()) emptySet() else music.playKeys()
        val restored = restoredFeeds()
        val all = Pending.of(saved)
        return all.copy(
            // Progress without a backed-up server or subscription (earlier backups kept that of trial subscriptions) never finds
            // its book; it would be looked up again at every start (review4 T25).
            // A server or subscription known only here (import under the local identifier, not mirrored yet) still counts.
            progress = saved.progress.values.filterNot { isOrphanHere(saved, it.serverId) },
            // Likewise bookmarks (review5 P31): one in an episode of a trial subscription kept the restore waiting for good, and it
            // applied again at every change of books, songs or playlists.
            bookmarks = all.bookmarks.filterNot { isOrphanHere(saved, it.serverId) },
            // And episodes selected for the watch: they would also keep the watch held (review5 8.12).
            wearBooks = all.wearBooks.filterNot { isOrphanHere(saved, it.serverId) },
            playEvents = saved.playEvents.filterKeys { it !in played }.values.toList(),
            restoredFeeds = saved.podcasts.keys.filter { feedId ->
                feedId in restored && podcastDao.feed(feedId)?.lastRefreshAt == 0L && podcastDao.episodeCount(feedId) == 0
            },
        )
    }

    /**
     * Book [remoteId] of the Audiobookshelf server [serverId] is not here, although the server is on and has fully synced on this
     * device (a restored one only after its first sync here): it was deleted on the server. Its progress with its own speed and its
     * bookmarks stayed in `user.db` for good, and after a restore they waited forever (review5 8.16 D5).
     *
     * Not for a server with hidden libraries: a sync never reads those, so their books are not here although the server has them, and
     * their bookmarks with notes and their own speed would be lost with the next mirror. Only those the server still lists count: a
     * deleted one would keep this off for good, and forgetting it as deselected brought it back to the sync when the account had
     * only lost access for a while (review6 XN11, 9.13). And only once a second full sync, at least
     * [SweepGuard.CONFIRM_AFTER_MS] after the first that lacked the book, still lacks it (a book the server reported as missing at the
     * first sync after a restore comes back later; review6 X8, 5.3 A).
     */
    private suspend fun goneFromSyncedServer(serverId: String, remoteId: String): Boolean {
        val server = bookDao.server(serverId) ?: return false
        if (!server.enabled || server.lastFullSyncAt <= 0) return false
        val hidden = server.hiddenLibraryIds
        if (hidden.isNotEmpty() && bookDao.libraries(serverId).any { it.libraryId in hidden }) return false
        if (bookDao.bookRefs(serverId, listOf(remoteId)).isNotEmpty()) return false
        return missingConfirmed(serverId, remoteId, server.lastFullSyncAt)
    }

    /**
     * The first full sync of [serverId] that lacked book [remoteId] is remembered (outside the backup, a restored value would be of
     * another device); the lack is confirmed by a later one at least [SweepGuard.CONFIRM_AFTER_MS] after it. Per book: remembered per
     * server, the first missing book confirmed every later one at once (review6 XN11). Books that came back and servers that were
     * removed are forgotten whenever a new one is remembered, so a book missing again later waits for its second sync as well.
     */
    private suspend fun missingConfirmed(serverId: String, remoteId: String, syncedAt: Long): Boolean = baselinesLock.withLock {
        val file = File(context.noBackupFilesDir, GONE_BASELINES)
        val baselines = withContext(Dispatchers.IO) { file.takeIf { it.isFile }?.readLines().orEmpty() }
            .mapNotNull { line ->
                val parts = line.split('\t').takeIf { it.size == 3 } ?: return@mapNotNull null
                parts[2].toLongOrNull()?.let { (parts[0] to parts[1]) to it }
            }
            .toMap(HashMap())
        baselines[serverId to remoteId]?.let { first -> return@withLock syncedAt - first >= SweepGuard.CONFIRM_AFTER_MS }
        for ((server, books) in baselines.keys.groupBy({ it.first }, { it.second })) {
            if (bookDao.server(server) == null) {
                baselines.keys.removeAll { it.first == server }
                continue
            }
            books.chunked(MAX_ARGS).flatMap { bookDao.bookRefs(server, it) }.forEach { baselines.remove(server to it.remoteId) }
        }
        baselines[serverId to remoteId] = syncedAt
        withContext(Dispatchers.IO) {
            file.writeText(baselines.entries.joinToString("\n") { (key, at) -> "${key.first}\t${key.second}\t$at" })
        }
        false
    }

    /** [serverId] has no backed-up server or subscription, nor one here. */
    private suspend fun isOrphanHere(saved: UserDataSnapshot, serverId: String): Boolean =
        saved.isOrphan(serverId) && bookDao.server(serverId) == null && bookDao.webDavServer(serverId) == null &&
            podcastDao.feed(serverId)?.subscribed != true

    /**
     * A backed-up subscription that is a trial subscription here (preview open, episode in the queue) becomes a real one, with the
     * backed-up automatic download. Otherwise the backup would be matched to the trial by its address, nothing would be created, and the
     * progress would land on the trial, which the cleaner deletes later (review4 T23). Its episodes are already there: as for a restored
     * subscription, the automation skips them, otherwise it could download played ones before the backed-up progress arrives; only
     * what was downloaded on the old device comes back (8.6 Y13). In one transaction with the subscribing, so the automation never sees
     * the subscription without it. @return how many.
     */
    private suspend fun subscribeTrials(saved: UserDataSnapshot): Int {
        val byKey = LocalFeedsByKey()
        return saved.podcasts.values.count { podcast -> subscribeTrial(podcast, byKey) }
    }

    private suspend fun subscribeTrial(podcast: UserPodcastEntity, byKey: LocalFeedsByKey): Boolean {
        val local = localFeedOf(podcast, byKey)
        if (local == null || local.subscribed) return false
        database.withTransaction {
            podcastDao.excludeAllFromAutomatic(local.feedId)
            podcastDao.subscribeTrial(local.feedId, podcast.autoDownload)
            // Subscribed long ago on the old device: what counted as new there still does, not only the newest episode here.
            if (podcast.newFrom != PodcastFeedEntity.NEW_FROM_FIRST_SYNC) podcastDao.setNewFrom(local.feedId, podcast.newFrom)
        }
        return true
    }

    /**
     * The subscription or trial subscription here that the backed-up [podcast] stands for: the same ID, otherwise the same address,
     * where `http` and `https` count as the same as in the sync ([SyncKeys.feedKey]). Subscribing silently upgrades an address to
     * HTTPS where the host allows it, so the other device may hold the other variant; matched only exactly, the restore created a
     * second subscription with the same sync key (review6 9.15). Among several with the key, a subscription before a trial.
     */
    private suspend fun localFeedOf(podcast: UserPodcastEntity, byKey: LocalFeedsByKey = LocalFeedsByKey()): PodcastFeedEntity? {
        podcastDao.feed(podcast.feedId)?.let { return it }
        podcastDao.feedByUrl(podcast.url)?.let { return it }
        return byKey.of(podcast.url)
    }

    /**
     * The subscriptions here by [SyncKeys.feedKey], read once for all podcasts of a backup instead of the whole table per podcast;
     * only for those without an exact match, so read at most once per restore step.
     */
    private inner class LocalFeedsByKey {
        private var feeds: Map<String, List<PodcastFeedEntity>>? = null

        suspend fun of(url: String): PodcastFeedEntity? {
            val all = feeds ?: podcastDao.allFeeds().groupBy { SyncKeys.feedKey(it.url) }.also { feeds = it }
            return all[SyncKeys.feedKey(url)]?.maxByOrNull { it.subscribed }
        }
    }

    /**
     * Backed-up feed address → address of the subscription here, where they differ (`http`/`https`, [localFeedOf]): the statistics
     * of episodes are grouped by the address and should land on the subscription here, as the sync does (`SyncApplier`).
     */
    private suspend fun localFeedUrls(saved: UserDataSnapshot): Map<String, String> {
        val byKey = LocalFeedsByKey()
        return saved.podcasts.values.mapNotNull { podcast ->
            localFeedOf(podcast, byKey)?.url?.takeIf { it != podcast.url }?.let { podcast.url to it }
        }.toMap()
    }

    /** The episode statistics of [saved] under the addresses here ([localFeedUrls]); rows meeting there keep the larger time. */
    private fun withLocalFeedUrls(saved: UserDataSnapshot, urls: Map<String, String>): UserDataSnapshot {
        if (urls.isEmpty()) return saved
        return saved.copy(
            listeningStats = saved.listeningStats.values
                .map { if (it.kind == BookKind.EPISODE) it.copy(groupKey = urls[it.groupKey] ?: it.groupKey) else it }
                .groupBy { StatKey(it.source, it.groupKey, it.itemKey) }
                .mapValues { (_, rows) -> rows.maxBy { it.listenedMs } },
            listeningDays = saved.listeningDays.values
                .map { if (it.kind == BookKind.EPISODE) it.copy(groupKey = urls[it.groupKey] ?: it.groupKey) else it }
                .groupBy { DayKey(it.day, it.kind.name, it.groupKey, it.source) }
                .mapValues { (_, rows) -> rows.maxBy { it.listenedMs } },
        )
    }

    /** Subscriptions created by a restore whose first sync is still outstanding; survives a restart. */
    private suspend fun restoredFeeds(): Set<String> = withContext(Dispatchers.IO) {
        File(context.noBackupFilesDir, RESTORED_FEEDS).takeIf { it.isFile }?.readLines()?.filterTo(HashSet()) { it.isNotBlank() }.orEmpty()
    }

    private suspend fun writeRestoredFeeds(feedIds: Collection<String>) = withContext(Dispatchers.IO) {
        val file = File(context.noBackupFilesDir, RESTORED_FEEDS)
        if (feedIds.isEmpty()) file.delete() else file.writeText(feedIds.joinToString("\n"))
    }

    /** [feedIds] were just created by a restore: they count as restored until their first sync ([pendingOf]). */
    private suspend fun rememberRestoredFeeds(feedIds: Collection<String>) {
        if (feedIds.isNotEmpty()) writeRestoredFeeds(restoredFeeds() + feedIds)
    }

    /**
     * The first apply after startup. If it fails, mirroring must still go on (e.g. after a full disk at startup, review2 J15),
     * but with all of [saved] as still waiting: otherwise the mirror would delete from `user.db` what isn't here yet (ARD books
     * not fetched yet, progress of books not synced yet), and [applyWhenLibraryChanges] would never apply it (review3 Q7).
     * [pending] only for tests.
     */
    internal suspend fun applyFirst(saved: UserDataSnapshot, pending: suspend () -> Pending = { pendingOf(saved) }) {
        savedWearSelections = saved.wearSelections.isNotEmpty()
        try {
            mutex.withLock { applyAndWait(saved, pending()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "User data could not be applied", e)
            mutex.withLock { waiting = Waiting(saved, Pending.of(saved)) }
        }
    }

    /**
     * Keeps [holdsWatch] up to date until it is released: on every change of the library and the servers (the last full sync
     * after a restore may change no song), when a scan of the books or podcasts on the device got through or ARD Sounds was
     * switched (neither changes a table, review5 8.16 W3), and at the deadline at the latest. Runs again after
     * [restoreInsteadOfMirroring].
     */
    private suspend fun releaseWatchHold() {
        while (true) {
            // Before checking: a scan finishing meanwhile still wakes the wait below.
            val signals = try {
                holdSignals()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Watch hold signals not read", e)
                HoldSignals(DeviceScans.books.value, DeviceScans.podcasts.value, ardOn = null)
            }
            val hold = try {
                watchHoldUntil()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Watch hold not checked", e)
                null
            }
            watchHold.value = hold != null
            if (hold == null) return
            awaitWatchHoldChange((hold - System.currentTimeMillis()).coerceAtLeast(1), signals)
            delay(APPLY_INTERVAL_MS)
        }
    }

    /**
     * What may release the watch without changing a table: the scans on the device ([DeviceScans]), and the ARD Sounds switch
     * ([ardOn]) while backed-up ARD books wait (`null` otherwise).
     */
    internal data class HoldSignals(val books: Long, val podcasts: Long, val ardOn: Boolean?)

    private suspend fun holdSignals(): HoldSignals {
        val ardWaits = waiting?.pending?.ardBooks?.isNotEmpty() == true
        return HoldSignals(DeviceScans.books.value, DeviceScans.podcasts.value, if (ardWaits) ardBooks.get().enabled.first() else null)
    }

    /**
     * Waits at most [timeoutMs] for a change that may release the watch: in the library and the servers, or a change of the
     * [signals] read before checking.
     */
    internal suspend fun awaitWatchHoldChange(timeoutMs: Long, signals: HoldSignals) {
        withTimeoutOrNull(timeoutMs) {
            merge(
                database.invalidationTracker.createFlow(*WATCH_HOLD_TABLES, emitInitialState = false),
                DeviceScans.books.filter { it != signals.books },
                DeviceScans.podcasts.filter { it != signals.podcasts },
                signals.ardOn?.let { on -> ardBooks.get().enabled.filter { it != on } } ?: emptyFlow(),
            ).first()
        }
    }

    /**
     * Until when the watch is held ([holdsWatch]); `null` = not (anymore). Backed-up selections for the watch wait until every
     * music server has been fully synced since the restore, even those already found here: "Favorites" and local playlists
     * apply at once, and would tell the watch they are empty, which deletes their downloads there (review5 8.16 W1). Selected
     * episodes and books wait until every Audiobookshelf server has been, and every subscription the restore created has fetched
     * its episodes; those on the device until their scan ([DeviceScans], podcasts too: review5 8.16 W2). Afterwards what still
     * waits has no song, episode or book anymore.
     */
    internal suspend fun watchHoldUntil(now: Long = System.currentTimeMillis()): Long? {
        if (restoreFailed) return failedRestoreHoldUntil(now)
        val pending = waiting?.pending ?: Pending()
        if (!savedWearSelections && pending.wearBooks.isEmpty()) return null
        val restoredAt = withContext(Dispatchers.IO) {
            File(context.noBackupFilesDir, RESTORED_MARKER).takeIf { it.exists() }?.lastModified()
        } ?: return null
        val until = restoredAt + WATCH_HOLD_MS
        if (now >= until) return null
        // A switched-off server never syncs: waiting for it would hold back the watch for the whole day. Music on the device counts
        // like a server (its first scan since the restore), books on the device and from ARD Sounds too (review5 8.12).
        val songsWait = savedWearSelections &&
            sourceDao.observeAll().first().any { it.type != SourceType.PHONE && it.enabled && it.lastFullSyncAt < restoredAt }
        val booksWait = pending.wearBooks.isNotEmpty() && (
            bookDao.servers().any { it.enabled && it.lastFullSyncAt < restoredAt } ||
                bookDao.webDavServers().any { share ->
                    share.enabled && share.lastFullSyncAt < restoredAt && pending.wearBooks.any { it.serverId == share.serverId }
                } ||
                restoredFeeds().any { podcastDao.feed(it)?.lastRefreshAt == 0L } ||
                (pending.wearBooks.any { it.serverId == LOCAL_BOOK_SERVER_ID } && DeviceScans.books.value < restoredAt) ||
                (pending.wearBooks.any { it.serverId.startsWith(LOCAL_PODCAST_PREFIX) } && DeviceScans.podcasts.value < restoredAt) ||
                (pending.wearBooks.any { it.serverId == ARD_BOOK_SERVER_ID } && pending.ardBooks.isNotEmpty() && ardBooks.get().enabled.first())
            )
        return until.takeIf { songsWait || booksWait }
    }

    /**
     * After a failed restore the watch stays held for [WATCH_HOLD_MS] from the creation of this database (review5 8.12): a fresh
     * installation would otherwise report everything as gone. An older database knows its state; then nothing is held.
     */
    private suspend fun failedRestoreHoldUntil(now: Long): Long? {
        val createdAt = withContext(Dispatchers.IO) {
            File(context.noBackupFilesDir, EarLoftDatabase.CREATED_MARKER).takeIf { it.exists() }?.lastModified()
        } ?: return null
        return (createdAt + WATCH_HOLD_MS).takeIf { now < it }
    }

    /** Under [mutex]: applies and remembers the rest for later. */
    private suspend fun applyAndWait(saved: UserDataSnapshot, pending: Pending) {
        val rest = applySaved(saved, pending)
        waiting = if (rest.isEmpty) null else Waiting(saved, rest)
        if (rest != pending) {
            // The remembered snapshot was taken while these rows waited and so lacks them, though `user.db` has them. Removed before
            // a mirroring saw them, the next one compared against it, found no change and kept them in `user.db` for good: they came
            // back with the next start (review6 X43, 9.13). Re-read on the next mirroring, as after an import.
            mirrored = null
            applyRounds.value++
        }
        // Synced (or removed) ones are done; the others stay restored across a restart.
        val restored = restoredFeeds()
        if (restored.isNotEmpty()) {
            writeRestoredFeeds(restored.filter { podcastDao.feed(it)?.lastRefreshAt == 0L && podcastDao.episodeCount(it) == 0 })
        }
    }

    /**
     * The snapshot for the full backup (`FullBackup`): `user.db` freshly mirrored, including what is still waiting for its book,
     * song etc.
     */
    suspend fun exportSnapshot(): UserDataSnapshot {
        // As with [import]: only after the first apply at startup. Before it, mirroring would delete from `user.db` what is
        // still waiting for its fetch (ARD books with their progress), and it would then live only in memory (review4 T24).
        if (started.get()) firstApplied.await() else restoreFinished.await()
        return mutex.withLock {
            if (restoreSucceeded) {
                mirror()
                readUser()
            } else {
                readMain(null, emptySet()).first.plusMissing(readUser())
            }
        }
    }

    /**
     * Restores the user data of a full backup. As with a device switch, data is only added: existing data stays,
     * progress and favorites apply if they are newer. Servers and subscriptions that already exist here under a different ID
     * (same address) are not created twice. Whatever has no book, song etc. yet goes into `user.db` and
     * follows as after a device switch, even across a restart. New servers then appear with "re-enter
     * password".
     */
    suspend fun import(saved: UserDataSnapshot): BackupImport {
        // Only after the first apply at startup: otherwise that would overwrite what is waiting here with its older state.
        if (started.get()) firstApplied.await() else restoreFinished.await()
        val (result, ids) = mutex.withLock {
            val trials = subscribeTrials(saved)
            val ids = localIdsOf(saved)
            // Before [withLocalIds]: that removes the podcasts matched here, whose addresses are needed.
            val adjusted = withLocalFeedUrls(withLocalIds(saved, ids), localFeedUrls(saved))
            val musicIds = sourceDao.getServers().map { it.sourceId }.toSet()
            val spokenIds = bookDao.servers().map { it.serverId }.toSet()
            val result = BackupCounts(
                musicServers = adjusted.servers.keys.count { it !in musicIds },
                audiobookServers = adjusted.spokenServers.keys.count { it !in spokenIds } +
                    adjusted.webDavBookServers.keys.count { bookDao.webDavServer(it) == null },
                podcasts = adjusted.podcasts.keys.count { podcastDao.feed(it) == null } + trials,
                playlists = music.missingPlaylists(adjusted.playlists.keys) + music.missingSmartPlaylists(adjusted.smartPlaylists.keys),
            )
            restore(adjusted, mergeBookStats = true)
            val current = readUser()
            val merged = current.plusMissing(adjusted)
            val changes = merged.changesSince(current)
            if (!changes.isEmpty) userDao.apply(changes)
            // The remembered snapshot no longer matches `user.db`; re-read on the next mirroring.
            mirrored = null
            applyAndWait(merged, pendingOf(merged))
            result to ids
        }
        scope.launch { restoreArdBooks() }
        // `FullBackup` reports the note about missing passwords with its result.
        if (result.musicServers > 0) registry.get().reload()
        if (saved.webDavBookServers.isNotEmpty()) webDavBooks.get().reload()
        Log.i(TAG, "Backup restored: $result")
        return BackupImport(result, ids)
    }

    /**
     * IDs of servers and subscriptions from [saved] that exist here under a different ID: backed-up → local. Music servers by
     * type, address and account, Audiobookshelf by address, WebDAV shares with audiobooks by address and account, subscriptions by
     * feed URL.
     */
    private suspend fun localIdsOf(saved: UserDataSnapshot): Map<String, String> {
        val music = sourceDao.getServers()
        val musicIds = saved.servers.values.mapNotNull { server ->
            music.firstOrNull { it.sourceId != server.sourceId && it.type == server.type && sameUrl(it.baseUrl, server.baseUrl) && it.username == server.username }
                ?.let { server.sourceId to it.sourceId }
        }
        val spoken = bookDao.servers()
        val spokenIds = saved.spokenServers.values.mapNotNull { server ->
            // By address: since multiple libraries, `libraryId` is only the first one shown and changes with selection and
            // order in Audiobookshelf. With several entries for the same address (old backups), the one with the same ID first.
            val local = spoken.firstOrNull { it.serverId == server.serverId }
                ?: spoken.filter { sameUrl(it.baseUrl, server.baseUrl) }.let { same -> same.firstOrNull { it.libraryId == server.libraryId } ?: same.firstOrNull() }
            local?.serverId?.takeIf { it != server.serverId }?.let { server.serverId to it }
        }
        val shares = bookDao.webDavServers()
        val shareIds = saved.webDavBookServers.values.mapNotNull { share ->
            if (shares.any { it.serverId == share.serverId }) return@mapNotNull null
            shares.firstOrNull { sameUrl(it.baseUrl, share.baseUrl) && it.username == share.username }?.let { share.serverId to it.serverId }
        }
        val byKey = LocalFeedsByKey()
        val feedIds = saved.podcasts.values.mapNotNull { podcast ->
            localFeedOf(podcast, byKey)?.feedId?.takeIf { it != podcast.feedId }?.let { podcast.feedId to it }
        }
        return (musicIds + spokenIds + shareIds + feedIds).toMap()
    }

    /**
     * Removes from [saved] the servers and subscriptions that exist here under a different ID, and attaches their progress,
     * bookmarks, downloads, book statistics (grouped by server) and the watch's server playlists to the local ID.
     */
    private fun withLocalIds(saved: UserDataSnapshot, ids: Map<String, String>): UserDataSnapshot {
        if (ids.isEmpty()) return saved
        return saved.copy(
            listeningStats = saved.listeningStats.values
                .map { if (it.kind == BookKind.BOOK) it.copy(groupKey = ids[it.groupKey] ?: it.groupKey) else it }
                .groupBy { StatKey(it.source, it.groupKey, it.itemKey) }
                .mapValues { (_, rows) -> rows.maxBy { it.listenedMs } },
            listeningDays = saved.listeningDays.values
                .map { if (it.kind == BookKind.BOOK) it.copy(groupKey = ids[it.groupKey] ?: it.groupKey) else it }
                .groupBy { DayKey(it.day, it.kind.name, it.groupKey, it.source) }
                .mapValues { (_, rows) -> rows.maxBy { it.listenedMs } },
            wearSelections = saved.wearSelections.values.map { it.withLocalSourceIds(ids) }.associateBy { it.key },
            servers = saved.servers.filterKeys { it !in ids },
            spokenServers = saved.spokenServers.filterKeys { it !in ids },
            webDavBookServers = saved.webDavBookServers.filterKeys { it !in ids },
            podcasts = saved.podcasts.filterKeys { it !in ids },
            progress = saved.progress.values
                .map { it.copy(serverId = ids[it.serverId] ?: it.serverId) }
                .groupBy { BookKey(it.serverId, it.remoteId) }
                .mapValues { (_, rows) -> rows.maxBy { it.updatedAt } },
            episodeDownloads = saved.episodeDownloads.values
                .map { it.copy(serverId = ids[it.serverId] ?: it.serverId) }
                .associateBy { BookKey(it.serverId, it.remoteId) },
            bookmarks = saved.bookmarks.values
                .map { it.copy(serverId = ids[it.serverId] ?: it.serverId) }
                .groupBy { it.key }
                .mapValues { (_, rows) -> rows.maxBy { it.updatedAt } },
            episodeStars = saved.episodeStars.values
                .map { it.copy(serverId = ids[it.serverId] ?: it.serverId) }
                .associateBy { BookKey(it.serverId, it.remoteId) },
            wearBooks = saved.wearBooks.values
                .map { it.copy(serverId = ids[it.serverId] ?: it.serverId) }
                .associateBy { BookKey(it.serverId, it.remoteId) },
        )
    }

    private fun sameUrl(a: String?, b: String?) = a != null && b != null && a.trimEnd('/').equals(b.trimEnd('/'), ignoreCase = true)

    /** The list of servers without a password is built on load; the settings should show "re-enter password". */
    private suspend fun serversRestored(music: Boolean, audiobooks: Boolean, shares: Boolean = false) {
        if (music) registry.get().reload()
        if (shares) webDavBooks.get().reload()
        if (music || audiobooks || shares) restoreNotice.serversRestored()
    }

    /**
     * Restores once per installation, and again whenever the main database was created after the last restore (e.g. Room
     * recreated it empty after corruption): otherwise mirroring would take the empty database for the wanted state and empty
     * `user.db` as well.
     */
    private suspend fun restoreOnce() {
        // Opening creates a missing main database now, so that its marker is older than the one set after restoring.
        withContext(Dispatchers.IO) { database.openHelper.writableDatabase }
        val restoredBefore = withContext(Dispatchers.IO) { File(context.noBackupFilesDir, RESTORED_MARKER).exists() }
        if (restoredBefore && !mainRecreatedSinceRestore()) return
        if (restoredBefore) Log.w(TAG, "Main database was created after the last restore, restoring again")
        restoreFromBackup(readUser())
    }

    /** Creates what is missing from [saved] in the main database and sets the restore marker to now. */
    private suspend fun restoreFromBackup(saved: UserDataSnapshot) {
        if (!saved.isEmpty) {
            val musicIds = sourceDao.getServers().mapTo(HashSet()) { it.sourceId }
            val spokenIds = bookDao.servers().mapTo(HashSet()) { it.serverId }
            val shareIds = bookDao.webDavServers().mapTo(HashSet()) { it.serverId }
            restore(saved)
            serversRestored(
                music = saved.servers.keys.any { it !in musicIds },
                audiobooks = saved.spokenServers.keys.any { it !in spokenIds },
                shares = saved.webDavBookServers.keys.any { it !in shareIds },
            )
            Log.i(
                TAG,
                "User data restored: ${saved.servers.size} music servers, ${saved.spokenServers.size} ABS servers, " +
                    "${saved.webDavBookServers.size} WebDAV book shares, " +
                    "${saved.podcasts.size} podcasts, ${saved.listeningStats.size} statistics entries, " +
                    "${saved.progress.size} progress entries, ${saved.bookmarks.size} bookmarks, ${saved.playlists.size} playlists, ${saved.favorites.size} favorites, " +
                    "${saved.playEvents.size} listening history entries, ${saved.wearSelections.size} watch selections, " +
                    "${saved.episodeDownloads.size} episode downloads, ${saved.episodeStars.size} saved episodes, " +
                    "${saved.wearBooks.size} episodes and books for the watch, ${saved.downloadExclusions.size} removed song downloads, " +
                    "${saved.smartPlaylists.size} smart playlists (follow with their books and songs)",
            )
        }
        withContext(Dispatchers.IO) {
            // `createNewFile` keeps the time of an existing file; a later restore must be newer than the database it restored into.
            File(context.noBackupFilesDir, RESTORED_MARKER).apply { createNewFile(); setLastModified(System.currentTimeMillis()) }
        }
    }

    /**
     * Identifies this main database: the time it was created, so a new installation or a database created anew after damage
     * gets a new one (the watch holds back removals then, review5 P1). `null` for a database older than the marker.
     */
    suspend fun databaseId(): String? = withContext(Dispatchers.IO) {
        File(context.noBackupFilesDir, EarLoftDatabase.CREATED_MARKER).takeIf { it.exists() }?.lastModified()?.toString()
    }

    /** Whether the main database was created after the last restore (both markers live in `noBackupFilesDir`). */
    private suspend fun mainRecreatedSinceRestore(): Boolean = withContext(Dispatchers.IO) {
        val restored = File(context.noBackupFilesDir, RESTORED_MARKER)
        val created = File(context.noBackupFilesDir, EarLoftDatabase.CREATED_MARKER)
        restored.exists() && created.exists() && created.lastModified() > restored.lastModified()
    }

    /**
     * Under [mutex], instead of mirroring: brings the backup back into the main database, which has lost it (see [mirror]).
     * Afterwards the next mirroring compares against `user.db` again.
     */
    private suspend fun restoreInsteadOfMirroring() {
        val saved = readUser()
        restoreFromBackup(saved)
        savedWearSelections = saved.wearSelections.isNotEmpty()
        watchHold.value = true
        applyAndWait(saved, pendingOf(saved))
        mirrored = null
        scope.launch { restoreArdBooks() }
        scope.launch { releaseWatchHold() }
    }

    /**
     * Creates what is missing in the main database; existing data stays unchanged. With [mergeBookStats] (importing a file), the
     * book statistics that exist here as well keep the larger time instead.
     */
    internal suspend fun restore(backup: UserDataSnapshot, mergeBookStats: Boolean = false) {
        subscribeTrials(backup)
        val saved = withLocalFeedUrls(backup, localFeedUrls(backup))
        // Matched against the subscriptions here before any is created: two backed-up ones with the same sync key (a device that
        // had both variants) are both created as there, instead of the second one matching the first and its progress waiting
        // forever for a subscription that never comes.
        val byKey = LocalFeedsByKey()
        val newFeeds = saved.podcasts.values.filter { localFeedOf(it, byKey) == null }
        database.withTransaction {
            saved.servers.values.forEach { sourceDao.insertIfAbsent(it.toMain()) }
            saved.spokenServers.values.forEach { if (bookDao.server(it.serverId) == null) bookDao.upsertServer(it.toMain()) }
            saved.webDavBookServers.values.forEach { if (bookDao.webDavServer(it.serverId) == null) bookDao.upsertWebDavServer(it.toMain()) }
            newFeeds.forEach {
                if (podcastDao.feed(it.feedId) == null && podcastDao.feedByUrl(it.url) == null) podcastDao.upsertFeed(it.toMain())
            }
            val deviceId = identity.deviceId
            val stats = restoredStats(withoutOwnShareKnownHere(saved.listeningStats.values.map { it.toMain() }, statsDao.all(), deviceId), deviceId)
            val days = restoredDays(withoutOwnShareDaysKnownHere(saved.listeningDays.values.map { it.toMain() }, statsDao.allDays(), deviceId), deviceId)
            if (mergeBookStats) {
                // Book statistics of a foreign device are attached to the local server and may overlap with local ones (review3 Q15).
                val (books, others) = stats.partition { it.kind == BookKind.BOOK }
                val (bookDays, otherDays) = days.partition { it.kind == BookKind.BOOK }
                statsDao.insertAllIfAbsent(others)
                statsDao.insertDaysIfAbsent(otherDays)
                statsDao.mergeStats(books)
                statsDao.mergeDays(bookDays)
            } else {
                statsDao.insertAllIfAbsent(stats)
                statsDao.insertDaysIfAbsent(days)
            }
            music.restorePlaylists(saved.playlists.values)
            music.restoreSmartPlaylists(saved.smartPlaylists.values)
        }
        rememberRestoredFeeds(newFeeds.map { it.feedId })
    }

    /**
     * Transfers backed-up progress into the main database if its book exists there and it is newer than the
     * existing one. Otherwise only the book's own speed and effects are taken over where the existing progress has none: the
     * sync of an Audiobookshelf server brings the position back first, but not those (review5 P28). Returns the rest whose
     * book is (still) missing.
     */
    internal suspend fun applyProgress(saved: Collection<UserBookProgressEntity>): List<UserBookProgressEntity> {
        if (saved.isEmpty()) return emptyList()
        val unresolved = mutableListOf<UserBookProgressEntity>()
        var applied = 0
        database.withTransaction {
            saved.groupBy { it.serverId }.forEach { (serverId, rows) ->
                val bookIds = rows.chunked(MAX_ARGS)
                    .flatMap { chunk -> bookDao.bookRefs(serverId, chunk.map { it.remoteId }) }
                    .associate { it.remoteId to it.bookId }
                val current = bookIds.values.chunked(MAX_ARGS).flatMap { bookDao.progressOf(it) }.associateBy { it.bookId }
                // Only there does a sync create the progress without them. Elsewhere an older backup must not bring back a speed the
                // user just reset to the default, before the next mirror (as `updatedAt` does not change with it).
                val fromBookServer = bookDao.server(serverId) != null
                rows.forEach { row ->
                    val bookId = bookIds[row.remoteId]
                    val existing = bookId?.let { current[it] }
                    when {
                        bookId == null -> unresolved += row
                        existing == null || existing.updatedAt < row.updatedAt -> {
                            bookDao.upsertProgress(row.toMain(bookId))
                            applied++
                        }
                        fromBookServer -> {
                            // Position and time stay; what was set here already wins.
                            val withEffects = existing.copy(
                                speed = existing.speed ?: row.speed,
                                skipSilence = existing.skipSilence ?: row.skipSilence,
                                volumeBoostDb = existing.volumeBoostDb ?: row.volumeBoostDb,
                            )
                            if (withEffects != existing) {
                                bookDao.upsertProgress(withEffects)
                                applied++
                            }
                        }
                    }
                }
            }
        }
        if (applied > 0) Log.i(TAG, "Progress restored: $applied, still without book: ${unresolved.size}")
        return unresolved
    }

    /**
     * Transfers backed-up bookmarks into the main database if their book exists there and has none at the same position
     * (not even a deleted one whose report is pending). If the existing one has no note, it gets the backed-up one:
     * Audiobookshelf has no notes, the sync brings its bookmarks back without them. Returns the rest whose
     * book is (still) missing.
     */
    internal suspend fun applyBookmarks(saved: Collection<UserBookmarkEntity>): List<UserBookmarkEntity> {
        if (saved.isEmpty()) return emptyList()
        val unresolved = mutableListOf<UserBookmarkEntity>()
        var applied = 0
        database.withTransaction {
            val abs = bookDao.servers().map { it.serverId }.toSet()
            saved.groupBy { it.serverId }.forEach { (serverId, rows) ->
                val bookIds = rows.map { it.remoteId }.distinct().chunked(MAX_ARGS)
                    .flatMap { chunk -> bookDao.bookRefs(serverId, chunk) }
                    .associate { it.remoteId to it.bookId }
                val current = bookIds.values.chunked(MAX_ARGS).flatMap { bookDao.bookmarksOf(it) }
                    .associateBy { it.bookId to it.positionMs }
                rows.forEach { row ->
                    val bookId = bookIds[row.remoteId]
                    val existing = bookId?.let { current[it to row.positionMs] }
                    when {
                        bookId == null -> unresolved += row
                        existing == null -> {
                            // For Audiobookshelf books, without a note only what the server doesn't have (in this form) is backed up:
                            // to be reported again. With a note it can also be one it already knows.
                            val dirty = serverId in abs && (row.remoteTime == null || row.note.isEmpty())
                            bookDao.insertBookmark(row.toMain(bookId, dirty))
                            applied++
                        }
                        !existing.deleted && existing.note.isEmpty() && row.note.isNotEmpty() -> {
                            bookDao.updateBookmark(existing.copy(note = row.note))
                            applied++
                        }
                    }
                }
            }
        }
        if (applied > 0) Log.i(TAG, "Bookmarks restored: $applied, still without book: ${unresolved.size}")
        return unresolved
    }

    /**
     * Transfers the backed-up download state to episodes that exist here and have never been downloaded here:
     * the automation skips removed and failed ones, downloaded ones come back as long as they have not been played to the end.
     * Returns the rest whose episode is (still) missing.
     */
    internal suspend fun applyEpisodeDownloads(saved: Collection<UserEpisodeDownloadEntity>): List<UserEpisodeDownloadEntity> {
        if (saved.isEmpty()) return emptyList()
        val unresolved = mutableListOf<UserEpisodeDownloadEntity>()
        var excluded = 0
        var queued = 0
        database.withTransaction {
            saved.groupBy { it.serverId }.forEach { (serverId, rows) ->
                val bookIds = rows.chunked(MAX_ARGS)
                    .flatMap { chunk -> bookDao.bookRefs(serverId, chunk.map { it.remoteId }) }
                    .associate { it.remoteId to it.bookId }
                val finished = bookIds.values.chunked(MAX_ARGS).flatMap { bookDao.progressOf(it) }.filter { it.finished }.map { it.bookId }.toSet()
                val found = rows.mapNotNull { row ->
                    val bookId = bookIds[row.remoteId]
                    if (bookId == null) unresolved += row
                    bookId?.let { row to it }
                }
                val (wanted, notWanted) = found.partition { (row, _) -> row.wanted }
                notWanted.map { it.second }.chunked(MAX_ARGS).forEach { excluded += podcastDao.excludeFromAutomatic(it) }
                wanted.map { it.second }.filter { it !in finished }.chunked(MAX_ARGS).forEach { queued += podcastDao.queueNeverDownloaded(it) }
            }
        }
        if (excluded > 0 || queued > 0) Log.i(TAG, "Downloads restored: $queued queued, $excluded excluded, still without episode: ${unresolved.size}")
        if (queued > 0) _downloadsQueued.tryEmit(Unit)
        return unresolved
    }

    /** Marks the backed-up saved episodes that exist here; returns the rest whose episode is (still) missing. */
    internal suspend fun applyEpisodeStars(saved: Collection<UserEpisodeStarEntity>): List<UserEpisodeStarEntity> {
        if (saved.isEmpty()) return emptyList()
        val unresolved = database.withTransaction {
            saved.filter { podcastDao.restoreStar(it.serverId, it.remoteId, it.starredAt) == 0 }
        }
        if (unresolved.size < saved.size) Log.i(TAG, "Saved episodes restored: ${saved.size - unresolved.size}, still without episode: ${unresolved.size}")
        return unresolved
    }

    /**
     * Selects the backed-up episodes and books for the watch that exist here; one selected already keeps its timestamp. Returns the
     * rest whose episode or book is (still) missing.
     */
    internal suspend fun applyWearBooks(saved: Collection<UserWearBookEntity>): List<UserWearBookEntity> {
        if (saved.isEmpty()) return emptyList()
        val unresolved = mutableListOf<UserWearBookEntity>()
        database.withTransaction {
            saved.groupBy { it.serverId }.forEach { (serverId, rows) ->
                val bookIds = rows.chunked(MAX_ARGS)
                    .flatMap { chunk -> bookDao.bookRefs(serverId, chunk.map { it.remoteId }) }
                    .associate { it.remoteId to it.bookId }
                rows.forEach { row ->
                    val bookId = bookIds[row.remoteId]
                    if (bookId == null) unresolved += row else database.wearDao().insertBook(WearBookEntity(bookId, row.addedAt))
                }
            }
        }
        if (unresolved.size < saved.size) {
            Log.i(TAG, "Watch episodes and books restored: ${saved.size - unresolved.size}, still without book: ${unresolved.size}")
        }
        return unresolved
    }

    /** Returns the backed-up books from ARD Sounds that don't exist here (yet); [restoreArdBooks] fetches them. */
    internal suspend fun applyArdBooks(saved: Collection<UserArdBookEntity>): List<UserArdBookEntity> {
        if (saved.isEmpty()) return emptyList()
        val here = bookDao.keyedBooksOf(ARD_BOOK_SERVER_ID).mapTo(HashSet()) { it.remoteId }
        return saved.filter { it.remoteId !in here }
    }

    /** Applies from [saved] what is listed in [pending]; returns what has no book, song etc. (yet). */
    internal suspend fun applySaved(saved: UserDataSnapshot, pending: Pending): Pending {
        // Their book was deleted on a server that has synced since: they would wait for good and apply again at every change.
        val progress = applyProgress(pending.progress).filterNot { goneFromSyncedServer(it.serverId, it.remoteId) }
        val bookmarks = applyBookmarks(pending.bookmarks).filterNot { goneFromSyncedServer(it.serverId, it.remoteId) }
        val episodeStars = applyEpisodeStars(pending.episodeStars)
        val wearBooks = applyWearBooks(pending.wearBooks)
        val ardBooks = applyArdBooks(pending.ardBooks)
        // After progress: played episodes don't come back.
        val episodeDownloads = applyEpisodeDownloads(pending.episodeDownloads)
        // Afterwards: for restored subscriptions the automation downloads no more than was downloaded on the old device.
        val restoredFeeds = pending.restoredFeeds.filter { feedId ->
            val arrived = podcastDao.episodeCount(feedId) > 0
            if (arrived) podcastDao.excludeAllFromAutomatic(feedId)
            !arrived
        }
        val rest = database.withTransaction {
            Pending(
                progress = progress,
                bookmarks = bookmarks,
                episodeDownloads = episodeDownloads,
                episodeStars = episodeStars,
                wearBooks = wearBooks,
                ardBooks = ardBooks,
                restoredFeeds = restoredFeeds,
                playlists = music.applyPlaylists(saved, pending.playlists),
                favorites = music.applyFavorites(pending.favorites),
                collectionFavorites = music.applyCollectionFavorites(pending.collectionFavorites),
                playEvents = music.applyPlayEvents(pending.playEvents, identity.deviceId),
                wearSelections = music.applyWearSelections(pending.wearSelections),
                downloadExclusions = music.applyDownloadExclusions(pending.downloadExclusions),
            )
        }
        val found = listOf(
            "favorites" to pending.favorites.size - rest.favorites.size,
            "albums/artists" to pending.collectionFavorites.size - rest.collectionFavorites.size,
            "listening history" to pending.playEvents.size - rest.playEvents.size,
            "watch" to pending.wearSelections.size - rest.wearSelections.size,
            "removed downloads" to pending.downloadExclusions.size - rest.downloadExclusions.size,
        ).filter { it.second > 0 }
        if (found.isNotEmpty() || rest.playlists != pending.playlists) {
            Log.i(
                TAG,
                "Music restored: ${found.joinToString { "${it.first} ${it.second}" }}; still without song: " +
                    "${rest.playlists.size} playlists, ${rest.favorites.size} favorites, " +
                    "${rest.collectionFavorites.size} albums/artists, ${rest.playEvents.size} listening history, " +
                    "${rest.wearSelections.size} watch, ${rest.downloadExclusions.size} removed downloads",
            )
        }
        return rest
    }

    /**
     * Fetches the backed-up books from ARD Sounds that don't exist here yet. Afterwards [applyWhenLibraryChanges] applies their progress.
     * Without a connection, twice more later, then on the next start; one that ARD Sounds no longer lists stays backed up.
     * Only when the source's switch is on (default: off): otherwise every start would query ARD Sounds although the user never
     * enabled the source. While it is off, the restore waits until it is enabled.
     */
    internal suspend fun restoreArdBooks(pendingRows: () -> Collection<UserArdBookEntity> = { waiting?.pending?.ardBooks.orEmpty() }) {
        if (pendingRows().isEmpty()) return
        ardBooks.get().enabled.first { it }
        var wait = ARD_RETRY_MS
        repeat(ARD_ATTEMPTS) { attempt ->
            val missing = pendingRows()
            if (missing.isEmpty()) return
            if (attempt > 0) {
                delay(wait)
                wait *= 10
            }
            if (fetchArdBooks(missing)) return
        }
    }

    /** Fetches the books [rows] from ARD Sounds; `false` if there was no connection (the rest then stays unfetched). */
    internal suspend fun fetchArdBooks(rows: Collection<UserArdBookEntity>): Boolean {
        for (row in rows) {
            try {
                ardBooks.get().restore(row.remoteId, row.addedAt, decodeArdParts(row.parts))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "Book from ARD Sounds not restored: ${row.remoteId}", e)
                return false
            } catch (e: Exception) {
                Log.e(TAG, "Book from ARD Sounds not restored: ${row.remoteId}", e)
            }
        }
        return true
    }

    /** Gradually applies what is waiting as soon as a scan or sync creates books, songs and playlists. */
    private suspend fun applyWhenLibraryChanges() {
        database.invalidationTracker.createFlow("books", "songs", "playlists")
            .conflate()
            .collect {
                if (waiting == null) return@collect
                try {
                    mutex.withLock { waiting?.let { applyAndWait(it.saved, it.pending) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "User data could not be restored", e)
                }
                delay(APPLY_INTERVAL_MS)
            }
    }

    /**
     * Forgets backed-up progress, bookmarks, stars and watch selections of the episodes [remoteIds] of [serverId] whose ID has
     * changed (switch source, concept 12.10): mirroring only deletes what still exists in the main database, and
     * the new IDs are added on their own.
     */
    suspend fun forgetProgress(serverId: String, remoteIds: Collection<String>) = mutex.withLock {
        remoteIds.chunked(MAX_ARGS).forEach {
            userDao.deleteProgressKeys(serverId, it)
            userDao.deleteBookmarkKeys(serverId, it)
            userDao.deleteEpisodeStarKeys(serverId, it)
            userDao.deleteWearBookKeys(serverId, it)
        }
        // The remembered snapshot no longer matches `user.db`; re-read on the next mirroring.
        mirrored = null
    }

    /**
     * [changedTables]: re-read only their parts; `null` = everything.
     *
     * Restores instead of mirroring if the main database lost what the backup holds: it was created after the last restore
     * (while the app runs, e.g. after corruption), or, compared against `user.db` for the first time in this process, it
     * has no server, subscription or statistics at all while the backup has some. Removing everything within a session
     * is mirrored as usual.
     */
    internal suspend fun mirror(changedTables: Set<String>? = null) {
        if (mainRecreatedSinceRestore()) {
            Log.w(TAG, "Main database was created after the last restore, restoring instead of mirroring")
            restoreInsteadOfMirroring()
            return
        }
        val previous = mirrored ?: readUser()
        val now = SystemClock.elapsedRealtime()
        val base = mirrored.takeIf { changedTables != null && now - fullReadAt < FULL_READ_INTERVAL_MS }
        if (base == null) fullReadAt = now
        val (main, playEventId) = readMain(base, changedTables.orEmpty(), mirroredPlayEventId)
        val current = main.keepingUnchangedPlaylists(previous)
        if (mirrored == null && previous.hasServersFeedsOrStats && !current.hasServersFeedsOrStats) {
            Log.w(TAG, "Main database has no servers, subscriptions or statistics, the backup has; restoring instead of mirroring")
            restoreInsteadOfMirroring()
            return
        }
        // If the book or song is missing, the entry has not been applied yet (or the episode is no longer in the feed, the
        // file is gone): keep it. Only what exists here and was removed here is deleted.
        // Whatever is still to be applied stays as well, even if its book is already there.
        val stillWaiting = waiting?.pending
        val waitingProgress = stillWaiting?.progress.orEmpty().map { BookKey(it.serverId, it.remoteId) }.toSet()
        val waitingDownloads = stillWaiting?.episodeDownloads.orEmpty().map { BookKey(it.serverId, it.remoteId) }.toSet()
        val waitingBookmarks = stillWaiting?.bookmarks.orEmpty().map { it.key }.toSet()
        val waitingStars = stillWaiting?.episodeStars.orEmpty().map { BookKey(it.serverId, it.remoteId) }.toSet()
        val waitingWearBooks = stillWaiting?.wearBooks.orEmpty().map { BookKey(it.serverId, it.remoteId) }.toSet()
        val waitingArdBooks = stillWaiting?.ardBooks.orEmpty().map { it.remoteId }.toSet()
        val waitingExclusions = stillWaiting?.downloadExclusions.orEmpty().map { it.song }.toSet()
        val changes = current.changesSince(previous).let { changes ->
            // A book from ARD Sounds that has not been fetched back yet stays backed up, otherwise it would be dropped before fetching.
            val ardBookDeletes = changes.ardBooks.deletes.filter { it.remoteId !in waitingArdBooks }
            // Removing a book from ARD Sounds takes its progress and bookmarks along (review2 Z10): there is no server whose
            // removal would, and otherwise they would apply again if the book is added months later.
            val removedArd = ardBookDeletes.mapTo(HashSet()) { it.remoteId }
            fun removedWithArdBook(serverId: String, remoteId: String) = serverId == ARD_BOOK_SERVER_ID && remoteId in removedArd
            val progressDeletes = changes.progress.deletes.filter {
                removedWithArdBook(it.serverId, it.remoteId) ||
                    BookKey(it.serverId, it.remoteId) !in waitingProgress &&
                    (bookDao.bookRefs(it.serverId, listOf(it.remoteId)).isNotEmpty() || current.isOrphan(it.serverId) ||
                        goneFromSyncedServer(it.serverId, it.remoteId))
            }
            val bookmarkDeletes = changes.bookmarks.deletes.filter {
                removedWithArdBook(it.serverId, it.remoteId) ||
                    it.key !in waitingBookmarks &&
                    (bookDao.bookRefs(it.serverId, listOf(it.remoteId)).isNotEmpty() || current.isOrphan(it.serverId) ||
                        goneFromSyncedServer(it.serverId, it.remoteId))
            }
            val downloadDeletes = changes.episodeDownloads.deletes.filter {
                BookKey(it.serverId, it.remoteId) !in waitingDownloads && bookDao.bookRefs(it.serverId, listOf(it.remoteId)).isNotEmpty()
            }
            val starDeletes = changes.episodeStars.deletes.filter {
                BookKey(it.serverId, it.remoteId) !in waitingStars && bookDao.bookRefs(it.serverId, listOf(it.remoteId)).isNotEmpty()
            }
            val wearBookDeletes = changes.wearBooks.deletes.filter {
                removedWithArdBook(it.serverId, it.remoteId) ||
                    BookKey(it.serverId, it.remoteId) !in waitingWearBooks &&
                    (bookDao.bookRefs(it.serverId, listOf(it.remoteId)).isNotEmpty() || current.isOrphan(it.serverId))
            }
            val songs = music.resolve(
                (changes.favorites.deletes.map { it.song } + changes.playEvents.deletes.map { it.song } +
                    changes.downloadExclusions.deletes.map { it.song }).toSet(),
            )
            // Rows without a year that the rows with a year here have replaced (review3 Q13): they match no edition, so the check
            // below would keep them for good.
            val replaced = AlbumsWithYear(current)
            changes.copy(
                progress = changes.progress.copy(deletes = progressDeletes),
                bookmarks = changes.bookmarks.copy(deletes = bookmarkDeletes),
                episodeDownloads = changes.episodeDownloads.copy(deletes = downloadDeletes),
                episodeStars = changes.episodeStars.copy(deletes = starDeletes),
                wearBooks = changes.wearBooks.copy(deletes = wearBookDeletes),
                ardBooks = changes.ardBooks.copy(deletes = ardBookDeletes),
                favorites = changes.favorites.copy(deletes = changes.favorites.deletes.filter { it.song in songs || replaced.supersedes(it) }),
                collectionFavorites = changes.collectionFavorites.copy(
                    deletes = changes.collectionFavorites.deletes.filter { music.collectionState(it) != null || replaced.supersedes(it) },
                ),
                playEvents = changes.playEvents.copy(deletes = changes.playEvents.deletes.filter { it.song in songs || replaced.supersedes(it) }),
                wearSelections = changes.wearSelections.copy(deletes = changes.wearSelections.deletes.filter { music.wearTarget(it) != null || replaced.supersedes(it) }),
                // Like favorites: one whose song isn't here (yet) stays backed up; so does one whose song came with the sync but
                // that isn't applied yet (otherwise it was gone if the process ended before the next apply).
                downloadExclusions = changes.downloadExclusions.copy(
                    deletes = changes.downloadExclusions.deletes.filter { it.song !in waitingExclusions && it.song in songs },
                ),
            )
        }
        if (!changes.isEmpty) userDao.apply(changes)
        mirrored = current
        mirroredPlayEventId = playEventId
    }

    /**
     * Re-reads the parts whose tables are in [changed] and takes the others from [base]; without [base], everything. Along with it
     * the newest event of the listening history read; if only that history changed, only events after [basePlayEventId] are read.
     */
    private suspend fun readMain(base: UserDataSnapshot?, changed: Set<String>, basePlayEventId: Long = 0): Pair<UserDataSnapshot, Long> {
        fun read(vararg tables: String) = base == null || tables.any { it in changed }
        val servers = read("sources")
        val spokenServers = read("spoken_servers")
        val shares = read("webdav_book_servers")
        val feeds = read("podcast_feeds")
        val stats = read("listening_stats")
        val days = read("listening_days")
        // Which progress is backed up also depends on the Audiobookshelf servers and on which feeds are trials (review4 8.6 Y12).
        val progress = read("book_progress", "spoken_servers", "podcast_feeds")
        val bookmarks = read("bookmarks", "spoken_servers")
        // Which downloads are backed up depends on the backed-up subscriptions.
        val downloads = read("book_tracks", "podcast_feeds")
        val stars = read("books")
        // Which watch selections are backed up depends on the backed-up servers and subscriptions.
        val wearBooks = read("wear_books", "books", "spoken_servers", "webdav_book_servers", "podcast_feeds")
        // The parts of the books from ARD Sounds change on sync.
        val ards = read("books", "book_tracks")
        // While music plays, only the listening history grows: then only its new events are read, not all of it (J18 in review2).
        val newPlaysOnly = base != null && MUSIC_TABLES.filter { it in changed } == listOf("play_events")
        val musicData = if (read(*MUSIC_TABLES) && !newPlaysOnly) music.read() else null
        val newPlays = if (newPlaysOnly) music.playEventsAfter(basePlayEventId) else null
        val newestRead = (musicData?.playEvents ?: newPlays).orEmpty().maxOfOrNull { it.eventId } ?: 0
        // A full read is the whole history: its newest event is the new start, even if lower than [basePlayEventId] (the main
        // database was created anew meanwhile, its IDs begin again; review3 Q16). Otherwise new events would only be seen at the
        // next full read.
        val playEventId = if (musicData != null) newestRead else maxOf(basePlayEventId, newestRead)
        val fresh = UserDataSnapshot.ofMain(
            sources = if (servers) sourceDao.getServers() else emptyList(),
            spokenServers = if (spokenServers || progress || bookmarks || wearBooks) bookDao.servers() else emptyList(),
            feeds = if (feeds || downloads || wearBooks) podcastDao.keptFeeds() else emptyList(),
            listeningStats = if (stats) statsDao.all().map { it.copy(source = backedUpSource(it.source, identity.deviceId)) } else emptyList(),
            listeningDays = if (days) statsDao.allDays().map { it.copy(source = backedUpSource(it.source, identity.deviceId)) } else emptyList(),
            progress = if (progress) bookDao.keyedProgressToBackUp() else emptyList(),
            playlists = musicData?.playlists.orEmpty(),
            playlistEntries = musicData?.playlistEntries.orEmpty(),
            favorites = musicData?.favorites.orEmpty(),
            playEvents = musicData?.playEvents.orEmpty().map { it.backedUp(identity.deviceId) },
            wearSelections = musicData?.wearSelections.orEmpty(),
            episodeDownloads = if (downloads) podcastDao.keyedEpisodeDownloads() else emptyList(),
            collectionFavorites = musicData?.collectionFavorites.orEmpty(),
            downloadExclusions = musicData?.downloadExclusions.orEmpty(),
            smartPlaylists = musicData?.smartPlaylists.orEmpty(),
            bookmarks = if (bookmarks) bookDao.keyedBookmarksToBackUp() else emptyList(),
            episodeStars = if (stars) podcastDao.keyedStarredEpisodes() else emptyList(),
            ardBooks = if (ards) bookDao.keyedBooksOf(ARD_BOOK_SERVER_ID) else emptyList(),
            ardParts = if (ards) bookDao.keyedPartsOf(ARD_BOOK_SERVER_ID) else emptyList(),
            wearBooks = if (wearBooks) database.wearDao().keyedBooks() else emptyList(),
            webDavBookServers = if (shares || wearBooks) bookDao.webDavServers() else emptyList(),
        )
        if (base == null) return fresh to playEventId
        return UserDataSnapshot(
            servers = if (servers) fresh.servers else base.servers,
            spokenServers = if (spokenServers) fresh.spokenServers else base.spokenServers,
            webDavBookServers = if (shares) fresh.webDavBookServers else base.webDavBookServers,
            podcasts = if (feeds) fresh.podcasts else base.podcasts,
            listeningStats = if (stats) fresh.listeningStats else base.listeningStats,
            listeningDays = if (days) fresh.listeningDays else base.listeningDays,
            progress = if (progress) fresh.progress else base.progress,
            playlists = if (musicData != null) fresh.playlists else base.playlists,
            playlistEntries = if (musicData != null) fresh.playlistEntries else base.playlistEntries,
            favorites = if (musicData != null) fresh.favorites else base.favorites,
            playEvents = when {
                musicData != null -> fresh.playEvents
                newPlays != null -> base.playEvents + newPlays.map { UserPlayEventEntity(it.song.key, it.playedAt, it.listenedMs, it.deviceId ?: identity.deviceId) }
                    .associateBy { PlayKey(it.song, it.playedAt) }
                else -> base.playEvents
            },
            wearSelections = if (musicData != null) fresh.wearSelections else base.wearSelections,
            episodeDownloads = if (downloads) fresh.episodeDownloads else base.episodeDownloads,
            collectionFavorites = if (musicData != null) fresh.collectionFavorites else base.collectionFavorites,
            bookmarks = if (bookmarks) fresh.bookmarks else base.bookmarks,
            episodeStars = if (stars) fresh.episodeStars else base.episodeStars,
            ardBooks = if (ards) fresh.ardBooks else base.ardBooks,
            wearBooks = if (wearBooks) fresh.wearBooks else base.wearBooks,
            downloadExclusions = if (musicData != null) fresh.downloadExclusions else base.downloadExclusions,
            smartPlaylists = if (musicData != null) fresh.smartPlaylists else base.smartPlaylists,
        ) to playEventId
    }

    private suspend fun readUser() = userDao.snapshot()

    private companion object {
        const val TAG = "UserDataBackup"
        const val RESTORED_MARKER = "user_data_restored"

        /** Feed IDs created by a restore and not synced yet, one per line ([pendingOf]). */
        const val RESTORED_FEEDS = "restored_feeds"
        const val GONE_BASELINES = "gone_book_baselines"
        const val MIRROR_INTERVAL_MS = 60_000L

        /** After a removal; short, but several removals in a row (selecting, undoing) still go in one mirroring. */
        const val REMOVAL_MIRROR_DELAY_MS = 2_000L

        /** Between two counts of the rows while waiting for a removal. */
        const val COUNT_INTERVAL_MS = 1_000L
        const val FULL_READ_INTERVAL_MS = 30 * 60_000L
        val MUSIC_TABLES = arrayOf(
            "songs", "albums", "artists", "playlists", "playlist_entries", "play_events", "wear_selections", "download_exclusions",
            "smart_playlists",
        )
        const val APPLY_INTERVAL_MS = 5_000L

        /** The longest the watch waits for its restored selections ([holdsWatch]); a full sync takes hours at most. */
        const val WATCH_HOLD_MS = 24 * 60 * 60_000L
        val WATCH_HOLD_TABLES = arrayOf(
            "sources", "songs", "wear_selections", "spoken_servers", "webdav_book_servers", "podcast_feeds", "books", "wear_books",
        )
        const val ARD_ATTEMPTS = 3
        const val ARD_RETRY_MS = 30_000L
        const val MAX_ARGS = 500
        val MIRRORED_TABLES = arrayOf(
            "sources", "spoken_servers", "webdav_book_servers", "podcast_feeds", "listening_stats", "listening_days", "book_progress", "bookmarks",
            "songs", "albums", "artists", "playlists", "playlist_entries", "play_events", "wear_selections", "download_exclusions", "book_tracks",
            "smart_playlists",
            // Only for the saved episodes and the watch selections; then only their parts are read.
            "books", "wear_books",
        )
    }
}

/** Servers, subscriptions and playlists of a full backup; on restore, the newly created ones. */
data class BackupCounts(
    val musicServers: Int = 0,
    val audiobookServers: Int = 0,
    val podcasts: Int = 0,
    val playlists: Int = 0,
)

/** Result of [UserDataBackup.import]: what was newly added, and IDs from the backup that are named differently here (backed-up → local). */
data class BackupImport(val counts: BackupCounts, val ids: Map<String, String>)

/** Backed-up data whose book, episode, song, album or playlist does not exist (yet); playlists by their key. */
internal data class Pending(
    val progress: List<UserBookProgressEntity> = emptyList(),
    val bookmarks: List<UserBookmarkEntity> = emptyList(),
    val playlists: List<String> = emptyList(),
    val favorites: List<UserFavoriteEntity> = emptyList(),
    val collectionFavorites: List<UserCollectionFavoriteEntity> = emptyList(),
    val playEvents: List<UserPlayEventEntity> = emptyList(),
    val wearSelections: List<UserWearSelectionEntity> = emptyList(),
    val episodeDownloads: List<UserEpisodeDownloadEntity> = emptyList(),
    val episodeStars: List<UserEpisodeStarEntity> = emptyList(),
    val ardBooks: List<UserArdBookEntity> = emptyList(),
    val wearBooks: List<UserWearBookEntity> = emptyList(),
    val downloadExclusions: List<UserDownloadExclusionEntity> = emptyList(),
    /** Restored subscriptions whose episodes are not there yet (see `PodcastDao.excludeAllFromAutomatic`). */
    val restoredFeeds: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = progress.isEmpty() && bookmarks.isEmpty() && playlists.isEmpty() && favorites.isEmpty() && collectionFavorites.isEmpty() && playEvents.isEmpty() &&
            wearSelections.isEmpty() && episodeDownloads.isEmpty() && episodeStars.isEmpty() && ardBooks.isEmpty() && wearBooks.isEmpty() &&
            downloadExclusions.isEmpty() && restoredFeeds.isEmpty()

    companion object {
        fun of(saved: UserDataSnapshot) = Pending(
            progress = saved.progress.values.toList(),
            bookmarks = saved.bookmarks.values.toList(),
            playlists = saved.playlists.keys.toList(),
            favorites = saved.favorites.values.toList(),
            collectionFavorites = saved.collectionFavorites.values.toList(),
            playEvents = saved.playEvents.values.toList(),
            wearSelections = saved.wearSelections.values.toList(),
            episodeDownloads = saved.episodeDownloads.values.toList(),
            episodeStars = saved.episodeStars.values.toList(),
            ardBooks = saved.ardBooks.values.toList(),
            wearBooks = saved.wearBooks.values.toList(),
            downloadExclusions = saved.downloadExclusions.values.toList(),
        )
    }
}
