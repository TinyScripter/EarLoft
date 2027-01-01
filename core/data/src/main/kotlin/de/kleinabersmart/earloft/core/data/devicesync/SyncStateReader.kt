package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import de.kleinabersmart.earloft.core.data.spoken.BookKeys
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.database.dao.StatsDao
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.model.FeedTags
import de.kleinabersmart.earloft.core.model.ARD_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.LOCAL_PODCAST_PREFIX
import javax.inject.Inject
import javax.inject.Singleton

/** A state of this device: its [payload] and, if the row has one, the time of its last change (device clock). */
data class LocalItem(val payload: String, val changedAt: Long?)

/**
 * Everything of this device that syncs, by cross-device key (`sync_konzept.md` 3), and the translation between local and
 * cross-device names of subscriptions and servers.
 */
class LocalSyncState(
    val items: Map<SyncId, LocalItem>,
    /** Subscriptions (incl. archived) by [SyncKeys.feedKey] → `feedId`. */
    val feedIds: Map<String, String>,
    /** Audiobookshelf servers by scope ([SyncKeys.absScope]) → `serverId`. */
    val absServerIds: Map<String, String>,
    /** WebDAV shares with audiobooks by scope ([SyncKeys.davScope]) → `serverId`. */
    val shareIds: Map<String, String> = emptyMap(),
) {
    private val scopeByServer: Map<String, String> =
        feedIds.entries.associate { (key, feedId) -> feedId to SyncKeys.feedScope(key) } +
            absServerIds.entries.associate { (scope, serverId) -> serverId to scope } +
            shareIds.entries.associate { (scope, serverId) -> serverId to scope } +
            (ARD_BOOK_SERVER_ID to SyncKeys.ardScope)

    private val serverByScope: Map<String, String> = scopeByServer.entries.associate { (server, scope) -> scope to server }

    /** The scope of a local `serverId` of a book or episode; `null` if it doesn't sync (device, trial, unknown). */
    fun scopeOf(serverId: String): String? = scopeByServer[serverId]

    /** The local `serverId` of a scope; `null` if it doesn't exist here (yet). */
    fun serverIdOf(scope: String): String? = serverByScope[scope]

    fun isKnown(scope: String): Boolean = scope in serverByScope

    /** A local book key (`BookKeys`) as an item key; `null` if its book doesn't sync. */
    fun itemOfBookKey(bookKey: String): String? {
        val (serverId, remoteId) = bookKey.split(BookKeys.SEPARATOR, limit = 2).takeIf { it.size == 2 } ?: return null
        return scopeOf(serverId)?.let { SyncKeys.item(it, remoteId) }
    }

    /** An item key as a local book key; `null` if its scope doesn't exist here. */
    fun bookKeyOfItem(item: String): String? {
        val (scope, remoteId) = SyncKeys.splitItem(item) ?: return null
        return serverIdOf(scope)?.let { BookKeys.encode(it, remoteId) }
    }
}

/**
 * Reads [LocalSyncState] from the database and the queue. The listening time comes from every device this one knows of
 * ([listeningShares]), not only its own: a device that restored another's backup passes that device's numbers on as that device's.
 */
