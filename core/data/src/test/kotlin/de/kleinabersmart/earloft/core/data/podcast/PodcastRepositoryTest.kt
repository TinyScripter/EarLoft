package de.kleinabersmart.earloft.core.data.podcast

import de.kleinabersmart.earloft.core.datasource.local.AudioFileChapters
import de.kleinabersmart.earloft.core.datasource.local.LocalBookChapter
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookChapterEntity
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookmarkEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningStatEntity
import de.kleinabersmart.earloft.core.model.EpisodeFilter
import de.kleinabersmart.earloft.core.model.filterEpisodes
import de.kleinabersmart.earloft.core.database.model.BookPeopleRow
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.ChapterSource
import de.kleinabersmart.earloft.core.model.DownloadFailure
import de.kleinabersmart.earloft.core.model.FEED_PROBLEM_AFTER
import de.kleinabersmart.earloft.core.model.FeedError
import de.kleinabersmart.earloft.core.model.FeedQueueMode
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.network.podcast.Opml
import de.kleinabersmart.earloft.core.network.podcast.OpmlFeed
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ArdSoundsApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import android.database.SQLException
import de.kleinabersmart.earloft.core.data.RaceSeam
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@RunWith(RobolectricTestRunner::class)
class PodcastRepositoryTest {

    private lateinit var seam: RaceSeam
    private lateinit var db: EarLoftDatabase
    private lateinit var repository: PodcastRepository
    private val settings = PodcastSettings(ApplicationProvider.getApplicationContext())

    /** What the "server" is currently serving; `null` = unreachable. */
    private var served: String? = feed("A" to "Thu, 30 Oct 2025 06:00:00 GMT", "B" to "Wed, 29 Oct 2025 06:00:00 GMT", "C" to "Tue, 28 Oct 2025 06:00:00 GMT")

    private val now = Instant.parse("2025-10-31T00:00:00Z").toEpochMilli()

    /** What the ARD Sounds GraphQL interface is currently serving; `null` = unreachable. */
    private var ardServed: String? = show("Fall 2", "Fall 1")

    /** HTTP status of the feed. */
    private var servedCode = 200

    /** `false`: the host doesn't speak HTTPS. */
    private var httpsAvailable = true

    /** All fetched addresses in order (feeds are fetched in parallel, so synchronized). */
    private val requested: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    /** Runs while the feed is being fetched (changes made during a sync). */
    private var duringFetch: () -> Unit = {}

    /** Feed addresses that serve their own body instead of [served]. */
    private val servedOverrides: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()

