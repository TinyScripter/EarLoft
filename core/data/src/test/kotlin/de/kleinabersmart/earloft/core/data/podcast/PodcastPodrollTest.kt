package de.kleinabersmart.earloft.core.data.podcast

import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.RaceSeam
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.database.entity.PodrollEntity
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import de.kleinabersmart.earloft.core.network.podcast.directory.DirectoryPodcast
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** Recommendations of the podcaster (`podcast:podroll`, concept 12.10): looked up only on the info page. */
@RunWith(RobolectricTestRunner::class)
class PodcastPodrollTest {

    private lateinit var seam: RaceSeam
    private lateinit var db: EarLoftDatabase

    /** Feed bodies by address; a missing address is unreachable, [gone] answers 404. */
    private val served = mutableMapOf<String, String>()
    private val gone = mutableSetOf<String>()
    private val forbidden = mutableSetOf<String>()
    private val requested = mutableListOf<String>()

    private var indexOn = false
    private var now = 1_000_000_000_000L
    private val index = mutableMapOf<String, DirectoryPodcast>()
    private val asked = mutableListOf<String>()

    private lateinit var podroll: PodcastPodroll

    @Before
    fun setUp() {
        seam = RaceSeam.inMemory(ApplicationProvider.getApplicationContext())
        db = seam.db
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                synchronized(requested) { requested += url }
                val code = when (url) {
                    in gone -> 404
                    in forbidden -> 403
                    else -> 200
                }
                val body = if (code != 200) "" else served[url] ?: throw IOException("offline")
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("OK")
                    .body(body.toResponseBody("application/rss+xml".toMediaType())).build()
            }
            .build()
        podroll = PodcastPodroll(
            db.podcastDao(),
            PodcastFeedApi(client),
            indexEnabled = { indexOn },
            byGuid = { guid ->
                synchronized(asked) { asked += guid }
                index[guid]
            },
            now = { now },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun feed(title: String, author: String = "", image: String? = null, guid: String? = null) = """
        <rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:podcast="https://podcastindex.org/namespace/1.0"><channel>
          <title>$title</title><itunes:author>$author</itunes:author>
          ${image?.let { "<itunes:image href=\"$it\"/>" }.orEmpty()}
          ${guid?.let { "<podcast:guid>$it</podcast:guid>" }.orEmpty()}
        </channel></rss>
    """.trimIndent()

    private suspend fun store(vararg items: Pair<String?, String?>) {
        db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = FEED, url = "https://own.example/feed", title = "Own"))
        db.podcastDao().replacePodroll(FEED, items.mapIndexed { index, (guid, url) -> PodrollEntity(FEED, index, guid, url) })
    }

    @Test
    fun `with podcast index off the feeds are loaded, an entry with only an id waits until the index is on`() = runTest {
        store("g-a" to null, "g-b" to "https://b.example/feed", null to "https://c.example/feed")
        served["https://b.example/feed"] = feed("Bee", "B. Author", "https://b.example/cover.jpg")
        served["https://c.example/feed"] = feed("")

        podroll.resolve(FEED)

        assertEquals(
            listOf(
                DirectoryPodcast("Bee", "B. Author", "https://b.example/feed", "https://b.example/cover.jpg", emptySet(), podcastGuid = "g-b"),
                DirectoryPodcast("c.example", "", "https://c.example/feed", null, emptySet()),
            ),
            podroll.recommendations(FEED).first(),
        )
        assertTrue(asked.isEmpty())
        assertEquals(0L, db.podcastDao().podroll(FEED).first().resolvedAt)

        indexOn = true
        index["g-a"] = DirectoryPodcast("Ay", "A", "https://a.example/feed", null, emptySet(), podcastGuid = "g-a")
        requested.clear()
        podroll.resolve(FEED)

        assertEquals(listOf("Ay", "Bee", "c.example"), podroll.recommendations(FEED).first().map { it.title })
        // What was found before is not looked up again.
        assertEquals(listOf("g-a"), asked)
        assertTrue(requested.isEmpty())
    }

    @Test
    fun `the index is asked first, its address only if it doesn't know the podcast`() = runTest {
        indexOn = true
        store("g-a" to "https://a.example/feed", "g-b" to "https://b.example/feed", "g-c" to null)
        index["g-a"] = DirectoryPodcast("From index", "", "https://a.example/new-feed", null, emptySet(), podcastGuid = "g-a")
        served["https://b.example/feed"] = feed("From feed")

        podroll.resolve(FEED)

        assertEquals(
            listOf("From index" to "https://a.example/new-feed", "From feed" to "https://b.example/feed"),
            podroll.recommendations(FEED).first().map { it.title to it.feedUrl },
        )
        assertEquals(listOf("https://b.example/feed"), requested)
        // Unknown to the index and without an address: nothing to find, not asked again.
        val unknown = db.podcastDao().podroll(FEED)[2]
        assertTrue(unknown.resolvedAt > 0)
        assertNull(unknown.url)
    }

    @Test
    fun `a feed that is gone is not asked again, an unreachable one is`() = runTest {
        store(null to "https://gone.example/feed", null to "https://offline.example/feed")
        gone += "https://gone.example/feed"

        podroll.resolve(FEED)
        assertTrue(podroll.recommendations(FEED).first().isEmpty())
        requested.clear()
        podroll.resolve(FEED)

        assertEquals(listOf("https://offline.example/feed"), requested)
        served["https://offline.example/feed"] = feed("Back")
        podroll.resolve(FEED)
        assertEquals(listOf("Back"), podroll.recommendations(FEED).first().map { it.title })
    }

    @Test
    fun `a web page or a protected feed is not loaded again on every visit`() = runTest {
        store(null to "https://page.example/podcast.html", null to "https://private.example/feed")
        served["https://page.example/podcast.html"] = "<html><body>Our podcast</body></html>"
        forbidden += "https://private.example/feed"

        podroll.resolve(FEED)
        requested.clear()
        podroll.resolve(FEED)

        assertEquals(emptyList<String>(), requested)
        assertTrue(podroll.recommendations(FEED).first().isEmpty())
    }

    @Test
    fun `an entry named only by its address carries the id its feed declares`() = runTest {
        store(null to "https://a.example/feed", "g-old" to "https://b.example/feed")
        served["https://a.example/feed"] = feed("Ay", guid = "g-a")
        served["https://b.example/feed"] = feed("Bee", guid = "g-b")

        podroll.resolve(FEED)

        // The id marks the entry as subscribed when the subscription uses another address (review6 9.19 R10).
        assertEquals(listOf("g-a", "g-b"), podroll.recommendations(FEED).first().map { it.podcastGuid })
    }

    @Test
    fun `an entry not found is looked up again after a week`() = runTest {
        store(null to "https://private.example/feed")
        // A bot check or a sign-in page answers for a while.
        forbidden += "https://private.example/feed"
        podroll.resolve(FEED)
        forbidden.clear()
        served["https://private.example/feed"] = feed("Back")

        now += 6 * DAY
        requested.clear()
        podroll.resolve(FEED)
        assertEquals(emptyList<String>(), requested)

        now += DAY
        podroll.resolve(FEED)
        assertEquals(listOf("Back"), podroll.recommendations(FEED).first().map { it.title })
    }

    @Test
    fun `a lookup for a list that changed meanwhile is dropped`() = runTest {
        store(null to "https://a.example/feed")
        served["https://a.example/feed"] = feed("Old")
        val old = db.podcastDao().podroll(FEED).single()
        db.podcastDao().replacePodroll(FEED, listOf(PodrollEntity(FEED, 0, null, "https://new.example/feed")))

        db.podcastDao().setPodrollResolved(FEED, 0, old.feedGuid, old.feedUrl, "Old", null, null, "https://a.example/feed", null, 1)

        assertEquals(0L, db.podcastDao().podroll(FEED).single().resolvedAt)
    }

    private companion object {
        const val FEED = "feed"
        const val DAY = 24 * 60 * 60 * 1000L
    }
}