@Singleton
class SyncStateReader @Inject constructor(
    private val podcastDao: PodcastDao,
    private val bookDao: BookDao,
    private val queue: EpisodeQueue,
    private val statsDao: StatsDao,
    private val identity: DeviceIdentity,
    private val moves: FeedMoves = FeedMoves.None,
    /** `null`: the music listening history doesn't sync (tests of other kinds). */
    private val musicPlays: MusicPlaysSync? = null,
) {
    /** Only the names of subscriptions and servers, without the states. */
    suspend fun names(): LocalSyncState = LocalSyncState(emptyMap(), feedIds(syncedFeeds()), absServerIds(), shareIds())

    // Trials are not kept feeds; podcasts from the device's folders exist only here.
    private suspend fun syncedFeeds() = podcastDao.keptFeeds().filterNot { it.feedId.startsWith(LOCAL_PODCAST_PREFIX) }

    private fun feedIds(feeds: List<PodcastFeedEntity>) = feeds.associate { SyncKeys.feedKey(it.url) to it.feedId }

    private suspend fun absServerIds() = bookDao.servers().associate { SyncKeys.absScope(it.baseUrl) to it.serverId }

    /**
     * Two shares at the same address (different accounts) share a scope: the one with the smallest ID takes it, so renaming
     * either doesn't swap them and remove the other's bookmarks on every device.
     */
    private suspend fun shareIds() = bookDao.webDavServers()
        .sortedBy { it.serverId }
        .distinctBy { SyncKeys.davScope(it.baseUrl) }
        .associate { SyncKeys.davScope(it.baseUrl) to it.serverId }

    suspend fun read(): LocalSyncState {
        val feeds = syncedFeeds()
        val feedIds = feedIds(feeds)
        val absServerIds = absServerIds()
        val shareIds = shareIds()
        val names = LocalSyncState(emptyMap(), feedIds, absServerIds, shareIds)
        val absIds = absServerIds.values.toSet()
        val items = HashMap<SyncId, LocalItem>()
        fun put(kind: SyncKind, key: String, payload: String, changedAt: Long?) {
            items[SyncId(kind, key)] = LocalItem(payload, changedAt)
        }

        val previousUrls = moves.previousUrls()
        val movedAt = moves.movedAt()
        for (feed in feeds) {
            val key = SyncKeys.feedKey(feed.url)
            val payload = feed.toPayload().copy(previousUrls = previousUrls[key].orEmpty(), movedAt = movedAt[key])
            put(SyncKind.FEED, key, FeedPayload.serializer().encode(payload), null)
        }

        for (row in bookDao.keyedProgressToBackUp()) {
            val scope = names.scopeOf(row.serverId) ?: continue
            val key = SyncKeys.item(scope, row.remoteId)
            if (row.serverId in absIds) {
                // Audiobookshelf keeps the position itself; only what it doesn't know.
                put(SyncKind.BOOK_EFFECTS, key, EffectsPayload.serializer().encode(row.progress.toEffects()), row.progress.updatedAt)
            } else {
                put(SyncKind.PROGRESS, key, ProgressPayload.serializer().encode(row.progress.toPayload()), row.progress.updatedAt)
            }
        }

        for (star in podcastDao.keyedStarredEpisodes()) {
            val scope = names.scopeOf(star.serverId) ?: continue
            put(SyncKind.STAR, SyncKeys.item(scope, star.remoteId), StarPayload.serializer().encode(StarPayload(star.starredAt)), star.starredAt)
        }

        for (row in bookDao.keyedBookmarksToBackUp()) {
            // Audiobookshelf syncs bookmarks itself; deleted ones only wait to be reported to it.
            if (row.bookmark.deleted || row.serverId in absIds) continue
            val scope = names.scopeOf(row.serverId) ?: continue
            val mark = row.bookmark
            put(
                SyncKind.BOOKMARK,
                SyncKeys.bookmark(scope, row.remoteId, mark.positionMs),
                BookmarkPayload.serializer().encode(BookmarkPayload(mark.title, mark.note, mark.createdAt)),
                mark.updatedAt,
            )
        }

        for (book in bookDao.keyedBooksOf(ARD_BOOK_SERVER_ID)) {
            put(SyncKind.ARD_BOOK, book.remoteId, ArdBookPayload.serializer().encode(ArdBookPayload(book.addedAt)), book.addedAt)
        }

        for (share in listeningShares(statsDao.statsOf(BookKind.EPISODE), statsDao.daysOf(BookKind.EPISODE), identity.deviceId)) {
            put(SyncKind.LISTENING, share.key, ListeningPayload.serializer().encode(share.payload), share.lastListenedAt)
        }
        val bookShares = listeningShares(statsDao.statsOf(BookKind.BOOK), statsDao.daysOf(BookKind.BOOK), identity.deviceId, BookKind.BOOK) {
            SyncKeys.bookStatsScope(it, names)
        }
        for (share in bookShares) {
            put(SyncKind.BOOK_LISTENING, share.key, ListeningPayload.serializer().encode(share.payload), share.lastListenedAt)
        }

        // The plays here, of this device and of the others: the ledger adds them to the records ([MusicPlays.union]).
        for (share in musicPlays?.shares(identity.deviceId).orEmpty()) {
            put(SyncKind.MUSIC_PLAYS, share.key, MusicPlaysPayload.serializer().encode(MusicPlays.payload(share.plays)), share.lastPlayedAt)
        }

        val lists = queue.storedLists()
        fun List<String>.items() = mapNotNull(names::itemOfBookKey).distinct()
        val queuePayload = QueuePayload(
            lists.order.items(),
            lists.hidden.items(),
            lists.recentHidden.items(),
            lists.recentCleared.items(),
            lists.arrived.orEmpty().items(),
        )
        // The time of the user's last change, not of the last change at all: new episodes and progress from elsewhere reach every
        // device by themselves, and a device that only took those in must not overwrite an order arranged on another one (review7
        // O6). Without one it is older than any state of another device; the ledger still records it just after its last record.
        put(SyncKind.QUEUE, SyncKeys.QUEUE, QueuePayload.serializer().encode(queuePayload), lists.arrangedAt.takeIf { it > 0 } ?: SyncLedger.UNKNOWN_AGE)

        return LocalSyncState(items, feedIds, absServerIds, shareIds)
    }
}

internal fun PodcastFeedEntity.toPayload() = FeedPayload(
    url = url,
    archived = archived,
    autoDownload = autoDownload,
    autoDownloadCount = autoDownloadCount,
    newestFirst = newestFirst,
    continuous = continuous,
    notifyNew = notifyNew,
    keepUpdated = keepUpdated,
    speed = speed,
    skipSilence = skipSilence,
    volumeBoostDb = volumeBoostDb,
    skipIntroS = skipIntroS,
    skipOutroS = skipOutroS,
    episodeFilter = episodeFilter.name,
    listOldestFirst = listOldestFirst,
    queueMode = queueMode.name,
    keepEpisodes = keepEpisodes,
    customTitle = customTitle,
    tags = FeedTags.decode(tags),
    newFrom = newFrom.takeIf { it >= 0 },
)

internal fun BookProgressEntity.toPayload() = ProgressPayload(
    positionMs = positionMs,
    durationMs = durationMs,
    finished = finished,
    finishedAt = finishedAt,
    hidden = hidden,
    speed = speed,
    skipSilence = skipSilence,
    volumeBoostDb = volumeBoostDb,
)

internal fun BookProgressEntity.toEffects() = EffectsPayload(speed, skipSilence, volumeBoostDb)
