package de.kleinabersmart.earloft.core.network.webdav

import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsServerRegistry
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinServerRegistry
import de.kleinabersmart.earloft.core.network.plex.PlexServerRegistry
import de.kleinabersmart.earloft.core.network.podcast.FeedAuth
import de.kleinabersmart.earloft.core.network.podcast.FeedAuthRegistry
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicCredentials
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicServer
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicServerRegistry
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Credentials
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
import java.io.IOException
import java.time.Instant

class WebDavClientTest {

    private lateinit var mockServer: MockWebServer
    private val registry = WebDavServerRegistry()
    private val subsonic = SubsonicServerRegistry()
    private val feeds = FeedAuthRegistry()
    private lateinit var client: OkHttpClient
    private lateinit var dav: WebDavClient

    @Before
    fun setUp() {
        mockServer = MockWebServer().apply { start() }
        client = OkHttpClient.Builder()
            .addNetworkInterceptor(WebDavAuthInterceptor(registry, subsonic, JellyfinServerRegistry(), AbsServerRegistry(), PlexServerRegistry(), feeds))
            .build()
        dav = WebDavClient(client)
    }

    @After
    fun tearDown() {
        mockServer.close()
    }

    private fun server(path: String) = WebDavServer("dav", mockServer.url(path), "anna", "geheim ü")

    private fun multistatus(fixture: String, headers: Map<String, String> = emptyMap()) =
        MockResponse.Builder().code(207).body(resource(fixture)).apply { headers.forEach { (k, v) -> addHeader(k, v) } }.build()

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResourceAsStream("webdav/$name")!!.use { it.readBytes().decodeToString() }

    @Test
    fun `copyparty root - folders decoded, the folder itself left out, signed in with Basic and depth 1`() = runTest {
        mockServer.enqueue(multistatus("copyparty_root.xml"))
        val share = server("/earloft/Probleme/Musik/")

        val entries = dav.list(share, "")

        val request = mockServer.takeRequest()
        assertEquals("PROPFIND", request.method)
        assertEquals("1", request.headers["Depth"])
        assertEquals(Credentials.basic("anna", "geheim ü", Charsets.UTF_8), request.headers["Authorization"])
        val names = entries.map { it.path }
        assertTrue(entries.all { it.isFolder })
        assertTrue("#recycle" in names)
        assertTrue("@eaDir" in names)
        assertTrue("Hash # und 100 % Prozent" in names)
        // NFD stays as the server names it, so the URL built from it finds the folder again.
        assertTrue("Umlaute NFD Größe Übermaß" in names)
        assertFalse("" in names)
    }

    @Test
    fun `copyparty files - size, date and type without an ETag`() = runTest {
        mockServer.enqueue(multistatus("copyparty_files.xml"))

        val entries = dav.list(server("/earloft/Probleme/Musik/"), "Ordnercover")

        assertEquals("/earloft/Probleme/Musik/Ordnercover/", mockServer.takeRequest().url.encodedPath)
        val mp3 = entries.single { it.path == "Ordnercover/01 Ohne eingebettetes Bild.mp3" }
        assertFalse(mp3.isFolder)
        assertEquals("audio/mpeg", mp3.contentType)
        assertTrue(mp3.size!! > 0)
        assertTrue(mp3.lastModified!! > Instant.parse("2026-01-01T00:00:00Z").toEpochMilli())
        assertNull(mp3.etag)
        assertEquals("01 Ohne eingebettetes Bild.mp3", mp3.name)
        assertTrue(entries.any { it.path == "Ordnercover/cover.jpg" })
    }

    @Test
    fun `rclone files carry their ETag`() = runTest {
        mockServer.enqueue(multistatus("rclone_files.xml", mapOf("Server" to "rclone/v1.73.2")))

        val entries = dav.list(server("/Musik/"), "Ordnercover")

        assertTrue(entries.filterNot { it.isFolder }.all { it.etag?.startsWith("\"") == true })
    }

