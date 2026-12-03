package de.kleinabersmart.earloft.core.data.podcast

import android.util.Log
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.database.entity.PodrollEntity
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.podcast.FeedFetch
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedException
import de.kleinabersmart.earloft.core.network.podcast.directory.DirectoryPodcast
import de.kleinabersmart.earloft.core.network.podcast.directory.PodcastDirectory
import de.kleinabersmart.earloft.core.network.podcast.directory.PodcastDirectoryApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Recommendations of the podcaster (`podcast:podroll`, concept 12.10) on the info page of a subscription or trial subscription.
 * The sync only stores what the feed names; [resolve] looks the entries up when the page is looked at, never during a sync:
 * through Podcast Index by their `podcast:guid` if that directory is turned on, otherwise by loading the feed at their
 * address (as a preview would). Entries with neither stay hidden. What was found is kept until the list in the feed changes.
 */
@Singleton
class PodcastPodroll internal constructor(
    private val dao: PodcastDao,
    private val feeds: PodcastFeedApi,
    /** Whether Podcast Index is turned on (and available in this build). */
    private val indexEnabled: suspend () -> Boolean,
    /** The podcast with a `podcast:guid` from Podcast Index; `null` if unknown, [IOException] if not reachable. */
    private val byGuid: suspend (String) -> DirectoryPodcast?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Inject constructor(dao: PodcastDao, feeds: PodcastFeedApi, directory: PodcastDirectoryApi, directorySearch: PodcastDirectorySearch) :
        this(
            dao,
            feeds,
            indexEnabled = { PodcastDirectory.PODCAST_INDEX in directorySearch.enabled.first() },
            byGuid = { directory.podcastByGuid(it) },
        )

    /** One resolution per podcast at a time: the page opened twice must not look everything up twice. */
    private val locks = ConcurrentHashMap<String, Mutex>()

    /**
     * The resolved recommendations of [feedId] in feed order, as directory hits (address, title, author, image and the
     * `podcast:guid` to mark them as subscribed); empty while nothing is resolved.
     */
    fun recommendations(feedId: String): Flow<List<DirectoryPodcast>> = dao.observePodroll(feedId)
        .map { rows ->
            rows.mapNotNull { row ->
                val url = row.url ?: return@mapNotNull null
                DirectoryPodcast(
                    title = row.title?.takeIf { it.isNotBlank() } ?: url.toHttpUrlOrNull()?.host ?: url,
                    author = row.author.orEmpty(),
                    feedUrl = url,
                    imageUrl = row.imageUrl,
                    directories = emptySet(),
                    // The feed's own id first: the podroll may name none, or an outdated one (review6 9.19 R10).
                    podcastGuid = row.urlGuid ?: row.feedGuid,
                )
            }
        }
        .distinctUntilChanged()

    /**
     * Looks up the entries of [feedId] not resolved yet, at most [PARALLEL] at once. An entry that couldn't be looked up now
     * (offline, or only a `podcast:guid` with Podcast Index off) is tried again the next time; one the index or the feed's host
     * doesn't know is remembered as such and tried again after [RETRY_NOT_FOUND_MS]: a 403 from a bot check or a sign-in page of a
     * hotel network looks the same as a feed that is gone, and hid the recommendation for good (review6 9.19 recheck).
     */
    suspend fun resolve(feedId: String) = locks.getOrPut(feedId) { Mutex() }.withLock {
        val now = now()
        val open = dao.podroll(feedId).filter { it.resolvedAt == 0L || (it.url == null && now - it.resolvedAt >= RETRY_NOT_FOUND_MS) }
        if (open.isEmpty()) return@withLock
        val byIndex = indexEnabled()
        val limit = Semaphore(PARALLEL)
        coroutineScope {
            open.forEach { row ->
                launch {
                    val found = limit.withPermit { lookUp(row, byIndex) } ?: return@launch
                    dao.setPodrollResolved(
                        feedId, row.position, row.feedGuid, row.feedUrl,
                        found.hit?.title, found.hit?.author, found.hit?.imageUrl, found.hit?.feedUrl, found.hit?.podcastGuid,
                        now,
                    )
                }
            }
        }
    }

    /** Outcome of a lookup; [hit] `null`: there is nothing to find. */
    private class Found(val hit: DirectoryPodcast?)

    /** `null`: not decidable now, try again later. */
    private suspend fun lookUp(row: PodrollEntity, byIndex: Boolean): Found? {
        val guid = row.feedGuid
        if (byIndex && guid != null) {
            try {
                byGuid(guid)?.let { return Found(it) }
                if (row.feedUrl == null) return Found(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "Recommendation not found in Podcast Index", e)
                if (row.feedUrl == null) return null
            }
        }
        val url = row.feedUrl?.toHttpUrlOrNull() ?: return null
        return try {
            when (val fetched = feeds.fetch(url)) {
                is FeedFetch.Fetched -> Found(
                    DirectoryPodcast(
                        title = fetched.feed.title.ifBlank { url.host },
                        author = fetched.feed.author,
                        feedUrl = fetched.movedTo ?: url.toString(),
                        imageUrl = fetched.feed.imageUrl ?: fetched.feed.episodes.firstNotNullOfOrNull { it.imageUrl },
                        directories = emptySet(),
                        podcastGuid = fetched.feed.podcastGuid ?: row.feedGuid,
                    ),
                )
                is FeedFetch.NotModified -> null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpStatusException) {
            // "Gone" and "not for everyone" (a private feed) are final; anything else may work next time.
            if (e.status in FINAL_STATUS) Found(null) else null
        } catch (e: PodcastFeedException) {
            // Not a feed (e.g. a web page) or one that can't be read: the next try would load the same again, on every visit
            // of the info page (review6 9.19 R8).
            Log.w(TAG, "Recommended address is no feed: ${url.host}", e)
            Found(null)
        } catch (e: IOException) {
            // Host names only: private feeds carry their access key in the path or query.
            Log.w(TAG, "Recommended feed not loaded: ${url.host}", e)
            null
        }
    }

    private companion object {
        const val TAG = "PodcastPodroll"
        const val PARALLEL = 4

        /** How long an entry that wasn't found stays hidden before it is looked up again. */
        const val RETRY_NOT_FOUND_MS = 7 * 24 * 60 * 60 * 1000L

        /** Answers after which a recommended feed is not loaded again. */
        val FINAL_STATUS = setOf(401, 403, 404, 410)
    }
}
