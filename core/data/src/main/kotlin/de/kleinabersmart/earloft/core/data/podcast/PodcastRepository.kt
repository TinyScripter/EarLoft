package de.kleinabersmart.earloft.core.data.podcast

import de.kleinabersmart.earloft.core.common.foldedSortKey
import android.database.SQLException
import android.text.Html
import android.util.Log
import androidx.room.withTransaction
import de.kleinabersmart.earloft.core.common.normalizeForMerge
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.HistoryRow
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.database.entity.BookChapterEntity
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.database.entity.EpisodePersonEntity
import de.kleinabersmart.earloft.core.model.FeedTags
import de.kleinabersmart.earloft.core.model.EpisodeType
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.database.entity.PodrollEntity
import de.kleinabersmart.earloft.core.data.refresh.NewEpisodes
import de.kleinabersmart.earloft.core.data.spoken.toModel
import de.kleinabersmart.earloft.core.datasource.local.AudioFileChapters
import de.kleinabersmart.earloft.core.datasource.local.LocalBookChapter
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.BookProgress
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.model.ChapterSource
import de.kleinabersmart.earloft.core.model.EffectOverrides
import de.kleinabersmart.earloft.core.model.EpisodeFilter
import de.kleinabersmart.earloft.core.model.DownloadFailure
import de.kleinabersmart.earloft.core.model.FeedError
import de.kleinabersmart.earloft.core.model.FeedQueueMode
import de.kleinabersmart.earloft.core.model.FeedStats
import de.kleinabersmart.earloft.core.model.keepNewest
import de.kleinabersmart.earloft.core.model.LOCAL_PODCAST_PREFIX
import de.kleinabersmart.earloft.core.model.PodcastFeed
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.podcast.FeedAuth
import de.kleinabersmart.earloft.core.network.podcast.FeedFetch
import de.kleinabersmart.earloft.core.network.podcast.Opml
import de.kleinabersmart.earloft.core.network.podcast.ParsedChapter
import de.kleinabersmart.earloft.core.network.podcast.OpmlFeed
import de.kleinabersmart.earloft.core.network.podcast.ParsedEpisode
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import de.kleinabersmart.earloft.core.network.podcast.PodrollItem
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedException
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ArdSoundsApi
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ardSoundsBridgeUrl
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ardSoundsShowId
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.parseArdSoundsInput
import de.kleinabersmart.earloft.core.network.podcast.normalizeFeedUrl
import de.kleinabersmart.earloft.core.network.podcast.splitCredentials
import de.kleinabersmart.earloft.core.network.podcast.directory.feedKey
import de.kleinabersmart.earloft.core.network.podcast.directory.guidKey
import de.kleinabersmart.earloft.core.network.podcast.directory.titleKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

sealed interface SubscribeResult {
    data class Added(val feedId: String) : SubscribeResult
    data class AlreadySubscribed(val feedId: String) : SubscribeResult

    /** The subscription already exists but is archived; it can be brought back with [PodcastRepository.reactivate]. */
    data class Archived(val feedId: String, val title: String) : SubscribeResult

    /**
     * The loaded feed names the `podcast:guid` of a subscription, archived or trial subscription under another address
     * ([source]: its host, concept 12.10). Nothing was created; the user goes there or adds the new address anyway.
     */
    data class SamePodcast(
        val feedId: String,
        val title: String,
        val source: String,
        val subscribed: Boolean,
        val archived: Boolean,
    ) : SubscribeResult
    data object InvalidUrl : SubscribeResult
    data object Unreachable : SubscribeResult
    data object NotAFeed : SubscribeResult

    /**
     * The feed requires a login (HTTP 401, concept 12.10 "Protected feeds"); [rejected]: the credentials sent along
     * were rejected.
     */
    data class CredentialsNeeded(val rejected: Boolean) : SubscribeResult
}

/** What an OPML import did: new subscriptions, skipped duplicates, subscriptions removed when replacing. */
data class OpmlImportResult(val added: Int, val skipped: Int, val removed: Int)

/** Result of a feed sync: `null` on error, otherwise the episodes that are new in the feed. */
data class RefreshResult(
    val newEpisodeIds: List<Long>,
    /** The subscription's first sync: its episodes don't count as new (no notification, nothing joins the queue). */
    val firstSync: Boolean = false,
)

/** Episodes of [feedId] (at [feedUrl]) that got a new ID in a sync: [renames] old → new (review G27). */
internal data class FeedRenames(val feedId: String, val feedUrl: String, val renames: Map<String, String>)

/**
 * Result of [PodcastRepository.refreshAll]: `ok` if no feed failed, and the subscriptions with new episodes.
 * [allFailed]: no feed was reachable – more likely the network than individual dead feeds. [moved]: titles of the subscriptions that moved to a new
 * address.
 */
data class PodcastRefreshSummary(
    val ok: Boolean,
    val newEpisodes: List<NewEpisodes>,
    val allFailed: Boolean = false,
    val moved: List<String> = emptyList(),
) {
    val newCount: Int get() = newEpisodes.sumOf { it.count }
}

/** A podcast with its fully downloaded episodes (count, bytes used). */
data class FeedDownload(val feed: PodcastFeed, val episodes: Int, val bytes: Long)

/**
 * A played episode in the history; title as last played. [feedId] and [bookId] are missing if the subscription or the episode no
 * longer exists; [listenedMs] is the content time. [lastListenedAt] is 0 if unknown (some imports, only in the most played).
 * [key] is unique in a list (podcast and episode as stored in the statistics): the visible fields are not, e.g. two imported
 * guids of a republished episode without a timestamp.
 */
data class EpisodeHistoryEntry(
    val key: String,
    val title: String,
    val podcast: String,
    val lastListenedAt: Long,
    val listenedMs: Long,
    val feedId: String?,
    val bookId: Long?,
    val imageUrl: String?,
    val durationMs: Long,
    val finished: Boolean,
)

