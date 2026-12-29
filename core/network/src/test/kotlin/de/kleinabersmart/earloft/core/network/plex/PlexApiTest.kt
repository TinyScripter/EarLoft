package de.kleinabersmart.earloft.core.network.plex

import de.kleinabersmart.earloft.core.network.ACCOUNT_PARAMETER
import de.kleinabersmart.earloft.core.network.AccountInterceptor
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsServer
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsServerRegistry
import de.kleinabersmart.earloft.core.network.forAccount
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinServerRegistry
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicCredentials
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicServer
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicServerRegistry
import de.kleinabersmart.earloft.core.network.webdav.WebDavServer
import de.kleinabersmart.earloft.core.network.webdav.WebDavServerRegistry
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class PlexApiTest {

    private lateinit var mockServer: MockWebServer
    private val registry = PlexServerRegistry()
    private val subsonic = SubsonicServerRegistry()
    private val abs = AbsServerRegistry()
    private val webDav = WebDavServerRegistry()
    private val clientInfo = PlexClientInfo("PixelÜ10", "1.0")
    private lateinit var client: OkHttpClient
    private lateinit var api: PlexApi
    private lateinit var server: PlexServer
    private val recorded = mutableListOf<RecordedRequest>()

    /** Appending to a playlist fails. */
    private var playlistFull = false

    @Before
    fun setUp() {
        mockServer = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    synchronized(recorded) { recorded += request }
                    val path = request.url.encodedPath
                    return when {
                        path.endsWith("/not-plex/identity") -> json("""{"something":"else"}""")
                        path.endsWith("/identity") -> json("""{"MediaContainer":{"size":0,"machineIdentifier":"m1","version":"1.43"}}""")
                        path.endsWith("/decision") -> json("""{"MediaContainer":{"generalDecisionCode":1001}}""")
                        path.endsWith("/start.ogg") && recorded.none { it.url.encodedPath.endsWith("/decision") } ->
                            MockResponse.Builder().code(400).build()
                        path.endsWith("/start.ogg") -> MockResponse.Builder().addHeader("Content-Type", "audio/ogg").body("OggS").build()
                        path.endsWith("/library/sections") ->
                            json("""{"MediaContainer":{"Directory":[{"key":"1","type":"artist","title":"Musik"},{"key":"2","type":"photo"}]}}""")
                        path.endsWith("/library/streams/684") ->
                            if (request.headers["Accept"] == "application/json") json("{}") else MockResponse.Builder().body("[00:01.00] Hello").build()
                        path.endsWith("/plex/playlists") -> json("""{"MediaContainer":{"Metadata":[{"ratingKey":"77","title":"Mix"}]}}""")
                        path.endsWith("/playlists/77") -> json("{}")
                        path.endsWith("/playlists/77/items") -> MockResponse.Builder().code(if (playlistFull) 500 else 200).build()
                        path.endsWith("/library/metadata/404") -> MockResponse.Builder().code(404).build()
                        else -> MockResponse.Builder().code(404).build()
                    }
                }
            }
            start()
        }
        client = OkHttpClient.Builder()
            .addInterceptor(AccountInterceptor())
            .addInterceptor(PlexTranscodeInterceptor(registry))
            .addNetworkInterceptor(PlexAuthInterceptor(registry, clientInfo, subsonic, abs, JellyfinServerRegistry(), webDav))
            .build()
        api = PlexApi(client, clientInfo)
        server = PlexServer("px", mockServer.url("/plex/"), token = "tok", machineId = "m1", clientId = "earloft-c1")
        registry.replaceAll(listOf(server))
    }

    @After
    fun tearDown() {
        mockServer.close()
    }

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private fun get(path: String): RecordedRequest {
        client.newCall(Request.Builder().url(mockServer.url(path)).build()).execute().close()
        return synchronized(recorded) { recorded.last() }
    }

    @Test
    fun `other servers below a plex at the root get no plex token`() = runTest {
        // Plex at the root of a reverse proxy, Navidrome, Audiobookshelf and a file share in folders below it (review9 R9-1, as G35).
        val root = PlexServer("root", mockServer.url("/"), token = "tok", machineId = "m1", clientId = "earloft-c1")
        registry.replaceAll(listOf(root))
        subsonic.register(SubsonicServer("nd", mockServer.url("/navidrome/"), SubsonicCredentials.Password("claude", "secret")))
        abs.register(AbsServer("abs", mockServer.url("/audiobookshelf/"), "abs-token"))
        webDav.replaceAll(listOf(WebDavServer("dav", mockServer.url("/dav/"), "a", "b")))

        assertNull(get("/navidrome/rest/stream").headers[PlexAuthInterceptor.TOKEN])
        assertNull(get("/navidrome/share/abc").headers[PlexAuthInterceptor.TOKEN])
        assertNull(get("/audiobookshelf/public/session/1").headers[PlexAuthInterceptor.TOKEN])
        assertNull(get("/dav/Musik/a.mp3").headers[PlexAuthInterceptor.TOKEN])
        // Plex's own files keep their token.
        assertEquals("tok", get("/library/parts/1/file.flac").headers[PlexAuthInterceptor.TOKEN])
    }

    @Test
    fun `a plex below another server keeps its token`() = runTest {
        // Navidrome at the root, Plex at `/plex/`: the deeper one is Plex, its paths are its own.
        subsonic.register(SubsonicServer("nd", mockServer.url("/"), SubsonicCredentials.Password("claude", "secret")))

        assertEquals("tok", get("/plex/library/parts/1/file.flac").headers[PlexAuthInterceptor.TOKEN])
    }

    @Test
    fun `API calls carry token and client headers, the device name only in ASCII`() = runTest {
        api.musicSections(server)

        val request = recorded.single()
        assertEquals("tok", request.headers["X-Plex-Token"])
        assertEquals("earloft-c1", request.headers["X-Plex-Client-Identifier"])
        assertEquals("EarLoft", request.headers["X-Plex-Product"])
        assertEquals("Pixel10", request.headers["X-Plex-Device-Name"])
        assertEquals("application/json", request.headers["Accept"])
    }

    @Test
    fun `only music libraries count`() = runTest {
        assertEquals(listOf("1"), api.musicSections(server).map { it.key })
    }

    @Test
    fun `streams of a registered server get the token without a tag, foreign hosts don't`() {
        client.newCall(Request.Builder().url(api.streamUrl(server, "11")).build()).execute().close()
        assertEquals("tok", recorded.last().headers["X-Plex-Token"])

        registry.replaceAll(emptyList())
        client.newCall(Request.Builder().url(api.streamUrl(server, "11")).build()).execute().close()
        assertNull(recorded.last().headers["X-Plex-Token"])
    }

    @Test
    fun `two users of one server each stream with their own token, the decision of a conversion too`() {
        // Plex Home or a shared server: another user sees other libraries.
        val kids = server.copy(sourceId = "kids", token = "kidstok", clientId = "earloft-c2")
        registry.replaceAll(listOf(server, kids))

        for ([account, token] in listOf(server to "tok", kids to "kidstok")) {
            recorded.clear()
            client.newCall(Request.Builder().url(api.streamUrl(account, "11").forAccount(account.sourceId)).build()).execute().close()
            client.newCall(Request.Builder().url(api.transcodeUrl(account, "1213", "opus", 128).forAccount(account.sourceId)).build())
                .execute().close()

            val [stream, decision, start] = recorded
            for (request in listOf(stream, decision, start)) {
                assertEquals(token, request.headers["X-Plex-Token"])
                assertNull(request.url.queryParameter(ACCOUNT_PARAMETER))
            }
            assertTrue(decision.url.encodedPath.endsWith("/decision"))
        }
    }

    @Test
    fun `another service on the same host gets no token, nor does a request signed in otherwise`() {
        MockWebServer().use { other ->
            other.enqueue(MockResponse.Builder().build())
            other.start()
            // Same host as Plex (localhost), another port: e.g. Navidrome next to Plex.
            client.newCall(Request.Builder().url(other.url("/plex/rest/stream")).build()).execute().close()
            assertNull(other.takeRequest().headers["X-Plex-Token"])
        }
        val signedIn = Request.Builder().url(api.streamUrl(server, "11")).header("Authorization", "Bearer abs").build()
        client.newCall(signedIn).execute().close()
        assertNull(recorded.last().headers["X-Plex-Token"])
    }

    @Test
    fun `the token stays on the server's host and port, HTTPS on the same port included`() {
        val plex = server.copy(baseUrl = "http://nas:32400/".toHttpUrl())
        assertTrue(plex.owns("http://nas:32400/library/parts/1/file.flac".toHttpUrl()))
        assertTrue(plex.owns("https://nas:32400/identity".toHttpUrl()))
        assertFalse(plex.owns("https://nas/rest/stream".toHttpUrl()))
        assertFalse(plex.owns("http://nas:4533/rest/stream".toHttpUrl()))
        // Never from HTTPS down to HTTP.
        assertFalse(server.copy(baseUrl = "https://nas:32400/".toHttpUrl()).owns("http://nas:32400/identity".toHttpUrl()))
    }

    @Test
    fun `a token in the URL is left alone`() {
        client.newCall(Request.Builder().url(api.withToken(server, api.streamUrl(server, "11"))).build()).execute().close()

        assertNull(recorded.last().headers["X-Plex-Token"])
        assertEquals("tok", recorded.last().url.queryParameter("X-Plex-Token"))
    }

    @Test
    fun `a conversion asks for the decision first, with the same parameters and the token`() {
        val url = api.transcodeUrl(server, "1213", "opus", 128)

        val body = client.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }

        assertEquals("OggS", body)
        val (decision, start) = recorded
        assertTrue(decision.url.encodedPath.endsWith("/music/:/transcode/universal/decision"))
        assertEquals(url.query, decision.url.query)
        assertEquals("tok", decision.headers["X-Plex-Token"])
        assertTrue(start.url.encodedPath.endsWith("/start.ogg"))
        assertEquals("128", start.url.queryParameter("musicBitrate"))
        assertEquals("/library/metadata/1213", start.url.queryParameter("path"))
        assertTrue(start.url.queryParameter("X-Plex-Client-Profile-Extra")!!.contains("container=ogg&audioCodec=opus"))
    }

    @Test
    fun `identity names the machine, other answers are no Plex server`() = runTest {
        assertEquals("m1", api.identity(server.baseUrl).machineIdentifier)
        try {
            api.identity(mockServer.url("/not-plex/"))
            fail("Expected NotPlexException")
        } catch (e: NotPlexException) {
            // expected
        }
        // No token to an address that belongs to no known server (addresses still being tried while signing in).
        assertNull(recorded.last().headers["X-Plex-Token"])
    }

    @Test
    fun `lyrics come as the file itself, not as JSON`() = runTest {
        assertEquals("[00:01.00] Hello", api.lyricsText(server, "/library/streams/684"))
    }

    @Test
    fun `a long playlist is created in chunks`() = runTest {
        val created = api.createPlaylist(server, "Mix", List(PlexApi.IDS_PER_REQUEST + 1) { "$it" })

        assertEquals("77", created.ratingKey)
        assertEquals(listOf("POST /plex/playlists", "PUT /plex/playlists/77/items"), recorded.map { "${it.method} ${it.url.encodedPath}" })
    }

    @Test
    fun `a playlist whose later chunk fails is deleted again`() = runTest {
        playlistFull = true
        try {
            api.createPlaylist(server, "Mix", List(PlexApi.IDS_PER_REQUEST + 1) { "$it" })
            fail("Expected HttpStatusException")
        } catch (e: HttpStatusException) {
            assertEquals(500, e.status)
        }

        // Otherwise the next attempt would create a second one next to the half one.
        assertEquals("DELETE /plex/playlists/77", recorded.last().let { "${it.method} ${it.url.encodedPath}" })
    }

    @Test
    fun `a missing item is null, other errors throw`() = runTest {
        assertNull(api.metadata(server, "404"))
        try {
            api.playlistItems(server, "nope")
            fail("Expected HttpStatusException")
        } catch (e: HttpStatusException) {
            assertEquals(404, e.status)
        }
    }
}
