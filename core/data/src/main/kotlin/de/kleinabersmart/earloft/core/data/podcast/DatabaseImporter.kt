package de.kleinabersmart.earloft.core.data.podcast

import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.database.dao.StatsDao
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningStatEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.model.FeedTags
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.network.podcast.OpmlFeed
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ardSoundsShowId
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.parseArdSoundsInput
import de.kleinabersmart.earloft.core.network.podcast.normalizeFeedUrl
import de.kleinabersmart.earloft.core.network.podcast.splitCredentials
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a backup import did: newly created podcasts (including archived ones), adopted progress, progress that was newer in the app
 * ([progressKept]) or whose episode is not (or no longer) in the feed ([progressMissing]), the number of statistics entries and of
 * newly saved episodes.
 */
data class DatabaseImportResult(
    val feedsAdded: Int,
    val progressApplied: Int,
    val progressKept: Int,
    val progressMissing: Int,
    val statsImported: Int,
    val starred: Int = 0,
)

/**
 * Imports subscriptions, listening progress and listened time from a database file.
 *
 * - Subscriptions that don't exist yet are created and synced; archived ones as archived subscriptions (an existing subscription in the app stays
 *   as it is). If a show from ARD Sounds is in it as `ardsounds:`, it is a subscription: that's how the export writes it without an
 *   RSS bridge (and older exports always) as archived, because other apps can't subscribe to it.
 * - Progress is matched by feed URL and guid and only adopted if it is newer than the one in the app.
 * - Saved episodes (`Favorites`) are matched the same way and saved; a star in the app stays, none is removed.
 * - The listened time for **all** episodes (including archived subscriptions and episodes no longer in the feed) goes into the
 *   statistics ([ListeningStatEntity]); a repeated import replaces its own rows.
 */