/** Podcast subscriptions and their episodes (concept 12.1): subscribe, sync, load chapters. */
@Singleton
class PodcastRepository @Inject constructor(
    private val database: EarLoftDatabase,
    private val dao: PodcastDao,
    private val bookDao: BookDao,
    private val api: PodcastFeedApi,
    private val ardSounds: ArdSoundsApi,
    private val settings: PodcastSettings,
    private val fileChapters: AudioFileChapters,
    private val chapterImages: ChapterImages,
    // Lazy: switching the source in turn needs this repository.
    private val sourceSwitch: dagger.Lazy<PodcastSourceSwitch>,
    private val credentials: FeedCredentials,
    private val queue: EpisodeQueue,
) {
    private val mutex = Mutex()

    /** One lock per feed for fetching and adopting it ([refreshOne]); taken before [mutex], never inside it. */
    private val fetchLocks = ConcurrentHashMap<String, Mutex>()

    private val _refreshed = MutableSharedFlow<String>(extraBufferCapacity = 16)

    /** Emits the ID of every podcast whose feed was just synced (even without changes), for the download automation. */
    val refreshed: SharedFlow<String> = _refreshed.asSharedFlow()

    private val importsRunning = AtomicInteger(0)

    /**
     * `true` while a database import runs: it creates and syncs subscriptions before the listening progress is applied, and must
     * never start downloads (review G26). The automation picks them up with the next regular sync.
     */
    val automationPaused: Boolean get() = importsRunning.get() > 0

    /** Runs [block] with the download automation paused ([automationPaused]). */
    suspend fun <T> withoutAutomation(block: suspend () -> T): T {
        importsRunning.incrementAndGet()
        try {
            return block()
        } finally {
            importsRunning.decrementAndGet()
        }
    }

    /** By title without case and accents (review G14); the other orders of the subscription list sort this list stably. */
    val feeds: Flow<List<PodcastFeed>> = dao.observeFeeds().map { list -> list.sortedBy { it.title.foldedSortKey() }.map { it.toModel() } }

    /** Subscriptions whose title or author contains [query] (ignoring case and accents). */
    suspend fun searchFeeds(query: String): List<PodcastFeed> {
        val needle = query.normalizeForMerge()
        if (needle.isEmpty()) return emptyList()
        return feeds.first().filter { it.title.normalizeForMerge().contains(needle) || it.author.normalizeForMerge().contains(needle) }
    }

    /** Podcasts with at least one downloaded episode, by title. */
    fun feedDownloads(): Flow<List<FeedDownload>> = combine(dao.observeAllFeeds(), dao.observeFeedDownloads()) { feeds, rows ->
        val byFeed = rows.associateBy { it.feedId }
        feeds.mapNotNull { feed -> byFeed[feed.feedId]?.let { FeedDownload(feed.toModel(), it.episodes, it.bytes) } }
    }

    /** Number of fully downloaded episodes per podcast (badge on the subscription tiles); podcasts without any are missing. */
    fun downloadedEpisodeCounts(): Flow<Map<String, Int>> =
        dao.observeFeedDownloads().map { rows -> rows.associate { it.feedId to it.episodes } }.distinctUntilChanged()

    /** Download state of all episodes with a download (badge on the tiles); episodes without an entry are not downloaded. */
    fun episodeDownloadStates(): Flow<Map<Long, TrackDownload>> =
        dao.observeEpisodeDownloads().map { rows -> rows.associate { it.bookId to it.state } }.distinctUntilChanged()

    fun feed(feedId: String): Flow<PodcastFeed?> = dao.observeFeed(feedId).map { it?.toModel() }

    /** Archived subscriptions by title (Settings → Podcasts → Sources). */
    val archivedFeeds: Flow<List<PodcastFeed>> = dao.observeArchivedFeeds().map { list -> list.map { it.toModel() } }

    /**
     * The subscriptions by the [feedKey] of their address and by the [guidKey] of their `podcast:guid`, to recognize directory
     * hits as already subscribed, also under another address (concept 12.10). A subscription via ARD Sounds also counts under
     * the public RSS feed of its show and under its title ([titleKey]): the directories only know the show's RSS feed, mostly
     * under another address than the one ARD Sounds names.
     */
    val subscribedByKey: Flow<Map<String, String>> = feeds.map { list ->
        val remote = list.filter { !it.isLocal }
        // The subscriptions' own addresses win over an ARD show's RSS feed that is also subscribed on its own.
        val ardShows = remote.filter { ardSoundsShowId(it.url) != null }.flatMap { feed ->
            listOfNotNull(feed.publicFeedUrl?.let { feedKey(it) to feed.id }, titleKey(feed.ownTitle) to feed.id)
        }
        ardShows.toMap() + remote.flatMap { feed ->
            listOfNotNull(feedKey(feed.url) to feed.id, feed.podcastGuid?.let { guidKey(it) to feed.id })
        }
    }

    /** Download state per episode of a podcast (episodes without an entry are not downloaded). */
    fun downloadStates(feedId: String): Flow<Map<Long, TrackDownload>> =
        dao.observeDownloadStates(feedId).map { rows -> rows.associate { it.bookId to it.state } }

    /** Why the episode's download failed; `null` while it hasn't failed or the reason is unknown (failed before v48). */
    fun downloadFailure(bookId: Long): Flow<DownloadFailure?> = dao.observeDownloadFailure(bookId).distinctUntilChanged()

    /**
     * Episodes of a podcast, newest first, with progress; without those hidden by "Keep episodes" ([keepNewest]), and
     * without trailers once there are real episodes ([withoutTrailers]).
     */
    fun episodes(feedId: String): Flow<List<BookWithProgress>> =
        combine(dao.observeEpisodesOf(feedId), bookDao.observeAllProgress(), dao.observeFeed(feedId)) { episodes, progress, feed ->
            val byBook = progress.associateBy { it.bookId }
            episodes
                .withoutTrailers(byBook)
                .keepNewest({ feedId }, { feed?.keepEpisodes ?: 0 }) { byBook[it.bookId].isUntouched && it.starredAt == null }
                .map { BookWithProgress(it.toModel(), byBook[it.bookId]?.toModel()) }
        }

    /**
     * Per subscription the newest episode, the last played time and the number of new episodes ([FeedStats.newEpisodes], without those
     * hidden by "Keep episodes"), for sorting and tiles.
     */
    fun feedStats(): Flow<Map<String, FeedStats>> =
        combine(dao.observeFeeds(), dao.observeEpisodes(), bookDao.observeAllProgress()) { feeds, episodes, progress ->
            val byBook = progress.associateBy { it.bookId }
            val newFrom = feeds.associate { it.feedId to it.newFrom }
            episodes.visibleIn(feeds, byBook).groupBy { it.serverId }.mapValues { (feedId, list) ->
                val from = newFrom[feedId] ?: 0
                FeedStats(
                    newestEpisodeAt = list.first().addedAt,
                    lastPlayedAt = list.maxOf { e -> byBook[e.bookId]?.takeUnless { it.isUntouched }?.updatedAt ?: 0L },
                    // The list is newest first: everything before the first started or played episode, without what was there when
                    // subscribing (except the newest).
                    newEpisodes = list.takeWhile { it.addedAt >= from && byBook[it.bookId].isUntouched }.size,
                )
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    /**
     * The library's "New" tab: the newest episodes of all subscriptions by publication, including played ones (unlike "Recently
     * added" on Home); whatever "Keep episodes" hides and trailers next to real episodes are missing as everywhere. With the
     * beginning of the show notes ([DescriptionStarts]).
     */
    fun latestEpisodes(limit: Int = LATEST_LIMIT): Flow<List<BookWithProgress>> = flow {
        val starts = DescriptionStarts()
        emitAll(
            combine(dao.observeFeeds(), dao.observeEpisodes(), bookDao.observeAllProgress()) { feeds, episodes, progress ->
                val byBook = progress.associateBy { it.bookId }
                starts.of(episodes, episodes.visibleIn(feeds, byBook).take(limit))
                    .map { BookWithProgress(it.toModel(), byBook[it.bookId]?.toModel()) }
            },
        )
    }.flowOn(Dispatchers.Default) // Over all episodes and all progress, every 15 s during playback.

    /** Beginning of the show notes of [bookIds] (as in [DescriptionStarts]), e.g. for searching the queue (review G22). */
    suspend fun descriptionStarts(bookIds: List<Long>): Map<Long, String> =
        bookIds.chunked(MAX_ARGS).flatMap { dao.descriptionStarts(it, NOTES_CHARS) }.associate { it.bookId to it.description }

    /**
     * Beginning of the show notes ([NOTES_CHARS] characters) for a short summary in lists spanning several subscriptions:
     * [PodcastDao.observeEpisodes] and [PodcastDao.observeStarredEpisodes] omit the description, here it is added only for
     * the episodes shown. It is re-read when the database delivers a new episode list or the selection
     * changes, not on every save of the listening progress (every 15 s during playback). One instance per collection.
     */
    private inner class DescriptionStarts {
        private var source: List<BookEntity>? = null
        private var ids = emptyList<Long>()
        private var notes = emptyMap<Long, String>()

        /** [shown] (from [episodes], as delivered by the database) with the beginning of their show notes. */
        suspend fun of(episodes: List<BookEntity>, shown: List<BookEntity>): List<BookEntity> {
            val shownIds = shown.map { it.bookId }
            if (episodes !== source || shownIds != ids) {
                notes = shownIds.chunked(MAX_ARGS)
                    .flatMap { dao.descriptionStarts(it, NOTES_CHARS) }
                    .associate { it.bookId to it.description }
                source = episodes
                ids = shownIds
            }
            return shown.map { it.copy(description = notes[it.bookId].orEmpty()) }
        }
    }

    /** The newest episodes of all subscriptions by publication without those played to the end ("New episodes" in Android Auto). */
    fun newestOpenEpisodes(limit: Int): Flow<List<BookWithProgress>> =
        combine(dao.observeFeeds(), dao.observeEpisodes(), bookDao.observeAllProgress()) { feeds, episodes, progress ->
            val byBook = progress.associateBy { it.bookId }
            episodes.visibleIn(feeds, byBook).asSequence()
                .filter { byBook[it.bookId]?.finished != true }
                .sortedByDescending { it.addedAt }
                .take(limit)
                .map { BookWithProgress(it.toModel(), byBook[it.bookId]?.toModel()) }
                .toList()
        }

    /**
     * "Recently added" on Home: the newest episodes of all subscriptions by publication, without those played to the end. Episodes from
     * "Continue listening" stay in, because new episodes appear there on their own anyway, just in queue order.
     *
     * So that old episodes nobody wants don't pile up, these are missing as well (concept 12.5):
     * - episodes published more than [RECENT_DAYS] days ago;
     * - never started episodes behind a newer started or played one of the same subscription (the user has moved past them,
     *   as with the count of new episodes on the subscription's tile, [feedStats]);
     * - episodes in [hidden]: removed by hand from this row or from "Continue listening", or there when the row was cleared
     *   ([RecentlyAdded] passes these lists).
     */
    fun recentEpisodes(
        hidden: Flow<Set<Long>> = flowOf(emptySet()),
        limit: Int = RECENT_LIMIT,
        now: () -> Long = System::currentTimeMillis,
    ): Flow<List<BookWithProgress>> =
        combine(
            combine(dao.observeFeeds(), dao.observeEpisodes(), bookDao.observeAllProgress(), ::Triple),
            hidden,
        ) { (feeds, episodes, progress), hiddenIds ->
            val byBook = progress.associateBy { it.bookId }
            val since = now() - RECENT_DAYS * DAY_MS
            // Subscriptions for which a started or played episode was already passed (the list is newest first).
            val movedPast = HashSet<String>()
            episodes.visibleIn(feeds, byBook)
                .filter { e ->
                    val p = byBook[e.bookId]
                    val untouched = p.isUntouched
                    val keep = if (untouched) e.serverId !in movedPast else !p!!.finished
                    if (!untouched) movedPast += e.serverId
                    keep
                }
                .asSequence()
                .filter { it.bookId !in hiddenIds && it.addedAt >= since }
                .sortedByDescending { it.addedAt }
                .take(limit)
                .map { BookWithProgress(it.toModel(), byBook[it.bookId]?.toModel()) }
                .toList()
        }

    /**
     * "Continue listening" (the podcast queue, concept 12.5): exactly the episodes of [order], in this order, without those played to
     * the end. Nothing appears on its own any more: new episodes join the stored order when they arrive ([queueArrivals]), started ones
     * move to its front (`ContinueListening.started`, [EpisodeQueue.listenedElsewhere]). Episodes of trial subscriptions only appear
     * where they were explicitly queued (concept 12.10).
     */
    fun continueListening(order: Flow<List<Long>> = flowOf(emptyList())): Flow<List<BookWithProgress>> =
        combine(
            combine(dao.observeEpisodes(), dao.observeTrialEpisodes(), ::Pair),
            bookDao.observeAllProgress(),
            order,
        ) { (episodes, trial), progress, orderIds ->
            val byBook = progress.associateBy { it.bookId }
            val byId = (episodes + trial).associateBy { it.bookId }
            orderIds.distinct().mapNotNull { id ->
                byId[id]?.takeIf { byBook[id]?.finished != true }?.let { BookWithProgress(it.toModel(), byBook[id]?.toModel()) }
            }
        }

    /**
     * The row as it was computed before the queue became a stored list (until 2026-12): [orderIds] in front, behind them the
     * started episodes (most recently played first) and the new, never started episodes of the last [NEW_DAYS] days (at most
     * [MAX_NEW], oldest first) as the subscription's [FeedQueueMode] allows; without [hiddenIds]. Only for taking it over once
     * ([ensureMaterialized]), so that nothing jumps or disappears with the update.
     */
    internal suspend fun legacyRow(orderIds: List<Long>, hiddenIds: Set<Long>, now: Long = System.currentTimeMillis()): List<Long> {
        val episodes = dao.observeEpisodes().first()
        val trial = dao.observeTrialEpisodes().first()
        val feeds = dao.observeFeeds().first()
        val byBook = bookDao.observeAllProgress().first().associateBy { it.bookId }
        val modes = feeds.associate { it.feedId to it.queueMode }
        val visible = episodes.visibleIn(feeds, byBook)
        val newest = HashMap<String, Long>()
        visible.forEach { newest.putIfAbsent(it.serverId, it.bookId) }
        val started = episodes
            .filter { it.bookId !in hiddenIds }
            .mapNotNull { e -> byBook[e.bookId]?.takeIf { !it.finished && it.positionMs > 0 }?.let { e.bookId to it.updatedAt } }
            .sortedByDescending { it.second }
            .map { it.first }
        val since = now - NEW_DAYS * DAY_MS
        val fresh = visible
            .filter { e -> e.bookId !in hiddenIds && byBook[e.bookId].isUntouched && e.addedAt >= since }
            .filter { e ->
                when (modes[e.serverId]) {
                    FeedQueueMode.MANUAL -> false
                    FeedQueueMode.NEWEST_ONLY -> newest[e.serverId] == e.bookId
                    FeedQueueMode.ALL_NEW, null -> true
                }
            }
            .take(MAX_NEW)
            .asReversed()
            .map { it.bookId }
        val byId = (episodes + trial).associateBy { it.bookId }
        val ordered = orderIds.filter { id -> id in byId && id !in hiddenIds && byBook[id]?.finished != true }
        return (ordered + started + fresh).distinct()
    }

    /** Takes the computed row over into the stored order once (see [legacyRow]); afterwards nothing. */
    internal suspend fun ensureMaterialized() = queue.materializeOnce { order, hidden -> legacyRow(order, hidden) }

    /**
     * New episodes [newIds] of [feedId] join the end of the queue (concept 12.5), the oldest first, as the subscription's
     * [FeedQueueMode] allows: "All new episodes" all of them, "Only the newest" only the newest episode of the subscription, "Only by
     * hand" none. Only those published in the last [NEW_DAYS] days: a feed that suddenly lists its archive doesn't fill the queue.
     * Episodes the subscription no longer offers then leave the queue if they were never started and aren't saved: with "Only the
     * newest" all older ones, otherwise those that "Keep episodes" hides. The frontmost episode (the one loaded) always stays, and so
     * does one the user queued or moved: only those that arrived on their own leave ([EpisodeQueue.appendArrivals], review7 O8).
     * Not for trial subscriptions and not for the first sync of a subscription.
     */
    internal suspend fun queueArrivals(feedId: String, newIds: Collection<Long>, now: Long = System.currentTimeMillis()) {
        if (newIds.isEmpty()) return
        val feed = dao.feed(feedId)?.takeIf { it.subscribed && !it.archived } ?: return
        if (feed.queueMode == FeedQueueMode.MANUAL) return
        ensureMaterialized()
        // Newest first, without trailers next to real episodes and without what "Keep episodes" hides.
        val visible = episodes(feedId).first()
        val arriving = newIds.toSet()
        val since = now - NEW_DAYS * DAY_MS
        val fresh = visible.filter { it.book.id in arriving && it.book.addedAt >= since && it.progress.isUntouched }
        val add = when (feed.queueMode) {
            FeedQueueMode.NEWEST_ONLY -> listOfNotNull(visible.firstOrNull()?.takeIf { it in fresh })
            else -> fresh
        }.map { it.book.id }.asReversed()
        if (add.isEmpty()) return
        val keep = if (feed.queueMode == FeedQueueMode.NEWEST_ONLY) add.toSet() else visible.mapTo(HashSet()) { it.book.id }
        val ofFeed = bookDao.booksOf(feedId).associateBy { it.bookId }
        val queued = queue.order.first()
        val front = queued.firstOrNull { ofFeed[it]?.kind == BookKind.EPISODE || bookDao.book(it)?.kind == BookKind.EPISODE }
        val drop = queued.filter { id ->
            val episode = ofFeed[id] ?: return@filter false
            id != front && id !in keep && episode.starredAt == null && bookDao.progress(id).isUntouched
        }
        queue.appendArrivals(add, drop)
    }

    /** Episodes heard in another app, imported from its database: see [EpisodeQueue.listenedElsewhere]. */
    internal suspend fun listenedElsewhere(bookIds: Collection<Long>) {
        if (bookIds.isEmpty()) return
        ensureMaterialized()
        queue.listenedElsewhere(bookIds)
    }

    /** As [queueArrivals] when subscribing by hand (concept 12.5): the newest episode of the subscription joins the end of the queue. */
    suspend fun queueNewest(feedId: String) {
        val feed = dao.feed(feedId)?.takeIf { it.subscribed && !it.archived && it.queueMode != FeedQueueMode.MANUAL } ?: return
        val newest = episodes(feed.feedId).first().firstOrNull()?.takeIf { it.progress.isUntouched } ?: return
        ensureMaterialized()
        queue.appendArrivals(listOf(newest.book.id), emptyList())
    }

    suspend fun isEpisode(bookId: Long): Boolean = bookDao.book(bookId)?.kind == BookKind.EPISODE

    /** An episode played to the end that restarts counts as open again (it starts from the beginning anyway). */
    suspend fun reopenIfFinished(bookId: Long) {
        if (bookDao.progress(bookId)?.finished == true) setPlayed(bookId, played = false)
    }

    /** IDs of all fully downloaded episodes. */
    fun downloadedIds(): Flow<Set<Long>> = dao.observeDownloadedIds().map { it.toSet() }

    /** Saved episodes of the subscriptions ("Saved" tab), most recently saved first, without description. */
    fun starredEpisodes(): Flow<List<BookWithProgress>> = flow {
        val starts = DescriptionStarts()
        emitAll(
            combine(dao.observeStarredEpisodes(), bookDao.observeAllProgress()) { episodes, progress ->
                val byBook = progress.associateBy { it.bookId }
                starts.of(episodes, episodes).map { BookWithProgress(it.toModel(), byBook[it.bookId]?.toModel()) }
            },
        )
    }

    /**
     * Saves the episodes or removes the star. Saved episodes stay even if the feed no longer lists them, and their
     * download is not cleaned up; already saved ones keep their timestamp. @return Number of changed episodes.
     */
    suspend fun setStarred(bookIds: Collection<Long>, starred: Boolean): Int =
        bookIds.distinct().chunked(MAX_ARGS).sumOf { dao.setStarred(it, if (starred) System.currentTimeMillis() else null) }

    /**
     * History of played episodes ([limit] most recently played), from the statistics: including episodes no longer in the feed
     * and those of ended subscriptions; the episode itself only as long as it exists.
     */
    fun history(limit: Int = HISTORY_LIMIT): Flow<List<EpisodeHistoryEntry>> = historyEntries(dao.observeHistory(limit))

    /**
     * The [limit] episodes with the most listening time (statistics, "Most played"), like [history] including those that no longer
     * exist. Only in total: the per-day numbers don't know the episode.
     */
    fun mostPlayed(limit: Int = MOST_PLAYED_LIMIT): Flow<List<EpisodeHistoryEntry>> = historyEntries(dao.observeMostPlayed(limit))

    private fun historyEntries(source: Flow<List<HistoryRow>>): Flow<List<EpisodeHistoryEntry>> =
        combine(source, bookDao.observeAllProgress()) { rows, progress ->
            val byBook = progress.associateBy { it.bookId }
            rows.map { row ->
                EpisodeHistoryEntry(
                    key = "${row.groupKey}|${row.itemKey}",
                    title = row.itemTitle,
                    podcast = row.groupTitle,
                    lastListenedAt = row.lastListenedAt,
                    listenedMs = row.listenedMs,
                    feedId = row.feedId,
                    bookId = row.bookId,
                    imageUrl = row.imageUrl,
                    durationMs = row.durationMs ?: 0,
                    finished = row.bookId?.let { byBook[it]?.finished } == true,
                )
            }
        }.distinctUntilChanged()

    /** Marks the episode as played (position at the end) or as unplayed (position 0). Local only, there is no server. */
    suspend fun setPlayed(bookId: Long, played: Boolean) {
        val book = bookDao.book(bookId) ?: return
        bookDao.upsertProgress(playedProgress(book, bookDao.progress(bookId), played, System.currentTimeMillis()))
    }

    /**
     * Like [setPlayed] for several episodes at once (multi-select and swiping, concept 12.5). The result restores the
     * previous state (position, speed, "played") for "Undo".
     */
    suspend fun setPlayed(bookIds: Collection<Long>, played: Boolean): suspend () -> Unit {
        val now = System.currentTimeMillis()
        // Episodes already in that state stay as they are: a played one would otherwise count as played today, for the statistics
        // and for "delete played after N days" (review5 P25).
        val before = bookIds.distinct().associateWith { bookDao.progress(it) }.filterValues { !it.isAlready(played) }
        val rows = before.mapNotNull { (id, old) -> bookDao.book(id)?.let { playedProgress(it, old, played, now) } }
        if (rows.isNotEmpty()) bookDao.upsertAllProgress(rows)
        return {
            // As the newest change, otherwise the backed-up state (`user.db`) would overwrite the restore.
            val restoredAt = System.currentTimeMillis()
            before.values.filterNotNull().map { it.copy(updatedAt = restoredAt) }.takeIf { it.isNotEmpty() }?.let { bookDao.upsertAllProgress(it) }
            before.filterValues { it == null }.keys.forEach { dao.deleteProgress(it) }
        }
    }

    /**
     * Whether [bookId] is an episode of [feedId], also a trailer or one "Keep episodes" hides: [setAllPlayed] marks those too, unlike
     * the list of [episodes] (review6 9.3, X61).
     */
    suspend fun isEpisodeOf(bookId: Long, feedId: String): Boolean =
        bookDao.book(bookId)?.let { it.kind == BookKind.EPISODE && it.serverId == feedId } == true

    /**
     * "Mark all as played": all still open episodes of the subscription at once; returns their count. In one transaction
     * and without the show notes: a position saved in between isn't overwritten, and 2000 episodes are a few queries
     * instead of 4000 (review G45).
     */
    suspend fun setAllPlayed(feedId: String): Int = database.withTransaction {
        val now = System.currentTimeMillis()
        val episodes = dao.episodeDurations(feedId)
        val progress = episodes.map { it.bookId }.chunked(MAX_ARGS).flatMap { bookDao.progressOf(it) }.associateBy { it.bookId }
        val rows = episodes
            .filter { progress[it.bookId]?.finished != true }
            .map { playedProgress(it.bookId, it.durationMs, progress[it.bookId], played = true, now) }
        if (rows.isNotEmpty()) bookDao.upsertAllProgress(rows)
        rows.size
    }

    private fun playedProgress(book: BookEntity, old: BookProgressEntity?, played: Boolean, now: Long) =
        playedProgress(book.bookId, book.durationMs, old, played, now)

    private fun BookProgressEntity?.isAlready(played: Boolean): Boolean =
        if (played) this?.finished == true else this == null || (!finished && positionMs == 0L)

    private fun playedProgress(bookId: Long, durationMs: Long, old: BookProgressEntity?, played: Boolean, now: Long): BookProgressEntity {
        val duration = durationMs.takeIf { it > 0 } ?: old?.durationMs ?: 0
        return BookProgressEntity(
            bookId = bookId,
            positionMs = if (played) duration else 0,
            durationMs = duration,
            finished = played,
            speed = old?.speed,
            updatedAt = now,
            skipSilence = old?.skipSilence,
            volumeBoostDb = old?.volumeBoostDb,
            // Played before: it keeps the day it was finished.
            finishedAt = if (played) old?.takeIf { it.finished }?.let { it.finishedAt ?: it.updatedAt } ?: now else null,
        )
    }

    /** Resets the episode to the beginning (including the "played" state). */
    suspend fun resetPosition(bookId: Long) = setPlayed(bookId, played = false)

    /**
     * Subscribes to the feed at [input]. An `http://` address is first silently tried over HTTPS and stored that way
     * on success; most hosts serve both. Only if that fails is it subscribed unencrypted.
     * An archived subscription with the same address stays archived and reports [SubscribeResult.Archived]. A new subscription downloads
     * automatically if [PodcastSettings.autoDownloadNew] is on. With [askSamePodcast], a feed naming the `podcast:guid` of
     * another stored feed creates nothing and reports [SubscribeResult.SamePodcast]; syncing between devices doesn't ask.
     */
    suspend fun subscribe(input: String, auth: Credentials? = null, askSamePodcast: Boolean = false): SubscribeResult {
        val entered = FeedAddress.of(input, auth) ?: return SubscribeResult.InvalidUrl
        knownFeed(entered)?.let { feed ->
            if (feed.archived) return SubscribeResult.Archived(feed.feedId, feed.title)
            if (feed.subscribed) return SubscribeResult.AlreadySubscribed(feed.feedId)
            // From the preview: episodes, progress, downloads and queue stay; it just becomes a subscription.
            subscribeTrial(feed.feedId)
            return SubscribeResult.Added(feed.feedId)
        }
        return fetchAndAdd(entered, subscribed = true, askSamePodcast = askSamePodcast)
    }

    /**
     * Opens the preview of the feed at [input] (concept 12.10): if it already exists (subscription or trial subscription), its ID –
     * a trial subscription is synced again in the process; otherwise it is loaded and created as a trial subscription (`subscribed = false`).
     * Result as with [subscribe]: [SubscribeResult.Added] or [SubscribeResult.AlreadySubscribed] carry the ID, an
     * archived subscription reports [SubscribeResult.Archived] (without sync). [imageUrl] is the image from the directory; it
     * applies as long as the feed itself names none. [askSamePodcast] as with [subscribe].
     */
    suspend fun openPreview(input: String, imageUrl: String? = null, askSamePodcast: Boolean = false): SubscribeResult {
        val entered = FeedAddress.of(input) ?: return SubscribeResult.InvalidUrl
        knownFeed(entered)?.let { feed ->
            if (feed.archived) return SubscribeResult.Archived(feed.feedId, feed.title)
            if (feed.subscribed) return SubscribeResult.AlreadySubscribed(feed.feedId)
            refresh(feed.feedId)
            return SubscribeResult.Added(feed.feedId)
        }
        return fetchAndAdd(entered, subscribed = false, askSamePodcast = askSamePodcast, imageUrl = imageUrl)
    }

    /** Turns the trial subscription [feedId] into a subscription, with the default for new subscriptions for the download automation. */
    suspend fun subscribeTrial(feedId: String) = dao.subscribeTrial(feedId, settings.autoDownloadNew.first())

    /** Username and password as entered by the user for a protected feed. */
    data class Credentials(val username: String, val password: String) {
        override fun toString() = "Credentials($username)"
    }

    /** Credentials of the subscription (only valid on the host they were entered for). */
    fun credentials(feedId: String): Flow<FeedAuth?> = credentials.observe(feedId)

    /**
     * A protected feed that permanently moved to another host and rejected the login there: subscription → new address.
     * The credentials rightly don't apply on the new host; newly entered ones belong there (review D25).
     */
    private val deniedMoves = MutableStateFlow<Map<String, String>>(emptyMap())

    /** The address for which the subscription needs credentials, if it isn't its own (moved, see [deniedMoves]). */
    fun credentialsAddress(feedId: String): Flow<String?> = deniedMoves.map { it[feedId] }.distinctUntilChanged()

    /**
     * Stores new credentials for the subscription under its current address – or the one it moved to
     * ([credentialsAddress]) – (`null` deletes them) and syncs it right away. `null` if the subsequent sync failed.
     */
    suspend fun setCredentials(feedId: String, auth: Credentials?): RefreshResult? {
        val feed = dao.feed(feedId) ?: return null
        val scope = normalizeFeedUrl(deniedMoves.value[feedId] ?: feed.url) ?: return null
        credentials.set(feedId, auth?.let { FeedAuth(scope, it.username, it.password) })
        return refresh(feedId)
    }

    /** After "Switch source" with credentials in the new address. */
    internal suspend fun storeCredentials(feedId: String, auth: FeedAuth) = credentials.set(feedId, auth)

    /** Stored credentials of the subscription, for a new source (they only apply if it is on the same host). */
    internal suspend fun storedCredentials(feedId: String): FeedAuth? = credentials.forFeed(feedId)

    /**
     * Subscription address from an input: an RSS/Atom feed or a show from ARD Sounds (subscription address `ardsounds:<id>`
     * or link to the show page, concept 12.10). Credentials in the address (`https://name:password@host/…`) are
     * extracted; entered [auth] takes precedence.
     */
    private sealed interface FeedAddress {
        data class Http(val url: HttpUrl, val auth: FeedAuth? = null) : FeedAddress
        data class ArdSounds(val url: String) : FeedAddress

        companion object {
            fun of(input: String, auth: Credentials? = null): FeedAddress? =
                parseArdSoundsInput(input)?.let(::ArdSounds) ?: normalizeFeedUrl(input)?.let { raw ->
                    val (url, inUrl) = raw.splitCredentials()
                    Http(url, auth?.let { FeedAuth(url, it.username, it.password) } ?: inUrl)
                }
        }
    }

    /**
     * The stored feed for [entered], otherwise the one under the `https://` variant of an `http://` address. The exact address
     * first: if both are stored (an import before review2 J2 created the second), the one named is meant, and "Replace" must
     * not delete it along with its progress (review3 Q8).
     */
    private suspend fun knownFeed(entered: FeedAddress): PodcastFeedEntity? = when (entered) {
        is FeedAddress.ArdSounds -> dao.feedByUrl(entered.url)
        is FeedAddress.Http -> listOfNotNull(entered.url, entered.url.secureVariant()).firstNotNullOfOrNull { dao.feedByUrl(it.toString()) }
    }

    /** The `https://` variant of an `http://` address; `null` if it already is one. */
    private fun HttpUrl.secureVariant(): HttpUrl? = if (isHttps) null else newBuilder().scheme("https").build()

    /** Loads the feed and creates it; with [askSamePodcast] not if it is a podcast already stored under another address. */
    private suspend fun fetchAndAdd(
        entered: FeedAddress,
        subscribed: Boolean,
        askSamePodcast: Boolean,
        imageUrl: String? = null,
    ): SubscribeResult = when (val source = fetchSource(entered)) {
        is SourceFetch.Loaded -> (if (askSamePodcast) samePodcastAs(source) else null)
            ?: add(source.url, source.fallbackTitle, source.fetched, subscribed, imageUrl, source.auth)
        is SourceFetch.Failed -> source.result
    }

    /**
     * The stored feed under another address with the `podcast:guid` of [source] (concept 12.10): a subscription before an archived
     * one before a trial subscription. No block: paid feeds partly take over the ID of the free one, and both may be wanted.
     */
    private suspend fun samePodcastAs(source: SourceFetch.Loaded): SubscribeResult.SamePodcast? {
        val guid = source.fetched.feed.podcastGuid ?: return null
        val stored = dao.feedsByGuid(guid)
            .filter { it.url != source.url && !it.isLocal }
            .minByOrNull { if (!it.subscribed) 2 else if (it.archived) 1 else 0 }
            ?: return null
        val host = if (ardSoundsShowId(stored.url) != null) "ARD Sounds" else stored.url.toHttpUrlOrNull()?.host ?: stored.url
        return SubscribeResult.SamePodcast(stored.feedId, stored.title, host.removePrefix("www."), stored.subscribed, stored.archived)
    }

    /**
     * Loads the feed or show at [input] without creating anything (switch source, concept 12.10). As when
     * subscribing, an `http://` address is first silently tried over HTTPS. [stored]: the subscription's credentials; they are only
     * sent along if the new source is on the same host and the address itself carries none.
     */
    internal suspend fun fetchSource(input: String, stored: FeedAuth? = null): SourceFetch {
        val entered = FeedAddress.of(input) ?: return SourceFetch.Failed(SubscribeResult.InvalidUrl)
        // Only on the same host: the HTTPS attempt of an `http://` address pins the credentials to its host.
        val withStored = if (entered is FeedAddress.Http && entered.auth == null) {
            entered.copy(auth = stored?.takeIf { it.scope.host == entered.url.host })
        } else {
            entered
        }
        return fetchSource(withStored)
    }

    /**
     * An `http://` address is first silently tried over HTTPS and used that way on success; only if that fails,
     * unencrypted.
     */
    private suspend fun fetchSource(entered: FeedAddress): SourceFetch {
        if (entered is FeedAddress.ArdSounds) {
            val showId = checkNotNull(ardSoundsShowId(entered.url))
            return fetchForSubscribe(entered.url, "ARD Sounds") { FeedFetch.Fetched(ardSounds.fetch(showId), null, null) }
        }
        val url = (entered as FeedAddress.Http).url
        val auth = entered.auth
        val secure = if (url.isHttps) null else url.newBuilder().scheme("https").build()
        if (secure != null) {
            // Under HTTPS, the credentials only apply there (no going back to HTTP).
            val secureAuth = auth?.copy(scope = secure)
            val attempt = fetchForSubscribe(secure.toString(), secure.host, secureAuth) { api.fetch(secure, auth = secureAuth) }
            // If the host requires a login over HTTPS, it exists there; unencrypted, the password would be readable.
            if (attempt is SourceFetch.Loaded || (attempt as SourceFetch.Failed).result is SubscribeResult.CredentialsNeeded) {
                return attempt
            }
            Log.i(TAG, "No HTTPS at ${secure.host}, loading unencrypted")
        }
        return fetchForSubscribe(url.toString(), url.host, auth) { api.fetch(url, auth = auth) }
    }

    /**
     * Loaded source at its final address [url]; [fallbackTitle] applies if it names no title. [auth]: the
     * credentials it was loaded with.
     */
    internal sealed interface SourceFetch {
        data class Loaded(
            val url: String,
            val fallbackTitle: String,
            val fetched: FeedFetch.Fetched,
            val auth: FeedAuth? = null,
        ) : SourceFetch
        data class Failed(val result: SubscribeResult) : SourceFetch
    }

    /** [source] only names the host in the log: private feeds carry their access token in the path or query. */
    private suspend fun fetchForSubscribe(
        url: String,
        source: String,
        auth: FeedAuth? = null,
        fetch: suspend () -> FeedFetch,
    ): SourceFetch = try {
        SourceFetch.Loaded(url, source, fetch() as FeedFetch.Fetched, auth)
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpStatusException) {
        Log.w(TAG, "Feed not loaded: $source (HTTP ${e.status})")
        if (e.status == 401) {
            SourceFetch.Failed(SubscribeResult.CredentialsNeeded(rejected = auth != null))
        } else {
            SourceFetch.Failed(SubscribeResult.Unreachable)
        }
    } catch (e: PodcastFeedException) {
        Log.w(TAG, "Not a feed: $source", e)
        SourceFetch.Failed(SubscribeResult.NotAFeed)
    } catch (e: IOException) {
        Log.w(TAG, "Feed unreachable: $source", e)
        SourceFetch.Failed(SubscribeResult.Unreachable)
    }

    private suspend fun add(
        url: String,
        fallbackTitle: String,
        fetched: FeedFetch.Fetched,
        subscribed: Boolean,
        imageUrl: String?,
        auth: FeedAuth?,
    ): SubscribeResult {
        val feed = PodcastFeedEntity(
            feedId = UUID.randomUUID().toString(),
            url = url,
            title = fetched.feed.title.ifBlank { fallbackTitle },
            imageUrl = imageUrl,
            autoDownload = subscribed && settings.autoDownloadNew.first(),
            subscribed = subscribed,
            newFrom = if (subscribed) PodcastFeedEntity.NEW_FROM_FIRST_SYNC else 0,
        )
        // Before creating: the download automation of a new subscription needs them immediately.
        if (auth != null) credentials.set(feed.feedId, auth)
        val existing = mutex.withLock {
            // Checked again under the lock: while loading, a parallel subscribe, OPML import or preview may have created the
            // address, and the replacing write would silently delete that subscription (review2 J29).
            dao.feedByUrl(url) ?: run {
                apply(feed, fetched, create = true)
                null
            }
        } ?: return SubscribeResult.Added(feed.feedId)
        if (auth != null) credentials.set(feed.feedId, null)
        return when {
            existing.archived -> SubscribeResult.Archived(existing.feedId, existing.title)
            existing.subscribed -> SubscribeResult.AlreadySubscribed(existing.feedId)
            subscribed -> {
                subscribeTrial(existing.feedId)
                SubscribeResult.Added(existing.feedId)
            }
            else -> SubscribeResult.Added(existing.feedId)
        }
    }

    suspend fun unsubscribe(feedId: String) = dao.deleteFeed(feedId)

    /**
     * Archives the subscription: it disappears from all lists and is no longer synced; episodes, progress and
     * statistics stay. The caller deletes the downloads (`EpisodeDownloads.removeAllOf`).
     */
    suspend fun archive(feedId: String) = dao.setArchived(feedId, true)

    /**
     * Brings back an archived subscription and syncs it right away. Whatever was published since archiving thus counts
     * as known: it doesn't trigger a notification and doesn't join the queue. `false` if the sync failed (the subscription is active
     * anyway).
     */
    suspend fun reactivate(feedId: String): Boolean {
        dao.setArchived(feedId, false)
        return refresh(feedId, queueNew = false) != null
    }

    /** IDs of the trial subscriptions (concept 12.10). */
    val trialFeedIds: Flow<List<String>> = dao.observeTrialFeedIds()

    /**
     * Those of [bookIds] that belong to a trial subscription: they keep a download and their progress only while they are in the
     * queue (`planTrialCleanup`).
     */
    suspend fun trialEpisodeIds(bookIds: Collection<Long>): Set<Long> =
        bookIds.distinct().chunked(MAX_ARGS).flatMapTo(HashSet()) { dao.trialEpisodeIds(it) }

    /** Episodes of the trial subscriptions with progress and download state, for cleanup. */
    val trialEpisodes: Flow<List<TrialEpisode>> = dao.observeTrialEpisodeStates().map { rows ->
        rows.map { TrialEpisode(it.bookId, it.feedId, it.finished, it.hasProgress, it.downloadState.isDownloadPresent()) }
    }

    /** Forgets the position of an episode (`EpisodeDownloads` deletes its file). */
    suspend fun forgetProgress(bookId: Long) = dao.deleteProgress(bookId)

    /**
     * The subscriptions as OPML text. Shows from ARD Sounds are listed as an RSS bridge feed under [rssBridge] (concept
     * 12.10); without a bridge they are missing, like the podcasts from the device, which have no feed.
     */
    suspend fun exportOpml(title: String, createdAt: String, rssBridge: String?): String =
        Opml.write(
            dao.feeds().filter { !it.isLocal }.sortedBy { it.title.lowercase() }.mapNotNull { feed ->
                val showId = ardSoundsShowId(feed.url) ?: return@mapNotNull OpmlFeed(feed.title, feed.url)
                rssBridge?.let { ardSoundsBridgeUrl(it, showId) }?.let { OpmlFeed(feed.title, it) }
            },
            title,
            createdAt,
        )

    /**
     * Adopts the subscriptions from [feeds]. Subscriptions that already exist (or appear several times in the file) are skipped.
     * With [replace], all other subscriptions are removed first (including episodes and listening progress); podcasts from the device stay, because
     * an OPML file can't contain them, as do ARD Sounds subscriptions if the file contains none (without an RSS bridge
     * EarLoft doesn't export them). A file without subscriptions replaces nothing. RSS bridge feeds for ARD Sounds (and links to show pages) become
     * subscriptions `ardsounds:<id>` again, which work without the bridge. Credentials in an address
     * (`https://name:password@host/feed`) are extracted and stored as when subscribing, not part of the subscription address
     * (otherwise they would end up in exports, the backup and on the watch, review D6). The episodes of the new subscriptions only come with the
     * next sync.
     *
     * A subscription counts as already there as when subscribing ([knownFeed]): also under the `https://` variant of an
     * `http://` address in the file (review J2). [reactivateArchived] `false`: an archived subscription stays archived (database import,
     * whose file states itself whether a subscription is archived).
     */
    suspend fun importOpml(feeds: List<OpmlFeed>, replace: Boolean, reactivateArchived: Boolean = true): OpmlImportResult = mutex.withLock {
        val auths = HashMap<String, FeedAuth>()
        val wanted = opmlWanted(feeds, auths)
        var removed = 0
        if (replace) {
            replacedBy(wanted).forEach {
                dao.deleteFeed(it.feedId)
                removed++
            }
        }
        val fresh = wanted.filter { (_, stored) ->
            stored == null || !stored.subscribed || (reactivateArchived && stored.archived)
        }
        val autoDownload = settings.autoDownloadNew.first()
        fresh.forEach { (feed, stored) ->
            // A trial or archived subscription with the same address becomes a subscription (again) (the address is unique).
            // Only the trial subscription gets the default for new subscriptions; the archived one keeps its setting.
            val feedId = if (stored != null) {
                if (!stored.subscribed) dao.subscribeTrial(stored.feedId, autoDownload)
                if (reactivateArchived) dao.setArchived(stored.feedId, false)
                stored.feedId
            } else {
                UUID.randomUUID().toString().also { feedId ->
                    dao.upsertFeed(
                        PodcastFeedEntity(
                            feedId = feedId, url = feed.url, title = feed.title, autoDownload = autoDownload,
                            newFrom = PodcastFeedEntity.NEW_FROM_FIRST_SYNC,
                        ),
                    )
                }
            }
            // Already stored (entered) credentials take precedence.
            auths[feed.url]?.let { auth -> if (credentials.forFeed(feedId) == null) credentials.set(feedId, auth) }
        }
        OpmlImportResult(added = fresh.size, skipped = feeds.size - fresh.size, removed = removed)
    }

    /** How many subscriptions [importOpml] with `replace` would remove for [feeds] (for the confirmation). */
    suspend fun opmlReplaceRemovals(feeds: List<OpmlFeed>): Int = replacedBy(opmlWanted(feeds, HashMap())).size

    /** The stored subscription for [url] as when subscribing (also the `https://` variant of an `http://` address); `null` if there is none. */
    suspend fun storedFeed(url: String): PodcastFeedEntity? = FeedAddress.of(url)?.let { knownFeed(it) }

    /**
     * The subscriptions from [feeds] with the address they get here and the stored feed they match (or `null`). Credentials in an
     * address go to [auths]; entries for the same subscription count once. A new address that is in the file both as `http://`
     * and as `https://` is one subscription, under `https://`, as when subscribing (review3 Q12).
     */
    private suspend fun opmlWanted(feeds: List<OpmlFeed>, auths: MutableMap<String, FeedAuth>): List<Pair<OpmlFeed, PodcastFeedEntity?>> {
        val entries = feeds.mapNotNull { feed ->
            val address = FeedAddress.of(feed.url) ?: return@mapNotNull null
            val imported = when (address) {
                is FeedAddress.ArdSounds -> feed.copy(url = address.url)
                is FeedAddress.Http -> feed.copy(url = address.url.toString()).also { imported ->
                    address.auth?.let { auths.putIfAbsent(imported.url, it) }
                }
            }
            Triple(imported, knownFeed(address), (address as? FeedAddress.Http)?.url?.secureVariant()?.toString())
        }
        val urls = entries.mapTo(HashSet()) { it.first.url }
        return entries
            .groupBy { (feed, stored, secure) -> stored?.feedId ?: secure?.takeIf { it in urls } ?: feed.url }
            .map { (_, same) -> same.firstOrNull { it.third == null } ?: same.first() }
            .map { (feed, stored) -> feed to stored }
    }

    /**
     * What "replace" removes: all other active subscriptions; podcasts from the device stay, as do ARD Sounds subscriptions if
     * the file contains none. A file without subscriptions replaces nothing.
     */
    private suspend fun replacedBy(wanted: List<Pair<OpmlFeed, PodcastFeedEntity?>>): List<PodcastFeedEntity> {
        if (wanted.isEmpty()) return emptyList()
        val keep = wanted.mapNotNullTo(HashSet()) { it.second?.feedId }
        val fileHasArdSounds = wanted.any { ardSoundsShowId(it.first.url) != null }
        return dao.feeds().filter { !it.isLocal && it.feedId !in keep && (fileHasArdSounds || ardSoundsShowId(it.url) == null) }
    }

    suspend fun setAutoDownload(feedId: String, enabled: Boolean) = dao.setAutoDownload(feedId, enabled)

    suspend fun setNewestFirst(feedId: String, newestFirst: Boolean) = dao.setNewestFirst(feedId, newestFirst)

    suspend fun setContinuous(feedId: String, continuous: Boolean) = dao.setContinuous(feedId, continuous)

    suspend fun setNotifyNew(feedId: String, enabled: Boolean) = dao.setNotifyNew(feedId, enabled)

    /** "Keep up to date"; `false` pauses the subscription (see [PodcastFeedEntity.keepUpdated]). */
    suspend fun setKeepUpdated(feedId: String, keepUpdated: Boolean) = dao.setKeepUpdated(feedId, keepUpdated)

    /** Own title of the subscription; `null` or blank brings back the feed's (see [PodcastFeedEntity.customTitle]). */
    suspend fun setCustomTitle(feedId: String, title: String?) = dao.setCustomTitle(feedId, title)

    /** The user's tags of the subscription ([FeedTags]); an empty list removes all. */
    suspend fun setTags(feedId: String, tags: List<String>) = dao.setTags(feedId, FeedTags.encode(tags))

    /** Renames the tag [old] on all subscriptions to [new]; `null` or a blank name removes it from all of them. */
    suspend fun renameTag(old: String, new: String?) = dao.replaceTag(old, new?.trim()?.takeIf { it.isNotEmpty() })

    suspend fun setEpisodeList(feedId: String, filter: EpisodeFilter, oldestFirst: Boolean) =
        dao.setEpisodeList(feedId, filter, oldestFirst)

    suspend fun setQueueMode(feedId: String, mode: FeedQueueMode) = dao.setQueueMode(feedId, mode)

    suspend fun setKeepEpisodes(feedId: String, keep: Int) = dao.setKeepEpisodes(feedId, keep.coerceAtLeast(0))

    /** `null` = default from the settings. */
    suspend fun setAutoDownloadCount(feedId: String, count: Int?) = dao.setAutoDownloadCount(feedId, count?.coerceAtLeast(1))

    /**
     * The unplayed episode that follows [bookId] in the podcast's order and is queued in the "Continue listening"
     * row. `null` for audiobooks, if queuing is off for the podcast, or if nothing unplayed follows.
     */
    suspend fun autoNextAfter(bookId: Long): Long? {
        val book = bookDao.book(bookId)?.takeIf { it.kind == BookKind.EPISODE } ?: return null
        // Trial subscriptions don't queue anything on their own: the queue only holds what was explicitly played or downloaded.
        val feed = dao.feed(book.serverId)?.takeIf { it.continuous && it.subscribed } ?: return null
        return nextEpisode(playOrder(feed), dao.finishedEpisodeIds(feed.feedId).toSet(), bookId)
    }

    private suspend fun playOrder(feed: PodcastFeedEntity): List<Long> =
        dao.episodeIdsOldestFirst(feed.feedId).let { if (feed.newestFirst) it.asReversed() else it }

    /**
     * Syncs all subscriptions, with [which] only some of them (the stale ones when opening the app). Paused subscriptions
     * ([PodcastFeedEntity.syncsWithOthers]) are always left out; only [refresh] fetches them. The episodes of a subscription being
     * synced for the first time don't count as new (otherwise every fresh subscription would report its entire episode list).
     * Up to [PARALLEL_FETCHES] feeds are fetched at the same time; adopting them stays one after the other ([refreshOne]).
     */
    suspend fun refreshAll(which: (PodcastFeedEntity) -> Boolean = { true }): PodcastRefreshSummary {
        val failures = mutableMapOf<String, FeedError>()
        val news = mutableListOf<NewEpisodes>()
        val moved = mutableListOf<String>()
        val feeds = dao.feeds().filter { !it.isLocal && it.syncsWithOthers && which(it) }
        val gate = Semaphore(PARALLEL_FETCHES)
        val outcomes = coroutineScope {
            feeds.map { feed -> async { gate.withPermit { refreshShielded(feed) } } }.awaitAll()
        }
        feeds.zip(outcomes).forEach { (feed, outcome) ->
            when (outcome) {
                is RefreshOutcome.Failed -> failures[feed.feedId] = outcome.error
                is RefreshOutcome.Done -> {
                    val ids = outcome.result.newEpisodeIds
                    if (feed.lastRefreshAt > 0 && ids.isNotEmpty()) {
                        news += NewEpisodes(feed.feedId, feed.title, ids, feed.notifyNew, feed.autoDownload)
                    }
                    if (!outcome.result.firstSync) queueArrivals(feed.feedId, ids)
                    if (follow(feed.feedId, outcome.movedTo)) moved += feed.title
                }
            }
        }
        val allFailed = failures.isNotEmpty() && failures.size == feeds.size
        // If no feed is reachable, it's the network, not the subscriptions: that doesn't count as their failure.
        val now = System.currentTimeMillis()
        failures.filterValues { !allFailed || it != FeedError.UNREACHABLE }
            .forEach { (feedId, error) -> dao.recordRefreshFailure(feedId, error, now) }
        return PodcastRefreshSummary(ok = failures.isEmpty(), newEpisodes = news, allFailed = allFailed, moved = moved)
    }

    /**
     * Syncs a feed. `null` if it is unreachable or unreadable (the old episodes stay, the failure
     * counts toward the subscription's error status). If the feed announces a new address, the subscription moves there afterwards.
     * New episodes join the queue ([queueArrivals]) unless [queueNew] is `false`.
     */
    suspend fun refresh(feedId: String, queueNew: Boolean = true): RefreshResult? =
        when (val outcome = refreshOne(feedId)) {
            is RefreshOutcome.Failed -> {
                dao.recordRefreshFailure(feedId, outcome.error, System.currentTimeMillis())
                null
            }
            is RefreshOutcome.Done -> outcome.result.also { result ->
                if (queueNew && !result.firstSync) queueArrivals(feedId, result.newEpisodeIds)
                follow(feedId, outcome.movedTo)
            }
        }

    /**
     * [refreshOne], but an unexpected exception (a parser bug, an unreadable feed that throws something other than an
     * [IOException]) only fails this one feed: inside `coroutineScope`, it would cancel the parallel fetches of all the other
     * feeds and fail every sync for as long as the feed is subscribed (review5 P3). A database error is no fault of the feed: it
     * fails the sync as before instead of marking every subscription "not a feed" (review5 8.12).
     */
    private suspend fun refreshShielded(feed: PodcastFeedEntity): RefreshOutcome =
        try {
            refreshOne(feed.feedId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SQLException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Sync of ${feed.title} failed unexpectedly", e)
            RefreshOutcome.Failed(FeedError.NOT_A_FEED)
        }

    /** Result of a fetch: adopted (with announced new address) or failed. */
    private sealed interface RefreshOutcome {
        data class Done(val result: RefreshResult, val movedTo: String? = null) : RefreshOutcome
        data class Failed(val error: FeedError) : RefreshOutcome
    }

    /**
     * Fetches the feed without the lock (so that several feeds can load at once), then adopts it under the lock. If the
     * subscription has moved to another address meanwhile (source switch, feed move), the result belongs to the old source and is
     * dropped: adopting it would bring back the old IDs as new episodes.
     *
     * Syncs of the same feed run one after the other (the periodic job, opening the app, pull to refresh and the feed's own page can
     * meet): the later one fetches with the ETag the earlier one stored, mostly a cheap "not modified". At the same time, an earlier
     * fetch adopted after a later one would win, drop the episode the later one found and bring it back as new on the next sync
     * (notification and auto-download again).
     */
    private suspend fun refreshOne(feedId: String): RefreshOutcome =
        fetchLocks.computeIfAbsent(feedId) { Mutex() }.withLock { fetchAndAdopt(feedId) }

    private suspend fun fetchAndAdopt(feedId: String): RefreshOutcome {
        val feed = dao.feed(feedId) ?: return RefreshOutcome.Done(RefreshResult(emptyList()))
        // Podcasts from the device have no feed; [LocalPodcasts] syncs their episodes.
        if (feed.isLocal) return RefreshOutcome.Done(RefreshResult(emptyList()))
        val fetched = try {
            fetch(feed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Sync of ${feed.title} failed", e)
            val moved = (e as? HttpStatusException)?.takeIf { it.status == 401 }?.movedTo
            deniedMoves.update { if (moved != null) it + (feedId to moved) else it - feedId }
            return RefreshOutcome.Failed(feedError(e))
        }
        deniedMoves.update { it - feedId }
        val result = mutex.withLock {
            val current = dao.feed(feedId)
            if (current == null || current.url != feed.url) {
                Log.i(TAG, "${feed.title} changed its address during the sync, result dropped")
                return RefreshOutcome.Done(RefreshResult(emptyList()))
            }
            when (fetched) {
                is FeedFetch.NotModified -> {
                    dao.recordNotModified(feedId, System.currentTimeMillis())
                    RefreshResult(emptyList())
                }
                is FeedFetch.Fetched -> apply(feed, fetched)
            }
        }
        _refreshed.tryEmit(feedId)
        val movedTo = fetched.movedTo ?: (fetched as? FeedFetch.Fetched)?.feed?.newFeedUrl
        return RefreshOutcome.Done(result, movedTo?.takeIf { !sameAddress(it, feed.url) })
    }

    /** Moves the subscription to the new address [movedTo] (concept 12.10 "Feed move"); `true` if it moved. */
    private suspend fun follow(feedId: String, movedTo: String?): Boolean =
        movedTo != null && sourceSwitch.get().follow(feedId, movedTo)

    /** Shows from ARD Sounds come via GraphQL, without a conditional fetch; an error there only affects them. */
    private suspend fun fetch(feed: PodcastFeedEntity): FeedFetch {
        ardSoundsShowId(feed.url)?.let { return FeedFetch.Fetched(ardSounds.fetch(it), etag = null, lastModified = null) }
        return api.fetch(feed.url.toHttpUrlOrThrow(), feed.etag, feed.lastModified, credentials.forFeed(feed.feedId))
    }

    /**
     * Runs [block] while no sync adopts a feed (switch source, concept 12.10). Fetches run outside the lock; one that
     * fetched the old source is dropped afterwards ([refreshOne]), otherwise it would bring back the old IDs as new episodes.
     */
    internal suspend fun <T> withFeedLock(block: suspend () -> T): T = mutex.withLock { block() }

    /**
     * Adopts [fetched] for [feed]; only inside [withFeedLock]. The caller may be inside a transaction: episodes that got a new
     * ID are then not followed up here (that takes the lock of the backup, never do that inside a transaction, review4 T1) but
     * added to [renames] for the caller to pass to [PodcastSourceSwitch.episodesRenamed] after the commit.
     */
    internal suspend fun applyLocked(
        feed: PodcastFeedEntity,
        fetched: FeedFetch.Fetched,
        renames: MutableList<FeedRenames>,
        queued: List<String>,
    ): RefreshResult = apply(feed, fetched, renames = renames, queuedEpisodes = queued).also { _refreshed.tryEmit(feed.feedId) }

    /**
     * The episodes of [feedId] in the queue: they stay even if the feed no longer lists them; the order lives outside the database.
     * Not inside a transaction: the queue takes a lock of its own (review6 X53).
     */
    internal suspend fun queuedEpisodes(feedId: String): List<String> = queue.queuedRemoteIds(feedId).take(MAX_ARGS)

    /**
     * In one transaction: an ARD show brings hundreds of episodes; written individually, each episode was its own commit and
     * its own UI notification (5 s for 352 episodes on the emulator, now 0.3 s).
     */
    private suspend fun apply(
        feed: PodcastFeedEntity,
        fetched: FeedFetch.Fetched,
        create: Boolean = false,
        renames: MutableList<FeedRenames>? = null,
        queuedEpisodes: List<String>? = null,
    ): RefreshResult {
        val queued = queuedEpisodes ?: queuedEpisodes(feed.feedId)
        val renamed = mutableMapOf<String, String>()
        var url = feed.url
        val result = database.withTransaction {
            // Read again: settings, "Subscribe" or "Archive" changed during the fetch must not be overwritten with the state
            // from before it, and a subscription ended meanwhile must not come back (review G2).
            val current = dao.feed(feed.feedId) ?: feed.takeIf { create }
            url = current?.url ?: url
            if (current == null) RefreshResult(emptyList()) else applyInTransaction(current, fetched, queued, renamed)
        }
        if (renamed.isNotEmpty()) {
            val pending = FeedRenames(feed.feedId, url, renamed)
            if (renames != null) renames += pending else sourceSwitch.get().episodesRenamed(pending)
        }
        return result
    }

    private suspend fun applyInTransaction(
        feed: PodcastFeedEntity,
        fetched: FeedFetch.Fetched,
        queued: List<String>,
        renamed: MutableMap<String, String>,
    ): RefreshResult {
        val parsed = fetched.feed
        val generation = feed.syncGeneration + 1
        val known = bookDao.booksOf(feed.feedId).associateBy { it.remoteId }
        // The title shown (and named by the episodes): the user's own if there is one, otherwise the feed's.
        val titled = feed.withOwnTitle(parsed.title.ifBlank { feed.ownTitle })
        val title = titled.title
        // Some feeds name no image (or an empty one, e.g. those of the rbb stations): then the known one stays – including the one from
        // the directory –, otherwise that of the newest episode.
        val image = parsed.imageUrl ?: feed.imageUrl ?: parsed.episodes.firstNotNullOfOrNull { it.imageUrl }
        val now = System.currentTimeMillis()
        val newIds = mutableListOf<Long>()
        val knownPersons = bookDao.personsOf(feed.feedId).groupBy { it.bookId }
        val playedLength = bookDao.booksWithPlayedDuration(feed.feedId).toHashSet()
        // Episodes without <guid> are identified by their audio address. A new tracking prefix or token would make every one
        // of them new (notification, auto-download) and leave the started ones behind as duplicates (review G27): such an
        // episode takes over a known one without guid that the feed no longer lists, with the same title and date or file.
        val listed = parsed.episodes.mapTo(HashSet()) { it.guid }
        val unlisted = known.values.filterTo(mutableListOf()) { it.remoteId !in listed && it.remoteId.isWebAddress() }
        // The feed lists the newest episode first; the first episode of a duplicate guid wins.
        parsed.episodes.distinctBy { it.guid }.forEach { episode ->
            val existing = known[episode.guid] ?: unlisted.takeIf { episode.guid == episode.audioUrl }
                ?.firstOrNull { it.isSameEpisodeAs(episode) }
                ?.let { previous ->
                    unlisted.remove(previous)
                    dao.setRemoteId(previous.bookId, episode.guid)
                    renamed[previous.remoteId] = episode.guid
                    previous.copy(remoteId = episode.guid)
                }
            val durationMs = episode.durationOver(existing, played = existing?.bookId in playedLength)
            val id = bookDao.upsertBook(episode.toEntity(feed.feedId, title, image, existing, durationMs, generation, now))
            if (existing == null) newIds += id
            // Contributors come back with every sync; only what changed is written.
            val persons = episode.persons.mapIndexed { index, p -> EpisodePersonEntity(id, index, p.name, p.role, p.group, p.imageUrl, p.url) }
            if (knownPersons[id].orEmpty() != persons) bookDao.replacePersons(id, persons)
            val track = BookTrackEntity(id, 0, episode.audioUrl, 0, durationMs, episode.mimeType)
            // The download state isn't part of the feed and must not trigger a write; nor does an automatic download (review5 P27).
            val stored = bookDao.tracks(id).map {
                it.copy(
                    downloadState = TrackDownload.NONE, filePath = null, fileSize = 0, downloadFailure = null, autoDownload = false,
                    unavailableSince = null, remoteItemId = null,
                )
            }
            if (stored != listOf(track)) dao.setTrack(track)
            if (episode.chapters.isNotEmpty()) storeChapters(id, episode.chapters, ChapterSource.FEED, track.durationMs, existing?.chapterSource)
        }
        // The recommendations only when the list changed: what was resolved for them stays until then (concept 12.10).
        if (dao.podroll(feed.feedId).map { PodrollItem(it.feedGuid, it.feedUrl) } != parsed.podroll) {
            dao.replacePodroll(feed.feedId, parsed.podroll.mapIndexed { index, item -> PodrollEntity(feed.feedId, index, item.feedGuid, item.feedUrl) })
        }
        if (shrinksPlausibly(known.values, parsed.episodes.mapTo(HashSet()) { it.guid } + renamed.keys)) {
            dao.deleteUnseenEpisodes(feed.feedId, generation, queued)
        } else {
            Log.w(TAG, "${feed.title}: feed lists ${parsed.episodes.size} episodes, sweep postponed")
        }
        dao.upsertFeed(
            titled.copy(
                author = parsed.author,
                description = parsed.description.toDescriptionHtml(),
                imageUrl = image,
                websiteUrl = parsed.websiteUrl,
                podcastGuid = parsed.podcastGuid,
                publicFeedUrl = parsed.publicFeedUrl,
                fundingUrl = parsed.fundingUrl,
                fundingLabel = parsed.fundingLabel.takeIf { parsed.fundingUrl != null },
                explicit = parsed.explicit,
                etag = fetched.etag,
                lastModified = fetched.lastModified,
                lastRefreshAt = now,
                syncGeneration = generation,
                // The first episodes of a new subscription: only the newest counts as new.
                newFrom = feed.newFrom.takeIf { it != PodcastFeedEntity.NEW_FROM_FIRST_SYNC }
                    ?: dao.newestEpisodeAt(feed.feedId) ?: PodcastFeedEntity.NEW_FROM_FIRST_SYNC,
            ).refreshSucceeded(),
        )
        return RefreshResult(newIds, firstSync = feed.lastRefreshAt == 0L)
    }

    /**
     * Before playback (concept 12.5 "Chapter sources"): loads the episode's chapter list (JSON) if the feed offers one
     * and it isn't loaded yet – it takes precedence over chapters from the feed and from the file. If the episode then has no
     * source at all, they come from the downloaded file ([chaptersFromFile]). Errors are non-critical.
     *
     * Startup waits at most [CHAPTERS_TIMEOUT_MS] for it. An empty or rejected list (404 …) is only requested again after
     * [CHAPTERS_ANSWERED_RETRY_MS], an unreachable one after [CHAPTERS_OFFLINE_RETRY_MS]; a new address
     * in the feed immediately ([chapterMisses]).
     */
    suspend fun ensureChapters(bookId: Long, now: () -> Long = System::currentTimeMillis) {
        val book = bookDao.book(bookId) ?: return
        if (book.kind != BookKind.EPISODE) return
        val url = book.chaptersUrl
        val miss = chapterMisses[bookId]?.takeIf { it.url == url }
        val wanted = book.chapterSource.let { it == null || it < ChapterSource.JSON }
        if (url != null && wanted && (miss == null || now() >= miss.retryAtMs)) {
            // On IO: the deadline runs in real time, even under the virtual time of the tests.
            val chapters = withContext(Dispatchers.IO) {
                try {
                    withTimeoutOrNull(CHAPTERS_TIMEOUT_MS) { api.chapters(url) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: HttpStatusException) {
                    Log.w(TAG, "Chapters of ${book.title} rejected", e)
                    // An overloaded server (5xx, 429) counts like no connection.
                    if (e.status >= 500 || e.status == 429) null else emptyList()
                } catch (e: IOException) {
                    Log.w(TAG, "Chapters of ${book.title} not available", e)
                    null
                }
            }
            if (!chapters.isNullOrEmpty()) {
                chapterMisses.remove(bookId)
                // While the list was loading, the player may have read the file's chapters; those stay.
                database.withTransaction { storeChapters(bookId, chapters, ChapterSource.JSON, book.durationMs, bookDao.chapterSource(bookId)) }
                return
            }
            val retryIn = if (chapters == null) CHAPTERS_OFFLINE_RETRY_MS else CHAPTERS_ANSWERED_RETRY_MS
            chapterMisses[bookId] = ChapterMiss(url, now() + retryIn)
        }
        // Chapters without a noted source come from a chapter list (before schema v29, or v30 for reloading); they stay.
        if (book.chapterSource == null && bookDao.chapters(bookId).isEmpty()) chaptersFromFile(bookId)
    }

    /** A chapter list that was last empty, rejected or unreachable; in memory only (one attempt per process). */
    private data class ChapterMiss(val url: String, val retryAtMs: Long)

    private val chapterMisses = ConcurrentHashMap<Long, ChapterMiss>()

    /**
     * Chapters from the episode's downloaded file (ID3 `CHAP`, MP4), see [adoptFileChapters]; after the download, and before playback
     * if it has none from another source. A file without chapters is also noted so it isn't read every time.
     *
     * Once the episode was started, its chapters and its progress belong to the version of the file that was streamed, and the player may
     * still be playing it. They stay until the downloaded file plays; then both move to it together.
     */
    suspend fun chaptersFromFile(bookId: Long) {
        val book = bookDao.book(bookId)?.takeIf { it.kind == BookKind.EPISODE } ?: return
        if (belongsToStream(book)) return
        val track = bookDao.tracks(bookId).firstOrNull { it.downloadState == TrackDownload.DONE } ?: return
        val file = track.filePath?.let(::File)?.takeIf { it.isFile } ?: return
        val chapters = fileChapters.read(file, track.mimeType, book.durationMs)
        if (chapters.isNotEmpty()) {
            adoptFileChapters(bookId, chapters)
            return
        }
        database.withTransaction {
            // Another source may have written in the meantime (sync, JSON); then its list stays.
            if (bookDao.chapterSource(bookId) == null && bookDao.chapters(bookId).isEmpty()) {
                bookDao.replaceChapters(bookId, emptyList(), ChapterSource.FILE)
            }
        }
    }

    private suspend fun belongsToStream(book: BookEntity): Boolean {
        if (bookDao.chapters(book.bookId).isEmpty()) return false
        if (book.chapterSource == ChapterSource.AUDIO || book.chapterSource == ChapterSource.FILE) return true
        return bookDao.progress(book.bookId)?.let { !it.finished && it.positionMs > 0 } == true
    }

    /**
     * Adopts the chapters of the audio file being played or just downloaded. If the feed names chapters, they stay (titles, links) and
     * get the file's times and pictures ([ChapterSource.AUDIO]), provided both lists describe the same ([placeInFile]); otherwise
     * the file's own are the episode's chapters. If the chapters move, the saved position moves with them ([shiftedPosition]).
     * `null` if nothing changed.
     */
    suspend fun adoptFileChapters(bookId: Long, chapters: List<LocalBookChapter>): AdoptedChapters? {
        if (chapters.isEmpty() || bookDao.book(bookId)?.kind != BookKind.EPISODE) return null
        // Before the transaction: it must not wait for files. Stored again even if known, the cache may have been cleared.
        val images = chapters.associateWith { chapter -> chapter.picture?.let { chapterImages.store(it.bytes) } }
        return database.withTransaction {
            val book = bookDao.book(bookId) ?: return@withTransaction null
            val known = bookDao.chapters(bookId)
            val placed = placeInFile(known, chapters)
            val moved = placed != null && placed.zip(known).any { (place, chapter) -> abs(place.startMs - chapter.startMs) > SAME_START_MS }
            // Chapters without a noted source are from the feed, too (see [ensureChapters]).
            val fromFeed = known.isNotEmpty() && book.chapterSource != ChapterSource.FILE
            val entities = if (!fromFeed) {
                chapters.mapIndexed { index, chapter ->
                    BookChapterEntity(bookId, index, chapter.title, chapter.startMs, chapter.endMs, imageUrl = images[chapter])
                }
            } else {
                if (placed == null) return@withTransaction null
                // Nothing the feed's list doesn't already say: it keeps its rank.
                if (!moved && placed.none { place -> place.inFile?.let(images::get) != null }) return@withTransaction null
                val end = maxOf(book.durationMs, chapters.last().endMs, placed.last().startMs + 1)
                known.mapIndexed { index, chapter ->
                    chapter.copy(
                        startMs = placed[index].startMs,
                        endMs = placed.getOrNull(index + 1)?.startMs ?: end,
                        imageUrl = placed[index].inFile?.let(images::get) ?: chapter.imageUrl,
                    )
                }
            }
            if (entities == known) return@withTransaction null
            bookDao.replaceChapters(bookId, entities, if (fromFeed) ChapterSource.AUDIO else ChapterSource.FILE)
            if (placed == null || !moved) return@withTransaction AdoptedChapters()
            val fileEndMs = chapters.last().endMs
            // The episode is as long as this file now. The player learns the exact length later, but saves the position before.
            bookDao.setSingleFileDuration(bookId, fileEndMs)
            val shift = { positionMs: Long -> shiftedPosition(positionMs, known, placed, fileEndMs) }
            val progress = bookDao.progress(bookId)?.takeIf { !it.finished && it.positionMs > 0 } ?: return@withTransaction AdoptedChapters(shift)
            val ofPlayedFile = book.chapterSource == ChapterSource.AUDIO || book.chapterSource == ChapterSource.FILE
            if (!isPositionIn(known, ofPlayedFile, progress.durationMs, placed, fileEndMs)) {
                return@withTransaction AdoptedChapters(shift, otherVersionAtMs = progress.positionMs)
            }
            bookDao.relocateProgress(bookId, shift(progress.positionMs), fileEndMs)
            AdoptedChapters(shift)
        }
    }

    /**
     * Writes chapters from [source], provided the existing ones ([current]) don't have a higher rank; identical chapters are not
     * rewritten (the feed brings them again on every sync). Each chapter ends at the start of the next, the last one
     * at the end of the episode.
     */
    private suspend fun storeChapters(bookId: Long, chapters: List<ParsedChapter>, source: ChapterSource, durationMs: Long, current: ChapterSource?) {
        if (current != null && current > source) return
        val lastStart = chapters.last().startMs
        val end = durationMs.takeIf { it > lastStart } ?: (lastStart + 1)
        val entities = chapters.mapIndexed { index, chapter ->
            BookChapterEntity(
                bookId,
                index,
                chapter.title.ifBlank { "${index + 1}" },
                chapter.startMs,
                chapters.getOrNull(index + 1)?.startMs ?: end,
                imageUrl = chapter.imageUrl,
                url = chapter.url,
            )
        }
        if (current == source && bookDao.chapters(bookId) == entities) return
        bookDao.replaceChapters(bookId, entities, source)
    }

    private fun String.isWebAddress() = startsWith("https://", ignoreCase = true) || startsWith("http://", ignoreCase = true)

    /** For episodes without guid (review G27): same title and the same date or the same file name in the address. */
    private fun BookEntity.isSameEpisodeAs(episode: ParsedEpisode): Boolean {
        if (episode.title.isBlank() || normTitle != episode.title.normalizeForMerge()) return false
        fun fileName(url: String) = url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        return (episode.publishedAt > 0 && addedAt == episode.publishedAt) || fileName(remoteId) == fileName(episode.audioUrl)
    }

    /**
     * The length the feed gives; the known one if it gives none, or if the chapters are those of the played file
     * ([ChapterSource.AUDIO]): that one is longer by the inserted advertising, and its last chapters may start after the feed's end.
     * The same without chapters in the file once it was [played]; otherwise every refresh brought back the feed's length.
     */
    private fun ParsedEpisode.durationOver(existing: BookEntity?, played: Boolean): Long {
        val known = existing?.durationMs ?: 0
        return if (durationMs <= 0 || (known > 0 && (played || existing?.chapterSource == ChapterSource.AUDIO))) known else durationMs
    }

    private fun ParsedEpisode.toEntity(
        feedId: String,
        feedTitle: String,
        feedImage: String?,
        existing: BookEntity?,
        durationMs: Long,
        generation: Long,
        now: Long,
    ) = BookEntity(
        serverId = feedId,
        kind = BookKind.EPISODE,
        remoteId = guid,
        title = title.ifBlank { guid },
        normTitle = title.normalizeForMerge(),
        author = feedTitle,
        description = description.toDescriptionHtml(),
        durationMs = durationMs,
        // Without a date in the feed, the time the episode first appeared stays. A date in the future counts from when the
        // episode appeared, otherwise it stood at the top of "Recently added" and "New" until that day (review3 Q6).
        addedAt = when {
            publishedAt <= 0 -> existing?.addedAt ?: now
            publishedAt > now -> existing?.addedAt?.coerceAtMost(now) ?: now
            else -> publishedAt
        },
        // Files come from the feed; there is no server that would have to deliver them later.
        detailsLoaded = true,
        seenInGeneration = generation,
        coverUrl = imageUrl ?: feedImage,
        chaptersUrl = chaptersUrl,
        webUrl = webUrl,
        chapterSource = existing?.chapterSource,
        season = season,
        episodeNumber = episodeNumber,
        episodeType = episodeType,
        transcriptUrl = transcriptUrl,
        transcriptType = transcriptType,
        explicit = explicit,
    )

    private fun String.toHttpUrlOrThrow() = normalizeFeedUrl(this) ?: throw IOException("Invalid feed address: $this")

    private companion object {
        const val TAG = "PodcastRepository"
        const val NEW_DAYS = 14L
        const val DAY_MS = 24 * 60 * 60 * 1000L
        const val MAX_NEW = 20

        /** As for books (`BookRepository.recentlyAdded`). */
        const val RECENT_LIMIT = 12

        /** "Recently added" shows only episodes published within this many days. */
        const val RECENT_DAYS = 30L

        /** "New" tab: enough to browse through without loading an archive with thousands of episodes into one list. */
        const val LATEST_LIMIT = 100

        /** Beginning of the show notes for the summary ([DescriptionStarts]); HTML included, enough for two lines of text. */
        const val NOTES_CHARS = 2_000

        /** Length of the history: enough to find things again without loading every episode ever played. */
        const val HISTORY_LIMIT = 200
        const val MOST_PLAYED_LIMIT = 10

        /** SQLite limit for parameters per query, with margin. */
        const val MAX_ARGS = 500

        /**
         * Feeds fetched at the same time by [refreshAll]: most of a sync is waiting for servers; more would mostly load the same
         * hosts harder (ARD Sounds, Podigee, Libsyn carry many subscriptions).
         */
        const val PARALLEL_FETCHES = 4

        /** How long starting an episode waits for its chapter list (like `BookProgressSync.PULL_TIMEOUT_MS`). */
        const val CHAPTERS_TIMEOUT_MS = 3_000L

        /** Empty or rejected: some feeds add the chapters a few hours after the episode. */
        const val CHAPTERS_ANSWERED_RETRY_MS = 6 * 60 * 60 * 1000L

        /** Unreachable or too slow. */
        const val CHAPTERS_OFFLINE_RETRY_MS = 10 * 60 * 1000L
    }
}

private val PodcastFeedEntity.isLocal: Boolean get() = feedId.startsWith(LOCAL_PODCAST_PREFIX)

/**
 * Part of syncing all subscriptions (periodic job, opening the app, "Sync all"): not when paused, unless the subscription was never
 * synced (restored from the backup, imported) – it would otherwise stay empty.
 */
internal val PodcastFeedEntity.syncsWithOthers: Boolean get() = keepUpdated || lastRefreshAt == 0L

/** A subscription with an RSS/Atom feed, i.e. neither from the device nor from ARD Sounds; only those are known to OPML and other apps. */
internal val PodcastFeedEntity.hasRssFeed: Boolean get() = !isLocal && ardSoundsShowId(url) == null

private fun PodcastFeedEntity.toModel() = PodcastFeed(
    id = feedId,
    url = url,
    title = title,
    author = author,
    description = description,
    imageUrl = imageUrl,
    autoDownload = autoDownload,
    lastRefreshAt = lastRefreshAt,
    newestFirst = newestFirst,
    continuous = continuous,
    notifyNew = notifyNew,
    subscribed = subscribed,
    archived = archived,
    effects = EffectOverrides(speed, skipSilence, volumeBoostDb),
    skipIntroS = skipIntroS,
    skipOutroS = skipOutroS,
    episodeFilter = episodeFilter,
    listOldestFirst = listOldestFirst,
    queueMode = queueMode,
    keepEpisodes = keepEpisodes,
    autoDownloadCount = autoDownloadCount,
    failedRefreshes = failedRefreshes,
    refreshError = lastError,
    failingSince = failingSince,
    fundingUrl = fundingUrl,
    fundingLabel = fundingLabel.orEmpty(),
    keepUpdated = keepUpdated,
    podcastGuid = podcastGuid,
    publicFeedUrl = publicFeedUrl,
    explicit = explicit,
    customTitle = customTitle,
    ownTitle = ownTitle,
    tags = FeedTags.decode(tags),
)

/** A successful sync ends the streak of failures. */
private fun PodcastFeedEntity.refreshSucceeded() = copy(failedRefreshes = 0, lastError = null, failingSince = 0)

/** Reason for a failed fetch, for the subscription's error status. */
internal fun feedError(e: IOException): FeedError = when {
    e is PodcastFeedException -> FeedError.NOT_A_FEED
    e is HttpStatusException && (e.status == 404 || e.status == 410) -> FeedError.GONE
    e is HttpStatusException && (e.status == 401 || e.status == 403) -> FeedError.DENIED
    e is HttpStatusException -> FeedError.SERVER
    e is SSLException -> FeedError.TLS
    else -> FeedError.UNREACHABLE
}

/**
 * Trailers (`itunes:episodeType`) are dropped once their subscription has real episodes in the list (concept 12.5 "Podcasting 2.0");
 * started, played and saved ones stay.
 */
internal fun List<BookEntity>.withoutTrailers(byBook: Map<Long, BookProgressEntity>): List<BookEntity> {
    if (none { it.episodeType == EpisodeType.TRAILER }) return this
    val withEpisodes = filter { it.episodeType != EpisodeType.TRAILER }.mapTo(HashSet()) { it.serverId }
    return filter { it.episodeType != EpisodeType.TRAILER || it.serverId !in withEpisodes || !byBook[it.bookId].isUntouched || it.starredAt != null }
}

/** Never started and not marked as played. */
private val BookProgress?.isUntouched: Boolean get() = this == null || (!finished && positionMs <= 0)

/** Never started and not marked as played. */
private val BookProgressEntity?.isUntouched: Boolean get() = this == null || (!finished && positionMs <= 0)

/** Episodes (newest first) without those hidden by their subscription's "Keep episodes". */
private fun List<BookEntity>.visibleIn(feeds: List<PodcastFeedEntity>, byBook: Map<Long, BookProgressEntity>): List<BookEntity> {
    val keep = feeds.filter { it.keepEpisodes > 0 }.associate { it.feedId to it.keepEpisodes }
    val shown = withoutTrailers(byBook)
    if (keep.isEmpty()) return shown
    return shown.keepNewest({ it.serverId }, { keep[it] ?: 0 }) { byBook[it.bookId].isUntouched && it.starredAt == null }
}

/**
 * Descriptions come as HTML and keep their tags; the UI renders them. Some feeds escape
 * the HTML twice (after parsing, `&lt;p&gt;` appears instead of `<p>`): this is resolved once here.
 */
internal fun String.toDescriptionHtml(): String {
    val text = trim()
    return if ('<' !in text && text.contains("&lt;")) Html.fromHtml(text, Html.FROM_HTML_MODE_COMPACT).toString().trim() else text
}

/**
 * Whether the sweep of unlisted episodes may run for this sync (review G3). A feed that suddenly lists no episodes (a fault at
 * the publisher) never sweeps. If more than half of the episodes the last listing sync saw are missing, the sweep waits one
 * sync: the episodes the feed still lists get the new generation, so the next sync compares against the shrunk list and only
 * then removes the rest. A publisher really trimming the archive thus takes effect one sync later.
 *
 * The comparison uses the newest generation an episode carries, not the feed's: an empty sync raises the feed's generation
 * without giving it to any episode, and a partly recovered feed right after it would otherwise sweep at once.
 */
internal fun shrinksPlausibly(known: Collection<BookEntity>, listed: Set<String>): Boolean {
    if (listed.isEmpty()) return false
    val lastGeneration = known.maxOfOrNull { it.seenInGeneration } ?: return true
    val lastListed = known.filter { it.seenInGeneration == lastGeneration }
    val missing = lastListed.count { it.remoteId !in listed }
    return missing * 2 <= lastListed.size
}