    @Test
    fun `apache - properties in their own prefix, encoded umlauts, 404 propstat ignored`() = runTest {
        mockServer.enqueue(multistatus("apache.xml"))

        val entries = dav.list(server("/dav/music/"), "Sigur Rós - Takk")

        val flac = entries.single { !it.isFolder && it.name.endsWith(".flac") }
        assertEquals("Sigur Rós - Takk/03 Hoppípolla.flac", flac.path)
        assertEquals(27_458_213L, flac.size)
        assertEquals("audio/flac", flac.contentType)
        assertEquals(Instant.parse("2026-12-01T10:00:01Z").toEpochMilli(), flac.createdAt)
        assertNull(flac.fileId)
        assertEquals(listOf("Sigur Rós - Takk/03 Hoppípolla.flac", "Sigur Rós - Takk/Folder.JPG"), entries.map { it.path })
    }

    @Test
    fun `nginx - unencoded hrefs and a folder without a closing slash`() = runTest {
        mockServer.enqueue(multistatus("nginx.xml"))

        val entries = dav.list(server("/dav/music/"), "Björk")

        assertEquals(listOf("Björk/Army of Me.mp3", "Björk/Hyperballad"), entries.map { it.path })
        assertFalse(entries[0].isFolder)
        assertEquals(6_043_221L, entries[0].size)
        assertTrue(entries[1].isFolder)
    }

    @Test
    fun `nextcloud - file IDs, and the probe recognises it`() = runTest {
        mockServer.enqueue(multistatus("nextcloud.xml"))
        mockServer.enqueue(multistatus("nextcloud.xml"))
        val share = server("/remote.php/dav/files/anna/Music/")

        val entries = dav.list(share, "")
        val probe = dav.probe(share)

        assertEquals("1203", entries.single { it.path == "01 So Easy.m4a" }.fileId)
        assertEquals("\"3c1f0d2e9a7b5c4d\"", entries.single { it.path == "01 So Easy.m4a" }.etag)
        assertTrue(entries.single { it.path == "Röyksopp - Melody A.M" }.isFolder)
        assertEquals(DavProbe("Nextcloud", null, nextcloud = true, share.baseUrl), probe)
        mockServer.takeRequest()
        assertEquals("0", mockServer.takeRequest().headers["Depth"])
    }

    @Test
    fun `the probe names the server from its header`() = runTest {
        mockServer.enqueue(multistatus("rclone_root.xml", mapOf("Server" to "rclone/v1.73.2")))

        assertEquals(DavProbe("rclone", "v1.73.2", nextcloud = false, mockServer.url("/Musik/")), dav.probe(server("/Musik/")))
    }

    @Test
    fun `the probe follows 307 and 308 on the same host with the password and reports where the folder answered`() = runTest {
        mockServer.enqueue(MockResponse.Builder().code(307).addHeader("Location", "/moved/").build())
        mockServer.enqueue(MockResponse.Builder().code(308).addHeader("Location", mockServer.url("/Musik/").toString()).build())
        mockServer.enqueue(multistatus("rclone_root.xml"))
        val share = server("/old/")

        val probe = dav.probe(share)

        assertEquals(mockServer.url("/Musik/"), probe.baseUrl)
        for (path in listOf("/old/", "/moved/", "/Musik/")) {
            val request = mockServer.takeRequest()
            assertEquals(path, request.url.encodedPath)
            assertEquals("PROPFIND", request.method)
            assertEquals(share.authorization, request.headers["Authorization"])
        }
    }

    @Test
    fun `a redirect to another port gets no password, and its address is not adopted`() = runTest {
        MockWebServer().use { other ->
            other.start()
            other.enqueue(multistatus("rclone_root.xml"))
            mockServer.enqueue(MockResponse.Builder().code(308).addHeader("Location", other.url("/Musik/").toString()).build())
            val share = server("/Musik/")

            val probe = dav.probe(share)

            assertNull(other.takeRequest().headers["Authorization"])
            assertEquals(share.baseUrl, probe.baseUrl)
        }
    }

