package de.kleinabersmart.earloft.core.network.podcast.directory

import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ArdSoundsApi
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.security.MessageDigest

class PodcastDirectoryApiTest {

    private lateinit var mockServer: MockWebServer
    private lateinit var api: PodcastDirectoryApi

    @Before
    fun setUp() {
        mockServer = MockWebServer().apply { start() }
        api = PodcastDirectoryApi(
            OkHttpClient(),
            DirectoryEndpoints(
                apple = mockServer.url("/search"),
                podcastIndex = mockServer.url("/api/1.0/search/byterm"),
                fyyd = mockServer.url("/0.2/search/podcast"),
                appleCharts = mockServer.url("/"),
                appleLookup = mockServer.url("/lookup"),
                podcastIndexTrending = mockServer.url("/api/1.0/podcasts/trending"),
                podcastIndexByGuid = mockServer.url("/api/1.0/podcasts/byguid"),
            ),
            DirectoryAccess(podcastIndexKey = "KEY", podcastIndexSecret = "SECRET", fyydEnabled = true),
            ArdSoundsApi(OkHttpClient(), mockServer.url("/graphql")),
            clock = { 1_700_000_000_123 },
        )
    }

    @After
    fun tearDown() {
        mockServer.close()
    }

    @Test
    fun `apple results carry the feed and the large artwork, hits without feed are dropped`() = runTest {
        mockServer.enqueue(
            json(
                """{"resultCount":2,"results":[
                    {"collectionName":"Lage der Nation","artistName":"Banse & Buermeyer","feedUrl":"https://feeds.example.org/ldn.xml",
                     "artworkUrl100":"https://img.example/100.jpg","artworkUrl600":"https://img.example/600.jpg"},
                    {"collectionName":"Without feed","artistName":"x"}
                ]}""",
            ),
        )

        val hits = api.search(PodcastDirectory.APPLE, "lage der nation", "DE")

        assertEquals(
            listOf(
                DirectoryPodcast(
                    "Lage der Nation",
                    "Banse & Buermeyer",
                    "https://feeds.example.org/ldn.xml",
                    "https://img.example/600.jpg",
                    setOf(PodcastDirectory.APPLE),
                ),
            ),
            hits,
        )
        val request = mockServer.takeRequest()
        assertEquals("lage der nation", request.url.queryParameter("term"))
        assertEquals("DE", request.url.queryParameter("country"))
        assertEquals("podcast", request.url.queryParameter("media"))
        assertEquals("EarLoft/1.0 (Android podcast client)", request.headers["User-Agent"])
    }

    @Test
    fun `podcast index requests are signed with key, secret and date`() = runTest {
        mockServer.enqueue(
            json(
                """{"status":"true","feeds":[{"title":"PI","author":"A","url":"http://pi.example/feed","image":"https://pi.example/i.png","artwork":"",
                    "podcastGuid":" 917393E3-1B1E-5CEF-ACE4-EDAA54E1F810 "}]}""",
            ),
        )

        val hits = api.search(PodcastDirectory.PODCAST_INDEX, "pi", "DE")

        assertEquals("http://pi.example/feed", hits.single().feedUrl)
        assertEquals("https://pi.example/i.png", hits.single().imageUrl)
        // As the feed parser stores it, so a subscription under another address is recognized.
        assertEquals("917393e3-1b1e-5cef-ace4-edaa54e1f810", hits.single().podcastGuid)
        val request = mockServer.takeRequest()
        assertEquals("pi", request.url.queryParameter("q"))
        assertEquals("KEY", request.headers["X-Auth-Key"])
        assertEquals("1700000000", request.headers["X-Auth-Date"])
        assertEquals(sha1("KEYSECRET1700000000"), request.headers["Authorization"])
    }