    @Before
    fun setUp() {
        seam = RaceSeam.inMemory(ApplicationProvider.getApplicationContext())
        db = seam.db
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requested += chain.request().url.toString()
                duringFetch()
                if (chain.request().url.isHttps && !httpsAvailable) throw IOException("no TLS")
                val ard = chain.request().url.host == "api.ardaudiothek.de"
                val address = chain.request().url.toString()
                val body = servedOverrides[address] ?: (if (ard) ardServed else served) ?: throw IOException("offline")
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (ard) 200 else servedCode).message("OK")
                    .body(body.toResponseBody("application/rss+xml".toMediaType()))
                    .build()
            }
            .build()
        repository = PodcastRepository(db, db.podcastDao(), db.bookDao(), PodcastFeedApi(client), ArdSoundsApi(client), settings, AudioFileChapters(ApplicationProvider.getApplicationContext()), ChapterImages(ApplicationProvider.getApplicationContext(), db.bookDao(), PodcastFeedApi(OkHttpClient())), { error("no source switch in tests") }, testFeedCredentials(db), EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao()))
        // The queue's DataStore outlives the test: start empty, with the row of earlier versions already taken over.
        kotlinx.coroutines.runBlocking {
            ApplicationProvider.getApplicationContext<android.content.Context>().episodeQueueDataStore.edit { it.clear() }
            EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao()).materializeOnce { _, _ -> emptyList() }
        }
    }

    @After
    fun tearDown() {
        // The DataStore outlives the test.
        kotlinx.coroutines.runBlocking { settings.setAutoDownloadNew(false) }
        db.close()
    }

    private suspend fun subscribe(): String = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Added).feedId

    private suspend fun idOf(feedId: String, title: String) = db.bookDao().booksOf(feedId).single { it.title == title }.bookId

    private suspend fun listen(bookId: Long, positionMs: Long, updatedAt: Long, finished: Boolean = false) =
        db.bookDao().upsertProgress(BookProgressEntity(bookId, positionMs, 600_000, finished, 1f, updatedAt))

    @Test
    fun `subscribing stores the feed and its episodes with one track each`() = runTest {
        val feedId = subscribe()

        val feed = db.podcastDao().feed(feedId)!!
        assertEquals("Test-Podcast", feed.title)
        val episodes = repository.episodes(feedId).first().map { it.book }
        assertEquals(listOf("A", "B", "C"), episodes.map { it.title })
        assertTrue(episodes.all { it.kind == BookKind.EPISODE && it.author == "Test-Podcast" })
        val track = db.bookDao().tracks(episodes.first().id).single()
        assertEquals("https://example.com/A.mp3", track.remoteFileId)
        assertEquals(600_000, track.durationMs)
        assertTrue(db.bookDao().book(episodes.first().id)!!.detailsLoaded)
    }

    @Test
    fun `an own title is shown by the subscription and its episodes, outlasts syncs and gives way to the feed's again`() = runTest {
        val feedId = subscribe()
        suspend fun shown() = repository.feed(feedId).first()!!
        suspend fun authors() = repository.episodes(feedId).first().map { it.book.author }.toSet()

        assertTrue(repository.setCustomTitle(feedId, "  Morning news "))
        assertEquals("Morning news", shown().title)
        assertEquals("Morning news", shown().customTitle)
        assertEquals("Test-Podcast", shown().ownTitle)
        assertEquals(setOf("Morning news"), authors())

        // The feed renames itself: the own title stays, the feed's is kept beside it; new episodes name the own title too.
        served = feed("D" to "Fri, 31 Oct 2025 06:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT")
            .replace("<title>Test-Podcast</title>", "<title>Test-Podcast (new)</title>")
        repository.refresh(feedId)
        assertEquals("Morning news", shown().title)
        assertEquals("Test-Podcast (new)", shown().ownTitle)
        assertEquals(setOf("Morning news"), authors())

        repository.setCustomTitle(feedId, null)
        assertEquals("Test-Podcast (new)", shown().title)
        assertNull(shown().customTitle)
        assertEquals(setOf("Test-Podcast (new)"), authors())

        // The feed's own title or a blank one is no own title.
        repository.setCustomTitle(feedId, "Test-Podcast (new)")
        repository.setCustomTitle(feedId, "   ")
        assertNull(shown().customTitle)
        assertFalse(repository.setCustomTitle("gone", "Title"))
    }

    @Test
    fun `tags are kept tidy, outlast syncs and a rename or removal reaches every subscription`() = runTest {
        val feedId = subscribe()
        suspend fun tags() = repository.feed(feedId).first()!!.tags

        repository.setTags(feedId, listOf(" news ", "Kids", "News", ""))
        assertEquals(listOf("Kids", "news"), tags())
        repository.refresh(feedId)
        assertEquals(listOf("Kids", "news"), tags())

        repository.renameTag("NEWS", "World")
        assertEquals(listOf("Kids", "World"), tags())
        repository.renameTag("Kids", null)
        assertEquals(listOf("World"), tags())
    }

    @Test
    fun `podcasting 2 0 details are stored, persons follow the feed and trailers hide behind real episodes`() = runTest {
        fun podcasting20(guest: String) = """
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:podcast="https://podcastindex.org/namespace/1.0">
              <channel>
                <title>P20</title>
                <podcast:guid>abc</podcast:guid>
                <podcast:funding url="https://example.com/support">Donate</podcast:funding>
                <itunes:explicit>true</itunes:explicit>
                <item>
                  <title>One</title><guid>1</guid><pubDate>Thu, 30 Oct 2025 06:00:00 GMT</pubDate>
                  <enclosure url="https://example.com/1.mp3"/>
                  <itunes:season>2</itunes:season><itunes:episode>7</itunes:episode>
                  <podcast:person role="guest">$guest</podcast:person>
                  <podcast:transcript url="https://example.com/1.vtt" type="text/vtt"/>
                </item>
                <item>
                  <title>Trailer</title><guid>t</guid><pubDate>Wed, 29 Oct 2025 06:00:00 GMT</pubDate>
                  <enclosure url="https://example.com/t.mp3"/>
                  <itunes:episodeType>trailer</itunes:episodeType>
                </item>
              </channel>
            </rss>
        """.trimIndent()
        served = podcasting20("Bob")
        val feedId = subscribe()

        val feed = db.podcastDao().feed(feedId)!!
        assertEquals("abc", feed.podcastGuid)
        assertEquals("https://example.com/support", repository.feed(feedId).first()!!.fundingUrl)
        assertEquals("Donate", repository.feed(feedId).first()!!.fundingLabel)
        assertTrue(repository.feed(feedId).first()!!.explicit)
        val episodes = repository.episodes(feedId).first().map { it.book }
        assertEquals(listOf("One"), episodes.map { it.title })
        val first = episodes.single()
        assertEquals(2, first.season)
        assertEquals(7, first.episodeNumber)
        assertEquals("https://example.com/1.vtt", first.transcriptUrl)
        assertTrue(first.explicit)
        assertEquals(listOf("Bob"), db.bookDao().personsOf(feedId).map { it.name })

        served = podcasting20("Carla")
        repository.refresh(feedId)
        assertEquals(listOf("Carla"), db.bookDao().personsOf(feedId).map { it.name })
    }

    private fun guidFeed(title: String, guid: String?) = """
        <rss version="2.0" xmlns:podcast="https://podcastindex.org/namespace/1.0">
          <channel>
            <title>$title</title>
            ${guid?.let { "<podcast:guid>$it</podcast:guid>" }.orEmpty()}
            <item>
              <title>One</title><guid>1</guid><pubDate>Thu, 30 Oct 2025 06:00:00 GMT</pubDate>
              <enclosure url="https://example.com/1.mp3"/>
            </item>
          </channel>
        </rss>
    """.trimIndent()

    @Test
    fun `a feed naming the podcast guid of a subscription under another address asks instead of adding a second one`() = runTest {
        servedOverrides["https://www.free.example.com/feed.xml"] = guidFeed("Free", "ABC-1")
        servedOverrides["https://paid.example.com/feed.xml"] = guidFeed("Paid", "abc-1")
        val free = (repository.subscribe("https://www.free.example.com/feed.xml", askSamePodcast = true) as SubscribeResult.Added).feedId

        val asked = repository.subscribe("https://paid.example.com/feed.xml", askSamePodcast = true)

        assertEquals(SubscribeResult.SamePodcast(free, "Free", "free.example.com", subscribed = true, archived = false), asked)
        assertEquals(asked, repository.openPreview("https://paid.example.com/feed.xml", askSamePodcast = true))
        assertNull(db.podcastDao().feedByUrl("https://paid.example.com/feed.xml"))
        // Directory hits from Podcast Index are marked by the ID as well.
        assertEquals(mapOf("free.example.com/feed.xml" to free, "guid:abc-1" to free), repository.subscribedByKey.first())

        // "Add anyway" and syncing between devices don't ask: paid feeds partly carry the ID of the free one.
        assertTrue(repository.subscribe("https://paid.example.com/feed.xml") is SubscribeResult.Added)
        assertEquals(2, db.podcastDao().feeds().size)
    }

    @Test
    fun `the same podcast is a subscription before an archived before a trial one, a feed without guid never asks`() = runTest {
        servedOverrides["https://a.example.com/feed.xml"] = guidFeed("Trial", "g")
        servedOverrides["https://b.example.com/feed.xml"] = guidFeed("Archived", "g")
        servedOverrides["https://c.example.com/feed.xml"] = guidFeed("Subscribed", "g")
        servedOverrides["https://d.example.com/feed.xml"] = guidFeed("New", "g")
        servedOverrides["https://e.example.com/feed.xml"] = guidFeed("Without ID", null)
        val trial = (repository.openPreview("https://a.example.com/feed.xml") as SubscribeResult.Added).feedId

        val toTrial = repository.subscribe("https://d.example.com/feed.xml", askSamePodcast = true) as SubscribeResult.SamePodcast
        assertEquals(trial, toTrial.feedId)
        assertFalse(toTrial.subscribed)

        val archived = (repository.subscribe("https://b.example.com/feed.xml") as SubscribeResult.Added).feedId
        repository.archive(archived)
        val toArchived = repository.openPreview("https://d.example.com/feed.xml", askSamePodcast = true) as SubscribeResult.SamePodcast
        assertEquals(archived to true, toArchived.feedId to toArchived.archived)

        val subscribed = (repository.subscribe("https://c.example.com/feed.xml") as SubscribeResult.Added).feedId
        assertEquals(subscribed, (repository.subscribe("https://d.example.com/feed.xml", askSamePodcast = true) as SubscribeResult.SamePodcast).feedId)

        // The address itself stays the way to an existing subscription; without an ID nothing is compared.
        assertEquals(SubscribeResult.AlreadySubscribed(subscribed), repository.subscribe("https://c.example.com/feed.xml", askSamePodcast = true))
        assertTrue(repository.subscribe("https://e.example.com/feed.xml", askSamePodcast = true) is SubscribeResult.Added)
    }

    @Test
    fun `the podroll comes with the sync, keeps what was found while unchanged and goes with the subscription`() = runTest {
        fun withPodroll(vararg urls: String) = """
            <rss version="2.0" xmlns:podcast="https://podcastindex.org/namespace/1.0">
              <channel>
                <title>P</title>
                <podcast:podroll>${urls.joinToString("") { "<podcast:remoteItem feedUrl=\"$it\"/>" }}</podcast:podroll>
                <item><title>One</title><guid>1</guid><enclosure url="https://example.com/1.mp3"/></item>
              </channel>
            </rss>
        """.trimIndent()
        val dao = db.podcastDao()
        served = withPodroll("https://a.example/feed", "https://b.example/feed")
        val feedId = subscribe()
        assertEquals(listOf("https://a.example/feed", "https://b.example/feed"), dao.podroll(feedId).map { it.feedUrl })
        // Nothing is looked up during the sync.
        assertEquals(listOf("https://example.com/feed.xml"), requested)

        dao.setPodrollResolved(feedId, 0, null, "https://a.example/feed", "A", null, null, "https://a.example/feed", null, 5)
        repository.refresh(feedId)
        assertEquals(listOf(5L, 0L), dao.podroll(feedId).map { it.resolvedAt })

        served = withPodroll("https://b.example/feed")
        repository.refresh(feedId)
        assertEquals(listOf("https://b.example/feed" to 0L), dao.podroll(feedId).map { it.feedUrl to it.resolvedAt })

        repository.unsubscribe(feedId)
        assertTrue(dao.podroll(feedId).isEmpty())
    }

    @Test
    fun `settings changed during a sync are not overwritten by it`() = runTest {
        val feedId = subscribe()
        duringFetch = {
            kotlinx.coroutines.runBlocking {
                db.podcastDao().setAutoDownload(feedId, true)
                db.podcastDao().setArchived(feedId, true)
            }
        }

        repository.refresh(feedId)
        val changed = db.podcastDao().feed(feedId)!!
        assertTrue(changed.autoDownload && changed.archived)

        // A 304 doesn't write the old row back either.
        duringFetch = { kotlinx.coroutines.runBlocking { db.podcastDao().setAutoDownload(feedId, false) } }
        servedCode = 304
        repository.refresh(feedId)
        assertEquals(false, db.podcastDao().feed(feedId)!!.autoDownload)
    }

    @Test
    fun `a subscription ended during a sync does not come back`() = runTest {
        val feedId = subscribe()
        duringFetch = { kotlinx.coroutines.runBlocking { repository.unsubscribe(feedId) } }

        repository.refresh(feedId)

        assertEquals(null, db.podcastDao().feed(feedId))
        assertTrue(db.bookDao().booksOf(feedId).isEmpty())
    }

    @Test
    fun `failed refreshes are counted with their reason until one succeeds`() = runTest {
        val feedId = subscribe()
        servedCode = 404

        repeat(3) { assertEquals(null, repository.refresh(feedId)) }

        val failing = repository.feed(feedId).first()!!
        assertEquals(3 to FeedError.GONE, failing.failedRefreshes to failing.refreshError)
        assertTrue(failing.hasProblem && failing.failingSince > 0)
        servedCode = 200
        assertNotNull(repository.refresh(feedId))
        val fine = db.podcastDao().feed(feedId)!!
        assertEquals(Triple(0, null, 0L), Triple(fine.failedRefreshes, fine.lastError, fine.failingSince))
    }

    @Test
    fun `when no feed is reachable it is the network, a dead feed still counts`() = runTest {
        val feedId = subscribe()
        served = null
        repository.refreshAll()
        assertEquals(0, db.podcastDao().feed(feedId)!!.failedRefreshes)

        served = feed("A" to "Thu, 30 Oct 2025 06:00:00 GMT")
        servedCode = 410
        val summary = repository.refreshAll()
        assertTrue(summary.allFailed)
        assertEquals(1 to FeedError.GONE, db.podcastDao().feed(feedId)!!.let { it.failedRefreshes to it.lastError })
        servedCode = 200
        served = "<html><body>Parkplatz</body></html>"
        repository.refresh(feedId)
        assertEquals(2 to FeedError.NOT_A_FEED, db.podcastDao().feed(feedId)!!.let { it.failedRefreshes to it.lastError })
    }

    @Test
    fun `an http address is subscribed over https when the host offers it`() = runTest {
        val feedId = (repository.subscribe("http://example.com/feed.xml") as SubscribeResult.Added).feedId

        assertEquals("https://example.com/feed.xml", db.podcastDao().feed(feedId)!!.url)
        assertEquals(listOf("https://example.com/feed.xml"), requested)
    }

    @Test
    fun `without https the feed is subscribed unencrypted`() = runTest {
        httpsAvailable = false

        val feedId = (repository.subscribe("http://example.com/feed.xml") as SubscribeResult.Added).feedId

        assertEquals("http://example.com/feed.xml", db.podcastDao().feed(feedId)!!.url)
        assertEquals(listOf("https://example.com/feed.xml", "http://example.com/feed.xml"), requested)
    }

    @Test
    fun `an http address finds the same feed already subscribed over https`() = runTest {
        val feedId = subscribe()
        requested.clear()

        assertEquals(SubscribeResult.AlreadySubscribed(feedId), repository.subscribe("http://example.com/feed.xml"))
        assertEquals(emptyList<String>(), requested)
    }

    @Test
    fun `an unreachable host stays unreachable after both attempts`() = runTest {
        served = null

        assertEquals(SubscribeResult.Unreachable, repository.subscribe("http://example.com/feed.xml"))
        assertEquals(2, requested.size)
    }

    @Test
    fun `a subscription created elsewhere while the feed loads is kept instead of replaced`() = runTest {
        var parallel = true
        duringFetch = {
            if (parallel) {
                parallel = false
                kotlinx.coroutines.runBlocking { repository.importOpml(listOf(OpmlFeed("Imported", "https://example.com/feed.xml")), replace = false) }
            }
        }

        val result = repository.subscribe("https://example.com/feed.xml")

        val feed = db.podcastDao().feeds().single()
        assertEquals("Imported", feed.title)
        assertEquals(SubscribeResult.AlreadySubscribed(feed.feedId), result)
    }

    @Test
    fun `opml import skips known and repeated feeds and replacing keeps matches and device podcasts`() = runTest {
        val kept = subscribe()
        val dropped = (repository.subscribe("https://example.com/other.xml") as SubscribeResult.Added).feedId
        db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "local:x", url = "local:x", title = "Device"))
        val file = listOf(
            OpmlFeed("Old", "https://example.com/feed.xml"),
            OpmlFeed("New", "https://example.com/new.xml"),
            OpmlFeed("New again", "https://example.com/new.xml"),
        )

        val added = repository.importOpml(file, replace = false)
        assertEquals(OpmlImportResult(added = 1, skipped = 2, removed = 0), added)
        assertEquals(4, db.podcastDao().feeds().size)

        val replaced = repository.importOpml(file, replace = true)
        assertEquals(OpmlImportResult(added = 0, skipped = 3, removed = 1), replaced)
        val ids = db.podcastDao().feeds().map { it.feedId }
        assertTrue(kept in ids && "local:x" in ids && dropped !in ids)
        assertEquals(3, ids.size)
        // The existing subscription kept its episodes.
        assertEquals(3, db.bookDao().booksOf(kept).size)
    }

    @Test
    fun `opml import finds a subscription stored under https by its http address`() = runTest {
        val stored = subscribe()
        val other = (repository.subscribe("https://example.com/other.xml") as SubscribeResult.Added).feedId
        val file = listOf(OpmlFeed("Old", "http://example.com/feed.xml"), OpmlFeed("Same", "https://example.com/feed.xml"))

        assertEquals(1, repository.opmlReplaceRemovals(file))
        assertEquals(OpmlImportResult(added = 0, skipped = 2, removed = 0), repository.importOpml(file, replace = false))
        assertEquals(2, db.podcastDao().feeds().size)

        val replaced = repository.importOpml(file, replace = true)
        assertEquals(OpmlImportResult(added = 0, skipped = 2, removed = 1), replaced)
        val ids = db.podcastDao().feeds().map { it.feedId }
        assertEquals(listOf(stored), ids)
        assertTrue(other !in ids)
        // Kept with its episodes rather than deleted and created again under the old address.
        assertEquals(3, db.bookDao().booksOf(stored).size)
        assertEquals(0, repository.opmlReplaceRemovals(file))
        assertEquals(0, repository.opmlReplaceRemovals(emptyList()))
    }

    @Test
    fun `with both the http and the https subscription stored, the file's exact address is the one kept`() = runTest {
        // Left over from an import before review2 J2: the same feed twice, the http one holding the imported progress.
        db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "plain", url = "http://example.com/feed.xml", title = "Plain"))
        db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "secure", url = "https://example.com/feed.xml", title = "Secure"))
        val file = listOf(OpmlFeed("Plain", "http://example.com/feed.xml"))

        // review3 Q8: the https one was matched first, and "Replace" deleted the one the file names.
        assertEquals(1, repository.opmlReplaceRemovals(file))
        assertEquals(OpmlImportResult(added = 0, skipped = 1, removed = 1), repository.importOpml(file, replace = true))
        assertEquals(listOf("plain"), db.podcastDao().feeds().map { it.feedId })
        assertEquals("plain", repository.storedFeed("http://example.com/feed.xml")!!.feedId)
    }

    @Test
    fun `a new address in the file under http and https becomes one subscription under https`() = runTest {
        val file = listOf(OpmlFeed("Plain", "http://example.com/new.xml"), OpmlFeed("Secure", "https://example.com/new.xml"))

        assertEquals(OpmlImportResult(added = 1, skipped = 1, removed = 0), repository.importOpml(file, replace = false))
        assertEquals(listOf("https://example.com/new.xml"), db.podcastDao().feeds().map { it.url })
    }

    @Test
    fun `replacing with a file without feeds or without ard sounds keeps those subscriptions`() = runTest {
        val feed = subscribe()
        db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "ard", url = "ardsounds:urn:ard:show:5fa94a3212aa9829", title = "ARD"))

        // Empty or differently structured file (e.g. `url` instead of `xmlUrl`): delete nothing.
        assertEquals(OpmlImportResult(added = 0, skipped = 0, removed = 0), repository.importOpml(emptyList(), replace = true))
        assertEquals(2, db.podcastDao().feeds().size)

        // Without RSS-Bridge EarLoft exports no ARD subscriptions; the file therefore doesn't replace them.
        val result = repository.importOpml(listOf(OpmlFeed("New", "https://example.com/new.xml")), replace = true)
        assertEquals(1, result.removed)
        val ids = db.podcastDao().feeds().map { it.feedId }
        assertTrue("ard" in ids && feed !in ids)
    }

    @Test
    fun `opml export lists subscriptions but not device podcasts`() = runTest {
        subscribe()
        db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "local:x", url = "local:x", title = "Device"))

        val feeds = Opml.parse(repository.exportOpml("Subscriptions", "Mon, 2 Nov 2026 14:10:40 +0100", rssBridge = null).byteInputStream())

        assertEquals(listOf(OpmlFeed("Test-Podcast", "https://example.com/feed.xml")), feeds)
    }

    @Test
    fun `feed search matches the title regardless of case and finds nothing for blank or foreign terms`() = runTest {
        val feedId = subscribe()

        assertEquals(listOf(feedId), repository.searchFeeds("test-POD").map { it.id })
        assertEquals(emptyList<String>(), repository.searchFeeds("   ").map { it.id })
        assertEquals(emptyList<String>(), repository.searchFeeds("Audiobook").map { it.id })
    }

    @Test
    fun `book search keeps episodes and books apart and lists book authors once`() = runTest {
        subscribe()
        val dao = db.bookDao()
        fun book(title: String, author: String, narrator: String = "") = BookEntity(
            serverId = "abs", remoteId = title, title = title, normTitle = title.lowercase(), author = author, narrator = narrator, durationMs = 1,
        )
        val first = dao.insertBook(book("Dune", "Frank Herbert"))
        dao.insertBook(book("Dune Messiah", "Frank Herbert"))
        val potter = dao.insertBook(book("Harry Potter", "J. K. Rowling", narrator = "Rufus Beck"))
        dao.insertBook(book("Sophies Welt", "Jostein Gaarder", narrator = "Rufus Beck"))

        assertEquals(listOf("A", "B", "C"), dao.searchRows(BookKind.EPISODE).map { it.normTitle.uppercase() }.sorted())
        assertEquals(listOf("dune", "dune messiah", "harry potter", "sophies welt"), dao.searchRows(BookKind.BOOK).map { it.normTitle }.sorted())
        assertEquals(listOf(first, first + 1, potter, potter + 1), dao.authorRows().map { it.bookId }.sorted())
        // Narrators as a separate hit group, without authors and without episodes.
        assertEquals(listOf(BookPeopleRow(potter, "Rufus Beck"), BookPeopleRow(potter + 1, "Rufus Beck")), dao.narratorRows().sortedBy { it.bookId })
    }

    @Test
    fun `the same feed cannot be subscribed twice and bad input is told apart`() = runTest {
        val feedId = subscribe()

        assertEquals(SubscribeResult.AlreadySubscribed(feedId), repository.subscribe("https://example.com/feed.xml"))
        assertEquals(SubscribeResult.InvalidUrl, repository.subscribe("not a feed"))
        served = "<html></html>"
        assertEquals(SubscribeResult.NotAFeed, repository.subscribe("https://example.com/other"))
        served = null
        assertEquals(SubscribeResult.Unreachable, repository.subscribe("https://example.com/third"))
    }

    /** Titles of the stored queue, as the row shows them. */
    private suspend fun queueTitles(queue: EpisodeQueue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())) =
        repository.continueListening(queue.order).first().map { it.book.title }

    private fun continueListening(queue: EpisodeQueue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())) =
        ContinueListening(queue, repository, PodcastSettings(ApplicationProvider.getApplicationContext()))

    /** RSS date [hours] before now: new episodes only join the queue if published in the last 14 days. */
    private fun hoursAgo(hours: Long): String =
        DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.now().minusSeconds(hours * 3600).atZone(ZoneOffset.UTC))

    @Test
    fun `the row of earlier versions put the most recently heard first and new episodes last, oldest first`() = runTest {
        val feedId = subscribe()
        listen(idOf(feedId, "B"), positionMs = 60_000, updatedAt = 100)
        listen(idOf(feedId, "C"), positionMs = 30_000, updatedAt = 200)
        served = feed(
            "D" to "Thu, 30 Oct 2025 18:00:00 GMT",
            "A" to "Thu, 30 Oct 2025 06:00:00 GMT",
            "B" to "Wed, 29 Oct 2025 06:00:00 GMT",
            "C" to "Tue, 28 Oct 2025 06:00:00 GMT",
        )
        repository.refresh(feedId)
        suspend fun titles(ids: List<Long>) = ids.map { id -> db.bookDao().book(id)!!.title }

        assertEquals(listOf("C", "B", "A", "D"), titles(repository.legacyRow(emptyList(), emptySet(), now)))
        // Played ones and old ones are not offered.
        listen(idOf(feedId, "A"), positionMs = 590_000, updatedAt = 300, finished = true)
        assertEquals(listOf("C", "B"), titles(repository.legacyRow(emptyList(), emptySet(), now + 30L * 24 * 60 * 60 * 1000)))
        // "Only the newest" / "Only by hand".
        repository.setQueueMode(feedId, FeedQueueMode.NEWEST_ONLY)
        assertEquals(listOf("C", "B", "D"), titles(repository.legacyRow(emptyList(), emptySet(), now)))
        repository.setQueueMode(feedId, FeedQueueMode.MANUAL)
        assertEquals(listOf("C", "B"), titles(repository.legacyRow(emptyList(), emptySet(), now)))
    }

    @Test
    fun `the update takes the computed row over once`() = runTest {
        ApplicationProvider.getApplicationContext<android.content.Context>().episodeQueueDataStore.edit { it.clear() }
        val feedId = subscribe()
        val (a, b, c) = listOf("A", "B", "C").map { idOf(feedId, it) }
        listen(b, positionMs = 60_000, updatedAt = 100)
        listen(c, positionMs = 30_000, updatedAt = 200)
        val queue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())
        queue.append(a)

        assertEquals(listOf("A", "C", "B"), continueListening(queue).episodes.first().map { it.book.title })
        assertEquals(listOf(a, c, b), queue.order.first())

        // Only once: a started episode that leaves the order doesn't come back on its own.
        val lists = queue.storedLists()
        queue.replaceStoredLists(lists.copy(order = lists.order - lists.order[1]))
        assertEquals(listOf("A", "B"), continueListening(EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())).episodes.first().map { it.book.title })
    }

    @Test
    fun `new episodes join the end of the queue, behind what the user arranged, oldest first`() = runTest {
        served = feed("B" to hoursAgo(48), "A" to hoursAgo(72))
        val feedId = subscribe()
        // The first sync of a subscription queues nothing.
        assertEquals(emptyList<String>(), queueTitles())
        val queue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())
        val row = continueListening(queue)
        row.append(idOf(feedId, "A"))
        row.append(idOf(feedId, "B"))
        row.reorder(listOf(idOf(feedId, "B"), idOf(feedId, "A")), movedId = idOf(feedId, "B"))

        served = feed("D" to hoursAgo(2), "C" to hoursAgo(5), "B" to hoursAgo(48), "A" to hoursAgo(72))
        repository.refresh(feedId)
        assertEquals(listOf("B", "A", "C", "D"), queueTitles(queue))

        // Always the end, whatever its date.
        served = feed("E" to hoursAgo(3), "D" to hoursAgo(2), "C" to hoursAgo(5), "B" to hoursAgo(48), "A" to hoursAgo(72))
        repository.refreshAll()
        assertEquals(listOf("B", "A", "C", "D", "E"), queueTitles(queue))

        // An old episode the feed only lists now doesn't fill the queue.
        served = feed("Old" to hoursAgo(24 * 40), "E" to hoursAgo(3), "D" to hoursAgo(2), "C" to hoursAgo(5), "B" to hoursAgo(48), "A" to hoursAgo(72))
        repository.refresh(feedId)
        assertEquals(listOf("B", "A", "C", "D", "E"), queueTitles(queue))
    }

    @Test
    fun `only the newest replaces the older untouched episode, only by hand queues nothing`() = runTest {
        served = feed("B" to hoursAgo(48), "A" to hoursAgo(72))
        val feedId = subscribe()
        repository.setQueueMode(feedId, FeedQueueMode.NEWEST_ONLY)
        val queue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())
        // The frontmost (loaded) one stays even untouched; a started one stays too.
        queue.append(idOf(feedId, "A"))
        queue.appendArrivals(listOf(idOf(feedId, "B")), emptyList())

        served = feed("C" to hoursAgo(5), "B" to hoursAgo(48), "A" to hoursAgo(72))
        repository.refresh(feedId)
        assertEquals(listOf("A", "C"), queueTitles(queue))

        // Queued again by hand: the user's, a newer episode doesn't push it out (review7 O8).
        queue.append(idOf(feedId, "B"))
        listen(idOf(feedId, "C"), positionMs = 10_000, updatedAt = 100)
        served = feed("E" to hoursAgo(1), "D" to hoursAgo(2), "C" to hoursAgo(5), "B" to hoursAgo(48), "A" to hoursAgo(72))
        repository.refresh(feedId)
        assertEquals(listOf("A", "C", "B", "E"), queueTitles(queue))

        repository.setQueueMode(feedId, FeedQueueMode.MANUAL)
        served = feed("F" to hoursAgo(0), "E" to hoursAgo(1), "D" to hoursAgo(2), "C" to hoursAgo(5), "B" to hoursAgo(48), "A" to hoursAgo(72))
        repository.refresh(feedId)
        assertEquals(listOf("A", "C", "B", "E"), queueTitles(queue))
    }

    @Test
    fun `what keep episodes hides leaves the queue when a new episode arrives`() = runTest {
        served = feed("B" to hoursAgo(48), "A" to hoursAgo(72))
        val feedId = subscribe()
        val queue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())
        val other = idOf(feedId, "A")
        queue.append(idOf(feedId, "B"))
        queue.appendArrivals(listOf(other), emptyList())
        repository.setKeepEpisodes(feedId, 2)

        served = feed("C" to hoursAgo(5), "B" to hoursAgo(48), "A" to hoursAgo(72))
        repository.refresh(feedId)

        assertEquals(listOf("B", "C"), queueTitles(queue))
        // Left by itself, not removed by hand: "Recently added" still offers it.
        assertFalse(other in queue.hidden.first())
    }

    @Test
    fun `subscribing by hand queues the newest episode, a reactivated subscription queues nothing`() = runTest {
        served = feed("B" to hoursAgo(48), "A" to hoursAgo(72))
        val feedId = subscribe()
        val queue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())

        repository.queueNewest(feedId)
        assertEquals(listOf("B"), queueTitles(queue))

        repository.archive(feedId)
        served = feed("C" to hoursAgo(5), "B" to hoursAgo(48), "A" to hoursAgo(72))
        repository.reactivate(feedId)
        assertEquals(listOf("B"), queueTitles(queue))
    }

    @Test
    fun `an episode heard elsewhere after the frontmost one moves to the front, an older one joins the end`() = runTest {
        val feedId = subscribe()
        val (a, b, c) = listOf("A", "B", "C").map { idOf(feedId, it) }
        val queue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())
        listen(a, positionMs = 10_000, updatedAt = 200)
        queue.append(a)

        listen(b, positionMs = 20_000, updatedAt = 300)
        queue.listenedElsewhere(listOf(b))
        assertEquals(listOf("B", "A"), queueTitles(queue))

        listen(c, positionMs = 20_000, updatedAt = 100)
        queue.listenedElsewhere(listOf(c))
        assertEquals(listOf("B", "A", "C"), queueTitles(queue))

        // Removed by hand: an older state doesn't bring it back, listening to it after the frontmost one does.
        queue.remove(c)
        queue.listenedElsewhere(listOf(c))
        assertEquals(listOf("B", "A"), queueTitles(queue))
        listen(c, positionMs = 30_000, updatedAt = 400)
        queue.listenedElsewhere(listOf(c))
        assertEquals(listOf("C", "B", "A"), queueTitles(queue))
    }

    @Test
    fun `keeping the newest episodes hides older untouched ones everywhere but keeps started ones`() = runTest {
        val feedId = subscribe()
        listen(idOf(feedId, "C"), positionMs = 30_000, updatedAt = 300)

        repository.setKeepEpisodes(feedId, 1)

        assertEquals(listOf("A", "C"), repository.episodes(feedId).first().map { it.book.title })
        assertEquals(listOf("A", "C"), repository.latestEpisodes().first().map { it.book.title })
        assertEquals(listOf("C", "A"), repository.legacyRow(emptyList(), emptySet(), now).map { id -> db.bookDao().book(id)!!.title })
        val stats = repository.feedStats().first().getValue(feedId)
        assertEquals(1, stats.newEpisodes)
        assertEquals(300L, stats.lastPlayedAt)
        assertEquals(Instant.parse("2025-10-30T06:00:00Z").toEpochMilli(), stats.newestEpisodeAt)
    }

    private suspend fun newEpisodes(feedId: String) = repository.feedStats().first().getValue(feedId).newEpisodes

    @Test
    fun `of a new subscription only the newest episode counts as new, later ones add up`() = runTest {
        served = feed("B" to hoursAgo(48), "A" to hoursAgo(72))
        val feedId = subscribe()
        assertEquals(1, newEpisodes(feedId))

        served = feed("D" to hoursAgo(2), "C" to hoursAgo(5), "B" to hoursAgo(48), "A" to hoursAgo(72))
        repository.refresh(feedId)
        assertEquals(3, newEpisodes(feedId))

        listen(idOf(feedId, "C"), positionMs = 600_000, updatedAt = 300, finished = true)
        assertEquals(1, newEpisodes(feedId))
    }

    @Test
    fun `a subscription from before newFrom keeps counting every episode`() = runTest {
        val feedId = subscribe()
        db.podcastDao().setNewFrom(feedId, 0)
        repository.refresh(feedId)
        assertEquals(3, newEpisodes(feedId))
    }

    @Test
    fun `a subscribed preview and an OPML import count only the newest episode as well`() = runTest {
        val previewed = (repository.openPreview("https://example.com/feed.xml") as SubscribeResult.Added).feedId
        repository.subscribeTrial(previewed)
        assertEquals(1, newEpisodes(previewed))
        repository.unsubscribe(previewed)

        repository.importOpml(listOf(OpmlFeed("Test", "https://example.com/feed.xml")), replace = false)
        val imported = db.podcastDao().feedByUrl("https://example.com/feed.xml")!!.feedId
        // Nothing synced yet: a feed without episodes at first waits for its first ones.
        served = feed()
        repository.refresh(imported)
        served = feed("B" to hoursAgo(48), "A" to hoursAgo(72))
        repository.refresh(imported)
        assertEquals(1, newEpisodes(imported))
    }

    @Test
    fun `starred episodes keep their star across refreshes and stay when the feed drops them`() = runTest {
        val feedId = subscribe()
        val (b, c) = listOf("B", "C").map { idOf(feedId, it) }
        db.podcastDao().setStarred(listOf(b), 100)
        db.podcastDao().setStarred(listOf(c), 200)
        assertEquals(listOf("C", "B"), repository.starredEpisodes().first().map { it.book.title })
        // Already remembered ones keep their timestamp.
        assertEquals(0, db.podcastDao().setStarred(listOf(b), 300))

        repository.setStarred(listOf(c), starred = false)
        served = feed("A" to "Thu, 30 Oct 2025 06:00:00 GMT")
        // Two of three gone: the second sync confirms (review G3).
        repository.refresh(feedId)
        repository.refresh(feedId)

        // B is no longer in the feed but stays along with its star; C went with the feed.
        assertEquals(listOf("A", "B"), repository.episodes(feedId).first().map { it.book.title })
        assertEquals(100L, db.bookDao().book(b)!!.starredAt)
        assertEquals(null, db.bookDao().book(c))
        assertEquals(listOf("B"), repository.starredEpisodes().first().map { it.book.title })
        assertEquals(1, repository.setStarred(listOf(b, b), starred = false))
        assertEquals(emptyList<String>(), repository.starredEpisodes().first().map { it.book.title })
    }

    @Test
    fun `episodes with a bookmark stay when the feed drops them, deleted bookmarks do not count`() = runTest {
        val feedId = subscribe()
        val (b, c) = listOf("B", "C").map { idOf(feedId, it) }
        val bookmark = BookmarkEntity(bookId = b, positionMs = 5_000, title = "Stelle", createdAt = 1, updatedAt = 1)
        db.bookDao().insertBookmark(bookmark)
        db.bookDao().insertBookmark(bookmark.copy(bookId = c, deleted = true))

        served = feed("A" to "Thu, 30 Oct 2025 06:00:00 GMT")
        repository.refresh(feedId)
        repository.refresh(feedId)

        assertEquals(listOf("A", "B"), repository.episodes(feedId).first().map { it.book.title })
        assertEquals(null, db.bookDao().book(c))
    }

    @Test
    fun `heard downloads of starred episodes are not cleaned up`() = runTest {
        val feedId = subscribe()
        val dao = db.podcastDao()
        val (a, b) = listOf("A", "B").map { idOf(feedId, it) }
        listOf(a, b).forEach { id ->
            dao.queueDownload(id)
            dao.markDownloadRunning(id)
            dao.markDownloadDone(id, "/tmp/$id.mp3", 1)
            listen(id, positionMs = 600_000, updatedAt = 100, finished = true)
        }
        repository.setStarred(listOf(b), starred = true)

        assertEquals(listOf(a), dao.observeFinishedDownloads().first().map { it.bookId })
        assertEquals(listOf(a), dao.finishedDownloads(feedId).map { it.bookId })
    }

    @Test
    fun `keeping the newest episodes still shows starred ones`() = runTest {
        val feedId = subscribe()
        repository.setStarred(listOf(idOf(feedId, "C")), starred = true)

        repository.setKeepEpisodes(feedId, 1)

        assertEquals(listOf("A", "C"), repository.episodes(feedId).first().map { it.book.title })
        assertEquals(listOf("A", "C"), repository.latestEpisodes().first().map { it.book.title })
        val episodes = repository.episodes(feedId).first()
        assertEquals(listOf("C"), episodes.filterEpisodes(EpisodeFilter.STARRED, oldestFirst = false, downloaded = emptySet()).map { it.book.title })
    }

    @Test
    fun `history lists heard episodes newest first, also ones that are gone`() = runTest {
        val feedId = subscribe()
        val a = idOf(feedId, "A")
        listen(a, positionMs = 600_000, updatedAt = 300, finished = true)
        fun stat(source: String, item: String, title: String, ms: Long, at: Long, group: String = "https://example.com/feed.xml") =
            ListeningStatEntity(source = source, kind = BookKind.EPISODE, groupKey = group, groupTitle = "Test-Podcast", itemKey = item, itemTitle = title, listenedMs = ms, lastListenedAt = at)
        db.statsDao().upsertAll(
            listOf(
                stat(ListeningStatEntity.SOURCE_APP, "guid-A", "A", 60_000, 300),
                stat(ListeningStatEntity.SOURCE_IMPORTED, "guid-A", "A", 30_000, 100),
                stat(ListeningStatEntity.SOURCE_APP, "guid-old", "Old", 10_000, 200),
                stat(ListeningStatEntity.SOURCE_IMPORTED, "x", "Foreign", 5_000, 400, group = "https://example.com/gone.xml"),
                // Without a timestamp it isn't in the history.
                stat(ListeningStatEntity.SOURCE_IMPORTED, "guid-B", "B", 5_000, 0),
            ),
        )

        val history = repository.history().first()

        assertEquals(listOf("Foreign", "A", "Old"), history.map { it.title })
        val (gone, heard, old) = history
        assertEquals(Triple(null, null, false), Triple(gone.feedId, gone.bookId, gone.finished))
        assertEquals(Triple(feedId, a, true), Triple(heard.feedId, heard.bookId, heard.finished))
        assertEquals(90_000L, heard.listenedMs)
        assertEquals(feedId to null, old.feedId to old.bookId)
    }

    @Test
    fun `most played sums all sources per episode, the most first, also without a timestamp`() = runTest {
        val feedId = subscribe()
        val a = idOf(feedId, "A")
        fun stat(source: String, item: String, title: String, ms: Long, at: Long, group: String = "https://example.com/feed.xml") =
            ListeningStatEntity(source = source, kind = BookKind.EPISODE, groupKey = group, groupTitle = "Test-Podcast", itemKey = item, itemTitle = title, listenedMs = ms, lastListenedAt = at)
        db.statsDao().upsertAll(
            listOf(
                stat(ListeningStatEntity.SOURCE_APP, "guid-A", "A", 60_000, 300),
                stat(ListeningStatEntity.SOURCE_IMPORTED, "guid-A", "A", 30_000, 100),
                // Imported without a timestamp still counts here.
                stat(ListeningStatEntity.SOURCE_IMPORTED, "guid-B", "B", 120_000, 0),
                // A tie: the more recently played first.
                stat(ListeningStatEntity.SOURCE_APP, "guid-old", "Old", 10_000, 200),
                stat(ListeningStatEntity.SOURCE_IMPORTED, "x", "Foreign", 10_000, 400, group = "https://example.com/gone.xml"),
                // Nothing listened: not in the list.
                stat(ListeningStatEntity.SOURCE_APP, "guid-C", "C", 0, 500),
                ListeningStatEntity(source = ListeningStatEntity.SOURCE_APP, kind = BookKind.BOOK, groupKey = "server", groupTitle = "S", itemKey = "book", itemTitle = "Book", listenedMs = 999_000, lastListenedAt = 600),
            ),
        )

        val mostPlayed = repository.mostPlayed().first()

        assertEquals(listOf("B", "A", "Foreign", "Old"), mostPlayed.map { it.title })
        assertEquals(listOf(120_000L, 90_000L, 10_000L, 10_000L), mostPlayed.map { it.listenedMs })
        assertEquals(0L, mostPlayed[0].lastListenedAt)
        assertEquals(a, mostPlayed[1].bookId)
        assertEquals(2, repository.mostPlayed(limit = 2).first().size)
    }

    @Test
    fun `two guids of a republished episode without a timestamp keep apart in the most played`() = runTest {
        subscribe()
        fun stat(item: String) = ListeningStatEntity(
            source = ListeningStatEntity.SOURCE_IMPORTED, kind = BookKind.EPISODE, groupKey = "https://example.com/old.xml",
            groupTitle = "Gone", itemKey = item, itemTitle = "Rerun", listenedMs = 60_000, lastListenedAt = 0,
        )
        db.statsDao().upsertAll(listOf(stat("guid-1"), stat("guid-2")))

        val mostPlayed = repository.mostPlayed().first()

        // Everything visible is the same; the list needs a unique key per row (a duplicate crashes it).
        assertEquals(2, mostPlayed.size)
        assertEquals(1, mostPlayed.map { listOf(it.title, it.podcast, it.feedId, it.bookId, it.lastListenedAt) }.distinct().size)
        assertEquals(2, mostPlayed.map { it.key }.distinct().size)
    }

    @Test
    fun `play next goes right behind the first episode and clearing keeps only the loaded one`() = runTest {
        val feedId = subscribe()
        val (a, b, c) = listOf("A", "B", "C").map { idOf(feedId, it) }
        val continueListening = ContinueListening(
            EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao()),
            repository,
            PodcastSettings(ApplicationProvider.getApplicationContext()),
        )
        continueListening.append(b)
        continueListening.append(c)
        assertEquals(listOf(b, c), continueListening.episodes.first().map { it.book.id })

        continueListening.playNext(a)
        assertEquals(listOf(b, a, c), continueListening.episodes.first().map { it.book.id })

        continueListening.playNext(c)
        assertEquals(listOf(b, c, a), continueListening.episodes.first().map { it.book.id })

        continueListening.clear(keepId = b)
        assertEquals(listOf(b), continueListening.episodes.first().map { it.book.id })
    }

    @Test
    fun `play next for several episodes keeps their order, with an empty queue and behind the first one`() = runTest {
        val feedId = subscribe()
        val (a, b, c) = listOf("A", "B", "C").map { idOf(feedId, it) }
        val continueListening = ContinueListening(
            EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao()),
            repository,
            PodcastSettings(ApplicationProvider.getApplicationContext()),
        )
        assertEquals(emptyList<Long>(), continueListening.episodes.first().map { it.book.id })

        continueListening.playNext(listOf(a, b, c))
        assertEquals(listOf(a, b, c), continueListening.episodes.first().map { it.book.id })

        // With the frontmost (a) in the selection it stays in front, the others follow in the order of the selection.
        continueListening.playNext(listOf(c, a, b))
        assertEquals(listOf(a, c, b), continueListening.episodes.first().map { it.book.id })
    }

    @Test
    fun `moving an episode keeps the whole order as arranged`() = runTest {
        val feedId = subscribe()
        val (a, b, c) = listOf("A", "B", "C").map { idOf(feedId, it) }
        val queue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())
        val continueListening = ContinueListening(queue, repository, PodcastSettings(ApplicationProvider.getApplicationContext()))
        listOf(a, b, c).forEach { continueListening.append(it) }

        continueListening.reorder(listOf(b, c, a), movedId = a)
        assertEquals(listOf(b, c, a), continueListening.episodes.first().map { it.book.id })

        continueListening.reorder(listOf(c, b, a), movedId = c)
        assertEquals(listOf(c, b, a), continueListening.episodes.first().map { it.book.id })
        assertEquals(listOf(c, b, a), queue.order.first())
    }

    @Test
    fun `chapters from the feed are stored and give way to the chapter list but not the other way round`() = runTest {
        val rss = """<rss version="2.0" xmlns:psc="http://podlove.org/simple-chapters" xmlns:podcast="https://podcastindex.org/namespace/1.0">
            <channel><title>Lage</title><item><title>LdN</title><guid>ldn</guid>
            <enclosure url="https://example.com/ldn.m4a" type="audio/mp4"/><itunes:duration xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">10:00</itunes:duration>
            <podcast:chapters url="https://example.com/ldn.json" type="application/json+chapters"/>
            <psc:chapters><psc:chapter start="0" title="Intro"/><psc:chapter start="00:01:00" title="Thema"/></psc:chapters>
            </item></channel></rss>"""
        served = rss
        val feedId = subscribe()
        val id = idOf(feedId, "LdN")
        suspend fun chapters() = db.bookDao().chapters(id).map { Triple(it.title, it.startMs, it.endMs) }

        assertEquals(listOf(Triple("Intro", 0L, 60_000L), Triple("Thema", 60_000L, 600_000L)), chapters())
        assertEquals(ChapterSource.FEED, db.bookDao().chapterSource(id))

        // The chapter list (JSON) takes precedence.
        served = """{"version":"1.2.0","chapters":[{"startTime":0,"title":"Welcome"},
            {"startTime":30.5,"title":"Ukraine","img":"https://example.com/karte.jpg","url":"https://example.com/quelle"}]}"""
        repository.ensureChapters(id)
        assertEquals(listOf(Triple("Welcome", 0L, 30_500L), Triple("Ukraine", 30_500L, 600_000L)), chapters())
        assertEquals(ChapterSource.JSON, db.bookDao().chapterSource(id))
        // Image and website come along.
        val ukraine = db.bookDao().chapters(id).last()
        assertEquals("https://example.com/karte.jpg" to "https://example.com/quelle", ukraine.imageUrl to ukraine.url)

        // The next sync brings the feed chapters again; they don't replace the list.
        served = rss
        repository.refresh(feedId)
        assertEquals("Ukraine", chapters().last().first)
        assertEquals(ChapterSource.JSON, db.bookDao().chapterSource(id))

        // Without a connection everything stays, and without a downloaded file there's nothing from the file.
        served = null
        repository.ensureChapters(id)
        repository.chaptersFromFile(id)
        assertEquals(2, chapters().size)
    }

    @Test
    fun `the played file gives the feed's chapters its times and the sync keeps them`() = runTest {
        val rss = """<rss version="2.0" xmlns:psc="http://podlove.org/simple-chapters">
            <channel><title>Lage</title><item><title>LdN</title><guid>ldn</guid>
            <enclosure url="https://example.com/ldn.mp3" type="audio/mpeg"/><itunes:duration xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">10:00</itunes:duration>
            <psc:chapters><psc:chapter start="0" title="Intro"/><psc:chapter start="00:01:00" title="Thema" href="https://example.com/quelle"/>
            <psc:chapter start="00:09:50" title="Ende"/></psc:chapters>
            </item></channel></rss>"""
        served = rss
        val feedId = subscribe()
        val id = idOf(feedId, "LdN")
        suspend fun chapters() = db.bookDao().chapters(id).map { Triple(it.title, it.startMs, it.endMs) }

        // Without advertising the file says nothing new: the feed's list keeps its rank.
        val plain = listOf(LocalBookChapter("Intro", 0, 60_000), LocalBookChapter("Thema", 60_000, 590_000), LocalBookChapter("Ende", 590_000, 600_000))
        assertEquals(null, repository.adoptFileChapters(id, plain))
        assertEquals(ChapterSource.FEED, db.bookDao().chapterSource(id))

        // 70 s of advertising after the intro.
        val shifted = listOf(LocalBookChapter("Intro", 0, 130_000), LocalBookChapter("Thema", 130_000, 660_000), LocalBookChapter("Ende", 660_000, 670_000))
        db.bookDao().setSingleFileDuration(id, 670_000)
        assertNotNull(repository.adoptFileChapters(id, shifted))
        val adopted = listOf(Triple("Intro", 0L, 130_000L), Triple("Thema", 130_000L, 660_000L), Triple("Ende", 660_000L, 670_000L))
        assertEquals(adopted, chapters())
        assertEquals("https://example.com/quelle", db.bookDao().chapters(id)[1].url)
        assertEquals(ChapterSource.AUDIO, db.bookDao().chapterSource(id))
        assertEquals(null, repository.adoptFileChapters(id, shifted))

        // Neither the sync nor a chapter list brings the feed's times back, and the last chapter stays within the episode.
        repository.refresh(feedId)
        repository.ensureChapters(id)
        assertEquals(adopted, chapters())
        assertEquals(670_000L, db.bookDao().book(id)!!.durationMs)
        assertEquals(670_000L, db.bookDao().tracks(id).single().durationMs)

        // Another day, another advertisement.
        assertNotNull(repository.adoptFileChapters(id, plain))
        assertEquals(listOf(0L, 60_000L, 590_000L), chapters().map { it.second })
    }

    /** An episode of 10 minutes in the feed: "Intro", from 1:00 "Topic", from 9:50 "End". */
    private suspend fun episodeWithChapters(): Long {
        served = """<rss version="2.0" xmlns:psc="http://podlove.org/simple-chapters" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">
            <channel><title>Lage</title><item><title>LdN</title><guid>ldn</guid>
            <enclosure url="https://example.com/ldn.mp3" type="audio/mpeg"/><itunes:duration>10:00</itunes:duration>
            <psc:chapters><psc:chapter start="0" title="Intro"/><psc:chapter start="00:01:00" title="Topic"/>
            <psc:chapter start="00:09:50" title="End"/></psc:chapters></item></channel></rss>"""
        return idOf(subscribe(), "LdN")
    }

    /** The chapters of that episode in a file with [adMs] of advertising within the intro. */
    private fun withAdvertising(adMs: Long) = listOf(
        LocalBookChapter("Intro", 0, 60_000 + adMs), LocalBookChapter("Topic", 60_000 + adMs, 590_000 + adMs),
        LocalBookChapter("End", 590_000 + adMs, 600_000 + adMs),
    )

    private suspend fun listenedTo(id: Long, positionMs: Long, durationMs: Long) =
        db.bookDao().upsertProgress(BookProgressEntity(id, positionMs, durationMs, updatedAt = 1_000))

    @Test
    fun `the saved position moves with the chapters of another version of the file`() = runTest {
        val id = episodeWithChapters()
        repository.adoptFileChapters(id, withAdvertising(70_000))
        db.bookDao().setSingleFileDuration(id, 670_000)
        listenedTo(id, positionMs = 200_000, durationMs = 670_000)

        val adopted = repository.adoptFileChapters(id, withAdvertising(30_000))!!

        // 1:10 into the topic in both versions. The state is no new one: other devices don't hear of it.
        assertEquals(BookProgressEntity(id, 160_000, 630_000, updatedAt = 1_000), db.bookDao().progress(id))
        assertEquals(630_000L, db.bookDao().book(id)!!.durationMs)
        assertEquals(630_000L, db.bookDao().chapters(id).last().endMs)
        assertEquals(150_000L, adopted.positionOf(190_000))
    }

    @Test
    fun `a position from a file without advertising moves as well`() = runTest {
        val id = episodeWithChapters()
        listenedTo(id, positionMs = 100_000, durationMs = 600_000)

        assertEquals(170_000L, repository.adoptFileChapters(id, withAdvertising(70_000))!!.positionOf(100_000))

        assertEquals(170_000L, db.bookDao().progress(id)!!.positionMs)
    }

    @Test
    fun `a position that was saved in this very file stays although the feed's times were shown`() = runTest {
        val id = episodeWithChapters()
        listenedTo(id, positionMs = 170_000, durationMs = 670_000)

        val adopted = repository.adoptFileChapters(id, withAdvertising(70_000))!!

        assertEquals(170_000L, db.bookDao().progress(id)!!.positionMs)
        // Resumed there, 10 s earlier by the resume rule.
        assertEquals(160_000L, adopted.positionOf(160_000))
        // Not resumed but chosen in the chapter list, which still had the feed's times.
        assertEquals(660_000L, adopted.positionOf(590_000))
    }

    @Test
    fun `a chapter chosen before the first start is found in the file`() = runTest {
        val id = episodeWithChapters()

        assertEquals(130_000L, repository.adoptFileChapters(id, withAdvertising(70_000))!!.positionOf(60_000))

        assertEquals(null, db.bookDao().progress(id))
    }

    @Test
    fun `an episode started from the beginning also plays what the server put before the first chapter`() = runTest {
        val id = episodeWithChapters()
        val behindAdvertising = withAdvertising(0).map { LocalBookChapter(it.title, it.startMs + 30_000, it.endMs + 30_000) }

        val adopted = repository.adoptFileChapters(id, behindAdvertising)!!

        assertEquals(0L, adopted.positionOf(0))
        // Already playing when the chapters are known.
        assertEquals(1_500L, adopted.positionOf(1_500))
        assertEquals(50_000L, adopted.positionOf(20_000))
    }

    @Test
    fun `the length of the played file survives the next sync, that of an unplayed episode follows the feed`() = runTest {
        fun rss(duration: String) = """<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel><title>Lage</title>
            <item><title>Played</title><guid>p</guid><enclosure url="https://example.com/p.mp3" type="audio/mpeg"/><itunes:duration>$duration</itunes:duration></item>
            <item><title>Unplayed</title><guid>u</guid><enclosure url="https://example.com/u.mp3" type="audio/mpeg"/><itunes:duration>$duration</itunes:duration></item>
            </channel></rss>"""
        served = rss("10:00")
        val feedId = subscribe()
        val played = idOf(feedId, "Played")
        val unplayed = idOf(feedId, "Unplayed")
        // The player found 70 s of advertising more and saves its position with that length.
        db.bookDao().setSingleFileDuration(played, 670_000)
        db.bookDao().upsertProgress(BookProgressEntity(played, 30_000, 670_000, finished = false, updatedAt = 1_000))

        served = rss("11:00")
        repository.refresh(feedId)

        assertEquals(670_000L, db.bookDao().book(played)!!.durationMs)
        assertEquals(670_000L, db.bookDao().tracks(played).single().durationMs)
        assertEquals(660_000L, db.bookDao().book(unplayed)!!.durationMs)
    }

    @Test
    fun `a finished episode stays finished`() = runTest {
        val id = episodeWithChapters()
        val finished = BookProgressEntity(id, 600_000, 600_000, finished = true, updatedAt = 1_000, finishedAt = 1_000)
        db.bookDao().upsertProgress(finished)

        repository.adoptFileChapters(id, withAdvertising(70_000))

        assertEquals(finished, db.bookDao().progress(id))
    }

    @Test
    fun `merged chapters without a noted source count as merged, not as the file's own`() = runTest {
        val feedId = subscribe()
        val id = idOf(feedId, "A")
        db.bookDao().insertChapters(listOf(BookChapterEntity(id, 0, "Intro", 0, 60_000), BookChapterEntity(id, 1, "Topic", 60_000, 600_000, url = "https://example.com/t")))

        assertNotNull(repository.adoptFileChapters(id, listOf(LocalBookChapter("Intro", 0, 90_000), LocalBookChapter("Topic", 90_000, 630_000))))

        assertEquals(listOf(0L to null, 90_000L to "https://example.com/t"), db.bookDao().chapters(id).map { it.startMs to it.url })
        assertEquals(ChapterSource.AUDIO, db.bookDao().chapterSource(id))
    }

    @Test
    fun `a chapter list arriving after the file's chapters doesn't bring the old times back`() = runTest {
        served = """<rss version="2.0" xmlns:podcast="https://podcastindex.org/namespace/1.0" xmlns:psc="http://podlove.org/simple-chapters">
            <channel><title>Lage</title><item><title>LdN</title><guid>ldn</guid><enclosure url="https://example.com/ldn.mp3" type="audio/mpeg"/>
            <podcast:chapters url="https://example.com/ldn.json" type="application/json+chapters"/>
            <psc:chapters><psc:chapter start="0" title="Intro"/><psc:chapter start="00:01:00" title="Topic"/></psc:chapters>
            </item></channel></rss>"""
        val id = idOf(subscribe(), "LdN")
        servedOverrides["https://example.com/ldn.json"] =
            """{"version":"1.2.0","chapters":[{"startTime":0,"title":"Intro"},{"startTime":60,"title":"Topic"}]}"""
        // The player reads the file while the list is still loading.
        duringFetch = {
            kotlinx.coroutines.runBlocking {
                repository.adoptFileChapters(id, listOf(LocalBookChapter("Intro", 0, 90_000), LocalBookChapter("Topic", 90_000, 600_000)))
            }
        }

        repository.ensureChapters(id)

        assertEquals("https://example.com/ldn.json", requested.last())
        assertEquals(listOf(0L, 90_000L), db.bookDao().chapters(id).map { it.startMs })
        assertEquals(ChapterSource.AUDIO, db.bookDao().chapterSource(id))
    }

    @Test
    fun `the file's chapters are the episode's own if the feed names none`() = runTest {
        val feedId = subscribe()
        val id = idOf(feedId, "A")

        assertNotNull(repository.adoptFileChapters(id, listOf(LocalBookChapter("Intro", 0, 60_000), LocalBookChapter("Topic", 60_000, 600_000))))

        assertEquals(listOf("Intro", "Topic"), db.bookDao().chapters(id).map { it.title })
        assertEquals(ChapterSource.FILE, db.bookDao().chapterSource(id))
    }

    @Test
    fun `an episode without any chapter source is left alone when it is not downloaded`() = runTest {
        val feedId = subscribe()
        val id = idOf(feedId, "A")

        repository.ensureChapters(id)

        assertEquals(emptyList<Any>(), db.bookDao().chapters(id))
        assertEquals(null, db.bookDao().chapterSource(id))
    }

    @Test
    fun `a missing or empty chapter list is not fetched again before every start`() = runTest {
        fun rss(chaptersUrl: String) = """<rss version="2.0" xmlns:podcast="https://podcastindex.org/namespace/1.0">
            <channel><title>Lage</title><item><title>LdN</title><guid>ldn</guid>
            <enclosure url="https://example.com/ldn.m4a" type="audio/mp4"/>
            <podcast:chapters url="$chaptersUrl" type="application/json+chapters"/>
            </item></channel></rss>"""
        served = rss("https://example.com/ldn.json")
        val feedId = subscribe()
        val id = idOf(feedId, "LdN")
        fun fetches() = requested.count { it.endsWith(".json") }
        var clock = 1_000_000L

        // 404: not asked again until the next attempt hours later.
        servedCode = 404
        repository.ensureChapters(id) { clock }
        repository.ensureChapters(id) { clock }
        assertEquals(1, fetches())
        clock += 60 * 60 * 1000L
        repository.ensureChapters(id) { clock }
        assertEquals(1, fetches())

        // Empty list: likewise; again after six hours, then with chapters.
        servedCode = 200
        clock += 6 * 60 * 60 * 1000L
        served = """{"version":"1.2.0","chapters":[]}"""
        repository.ensureChapters(id) { clock }
        repository.ensureChapters(id) { clock }
        assertEquals(2, fetches())
        clock += 6 * 60 * 60 * 1000L
        served = """{"version":"1.2.0","chapters":[{"startTime":0,"title":"Welcome"}]}"""
        repository.ensureChapters(id) { clock }
        assertEquals(3, fetches())
        assertEquals(ChapterSource.JSON, db.bookDao().chapterSource(id))
    }

    @Test
    fun `an unreachable chapter list is tried again after minutes and a new address at once`() = runTest {
        fun rss(chaptersUrl: String) = """<rss version="2.0" xmlns:podcast="https://podcastindex.org/namespace/1.0">
            <channel><title>Lage</title><item><title>LdN</title><guid>ldn</guid>
            <enclosure url="https://example.com/ldn.m4a" type="audio/mp4"/>
            <podcast:chapters url="$chaptersUrl" type="application/json+chapters"/>
            </item></channel></rss>"""
        served = rss("https://example.com/ldn.json")
        val feedId = subscribe()
        val id = idOf(feedId, "LdN")
        fun fetches() = requested.count { it.endsWith(".json") }
        var clock = 1_000_000L

        served = null
        repository.ensureChapters(id) { clock }
        repository.ensureChapters(id) { clock }
        assertEquals(1, fetches())
        clock += 10 * 60 * 1000L
        repository.ensureChapters(id) { clock }
        assertEquals(2, fetches())

        // The feed names a new address: immediately.
        served = rss("https://example.com/ldn-v2.json")
        repository.refresh(feedId)
        served = null
        repository.ensureChapters(id) { clock }
        assertEquals(3, fetches())
    }

    @Test
    fun `queueing a finished episode marks it unheard and it shows in the queue`() = runTest {
        val feedId = subscribe()
        val c = idOf(feedId, "C")
        listen(c, positionMs = 600_000, updatedAt = 100, finished = true)
        val continueListening = ContinueListening(
            EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao()),
            repository,
            PodcastSettings(ApplicationProvider.getApplicationContext()),
        )

        continueListening.append(c)

        val progress = db.bookDao().progress(c)!!
        assertEquals(false, progress.finished)
        assertEquals(0L, progress.positionMs)
        assertTrue(continueListening.episodes.first().any { it.book.id == c })
    }

    @Test
    fun `a removed episode is not queued again by itself when the one before it starts`() = runTest {
        val feedId = subscribe()
        val (b, c) = listOf("B", "C").map { idOf(feedId, it) }
        val queue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())
        val continueListening = ContinueListening(queue, repository, PodcastSettings(ApplicationProvider.getApplicationContext()))
        continueListening.started(c)
        assertEquals(listOf(c, b), continueListening.episodes.first().map { it.book.id })

        continueListening.remove(b)
        continueListening.started(c)

        assertEquals(listOf(c), continueListening.episodes.first().map { it.book.id })
        assertEquals(setOf(b), queue.hidden.first())

        // Played manually, it's back in the row.
        continueListening.started(b)
        assertTrue(continueListening.episodes.first().any { it.book.id == b })
        assertEquals(emptySet<Long>(), queue.hidden.first())
    }

    @Test
    fun `a preview stores a trial feed that is missing from all subscription lists`() = runTest {
        val feedId = (repository.openPreview("https://example.com/feed.xml") as SubscribeResult.Added).feedId
        listen(idOf(feedId, "B"), positionMs = 60_000, updatedAt = 100)

        assertEquals(false, repository.feed(feedId).first()!!.subscribed)
        assertEquals(listOf("A", "B", "C"), repository.episodes(feedId).first().map { it.book.title })
        assertTrue(repository.feeds.first().isEmpty())
        assertTrue(repository.latestEpisodes().first().isEmpty())
        assertTrue(repository.recentEpisodes().first().isEmpty())
        // Neither as new nor as started does it appear in "Continue listening" on its own.
        assertTrue(repository.continueListening().first().isEmpty())
        assertTrue(repository.subscribedByKey.first().isEmpty())
        assertTrue(repository.searchFeeds("Test").isEmpty())
    }

    @Test
    fun `trial episodes appear in the queue only where they were put`() = runTest {
        val feedId = (repository.openPreview("https://example.com/feed.xml") as SubscribeResult.Added).feedId
        val b = idOf(feedId, "B")

        val titles = repository.continueListening(flowOf(listOf(b))).first().map { it.book.title }

        assertEquals(listOf("B"), titles)
        assertEquals(null, repository.autoNextAfter(b))
    }

    @Test
    fun `trial episode ids name only the episodes of trial feeds`() = runTest {
        val trialId = (repository.openPreview("https://example.com/feed.xml") as SubscribeResult.Added).feedId
        val trialB = idOf(trialId, "B")
        val trialC = idOf(trialId, "C")
        served = feed("X" to "Thu, 30 Oct 2025 06:00:00 GMT")
        val subscribedX = idOf((repository.subscribe("https://example.org/other.xml") as SubscribeResult.Added).feedId, "X")

        assertEquals(setOf(trialB, trialC), repository.trialEpisodeIds(listOf(trialB, subscribedX, trialC, trialB)))

        repository.subscribeTrial(trialId)
        assertEquals(emptySet<Long>(), repository.trialEpisodeIds(listOf(trialB, subscribedX)))
    }

    @Test
    fun `subscribing a trial feed keeps its episodes and progress`() = runTest {
        val trialId = (repository.openPreview("https://example.com/feed.xml") as SubscribeResult.Added).feedId
        val b = idOf(trialId, "B")
        listen(b, positionMs = 60_000, updatedAt = 100)
        requested.clear()

        assertEquals(SubscribeResult.Added(trialId), repository.subscribe("http://example.com/feed.xml"))

        assertEquals(emptyList<String>(), requested)
        assertEquals(listOf(trialId), repository.feeds.first().map { it.id })
        assertEquals(60_000L, db.bookDao().progress(b)!!.positionMs)
        assertEquals(SubscribeResult.AlreadySubscribed(trialId), repository.openPreview("https://example.com/feed.xml"))
    }

    @Test
    fun `new subscriptions take the default for automatic downloads, existing ones keep theirs`() = runTest {
        val before = subscribe()
        settings.setAutoDownloadNew(true)
        val after = (repository.subscribe("https://example.com/other.xml") as SubscribeResult.Added).feedId
        repository.setAutoDownload(after, false)
        val trial = (repository.openPreview("https://example.com/trial.xml") as SubscribeResult.Added).feedId

        assertEquals(false, db.podcastDao().feed(trial)!!.autoDownload)
        repository.subscribeTrial(trial)
        settings.setAutoDownloadNew(false)

        assertEquals(false, db.podcastDao().feed(before)!!.autoDownload)
        assertEquals(false, db.podcastDao().feed(after)!!.autoDownload)
        assertEquals(true, db.podcastDao().feed(trial)!!.autoDownload)
    }

    @Test
    fun `opml import gives new and trial feeds the default, an archived one keeps its setting`() = runTest {
        val archived = subscribe()
        repository.archive(archived)
        val trial = (repository.openPreview("https://example.com/trial.xml") as SubscribeResult.Added).feedId
        settings.setAutoDownloadNew(true)

        repository.importOpml(
            listOf(
                OpmlFeed("Archiviert", "https://example.com/feed.xml"),
                OpmlFeed("Probe", "https://example.com/trial.xml"),
                OpmlFeed("New", "https://example.com/new.xml"),
            ),
            replace = false,
        )

        assertEquals(false, db.podcastDao().feed(archived)!!.autoDownload)
        assertEquals(true, db.podcastDao().feed(trial)!!.autoDownload)
        assertEquals(true, db.podcastDao().feedByUrl("https://example.com/new.xml")!!.autoDownload)
    }

    @Test
    fun `opening the preview of a known trial feed refreshes it instead of adding another`() = runTest {
        val trialId = (repository.openPreview("https://example.com/feed.xml") as SubscribeResult.Added).feedId

        assertEquals(SubscribeResult.Added(trialId), repository.openPreview("https://example.com/feed.xml"))
        assertEquals(1, db.podcastDao().observeAllFeeds().first().size)
    }

    @Test
    fun `a feed with an empty image keeps the directory image across refreshes`() = runTest {
        served = feedWithoutImage(episodeImage = null)
        val feedId = (repository.openPreview("https://example.com/feed.xml", "https://dir.example/cover.jpg") as SubscribeResult.Added).feedId
        repository.refresh(feedId)
        repository.subscribeTrial(feedId)

        assertEquals("https://dir.example/cover.jpg", db.podcastDao().feed(feedId)!!.imageUrl)
        assertEquals("https://dir.example/cover.jpg", db.bookDao().booksOf(feedId).single().coverUrl)
    }

    @Test
    fun `a feed without an image of its own shows the image of the newest episode`() = runTest {
        served = feedWithoutImage(episodeImage = "https://example.com/episode.jpg")

        val feedId = subscribe()

        assertEquals("https://example.com/episode.jpg", db.podcastDao().feed(feedId)!!.imageUrl)
    }

    /** Like the feeds of the rbb stations: channel image elements present, but empty. */
    private fun feedWithoutImage(episodeImage: String?) = """
        <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel><title>No image</title>
        <itunes:image href=""/><image><url></url><title>No image</title></image>
        <item><title>A</title><guid>guid-A</guid><enclosure url="https://example.com/A.mp3" type="audio/mpeg"/>
        ${episodeImage?.let { "<itunes:image href=\"$it\"/>" }.orEmpty()}</item>
        </channel></rss>
    """.trimIndent()

    @Test
    fun `an opml entry turns a trial feed into a subscription`() = runTest {
        val trialId = (repository.openPreview("https://example.com/feed.xml") as SubscribeResult.Added).feedId

        repository.importOpml(listOf(OpmlFeed("Test", "https://example.com/feed.xml")), replace = false)

        assertEquals(listOf(trialId), repository.feeds.first().map { it.id })
        assertEquals(3, db.bookDao().booksOf(trialId).size)
    }

    @Test
    fun `an archived feed is missing from all lists but keeps its episodes and progress`() = runTest {
        val feedId = subscribe()
        val b = idOf(feedId, "B")
        listen(b, positionMs = 60_000, updatedAt = 100)

        repository.archive(feedId)

        assertTrue(repository.feeds.first().isEmpty())
        assertTrue(repository.latestEpisodes().first().isEmpty())
        assertTrue(repository.recentEpisodes().first().isEmpty())
        assertTrue(repository.continueListening(flowOf(listOf(b))).first().isEmpty())
        assertTrue(repository.subscribedByKey.first().isEmpty())
        assertTrue(repository.searchFeeds("Test").isEmpty())
        assertTrue(db.bookDao().searchRows(BookKind.EPISODE).isEmpty())
        assertEquals(listOf(feedId), repository.archivedFeeds.first().map { it.id })
        assertEquals(3, db.bookDao().booksOf(feedId).size)
        assertEquals(60_000L, db.bookDao().progress(b)!!.positionMs)
        // No more syncing.
        requested.clear()
        repository.refreshAll()
        assertEquals(emptyList<String>(), requested)
    }

    @Test
    fun `subscribing or previewing an archived feed asks instead of adding and reactivating brings it back`() = runTest {
        val feedId = subscribe()
        val b = idOf(feedId, "B")
        listen(b, positionMs = 60_000, updatedAt = 100)
        repository.archive(feedId)
        requested.clear()

        assertEquals(SubscribeResult.Archived(feedId, "Test-Podcast"), repository.subscribe("http://example.com/feed.xml"))
        assertEquals(SubscribeResult.Archived(feedId, "Test-Podcast"), repository.openPreview("https://example.com/feed.xml"))
        assertEquals(emptyList<String>(), requested)
        assertEquals(1, db.podcastDao().observeAllFeeds().first().size)

        served = feed("D" to "Fri, 31 Oct 2025 06:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT", "B" to "Wed, 29 Oct 2025 06:00:00 GMT")
        assertTrue(repository.reactivate(feedId))

        assertEquals(listOf(feedId), repository.feeds.first().map { it.id })
        assertTrue(repository.archivedFeeds.first().isEmpty())
        assertEquals(listOf("D", "A", "B"), repository.episodes(feedId).first().map { it.book.title })
        assertEquals(60_000L, db.bookDao().progress(b)!!.positionMs)
    }

    @Test
    fun `unsubscribing an archived feed removes it with its episodes`() = runTest {
        val feedId = subscribe()
        repository.archive(feedId)

        repository.unsubscribe(feedId)

        assertTrue(repository.archivedFeeds.first().isEmpty())
        assertTrue(db.bookDao().booksOf(feedId).isEmpty())
        assertTrue(repository.subscribe("https://example.com/feed.xml") is SubscribeResult.Added)
    }

    @Test
    fun `an opml entry reactivates an archived feed`() = runTest {
        val feedId = subscribe()
        repository.archive(feedId)

        val result = repository.importOpml(listOf(OpmlFeed("Test", "https://example.com/feed.xml")), replace = false)

        assertEquals(1, result.added)
        assertEquals(listOf(feedId), repository.feeds.first().map { it.id })
    }

    @Test
    fun `trial episodes report progress and downloads for the cleanup`() = runTest {
        val trialId = (repository.openPreview("https://example.com/feed.xml") as SubscribeResult.Added).feedId
        val a = idOf(trialId, "A")
        listen(a, positionMs = 600_000, updatedAt = 100, finished = true)
        db.podcastDao().queueDownload(idOf(trialId, "B"))

        val byTitle = repository.trialEpisodes.first().associateBy { it.bookId }

        assertEquals(listOf(trialId), repository.trialFeedIds.first())
        assertEquals(TrialEpisode(a, trialId, finished = true, hasProgress = true, downloaded = false), byTitle[a])
        assertEquals(true, byTitle[idOf(trialId, "B")]!!.downloaded)
        repository.forgetProgress(a)
        assertEquals(null, db.bookDao().progress(a))
    }

    @Test
    fun `recently added lists the newest episodes first without finished ones`() = runTest {
        val feedId = subscribe()
        listen(idOf(feedId, "B"), positionMs = 600_000, updatedAt = 100, finished = true)
        listen(idOf(feedId, "C"), positionMs = 30_000, updatedAt = 200)

        assertEquals(listOf("A", "C"), repository.recentEpisodes { now }.first().map { it.book.title })
        assertEquals(listOf("A"), repository.recentEpisodes(limit = 1) { now }.first().map { it.book.title })
    }

    @Test
    fun `recently added drops episodes published more than 30 days ago`() = runTest {
        subscribe()
        // 30 days back from here is 29 Oct, 00:00: B (06:00 that day) is still in, C (28 Oct) is not.
        val later = Instant.parse("2025-11-28T00:00:00Z").toEpochMilli()

        assertEquals(listOf("A", "B"), repository.recentEpisodes { later }.first().map { it.book.title })
    }

    @Test
    fun `recently added drops never started episodes behind a newer started or played one of the subscription`() = runTest {
        val feedId = subscribe()
        listen(idOf(feedId, "B"), positionMs = 30_000, updatedAt = 100)

        assertEquals(listOf("A", "B"), repository.recentEpisodes { now }.first().map { it.book.title })

        listen(idOf(feedId, "B"), positionMs = 600_000, updatedAt = 200, finished = true)

        assertEquals(listOf("A"), repository.recentEpisodes { now }.first().map { it.book.title })
    }

    @Test
    fun `recently added leaves out hidden episodes`() = runTest {
        val feedId = subscribe()

        val hidden = repository.recentEpisodes(hidden = flowOf(setOf(idOf(feedId, "A")))) { now }.first()

        assertEquals(listOf("B", "C"), hidden.map { it.book.title })
    }

    @Test
    fun `a cleared recently added row comes back with a newer episode, a hidden episode with undo`() = runTest {
        val queue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())
        val feedId = subscribe()
        val c = idOf(feedId, "C")
        val hidden = combine(queue.hidden, queue.recentHidden, queue.recentCleared) { x, y, z -> x + y + z }
        val recent = { repository.recentEpisodes(hidden) { now } }
        val continueTitles = suspend { repository.continueListening(queue.order).first().map { it.book.title } }
        try {
            queue.append(c)
            queue.hideFromRecent(c)
            assertEquals(listOf("A", "B"), recent().first().map { it.book.title })
            assertEquals("Continue listening keeps it", listOf("C"), continueTitles())
            queue.unhideFromRecent(c)
            assertEquals(listOf("A", "B", "C"), recent().first().map { it.book.title })

            queue.setRecentCleared(recent().first().map { it.book.id })
            assertTrue(recent().first().isEmpty())

            served = feed("D" to "Thu, 30 Oct 2025 18:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT")
            repository.refresh(feedId)
            assertEquals(listOf("D"), recent().first().map { it.book.title })
        } finally {
            // The DataStore outlives the test.
            queue.unhideFromRecent(c)
            queue.setRecentCleared(emptyList())
        }
    }

    @Test
    fun `an episode arriving after clearing appears even with an older date than the cleared ones`() = runTest {
        val queue = EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao())
        val recentlyAdded = RecentlyAdded(queue, repository)
        // The row counts its 30 days from the real time.
        val hour = 60 * 60 * 1000L
        val start = System.currentTimeMillis()
        fun date(ago: Long) = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(start - ago).atZone(ZoneOffset.UTC))
        served = feed("A" to date(hour), "B" to date(5 * hour))
        val feedId = subscribe()
        try {
            assertEquals(listOf("A", "B"), recentlyAdded.episodes.first().map { it.book.title })
            recentlyAdded.clear()
            assertTrue(recentlyAdded.episodes.first().isEmpty())

            // review3 Q6: the feed brings an episode dated before the newest cleared one; it was hidden by the date.
            served = feed("A" to date(hour), "Late" to date(3 * hour), "B" to date(5 * hour))
            repository.refresh(feedId)
            assertEquals(listOf("Late"), recentlyAdded.episodes.first().map { it.book.title })
        } finally {
            queue.setRecentCleared(emptyList())
        }
    }

    @Test
    fun `an episode dated in the future counts from when it appeared`() = runTest {
        val feedId = subscribe()
        served = feed("Soon" to "Fri, 01 Jan 2100 06:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT")
        val before = System.currentTimeMillis()
        repository.refresh(feedId)

        val soon = db.bookDao().booksOf(feedId).single { it.title == "Soon" }
        assertTrue(soon.addedAt in before..System.currentTimeMillis())
        // A second sync keeps the time it appeared instead of moving it up again.
        repository.refresh(feedId)
        assertEquals(soon.addedAt, db.bookDao().booksOf(feedId).single { it.title == "Soon" }.addedAt)
    }

    @Test
    fun `the new tab lists the newest episodes first including finished ones`() = runTest {
        val feedId = subscribe()
        listen(idOf(feedId, "B"), positionMs = 600_000, updatedAt = 100, finished = true)

        assertEquals(listOf("A", "B", "C"), repository.latestEpisodes().first().map { it.book.title })
        assertEquals(listOf("A", "B"), repository.latestEpisodes(limit = 2).first().map { it.book.title })
    }

    @Test
    fun `the new and starred tabs carry the start of the shownotes, other episode lists none`() = runTest {
        val notes = "<p>" + "Inhalt ".repeat(500) + "</p>"
        served = """<rss version="2.0"><channel><title>Test-Podcast</title><item><title>A</title><guid>guid-A</guid>""" +
            """<description><![CDATA[$notes]]></description><enclosure url="https://example.com/A.mp3" type="audio/mpeg"/></item></channel></rss>"""
        val feedId = subscribe()
        repository.setStarred(listOf(idOf(feedId, "A")), starred = true)

        assertEquals(notes.take(2_000), repository.latestEpisodes().first().single().book.description)
        assertEquals(notes.take(2_000), repository.starredEpisodes().first().single().book.description)
        assertEquals("", repository.recentEpisodes { now }.first().single().book.description)
    }

    @Test
    fun `refresh keeps started episodes the feed no longer lists and drops the rest`() = runTest {
        val feedId = subscribe()
        listen(idOf(feedId, "B"), positionMs = 60_000, updatedAt = 100)
        val ids = db.bookDao().booksOf(feedId).associate { it.title to it.bookId }
        served = feed("D" to "Fri, 31 Oct 2025 06:00:00 GMT")

        val result = repository.refresh(feedId)
        // All three listed episodes are gone at once: the sweep waits for the next sync to confirm (review G3).
        repository.refresh(feedId)

        assertEquals(1, result!!.newEpisodeIds.size)
        val titles = repository.episodes(feedId).first().map { it.book.title }
        assertEquals(listOf("D", "B"), titles)
        assertEquals("a started episode keeps its row and id", ids.getValue("B"), db.bookDao().booksOf(feedId).single { it.title == "B" }.bookId)
        assertNotNull(db.bookDao().progress(ids.getValue("B")))
    }

    @Test
    fun `refresh keeps downloaded episodes the feed no longer lists`() = runTest {
        val feedId = subscribe()
        db.podcastDao().queueDownload(idOf(feedId, "C"))
        served = feed("D" to "Fri, 31 Oct 2025 06:00:00 GMT")

        repository.refresh(feedId)
        repository.refresh(feedId)

        assertEquals(setOf("C", "D"), repository.episodes(feedId).first().map { it.book.title }.toSet())
    }

    @Test
    fun `refresh keeps queued episodes the feed no longer lists`() = runTest {
        val feedId = subscribe()
        val queued = idOf(feedId, "C")
        EpisodeQueue(ApplicationProvider.getApplicationContext(), db.bookDao()).append(queued)
        served = feed("D" to "Fri, 31 Oct 2025 06:00:00 GMT")

        repository.refresh(feedId)
        repository.refresh(feedId)

        assertEquals(setOf("C", "D"), repository.episodes(feedId).first().map { it.book.title }.toSet())
        assertEquals("the queue keeps pointing at it", queued, db.bookDao().booksOf(feedId).single { it.title == "C" }.bookId)
    }

    @Test
    fun `a feed without episodes never sweeps`() = runTest {
        val feedId = subscribe()
        served = feed()

        repository.refresh(feedId)
        repository.refresh(feedId)

        assertEquals(setOf("A", "B", "C"), repository.episodes(feedId).first().map { it.book.title }.toSet())
    }

    @Test
    fun `a feed losing more than half waits one sync, then a recovered feed keeps everything`() = runTest {
        val feedId = subscribe()
        val full = served
        served = feed("A" to "Wed, 29 Oct 2025 06:00:00 GMT")

        repository.refresh(feedId)
        assertEquals("postponed", setOf("A", "B", "C"), repository.episodes(feedId).first().map { it.book.title }.toSet())

        served = full
        repository.refresh(feedId)
        repository.refresh(feedId)
        assertEquals(setOf("A", "B", "C"), repository.episodes(feedId).first().map { it.book.title }.toSet())
    }

    @Test
    fun `a feed coming back shrunk after an empty sync still waits one sync`() = runTest {
        val feedId = subscribe()
        served = feed()
        repository.refresh(feedId)
        served = feed("A" to "Wed, 29 Oct 2025 06:00:00 GMT")

        repository.refresh(feedId)
        assertEquals("postponed", setOf("A", "B", "C"), repository.episodes(feedId).first().map { it.book.title }.toSet())

        repository.refresh(feedId)
        assertEquals("confirmed", setOf("A"), repository.episodes(feedId).first().map { it.book.title }.toSet())
    }

    @Test
    fun `a feed losing at most half sweeps right away`() = runTest {
        val feedId = subscribe()
        served = feed("A" to "Wed, 29 Oct 2025 06:00:00 GMT", "B" to "Tue, 28 Oct 2025 06:00:00 GMT")

        repository.refresh(feedId)

        assertEquals(setOf("A", "B"), repository.episodes(feedId).first().map { it.book.title }.toSet())
    }

    @Test
    fun `a failed refresh changes nothing`() = runTest {
        val feedId = subscribe()
        served = null
        assertEquals(null, repository.refresh(feedId))
        served = "<rss><channel>"
        assertEquals(null, repository.refresh(feedId))

        assertEquals(3, repository.episodes(feedId).first().size)
    }

    @Test
    fun `refreshing all reports new episodes per feed and respects the notification switch`() = runTest {
        val feedId = subscribe()
        served = feed("D" to "Fri, 31 Oct 2025 06:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT")

        val summary = repository.refreshAll()

        assertTrue(summary.ok)
        assertEquals(1, summary.newCount)
        val news = summary.newEpisodes.single()
        assertEquals(feedId, news.feedId)
        assertTrue(news.notify)

        repository.setNotifyNew(feedId, false)
        served = feed("E" to "Sat, 01 Nov 2025 06:00:00 GMT", "D" to "Fri, 31 Oct 2025 06:00:00 GMT")
        assertEquals(false, repository.refreshAll().newEpisodes.single().notify)
    }

    @Test
    fun `refreshing all reports a failure and counts nothing for an unreachable feed`() = runTest {
        subscribe()
        served = null

        val summary = repository.refreshAll()

        assertEquals(false, summary.ok)
        assertEquals(0, summary.newCount)
    }

    @Test
    fun `an episode keeps its id and first-seen date across refreshes`() = runTest {
        served = feed("A" to "")
        val feedId = subscribe()
        val before = db.bookDao().booksOf(feedId).single()

        repository.refresh(feedId)
        val after = db.bookDao().booksOf(feedId).single()

        assertEquals(before.bookId, after.bookId)
        assertEquals(before.addedAt, after.addedAt)
    }

    @Test
    fun `unsubscribing removes episodes and progress`() = runTest {
        val feedId = subscribe()
        val id = idOf(feedId, "A")
        listen(id, 1_000, 1)

        repository.unsubscribe(feedId)

        assertTrue(db.bookDao().booksOf(feedId).isEmpty())
        assertEquals(null, db.bookDao().progress(id))
        assertTrue(repository.feeds.first().isEmpty())
    }

    @Test
    fun `the next episode follows in the order of the podcast`() = runTest {
        val feedId = subscribe()
        val (a, b, c) = listOf("A", "B", "C").map { idOf(feedId, it) }

        assertEquals(b, repository.autoNextAfter(c))
        assertEquals(a, repository.autoNextAfter(b))
        assertEquals(null, repository.autoNextAfter(a))
    }

    @Test
    fun `newest first reverses the order and finished episodes are skipped`() = runTest {
        val feedId = subscribe()
        val (a, b, c) = listOf("A", "B", "C").map { idOf(feedId, it) }
        repository.setNewestFirst(feedId, true)
        listen(b, positionMs = 600_000, updatedAt = 1, finished = true)

        assertEquals("B is finished", c, repository.autoNextAfter(a))
        assertEquals(null, repository.autoNextAfter(c))
    }

    @Test
    fun `marking all as played finishes the open episodes and keeps the speed`() = runTest {
        val feedId = subscribe()
        val (a, b, c) = listOf("A", "B", "C").map { idOf(feedId, it) }
        listen(a, positionMs = 600_000, updatedAt = 1, finished = true)
        db.bookDao().upsertProgress(BookProgressEntity(b, 60_000, 600_000, finished = false, speed = 1.5f, updatedAt = 2))

        assertEquals("A was already finished", 2, repository.setAllPlayed(feedId))

        listOf(a, b, c).forEach { assertEquals(true, db.bookDao().progress(it)!!.finished) }
        assertEquals(600_000, db.bookDao().progress(c)!!.positionMs)
        assertEquals(1.5f, db.bookDao().progress(b)!!.speed)
        assertEquals(0, repository.setAllPlayed(feedId))
        assertEquals(emptyList<String>(), repository.continueListening().first().map { it.book.title })
    }

    @Test
    fun `marking several as played can be undone to the exact state before`() = runTest {
        val feedId = subscribe()
        val (a, b, c) = listOf("A", "B", "C").map { idOf(feedId, it) }
        db.bookDao().upsertProgress(BookProgressEntity(b, 60_000, 600_000, finished = false, speed = 1.5f, updatedAt = 2))

        val undo = repository.setPlayed(listOf(b, c), played = true)

        assertEquals(true, db.bookDao().progress(b)!!.finished)
        assertEquals(true, db.bookDao().progress(c)!!.finished)
        assertEquals(null, db.bookDao().progress(a))

        undo()

        val restored = db.bookDao().progress(b)!!
        assertEquals(60_000, restored.positionMs)
        assertEquals(false, restored.finished)
        assertEquals(1.5f, restored.speed)
        assertTrue("newer than the marking", restored.updatedAt > 2)
        assertEquals("never started again", null, db.bookDao().progress(c))
    }

    @Test
    fun `marking several as played keeps the day an already played one was finished`() = runTest {
        val feedId = subscribe()
        val (a, b) = listOf("A", "B").map { idOf(feedId, it) }
        db.bookDao().upsertProgress(BookProgressEntity(a, 600_000, 600_000, finished = true, updatedAt = 5, finishedAt = 3))

        repository.setPlayed(listOf(a, b), played = true)

        // review5 P25: A counted as played today, for the statistics and "delete played after N days".
        val played = db.bookDao().progress(a)!!
        assertEquals(3L, played.finishedAt)
        assertEquals(5L, played.updatedAt)
        assertTrue(db.bookDao().progress(b)!!.finishedAt!! > 5)
    }

    @Test
    fun `nothing is queued when queueing the next episode is off`() = runTest {
        val feedId = subscribe()
        repository.setContinuous(feedId, false)

        assertEquals(null, repository.autoNextAfter(idOf(feedId, "C")))
    }

    private suspend fun stateOf(bookId: Long) = db.podcastDao().trackOf(bookId)!!.downloadState

    @Test
    fun `download marks list episodes with a download and count the finished ones per feed`() = runTest {
        val feedId = subscribe()
        val (a, b, c) = listOf("A", "B", "C").map { idOf(feedId, it) }
        val dao = db.podcastDao()
        dao.queueDownload(a)
        dao.markDownloadRunning(a)
        dao.markDownloadDone(a, "/files/episode-$a.mp3", 1234)
        dao.queueDownload(b)

        assertEquals(mapOf(a to TrackDownload.DONE, b to TrackDownload.QUEUED), repository.episodeDownloadStates().first())
        assertEquals(mapOf(feedId to 1), repository.downloadedEpisodeCounts().first())
        assertEquals(TrackDownload.NONE, stateOf(c))
    }

    @Test
    fun `a refresh keeps the download of an episode whose file address is unchanged`() = runTest {
        val feedId = subscribe()
        val a = idOf(feedId, "A")
        val dao = db.podcastDao()
        dao.queueDownload(a)
        dao.markDownloadRunning(a)
        dao.markDownloadDone(a, "/files/episode-$a.mp3", 1234)

        repository.refresh(feedId)

        val track = dao.trackOf(a)!!
        assertEquals(TrackDownload.DONE, track.downloadState)
        assertEquals("/files/episode-$a.mp3", track.filePath)
        assertEquals(1234, track.fileSize)
    }

    @Test
    fun `a new file address of the same episode keeps its download and only the address changes`() = runTest {
        val feedId = subscribe()
        val a = idOf(feedId, "A")
        val dao = db.podcastDao()
        dao.queueDownload(a)
        dao.markDownloadRunning(a)
        dao.markDownloadDone(a, "/files/old.mp3", 1)
        // E.g. a token that changes on every fetch.
        served = served!!.replace("https://example.com/A.mp3", "https://example.com/A.mp3?token=2")

        repository.refresh(feedId)

        val track = dao.trackOf(a)!!
        assertEquals("https://example.com/A.mp3?token=2", track.remoteFileId)
        assertEquals(TrackDownload.DONE, track.downloadState)
        assertEquals("/files/old.mp3", track.filePath)
        assertEquals(1, track.fileSize)
    }

    @Test
    fun `a failed download starts over with a new file address`() = runTest {
        val feedId = subscribe()
        val a = idOf(feedId, "A")
        val dao = db.podcastDao()
        dao.queueDownload(a)
        dao.markDownloadRunning(a)
        dao.markDownloadFailed(a, DownloadFailure.NOT_FOUND)
        served = served!!.replace("https://example.com/A.mp3", "https://example.com/A-new.mp3")

        repository.refresh(feedId)

        val track = dao.trackOf(a)!!
        assertEquals("https://example.com/A-new.mp3", track.remoteFileId)
        assertEquals(TrackDownload.NONE, track.downloadState)
        assertEquals(null, track.downloadFailure)
    }

    @Test
    fun `the reason of a failed download is kept until it is retried or removed and syncs do not touch it`() = runTest {
        val feedId = subscribe()
        val a = idOf(feedId, "A")
        val dao = db.podcastDao()
        assertEquals(null, repository.downloadFailure(a).first())
        dao.queueDownload(a)
        dao.markDownloadRunning(a)
        dao.markDownloadFailed(a, DownloadFailure.NOT_FOUND)
        assertEquals(DownloadFailure.NOT_FOUND, repository.downloadFailure(a).first())

        // Same address: the sync leaves the failed state and its reason alone.
        repository.refresh(feedId)
        assertEquals(DownloadFailure.NOT_FOUND, repository.downloadFailure(a).first())

        // Retrying clears it; a finished download has none.
        assertEquals(1, dao.queueDownload(a))
        assertEquals(null, dao.trackOf(a)!!.downloadFailure)
        dao.markDownloadRunning(a)
        dao.markDownloadFailed(a, DownloadFailure.SERVER)
        dao.markDownloadRemoved(a)
        assertEquals(null, dao.trackOf(a)!!.downloadFailure)
        assertEquals(null, repository.downloadFailure(a).first())
    }

    @Test
    fun `the automatic download takes the newest unheard episodes after the last heard one and leaves removed ones alone`() = runTest {
        served = feed(
            "E" to "Fri, 31 Oct 2025 06:00:00 GMT", "D" to "Thu, 30 Oct 2025 06:00:00 GMT", "C" to "Wed, 29 Oct 2025 06:00:00 GMT",
            "B" to "Tue, 28 Oct 2025 06:00:00 GMT", "A" to "Mon, 27 Oct 2025 06:00:00 GMT",
        )
        val feedId = subscribe()
        val (e, d, c, b) = listOf("E", "D", "C", "B").map { idOf(feedId, it) }
        val dao = db.podcastDao()
        listen(b, positionMs = 600_000, updatedAt = 1, finished = true)
        dao.queueDownload(c)
        dao.markDownloadRemoved(c)

        dao.queueLatestUnheard(feedId, 3)

        assertEquals(TrackDownload.QUEUED, stateOf(e))
        assertEquals(TrackDownload.QUEUED, stateOf(d))
        assertEquals("removed by the user", TrackDownload.REMOVED, stateOf(c))
        assertEquals("finished", TrackDownload.NONE, stateOf(b))
        assertEquals("older than the last heard one", TrackDownload.NONE, stateOf(idOf(feedId, "A")))
        assertEquals("newest queued first", e, dao.nextQueuedDownload()!!.bookId)
    }

    @Test
    fun `the automatic download leaves the backlog alone once the newest episode is heard`() = runTest {
        served = feed(
            "C" to "Wed, 29 Oct 2025 06:00:00 GMT", "B" to "Tue, 28 Oct 2025 06:00:00 GMT", "A" to "Mon, 27 Oct 2025 06:00:00 GMT",
        )
        val feedId = subscribe()
        val (c, b, a) = listOf("C", "B", "A").map { idOf(feedId, it) }
        listen(c, positionMs = 600_000, updatedAt = 1, finished = true)

        assertEquals(0, db.podcastDao().queueLatestUnheard(feedId, 3))
        assertEquals(TrackDownload.NONE, stateOf(b))
        assertEquals(TrackDownload.NONE, stateOf(a))
    }

    @Test
    fun `newest only removes older automatic downloads once a newer one is done but keeps manual and started ones`() = runTest {
        served = feed(
            "D" to "Thu, 30 Oct 2025 06:00:00 GMT", "C" to "Wed, 29 Oct 2025 06:00:00 GMT",
            "B" to "Tue, 28 Oct 2025 06:00:00 GMT", "A" to "Mon, 27 Oct 2025 06:00:00 GMT",
        )
        val feedId = subscribe()
        val (d, c, b, a) = listOf("D", "C", "B", "A").map { idOf(feedId, it) }
        val dao = db.podcastDao()
        dao.queueLatestUnheard(feedId, 3)
        dao.queueDownload(a)
        for (id in listOf(c, b, a)) {
            dao.markDownloadRunning(id)
            dao.markDownloadDone(id, "/x/episode-$id.mp3", 100)
        }
        listen(b, positionMs = 60_000, updatedAt = 1, finished = false)

        // The newest one is still downloading: nothing goes.
        assertEquals(emptyList<Long>(), dao.supersededAutomaticDownloads(feedId))

        dao.markDownloadRunning(d)
        dao.markDownloadDone(d, "/x/episode-$d.mp3", 100)

        // C automatic and never started; B started, A manual.
        assertEquals(listOf(c), dao.supersededAutomaticDownloads(feedId))
    }

    @Test
    fun `removing a queued or finished download is remembered and manual download works again`() = runTest {
        val feedId = subscribe()
        val a = idOf(feedId, "A")
        val dao = db.podcastDao()
        assertEquals(1, dao.queueDownload(a))
        assertEquals(0, dao.queueDownload(a))

        dao.markDownloadRemoved(a)
        assertEquals(TrackDownload.REMOVED, stateOf(a))
        dao.queueLatestUnheard(feedId, 3)
        assertEquals("the automation does not bring it back", TrackDownload.REMOVED, stateOf(a))
        assertEquals(1, dao.queueDownload(a))
    }

    @Test
    fun `a show from ARD Sounds is subscribed by its link and refreshed over graphql`() = runTest {
        val feedId = (repository.subscribe("https://www.ardsounds.de/sendung/radio-tatort/urn:ard:show:abc/") as SubscribeResult.Added).feedId

        val feed = db.podcastDao().feed(feedId)!!
        assertEquals("ardsounds:urn:ard:show:abc", feed.url)
        assertEquals("Radio Tatort", feed.title)
        assertEquals("ARD", feed.author)
        assertEquals(listOf("Fall 2", "Fall 1"), repository.episodes(feedId).first().map { it.book.title })
        assertEquals("https://dl.example/Fall 2.mp3", db.bookDao().tracks(idOf(feedId, "Fall 2")).single().remoteFileId)
        assertEquals(listOf("https://api.ardaudiothek.de/graphql"), requested)
        assertEquals(SubscribeResult.AlreadySubscribed(feedId), repository.subscribe("ardsounds:urn:ard:show:abc"))
        // Also by its title: the directories know the show's RSS feed, mostly under another address than ARD Sounds names.
        assertEquals(
            mapOf("ardsounds:urn:ard:show:abc" to feedId, "title:radio tatort" to feedId),
            repository.subscribedByKey.first(),
        )

        ardServed = show("Fall 3", "Fall 2", "Fall 1")
        val result = repository.refresh(feedId)!!

        assertEquals(listOf(idOf(feedId, "Fall 3")), result.newEpisodeIds)
    }

    @Test
    fun `a show from ARD Sounds also counts as subscribed under its public rss feed, unless that one is subscribed itself`() = runTest {
        ardServed = show("Fall 1").replace(""""title":"Radio Tatort",""", """"title":"Radio Tatort","feedUrl":"https://www.feeds.example/tatort.xml",""")
        val ard = (repository.subscribe("ardsounds:urn:ard:show:abc") as SubscribeResult.Added).feedId

        assertEquals("https://www.feeds.example/tatort.xml", db.podcastDao().feed(ard)!!.publicFeedUrl)
        // The charts write the feed differently (no www., http): the directory key is the same.
        assertEquals(
            mapOf("ardsounds:urn:ard:show:abc" to ard, "feeds.example/tatort.xml" to ard, "title:radio tatort" to ard),
            repository.subscribedByKey.first(),
        )

        val rss = (repository.subscribe("https://feeds.example/tatort.xml") as SubscribeResult.Added).feedId

        assertEquals(rss, repository.subscribedByKey.first()["feeds.example/tatort.xml"])
        assertEquals(ard, repository.subscribedByKey.first()["ardsounds:urn:ard:show:abc"])
        // An RSS subscription is never listed by its title.
        assertEquals(ard, repository.subscribedByKey.first()["title:radio tatort"])
        assertEquals(null, repository.subscribedByKey.first()["title:test podcast"])
    }

    @Test
    fun `syncing all fetches several feeds at once but never more than the limit`() = runTest {
        val feedIds = (1..6).map { (repository.subscribe("https://example.com/feed$it.xml") as SubscribeResult.Added).feedId }
        served = feed("New" to "Fri, 31 Oct 2025 06:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT")
        val inFlight = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        duringFetch = {
            most.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            Thread.sleep(200)
            inFlight.decrementAndGet()
        }

        val summary = repository.refreshAll()

        assertTrue("at most ${most.get()} at once", most.get() in 2..4)
        assertTrue(summary.ok)
        // Every subscription adopted its own result.
        assertEquals(feedIds.toSet(), summary.newEpisodes.map { it.feedId }.toSet())
        feedIds.forEach { id -> assertTrue(db.bookDao().booksOf(id).any { it.title == "New" }) }
    }

    @Test
    fun `one feed that cannot be read does not fail the sync of the others`() = runTest {
        val good = (repository.subscribe("https://example.com/good.xml") as SubscribeResult.Added).feedId
        val bad = (repository.subscribe("https://example.com/bad.xml") as SubscribeResult.Added).feedId
        served = feed("New" to "Fri, 31 Oct 2025 06:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT")
        // An attribute with an undeclared prefix makes the XML parser throw a plain RuntimeException (review5 P3).
        servedOverrides["https://example.com/bad.xml"] =
            """<rss version="2.0"><channel><title>Bad</title><item><title>X</title><enclosure url="https://example.com/x.mp3" foo:bar="1"/></item></channel></rss>"""

        val summary = repository.refreshAll()

        assertEquals(false, summary.ok)
        assertEquals(false, summary.allFailed)
        assertEquals(setOf(good), summary.newEpisodes.map { it.feedId }.toSet())
        assertTrue(db.bookDao().booksOf(good).any { it.title == "New" })
        assertEquals(1, db.podcastDao().feed(bad)!!.failedRefreshes)
        assertEquals(FeedError.NOT_A_FEED, db.podcastDao().feed(bad)!!.lastError)
    }

    @Test
    fun `a sync with new content does not rewrite the files of downloaded or unavailable episodes`() = runTest {
        val feedId = subscribe()
        // A downloaded automatically, B no longer available, C known to another source by an item id (review5 P27).
        val (a, b, c) = listOf("A", "B", "C").map { idOf(feedId, it) }
        db.bookDao().queueBookDownload(a)
        db.bookDao().markBookTrackRunning(a, 0)
        db.bookDao().markBookTrackDone(a, 0, "/data/a.mp3", 1_000)
        db.openHelper.writableDatabase.execSQL("UPDATE book_tracks SET autoDownload = 1 WHERE bookId = $a")
        db.bookDao().setTrackUnavailable(b, 0, since = 5)
        db.openHelper.writableDatabase.execSQL("UPDATE book_tracks SET remoteItemId = 'item-c' WHERE bookId = $c")
        served = feed(
            "New" to "Fri, 31 Oct 2025 06:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT", "B" to "Wed, 29 Oct 2025 06:00:00 GMT",
            "C" to "Tue, 28 Oct 2025 06:00:00 GMT",
        )
        seam.clearStatements()

        repository.refresh(feedId)!!

        assertEquals(emptyList<String>(), seam.statements.filter { it.startsWith("UPDATE book_tracks") })
        assertEquals(1, seam.statements.count { it.startsWith("INSERT") && it.contains("book_tracks") })
        assertTrue(db.bookDao().tracks(a).single().autoDownload)
    }

    @Test
    fun `a database error fails the sync instead of marking every subscription as not a feed`() = runTest {
        val first = (repository.subscribe("https://example.com/first.xml") as SubscribeResult.Added).feedId
        val second = (repository.subscribe("https://example.com/second.xml") as SubscribeResult.Added).feedId
        served = feed("New" to "Fri, 31 Oct 2025 06:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT")
        // A real database error while the new episodes are written, like a full disk (review5 P3, 8.12).
        db.openHelper.writableDatabase.execSQL(
            "CREATE TEMP TRIGGER full_disk BEFORE INSERT ON books BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END",
        )

        val thrown = runCatching { repository.refreshAll() }.exceptionOrNull()

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER full_disk")
        assertTrue("$thrown", thrown is SQLException)
        listOf(first, second).forEach { feedId ->
            val feed = db.podcastDao().feed(feedId)!!
            assertEquals(0, feed.failedRefreshes)
            assertEquals(null, feed.lastError)
        }
    }

    @Test
    fun `two syncs of the same feed fetch it one after the other, the later one with what the earlier stored`() = runTest {
        val feedId = subscribe()
        served = feed("New" to "Fri, 31 Oct 2025 06:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT")
        val inFlight = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        duringFetch = {
            most.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            Thread.sleep(200)
            inFlight.decrementAndGet()
        }

        // The periodic job and pull to refresh, say.
        val results = listOf(
            async(Dispatchers.Default) { repository.refreshAll() },
            async(Dispatchers.Default) { repository.refresh(feedId) },
        ).awaitAll()

        assertEquals(1, most.get())
        assertEquals(2, requested.count { it == "https://example.com/feed.xml" } - 1)
        // The new episode is new once, for whichever came first.
        val summary = results[0] as PodcastRefreshSummary
        val single = results[1] as RefreshResult
        assertEquals(1, summary.newEpisodes.sumOf { it.episodeIds.size } + single.newEpisodeIds.size)
        assertEquals(1, db.bookDao().booksOf(feedId).count { it.title == "New" })
    }

    @Test
    fun `a fetch of the old address is dropped when the subscription moves meanwhile`() = runTest {
        val feedId = subscribe()
        served = feed("Old source" to "Fri, 31 Oct 2025 06:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT")
        duringFetch = {
            duringFetch = {}
            kotlinx.coroutines.runBlocking {
                val feed = db.podcastDao().feed(feedId)!!
                db.podcastDao().upsertFeed(feed.copy(url = "https://example.com/moved.xml", etag = null, lastModified = null))
            }
        }

        assertEquals(emptyList<Long>(), repository.refresh(feedId)!!.newEpisodeIds)
        assertTrue(db.bookDao().booksOf(feedId).none { it.title == "Old source" })

        // The next sync fetches the new address and adopts it.
        repository.refresh(feedId)
        assertEquals("https://example.com/moved.xml", requested.last())
        assertTrue(db.bookDao().booksOf(feedId).any { it.title == "Old source" })
    }

    @Test
    fun `a paused subscription is left out of syncing all and only its own refresh fetches it`() = runTest {
        val feedId = subscribe()
        repository.setKeepUpdated(feedId, false)
        served = feed("New" to "Fri, 31 Oct 2025 06:00:00 GMT", "A" to "Thu, 30 Oct 2025 06:00:00 GMT")
        requested.clear()

        val summary = repository.refreshAll()

        assertTrue(requested.isEmpty())
        assertTrue(summary.ok && !summary.allFailed && summary.newEpisodes.isEmpty())
        assertTrue(db.bookDao().booksOf(feedId).none { it.title == "New" })
        assertTrue(repository.feed(feedId).first()!!.isPaused)

        val own = repository.refresh(feedId)!!
        assertEquals(listOf(idOf(feedId, "New")), own.newEpisodeIds)

        repository.setKeepUpdated(feedId, true)
        served = feed("Newer" to "Sat, 01 Nov 2025 06:00:00 GMT", "New" to "Fri, 31 Oct 2025 06:00:00 GMT")
        val resumed = repository.refreshAll()
        assertEquals(listOf(idOf(feedId, "Newer")), resumed.newEpisodes.single().episodeIds)
    }

    @Test
    fun `a paused subscription that was never synced is fetched once with the others`() = runTest {
        db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "restored", url = "https://example.com/feed.xml", title = "Restored", keepUpdated = false))

        repository.refreshAll()

        assertEquals(3, db.bookDao().booksOf("restored").size)
        requested.clear()
        repository.refreshAll()
        assertTrue(requested.isEmpty())
    }

    @Test
    fun `a paused subscription shows no problem from an old failure streak`() = runTest {
        val feedId = subscribe()
        servedCode = 410
        repeat(FEED_PROBLEM_AFTER) { repository.refresh(feedId) }
        assertTrue(repository.feed(feedId).first()!!.hasProblem)

        repository.setKeepUpdated(feedId, false)

        assertEquals(false, repository.feed(feedId).first()!!.hasProblem)
    }

    @Test
    fun `refreshing only the stale feeds does not count a lost connection against them`() = runTest {
        val stale = subscribe()
        val current = (repository.subscribe("ardsounds:urn:ard:show:abc") as SubscribeResult.Added).feedId
        served = null
        requested.clear()

        val summary = repository.refreshAll { it.feedId == stale }

        assertTrue(summary.allFailed)
        assertEquals(0, db.podcastDao().feed(stale)!!.failedRefreshes)
        assertEquals(null, db.podcastDao().feed(stale)!!.lastError)
        // Only the part was queried.
        assertTrue(requested.none { it.contains("api.ardaudiothek.de") })
        assertNotNull(db.podcastDao().feed(current))

        // If something gets through, it's the feed's fault: that counts.
        val both = repository.refreshAll()
        assertEquals(false, both.allFailed)
        assertEquals(1, db.podcastDao().feed(stale)!!.failedRefreshes)
    }

    @Test
    fun `a broken ARD Sounds answer fails only its own shows`() = runTest {
        val rss = subscribe()
        val ard = (repository.openPreview("ardsounds:urn:ard:show:abc") as SubscribeResult.Added).feedId
        repository.subscribeTrial(ard)

        ardServed = """{"data":{"show":{"items":{"nodes":"changed"}}}}"""
        val summary = repository.refreshAll()

        assertEquals(false, summary.ok)
        assertEquals(null, repository.refresh(ard))
        assertNotNull(repository.refresh(rss))
        assertEquals(2, db.bookDao().booksOf(ard).size)
        ardServed = """{"data":{"show":null}}"""
        assertEquals(SubscribeResult.NotAFeed, repository.subscribe("ardsounds:urn:ard:show:gone"))
    }

    @Test
    fun `ARD Sounds shows go into opml as rss bridge feeds and come back as ARD Sounds subscriptions`() = runTest {
        subscribe()
        val ard = (repository.subscribe("ardsounds:urn:ard:show:abc") as SubscribeResult.Added).feedId
        val bridgeFeed = OpmlFeed(
            "Radio Tatort",
            "https://bridge.example/rss/?action=display&bridge=ARDAudiothekBridge&path=urn%3Aard%3Ashow%3Aabc&format=Atom",
        )

        val exported = Opml.parse(repository.exportOpml("Subscriptions", "Mon, 2 Nov 2026 14:10:40 +0100", "https://bridge.example/rss/").byteInputStream())
        val withoutBridge = Opml.parse(repository.exportOpml("Subscriptions", "Mon, 2 Nov 2026 14:10:40 +0100", rssBridge = null).byteInputStream())

        assertEquals(listOf(bridgeFeed, OpmlFeed("Test-Podcast", "https://example.com/feed.xml")), exported)
        assertEquals(listOf(OpmlFeed("Test-Podcast", "https://example.com/feed.xml")), withoutBridge)
        // The own file back: nothing new, the show stays the same subscription.
        assertEquals(OpmlImportResult(added = 0, skipped = 2, removed = 0), repository.importOpml(exported, replace = true))
        assertTrue(ard in db.podcastDao().feeds().map { it.feedId })

        // A file without ARD shows (exported without bridge) doesn't replace them; one with other shows does.
        repository.importOpml(withoutBridge, replace = true)
        assertTrue(ard in db.podcastDao().feeds().map { it.feedId })
        repository.importOpml(withoutBridge + OpmlFeed("Andere", "ardsounds:urn:ard:show:xyz"), replace = true)
        assertTrue(ard !in db.podcastDao().feeds().map { it.feedId })
        // A bridge address recreates it.
        repository.importOpml(listOf(bridgeFeed), replace = false)
        assertEquals("ardsounds:urn:ard:show:abc", db.podcastDao().feeds().single { it.title == "Radio Tatort" }.url)
    }

    @Test
    fun `descriptions keep their html and doubly escaped markup is resolved`() {
        assertEquals("<p>Hello <b>world</b></p>", " <p>Hello <b>world</b></p>\n".toDescriptionHtml())
        assertEquals("<p>Hello <b>world</b></p>", "&lt;p&gt;Hello &lt;b&gt;world&lt;/b&gt;&lt;/p&gt;".toDescriptionHtml())
        assertEquals("Tom &amp; Jerry", "Tom &amp; Jerry".toDescriptionHtml())
    }

    private companion object {
        /** ARD Sounds response for a show with the episodes [titles], newest first. */
        fun show(vararg titles: String): String = buildString {
            append("""{"data":{"show":{"id":"9","coreId":"urn:ard:show:abc","title":"Radio Tatort","description":"Krimis",""")
            append(""""publicationService":{"title":"ARD"},"items":{"nodes":[""")
            titles.forEachIndexed { index, title ->
                if (index > 0) append(',')
                append("""{"coreId":"urn:ard:publication:$title","title":"$title","publishDate":"2026-10-${20 - index}T10:00:00+02:00","duration":600,""")
                append(""""audios":[{"url":"https://dl.example/$title.mp3","downloadUrl":"https://dl.example/$title.mp3","allowDownload":true,"mimeType":"audio/mp3"}]}""")
            }
            append("]}}}}")
        }

        fun feed(vararg episodes: Pair<String, String>): String = buildString {
            append("""<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel><title>Test-Podcast</title>""")
            episodes.forEach { (title, date) ->
                append("<item><title>$title</title><guid>guid-$title</guid>")
                if (date.isNotEmpty()) append("<pubDate>$date</pubDate>")
                append("""<enclosure url="https://example.com/$title.mp3" type="audio/mpeg"/><itunes:duration>10:00</itunes:duration></item>""")
            }
            append("</channel></rss>")
        }
    }
}