    @Test
    fun `a share takes only requests at exactly its scheme, host and port`() {
        // At the root of its server: with the HTTP -> HTTPS leeway every HTTPS request to the host carried its password.
        val share = WebDavServer("d", "http://nas:8081/".toHttpUrl(), "u", "p")
        registry.replaceAll(listOf(share))

        assertTrue(share.owns("http://nas:8081/Album/01.flac".toHttpUrl()))
        for (other in listOf("https://nas/rest/stream?id=1", "https://nas:8081/Album/01.flac", "http://nas/feed.xml", "http://nas:8082/")) {
            assertFalse(other, share.owns(other.toHttpUrl()))
            assertNull(other, registry.forUrl(other.toHttpUrl()))
        }
        // Nested shares: the deepest one.
        val inner = WebDavServer("e", "http://nas:8081/Hörbücher/".toHttpUrl(), "u2", "p2")
        registry.replaceAll(listOf(share, inner))
        assertEquals(inner, registry.forUrl("http://nas:8081/H%C3%B6rb%C3%BCcher/a.mp3".toHttpUrl()))
        assertEquals(share, registry.forUrl("http://nas:8081/Musik/a.mp3".toHttpUrl()))
    }

    @Test
    fun `absolute hrefs and hrefs outside the share`() = runTest {
        val base = mockServer.url("/share/")
        val xml = """<?xml version="1.0"?><D:multistatus xmlns:D="DAV:">
            <D:response><D:href>${base}a%20b.ogg</D:href><D:propstat><D:prop><D:resourcetype/><D:getcontentlength>5</D:getcontentlength></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
            <D:response><D:href>/elsewhere/x.ogg</D:href><D:propstat><D:prop><D:resourcetype/></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
            </D:multistatus>"""
        mockServer.enqueue(MockResponse.Builder().code(207).body(xml).build())

        assertEquals(listOf("a b.ogg"), dav.list(server("/share/"), "").map { it.path })
    }