    @Test
    fun `podcast index finds a podcast by its guid and says when it doesn't know it`() = runTest {
        mockServer.enqueue(
            json(
                """{"status":"true","feed":{"title":"Rec","author":"R","url":"https://rec.example/feed","artwork":"https://img/r",
                    "podcastGuid":"G-1"}}""",
            ),
        )
        mockServer.enqueue(json("""{"status":"true","feed":[],"description":"No feeds match this guid."}"""))

        val hit = api.podcastByGuid("g-1")!!

        assertEquals(listOf("Rec", "R", "https://rec.example/feed", "https://img/r", "g-1"), listOf(hit.title, hit.author, hit.feedUrl, hit.imageUrl, hit.podcastGuid))
        val request = mockServer.takeRequest()
        assertEquals("/api/1.0/podcasts/byguid", request.url.encodedPath)
        assertEquals("g-1", request.url.queryParameter("guid"))
        assertEquals(sha1("KEYSECRET1700000000"), request.headers["Authorization"])
        assertEquals(null, api.podcastByGuid("unknown"))
    }

    @Test
    fun `directory answers are not written to the HTTP cache`() = runTest {
        // review6 X54: searches and charts pushed the offline covers out of the shared cache.
        val directory = java.nio.file.Files.createTempDirectory("directory-cache").toFile()
        val cache = okhttp3.Cache(directory, 10L * 1024 * 1024)
        try {
            val cached = PodcastDirectoryApi(
                OkHttpClient.Builder().cache(cache).build(),
                DirectoryEndpoints(
                    apple = mockServer.url("/search"), podcastIndex = mockServer.url("/pi"), fyyd = mockServer.url("/fyyd"),
                    appleCharts = mockServer.url("/"), appleLookup = mockServer.url("/lookup"), podcastIndexTrending = mockServer.url("/trend"),
                ),
                DirectoryAccess(podcastIndexKey = "KEY", podcastIndexSecret = "SECRET", fyydEnabled = true),
                ArdSoundsApi(OkHttpClient(), mockServer.url("/graphql")),
                clock = { 1_700_000_000_123 },
            )
            mockServer.enqueue(
                MockResponse.Builder().addHeader("Content-Type", "application/json").addHeader("Cache-Control", "public, max-age=3600")
                    .addHeader("ETag", "\"v1\"").body("""{"resultCount":0,"results":[]}""").build(),
            )

            cached.search(PodcastDirectory.APPLE, "anything", "DE")

            assertEquals(0, cache.writeSuccessCount())
        } finally {
            cache.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun `fyyd results use the small image`() = runTest {
        mockServer.enqueue(
            json(
                """{"status":1,"msg":"ok","data":[{"title":"Das Interview","author":"Philip Banse",
                    "xmlURL":"https:\/\/www.example.io\/feed\/mp3\/","imgURL":"https://big","smallImageURL":"https://small"}]}""",
            ),
        )

        val hit = api.search(PodcastDirectory.FYYD, "banse", "DE").single()

        assertEquals("https://www.example.io/feed/mp3/", hit.feedUrl)
        assertEquals("https://small", hit.imageUrl)
        assertEquals("banse", mockServer.takeRequest().url.queryParameter("term"))
    }

    @Test
    fun `apple charts of a genre keep their order and get their feeds from one lookup`() = runTest {
        mockServer.enqueue(
            json(
                """{"feed":{"title":{"label":"Top"},"entry":[
                    {"im:name":{"label":"Two"},"id":{"label":"https://podcasts.apple.com/de/podcast/id2","attributes":{"im:id":"2"}}},
                    {"im:name":{"label":"One"},"id":{"label":"https://podcasts.apple.com/de/podcast/id1","attributes":{"im:id":"1"}}},
                    {"im:name":{"label":"Without feed"},"id":{"label":"x","attributes":{"im:id":"3"}}}
                ]}}""",
            ),
        )
        mockServer.enqueue(
            json(
                """{"resultCount":3,"results":[
                    {"collectionId":1,"collectionName":"One","artistName":"A","feedUrl":"https://one.example/feed","artworkUrl600":"https://img/1"},
                    {"collectionId":2,"collectionName":"Two","artistName":"B","feedUrl":"https://two.example/feed"},
                    {"collectionId":3,"collectionName":"Without feed"}
                ]}""",
            ),
        )

        val hits = api.popular(PodcastDirectory.APPLE, PodcastCategory.NEWS, "DE", "de")

        assertEquals(listOf("https://two.example/feed", "https://one.example/feed"), hits.map { it.feedUrl })
        assertEquals("https://img/1", hits[1].imageUrl)
        assertEquals("/de/rss/toppodcasts/limit=50/genre=1489/json", mockServer.takeRequest().url.encodedPath)
        val lookup = mockServer.takeRequest().url
        assertEquals("2,1,3", lookup.queryParameter("id"))
        assertEquals("DE", lookup.queryParameter("country"))
    }

    @Test
    fun `apple charts without genre, with a single entry or none`() = runTest {
        mockServer.enqueue(json("""{"feed":{"entry":{"id":{"label":"x","attributes":{"im:id":"7"}}}}}"""))
        mockServer.enqueue(json("""{"results":[{"collectionId":7,"collectionName":"Seven","feedUrl":"https://seven.example/feed"}]}"""))
        mockServer.enqueue(json("""{"feed":{"title":{"label":"Empty"}}}"""))

        assertEquals(listOf("Seven"), api.popular(PodcastDirectory.APPLE, null, "AT", "de").map { it.title })
        assertEquals("/at/rss/toppodcasts/limit=50/json", mockServer.takeRequest().url.encodedPath)
        mockServer.takeRequest()
        // No entries, no second request.
        assertEquals(emptyList<DirectoryPodcast>(), api.popular(PodcastDirectory.APPLE, null, "AT", "de"))
        assertEquals(3, mockServer.requestCount)
    }

    @Test
    fun `podcast index trends are signed and filtered by language and category`() = runTest {
        mockServer.enqueue(
            json("""{"status":"true","feeds":[{"title":"Trend","author":"T","url":"https://trend.example/feed","artwork":"https://img/t","podcastGuid":""}]}"""),
        )

        val hit = api.popular(PodcastDirectory.PODCAST_INDEX, PodcastCategory.HEALTH, "DE", "de").single()

        assertEquals("https://trend.example/feed" to "https://img/t", hit.feedUrl to hit.imageUrl)
        assertEquals(null, hit.podcastGuid)
        val request = mockServer.takeRequest()
        assertEquals("/api/1.0/podcasts/trending", request.url.encodedPath)
        assertEquals("de,de-de", request.url.queryParameter("lang"))
        assertEquals("Health,Fitness", request.url.queryParameter("cat"))
        assertEquals(sha1("KEYSECRET1700000000"), request.headers["Authorization"])
    }

    @Test
    fun `an unexpected chart form is an io error`() = runTest {
        mockServer.enqueue(json("""{"feed":[1,2]}"""))

        assertTrue(runCatching { api.popular(PodcastDirectory.APPLE, null, "DE", "de") }.exceptionOrNull() is IOException)
    }

    @Test
    fun `http errors and unreadable answers are io errors`() = runTest {
        mockServer.enqueue(MockResponse.Builder().code(503).build())
        mockServer.enqueue(json("<html>"))

        assertTrue(runCatching { api.search(PodcastDirectory.APPLE, "x", "DE") }.exceptionOrNull() is IOException)
        assertTrue(runCatching { api.search(PodcastDirectory.FYYD, "x", "DE") }.exceptionOrNull() is IOException)
    }

    @Test
    fun `only directories the build unlocks are available`() {
        val locked = PodcastDirectoryApi(OkHttpClient(), DirectoryEndpoints(), DirectoryAccess("", "", fyydEnabled = false), ArdSoundsApi(OkHttpClient()), clock = { 0 })
        assertEquals(listOf(PodcastDirectory.APPLE, PodcastDirectory.ARD_SOUNDS), locked.available)
        assertEquals(PodcastDirectory.entries, api.available)
    }

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private fun sha1(text: String) = MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
