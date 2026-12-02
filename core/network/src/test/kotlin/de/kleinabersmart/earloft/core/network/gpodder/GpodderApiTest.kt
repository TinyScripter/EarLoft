package de.kleinabersmart.earloft.core.network.gpodder

import de.kleinabersmart.earloft.core.network.HttpStatusException
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Credentials
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class GpodderApiTest {

    private lateinit var mockServer: MockWebServer
    private val api = GpodderApi(OkHttpClient())
    private val times = mutableListOf<Long>()

    @Before
    fun setUp() {
        mockServer = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        mockServer.close()
    }

    private fun server(dialect: GpodderDialect = GpodderDialect.GPODDER) =
        GpodderServer(dialect, mockServer.url("/base/"), "user name", "pass:wörd", onServerTime = { server, _ -> times += server })

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json")
            .addHeader("Date", "Mon, 30 Nov 2026 12:00:00 GMT").body(body).build()

    @Test
    fun `login posts with basic auth and reports the server time`() = runTest {
        mockServer.enqueue(json(""))

        api.checkLogin(server())

        val request = mockServer.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/base/api/2/auth/user%20name/login.json", request.url.encodedPath)
        assertEquals(Credentials.basic("user name", "pass:wörd", Charsets.UTF_8), request.headers["Authorization"])
        assertTrue(request.headers["User-Agent"]!!.startsWith("EarLoft/"))
        assertEquals(listOf(parseGpodderTime("2026-11-30T12:00:00Z")), times)
    }

    @Test
    fun `all subscriptions come with their titles`() = runTest {
        mockServer.enqueue(json("""[{"url":"https://a.org/feed","title":"A","author":"Ann","subscribers":3,"logo_url":null}]"""))

        val podcasts = api.allSubscriptions(server())

        assertEquals(listOf(GpPodcast("https://a.org/feed", "A", "Ann")), podcasts)
        assertEquals("/base/subscriptions/user%20name.json", mockServer.takeRequest().url.encodedPath)
        assertTrue(api.allSubscriptions(server(GpodderDialect.NEXTCLOUD)).isEmpty())
    }

    @Test
    fun `wrong credentials are an auth error`() = runTest {
        mockServer.enqueue(json("", code = 401))
        try {
            api.checkLogin(server())
            fail()
        } catch (e: HttpStatusException) {
            assertTrue(e.isAuthError)
        }
    }

    @Test
    fun `devices and the update of this device`() = runTest {
        mockServer.enqueue(json("""[{"id":"phone","caption":"Phone","type":"mobile","subscriptions":11}]"""))
        mockServer.enqueue(json(""))

        val devices = api.devices(server())
        api.updateDevice(server(), "earloft-1234", "EarLoft (Pixel)")

        assertEquals(listOf(GpDevice("phone", "Phone", "mobile", 11)), devices)
        assertEquals("/base/api/2/devices/user%20name.json", mockServer.takeRequest().url.encodedPath)
        val update = mockServer.takeRequest()
        assertEquals("/base/api/2/devices/user%20name/earloft-1234.json", update.url.encodedPath)
        assertEquals("""{"caption":"EarLoft (Pixel)","type":"mobile"}""", update.body?.utf8())
    }

    @Test
    fun `subscriptions per device and the cleaned up addresses`() = runTest {
        mockServer.enqueue(json("""{"add":["https://a.org/feed"],"remove":["https://b.org/feed"],"timestamp":1700000000}"""))
        mockServer.enqueue(json("""{"timestamp":1700000010,"update_urls":[["http://c.org/feed ","http://c.org/feed"]]}"""))

        val changes = api.subscriptionChanges(server(), "earloft-1234", since = 5)
        val upload = api.uploadSubscriptionChanges(server(), "earloft-1234", add = listOf("http://c.org/feed "), remove = emptyList())

        assertEquals(GpSubscriptionChanges(listOf("https://a.org/feed"), listOf("https://b.org/feed"), 1700000000), changes)
        assertEquals(listOf(listOf("http://c.org/feed ", "http://c.org/feed")), upload.updateUrls)
        val get = mockServer.takeRequest()
        assertEquals("/base/api/2/subscriptions/user%20name/earloft-1234.json", get.url.encodedPath)
        assertEquals("5", get.url.queryParameter("since"))
        assertEquals("""{"add":["http://c.org/feed "],"remove":[]}""", mockServer.takeRequest().body?.utf8())
    }

    @Test
    fun `episode actions of gpodder net with aggregation and without guid`() = runTest {
        mockServer.enqueue(
            json(
                """{"actions":[{"podcast":"https://a.org/feed","episode":"https://a.org/1.mp3","guid":null,"action":"play",
                |"timestamp":"2026-04-03T18:37:50Z","device":"phone","started":3122,"position":3122,"total":3122}],"timestamp":1777672011}""".trimMargin(),
            ),
        )

        val answer = api.episodeActions(server(), since = 0, aggregated = true)

        val action = answer.actions.single()
        assertNull(action.guid)
        assertEquals(3122, action.position)
        assertEquals(parseGpodderTime("2026-04-03T18:37:50Z"), action.timestampMs)
        assertEquals(1777672011, answer.timestamp)
        val request = mockServer.takeRequest()
        assertEquals("/base/api/2/episodes/user%20name.json", request.url.encodedPath)
        assertEquals("true", request.url.queryParameter("aggregated"))
    }

    @Test
    fun `uploads leave out what has no value`() = runTest {
        mockServer.enqueue(json("""{"timestamp":1,"update_urls":[]}"""))

        api.uploadEpisodeActions(
            server(),
            listOf(GpEpisodeAction("https://a.org/feed", "https://a.org/1.mp3", GpEpisodeAction.NEW, timestamp = GpEpisodeAction.formatTime(1_000), device = "d")),
        )

        assertEquals(
            """[{"podcast":"https://a.org/feed","episode":"https://a.org/1.mp3","action":"new","timestamp":"1970-01-01T00:00:01","device":"d"}]""",
            mockServer.takeRequest().body?.utf8(),
        )
    }

    @Test
    fun `nextcloud has its own paths, actions in upper case and times with an offset`() = runTest {
        mockServer.enqueue(json("""{"add":["https://a.org/feed"],"remove":[],"timestamp":1700000000}"""))
        mockServer.enqueue(
            json(
                """{"actions":[{"podcast":"https://a.org/feed","episode":"https://a.org/1.mp3","guid":"g-1","action":"PLAY",
                |"timestamp":"2009-12-12T09:00:00+00:00","started":-1,"position":60,"total":600}],"timestamp":1700000001}""".trimMargin(),
            ),
        )
        mockServer.enqueue(json("""{"timestamp":1700000002}"""))

        val server = server(GpodderDialect.NEXTCLOUD)
        api.subscriptionChanges(server, deviceId = "ignored", since = 0)
        val action = api.episodeActions(server, since = 0).actions.single()
        val upload = api.uploadSubscriptionChanges(server, "ignored", add = emptyList(), remove = listOf("https://a.org/feed"))

        assertEquals(GpEpisodeAction.PLAY, action.action)
        assertEquals("g-1", action.guid)
        assertEquals(parseGpodderTime("2009-12-12T09:00:00Z"), action.timestampMs)
        assertEquals(emptyList<List<String>>(), upload.updateUrls)
        assertEquals("/base/index.php/apps/gpoddersync/subscriptions", mockServer.takeRequest().url.encodedPath)
        val actions = mockServer.takeRequest()
        assertEquals("/base/index.php/apps/gpoddersync/episode_action", actions.url.encodedPath)
        assertEquals("true", actions.url.queryParameter("allActions"))
        assertEquals("/base/index.php/apps/gpoddersync/subscription_change/create", mockServer.takeRequest().url.encodedPath)
    }

    @Test
    fun `an html page is not a sync server`() = runTest {
        mockServer.enqueue(MockResponse.Builder().body("<html>Login</html>").build())
        try {
            api.devices(server())
            fail()
        } catch (_: NotGpodderException) {
        }
    }

    @Test
    fun `a redirect is not followed but reported with its target`() = runTest {
        mockServer.enqueue(
            MockResponse.Builder().code(301).addHeader("Location", "https://sync.example.org/base/api/2/auth/user%20name/login.json").build(),
        )
        try {
            api.checkLogin(server())
            fail()
        } catch (e: HttpStatusException) {
            assertEquals(301, e.status)
            assertEquals("https://sync.example.org/base/api/2/auth/user%20name/login.json", e.redirectedTo)
        }
        assertEquals(1, mockServer.requestCount)
    }

    @Test
    fun `times without zone are utc`() {
        assertEquals(1_000L, parseGpodderTime("1970-01-01T00:00:01"))
        assertEquals(1_000L, parseGpodderTime("1970-01-01T00:00:01Z"))
        assertEquals(1_000L, parseGpodderTime("1970-01-01T01:00:01+01:00"))
        assertNull(parseGpodderTime("yesterday"))
        assertEquals("1970-01-01T00:00:01", GpEpisodeAction.formatTime(1_999))
    }
}