    @Test
    fun `errors - credentials, missing folder, no WebDAV, entity declarations`() = runTest {
        val share = server("/share/")
        mockServer.enqueue(MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"x\"").build())
        assertEquals(401, statusOf { dav.probe(share) })
        mockServer.enqueue(MockResponse.Builder().code(404).build())
        assertEquals(404, statusOf { dav.list(share, "gone") })
        mockServer.enqueue(MockResponse.Builder().code(200).body("<html><body>Login</body></html>").build())
        assertNotWebDav { dav.probe(share) }
        mockServer.enqueue(MockResponse.Builder().code(405).build())
        assertNotWebDav { dav.probe(share) }
        val bomb = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY a "aaaa">]><D:multistatus xmlns:D="DAV:"/>"""
        mockServer.enqueue(MockResponse.Builder().code(207).body(bomb).build())
        assertNotWebDav { dav.list(share, "") }
    }

    @Test(timeout = 10_000)
    fun `a listing that ends early is an error, not a shorter folder`() {
        val base = "http://nas/share/".toHttpUrl()
        val first = """<D:response><D:href>/share/a.ogg</D:href><D:propstat><D:prop><D:resourcetype/></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"""
        val complete = """<?xml version="1.0"?><D:multistatus xmlns:D="DAV:">$first<D:response><D:href>/share/B/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response></D:multistatus>"""
        fun parse(xml: String) = WebDavClient.parse(xml.byteInputStream(), base, base)
        assertEquals(listOf("a.ogg", "B"), parse(complete).map { it.path })

        // Wherever the answer stops: between two entries, inside of one, in a text or in the middle of a tag.
        for (end in complete.indexOf(first) until complete.length) {
            try {
                parse(complete.take(end))
                fail("Accepted: ${complete.take(end)}")
            } catch (_: IOException) {
            }
        }
        for (marker in listOf("<D:response><D:href>/share/B/", "/share/B/", "<D:collection/>", "</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response></D:multi")) {
            val cut = complete.take(complete.lastIndexOf(marker))
            try {
                parse(cut)
                fail("Accepted: $cut")
            } catch (e: IOException) {
                assertFalse(cut, e is NotWebDavException)
            }
        }
    }

    @Test
    fun `the probe refuses a file`() = runTest {
        // The address of a file was typed; normalising added the slash of a folder, the server answers for the file.
        val xml = """<?xml version="1.0"?><D:multistatus xmlns:D="DAV:"><D:response><D:href>/song.mp3</D:href>
            <D:propstat><D:prop><D:resourcetype/></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response></D:multistatus>"""
        mockServer.enqueue(MockResponse.Builder().code(207).body(xml).build())

        assertNotWebDav { dav.probe(server("/song.mp3/")) }
    }

    @Test
    fun `streams of a registered share are signed in, a deeper server below it and other hosts are not`() {
        val share = server("/")
        registry.replaceAll(listOf(share))
        repeat(3) { mockServer.enqueue(MockResponse.Builder().build()) }

        get(share.fileUrl("Album/01 Song.flac").toString())
        assertEquals(share.authorization, mockServer.takeRequest().headers["Authorization"])

        // A Navidrome below the share's folder on the same host keeps its requests (and doesn't learn the share's password).
        subsonic.replaceAll(listOf(SubsonicServer("nd", mockServer.url("/navidrome/"), SubsonicCredentials.Password("u", "p"))))
        get(mockServer.url("/navidrome/rest/stream").toString())
        assertNull(mockServer.takeRequest().headers["Authorization"])

        // An authorization of its own stays.
        client.newCall(Request.Builder().url(share.fileUrl("a.mp3")).header("Authorization", "Bearer x").build()).execute().close()
        assertEquals("Bearer x", mockServer.takeRequest().headers["Authorization"])
    }

    @Test
    fun `a protected feed below a share keeps its own credentials`() {
        val share = server("/")
        registry.replaceAll(listOf(share))
        val feed = FeedAuth(mockServer.url("/podcasts/feed.xml"), "hoerer", "feed-pw")
        feeds.replaceAll(mapOf("f" to feed))
        repeat(3) { mockServer.enqueue(MockResponse.Builder().build()) }

        // Its fetch and its files: the feed's interceptor signs them in with the feed's password, not this one.
        client.newCall(Request.Builder().url(feed.scope).tag(FeedAuth::class.java, feed).build()).execute().close()
        assertNull(mockServer.takeRequest().headers["Authorization"])
        get(mockServer.url("/podcasts/episode.mp3").toString())
        assertNull(mockServer.takeRequest().headers["Authorization"])

        // The rest of the share stays the share's.
        get(share.fileUrl("Album/01.mp3").toString())
        assertEquals(share.authorization, mockServer.takeRequest().headers["Authorization"])
    }

    @Test
    fun `file URLs encode each segment, base URLs are normalised`() {
        val share = WebDavServer("d", WebDavServer.normalizeBaseUrl("https://user:pw@cloud.example.org/dav/Musik?x=1#y")!!, "u", "p")

        assertEquals("https://cloud.example.org/dav/Musik/", share.baseUrl.toString())
        assertEquals(
            "https://cloud.example.org/dav/Musik/Hash%20%23%20und%20100%20%25%20Prozent/01%20%3F.mp3",
            share.fileUrl("Hash # und 100 % Prozent/01 ?.mp3").toString(),
        )
        assertEquals("https://nas.local/", WebDavServer.normalizeBaseUrl("nas.local")!!.toString())
        assertNull(WebDavServer.normalizeBaseUrl("ftp://nas.local/"))
        assertNull(WebDavServer.normalizeBaseUrl("  "))
    }

    private fun get(url: String) = client.newCall(Request.Builder().url(url).build()).execute().close()

    private suspend fun statusOf(block: suspend () -> Unit): Int =
        try {
            block()
            fail("No error")
            0
        } catch (e: HttpStatusException) {
            e.status
        }

    private suspend fun assertNotWebDav(block: suspend () -> Unit) {
        try {
            block()
            fail("No error")
        } catch (_: NotWebDavException) {
        }
    }

}