@Singleton
class DatabaseImporter @Inject constructor(
    private val repository: PodcastRepository,
    private val podcastDao: PodcastDao,
    private val bookDao: BookDao,
    private val statsDao: StatsDao,
) {
    /**
     * Never starts downloads (review G26): the subscriptions are synced before their progress is applied, so the automation
     * would load played episodes. With "auto-download new subscriptions" on, it starts with the next regular sync.
     */
    suspend fun import(backup: ImportData): DatabaseImportResult = repository.withoutAutomation { importPaused(backup) }

    private suspend fun importPaused(backup: ImportData): DatabaseImportResult {
        // Active and archived subscriptions of the app stay as they are (review J30); trial subscriptions become subscriptions.
        val subscribedBefore = podcastDao.keptFeeds().mapTo(HashSet()) { it.feedId }
        // If an address is in the file as both active and archived, it counts as active.
        val wanted = backup.feeds
            .mapNotNull { f -> key(f.url)?.let { url -> WantedFeed(url, f.title.ifBlank { url }, f.active || ardSoundsShowId(f.url) != null, f) } }
            .groupBy { it.url }
            .map { (_, same) -> same.firstOrNull { it.active } ?: same.first() }
        // The address from the file: the import extracts credentials in it and stores them (review D6).
        repository.importOpml(wanted.map { OpmlFeed(it.title, it.source.url) }, replace = false, reactivateArchived = false)
        // As when subscribing, an `http://` address in the file also finds the subscription stored under `https://` (review J2).
        // Several entries for one subscription (`http://` and `https://`): "active wins" applies to the subscription, not to
        // each entry, otherwise an archived one archived what another lists as active (review3 Q12).
        val added = wanted
            .mapNotNull { wish -> repository.storedFeed(wish.url)?.takeIf { it.feedId !in subscribedBefore }?.let { it to wish } }
            .groupBy { (feed, _) -> feed.feedId }
            .map { (_, same) -> same.firstOrNull { (_, wish) -> wish.active } ?: same.first() }
            .map { (feed, wish) ->
                if (!wish.active) podcastDao.setArchived(feed.feedId, true)
                // Speed and effects only for new subscriptions; an existing subscription keeps its settings.
                val source = wish.source
                podcastDao.setEffects(feed.feedId, source.speed, source.skipSilence, source.volumeBoostDb)
                podcastDao.setSkipIntroOutro(feed.feedId, source.skipIntroS, source.skipOutroS)
                // Paused in the file: synced once below (otherwise it stayed empty), then only on its own page. Only for one
                // active in the file: an archived one is never kept up to date there, also an ARD Sounds show that comes back active.
                if (source.active && !source.keepUpdated) podcastDao.setKeepUpdated(feed.feedId, false)
                if (source.tags.isNotEmpty()) podcastDao.setTags(feed.feedId, FeedTags.encode(source.tags))
                feed to source.customTitle
            }
        // Without episodes there is nothing progress could be matched to. The own title only afterwards: it keeps the feed's
        // title the sync brings beside it.
        added.forEach { (feed, customTitle) ->
            repository.refresh(feed.feedId)
            if (customTitle != null) podcastDao.setCustomTitle(feed.feedId, customTitle, asGiven = true)
        }

        val subscriptions = HashMap<String, PodcastFeedEntity?>()
        suspend fun feedOf(url: String): PodcastFeedEntity? =
            if (url in subscriptions) subscriptions[url] else repository.storedFeed(url)?.takeIf { it.subscribed }.also { subscriptions[url] = it }
        val titles = backup.feeds.associate { (key(it.url) ?: it.url) to it.title }
        val booksByFeed = HashMap<String, Map<String, BookEntity>>()
        var applied = 0
        var kept = 0
        var missing = 0
        val stars = mutableListOf<Long>()
        val stats = mutableListOf<ListeningStatEntity>()
        val started = mutableListOf<Long>()

        for (episode in backup.episodes) {
            val feedUrl = key(episode.feedUrl) ?: episode.feedUrl
            val feed = feedOf(feedUrl)
            val book = feed?.let { f -> booksByFeed.getOrPut(f.feedId) { bookDao.booksOf(f.feedId).associateBy { it.remoteId } }[episode.guid] }
            if (episode.starred && book != null) stars += book.bookId
            if (episode.played || episode.positionMs > 0) {
                if (book == null) {
                    missing++
                } else if (applyProgress(book, episode)) {
                    applied++
                    if (!episode.played) started += book.bookId
                } else {
                    kept++
                }
            }
            if (episode.listenedMs > 0) {
                stats += ListeningStatEntity(
                    source = ListeningStatEntity.SOURCE_IMPORTED,
                    kind = BookKind.EPISODE,
                    groupKey = feedUrl,
                    groupTitle = titles[feedUrl].orEmpty().ifBlank { feedUrl },
                    itemKey = episode.guid,
                    itemTitle = episode.title,
                    listenedMs = episode.listenedMs,
                    lastListenedAt = episode.lastPlayedAt,
                )
            }
        }
        statsDao.upsertAll(stats)
        // Heard in the other app before: what came after that is new, as it was there, not only the newest episode.
        added.forEach { (feed, _) -> podcastDao.countAllAfterHeard(feed.feedId) }
        // Started in the other app: into the queue as if heard elsewhere (concept 12.5).
        repository.listenedElsewhere(started)
        val starred = repository.setStarred(stars, starred = true)
        return DatabaseImportResult(added.size, applied, kept, missing, stats.size, starred)
    }

    /** `false` if the app has a newer state and it stays. */
    private suspend fun applyProgress(book: BookEntity, episode: ImportEpisode): Boolean {
        val existing = bookDao.progress(book.bookId)
        if (existing != null && existing.updatedAt > episode.lastPlayedAt) return false
        val duration = book.durationMs.takeIf { it > 0 } ?: episode.durationMs
        val position = when {
            episode.played -> duration
            duration > 0 -> episode.positionMs.coerceIn(0, duration)
            else -> episode.positionMs
        }
        bookDao.upsertProgress(
            BookProgressEntity(
                bookId = book.bookId,
                positionMs = position,
                durationMs = duration,
                finished = episode.played,
                speed = existing?.speed,
                updatedAt = episode.lastPlayedAt,
                skipSilence = existing?.skipSilence,
                volumeBoostDb = existing?.volumeBoostDb,
            ),
        )
        return true
    }

    private data class WantedFeed(val url: String, val title: String, val active: Boolean, val source: ImportFeed)

    /**
     * Subscription URL as in the app: shows from ARD Sounds (also via the RSS bridge) as `ardsounds:<id>`, otherwise the feed
     * without credentials.
     */
    private fun key(url: String): String? = parseArdSoundsInput(url) ?: normalizeFeedUrl(url)?.splitCredentials()?.first?.toString()
}
