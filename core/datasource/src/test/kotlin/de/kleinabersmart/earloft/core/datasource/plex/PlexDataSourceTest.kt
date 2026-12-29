package de.kleinabersmart.earloft.core.datasource.plex

import de.kleinabersmart.earloft.core.datasource.IncompleteScanException
import de.kleinabersmart.earloft.core.datasource.RemotePlaylist
import de.kleinabersmart.earloft.core.datasource.RemotePlaylistInfo
import de.kleinabersmart.earloft.core.datasource.local.FallbackNames
import de.kleinabersmart.earloft.core.network.plex.PlexApi
import de.kleinabersmart.earloft.core.network.plex.PlexClientInfo
import de.kleinabersmart.earloft.core.network.plex.PlexServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class PlexDataSourceTest {

    private val names = FallbackNames("Unknown title", "Unknown artist", "Unknown album", "Various artists")
    private lateinit var mockServer: MockWebServer
    private lateinit var source: PlexDataSource

    /** Tracks of library 1 by `X-Plex-Container-Start`; albums by [albumPage]. */
    private var trackPage: (start: Int, size: Int) -> String = { _, _ -> container(emptyList()) }
    private var albumPage: (sort: String, start: Int) -> String = { _, _ -> container(emptyList()) }
    private var playlistItems: List<Pair<String, Long>> = emptyList()
    private val requests = mutableListOf<String>()

    /** `respectTags` of the music library ("Prefer local metadata"); `null`: the settings are not readable (shared server). */
    private var respectTags: Boolean? = true

    @Before
    fun setUp() {
        mockServer = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.url
                    val path = url.encodedPath.removePrefix("/plex/")
                    synchronized(requests) { requests += "${request.method} $path${url.encodedQuery?.let { "?$it" } ?: ""}" }
                    val start = url.queryParameter("X-Plex-Container-Start")?.toInt() ?: 0
                    val size = url.queryParameter("X-Plex-Container-Size")?.toInt() ?: Int.MAX_VALUE
                    val body = when {
                        path == "library/sections" ->
                            """{"MediaContainer":{"Directory":[{"key":"1","type":"artist","title":"Musik"},{"key":"2","type":"movie","title":"Filme"}]}}"""
                        path == "library/sections/1/all" && url.queryParameter("userRating") == "10" -> when (url.queryParameter("type")) {
                            "10" -> container(listOf(trackJson("t1", 11, rating = 10)))
                            "9" -> container(listOf("""{"ratingKey":"a1","userRating":10,"lastRatedAt":5}"""))
                            else -> container(emptyList())
                        }
                        path == "library/sections/1/all" && url.queryParameter("type") == "9" ->
                            albumPage(url.queryParameter("sort").orEmpty(), start)
                        path == "library/sections/1/all" && url.queryParameter("type") == "10" && url.queryParameter("album.id") != null ->
                            container(url.queryParameter("album.id")!!.split(",").map { trackJson("t-$it", 1, album = it) })
                        path == "library/sections/1/all" && url.queryParameter("type") == "10" -> trackPage(start, size)
                        path == "library/sections/1/prefs" -> respectTags?.let {
                            """{"MediaContainer":{"Setting":[{"id":"hidden","value":0},{"id":"respectTags","value":$it,"type":"bool"}]}}"""
                        } ?: return MockResponse.Builder().code(401).build()
                        path == "playlists/p1/items" && request.method == "GET" ->
                            container(playlistItems.map { (key, itemId) -> trackJson(key, key.hashCode().toLong() and 0xffff, playlistItemId = itemId) })
                        path == "playlists/p1" && request.method == "GET" ->
                            container(listOf("""{"ratingKey":"p1","title":"Summer","updatedAt":42}"""))
                        request.method != "GET" -> return MockResponse.Builder().code(200).build()
                        else -> return MockResponse.Builder().code(404).build()
                    }
                    return MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
                }
            }
            start()
        }
        val server = PlexServer("px", mockServer.url("/plex/"), token = "tok", machineId = "m1", clientId = "earloft-test")
        source = PlexDataSource(server, "Test", PlexApi(OkHttpClient(), PlexClientInfo("Test", "1.0")), names)
    }

    @After
    fun tearDown() {
        mockServer.close()
    }

    @Test
    fun `a music library that replaces the tags is recognized, unreadable settings count as no`() = runTest {
        assertFalse(source.replacesTags())
        respectTags = false
        assertTrue(source.replacesTags())
        respectTags = null
        assertFalse(source.replacesTags())
        // Only the music library is asked.
        assertTrue(requests.none { "sections/2" in it })
    }

    @Test
    fun `full scan reads the music libraries in pages up to the total and takes album details`() = runTest {
        albumPage = { _, _ -> container(listOf("""{"ratingKey":"a1","addedAt":1000,"Genre":[{"tag":"Jazz"}]}"""), total = 1) }
        // Pages of two although 500 were asked for (a proxy cutting them short).
        trackPage = { start, size -> container((start until minOf(start + minOf(size, 2), 5)).map { trackJson("t$it", it + 100L, album = "a1") }, total = 5) }

        val tracks = source.fullScan().toList().flatMap { it.tracks }

        assertEquals(listOf("t0.100", "t1.101", "t2.102", "t3.103", "t4.104"), tracks.map { it.remoteId })
        assertEquals(listOf("Jazz"), tracks.first().genres)
        assertEquals(1_000_000L, tracks.first().dateAdded)
        // Only the music library, sorted by creation in Plex (stable pages).
        assertTrue(requests.none { "sections/2" in it })
        assertTrue(requests.filter { "type=10" in it }.all { "sort=id" in it })
    }

    @Test
    fun `a track removed before the offset during the scan starts the library over`() = runTest {
        var removed = false
        trackPage = { start, _ ->
            // After the first page t1 disappears: the overlap no longer matches.
            val all = (0 until 4).map { "t$it" }.filterNot { removed && it == "t1" }
            val page = all.drop(start).take(2).map { trackJson(it, 1) }
            if (start == 0) removed = true
            container(page, total = all.size)
        }

        val ids = source.fullScan().toList().flatMap { batch -> batch.tracks.map { PlexIds.ratingKey(it.remoteId) } }

        // The first attempt is given up after the shift; the second delivers the whole library.
        assertEquals(listOf("t0", "t1", "t0", "t2", "t3"), ids)
    }

    @Test
    fun `a library that keeps shifting aborts instead of deleting`() = runTest {
        var round = 0
        trackPage = { start, _ ->
            if (start == 0) round++
            // Each round loses its second track before the next page.
            val page = if (start == 0) listOf(trackJson("r$round-a", 1), trackJson("r$round-b", 1)) else listOf(trackJson("x", 1))
            container(page, total = 4)
        }

        try {
            source.fullScan().toList()
            fail("Expected an incomplete scan")
        } catch (e: IncompleteScanException) {
            assertEquals("Musik", e.libraryName)
        }
    }

    @Test
    fun `quick sync takes the tracks of the albums added after the time`() = runTest {
        albumPage = { sort, _ ->
            assertEquals("addedAt:desc", sort)
            container(listOf("""{"ratingKey":"new","addedAt":2000}""", """{"ratingKey":"old","addedAt":500}"""))
        }

        val tracks = source.tracksAddedSince(1_000_000L)

        assertEquals(listOf("t-new"), tracks.map { PlexIds.ratingKey(it.remoteId) })
        assertEquals(2_000_000L, tracks.single().dateAdded)
    }

    @Test
    fun `favorites are the five-star ratings per kind`() = runTest {
        val starred = source.starred()

        assertEquals(setOf("t1.11"), starred.songs.keys)
        assertEquals(mapOf("a1" to 5_000L), starred.albums)
        assertTrue(starred.artists.isEmpty())
    }

    @Test
    fun `replacing keeps the common beginning and removes the rest from the back`() = runTest {
        playlistItems = listOf("a" to 1L, "b" to 2L, "c" to 3L)
        val current = RemotePlaylist(RemotePlaylistInfo("p1", "Summer", 42_000), listOf("a.1", "b.2", "c.3"))
        requests.clear()

        source.replacePlaylist(current, "Summer", listOf("a.1", "d.4"))

        val changes = requests.filter { !it.startsWith("GET") }
        assertEquals("DELETE playlists/p1/items/3", changes[0])
        assertEquals("DELETE playlists/p1/items/2", changes[1])
        assertTrue(changes[2].startsWith("PUT playlists/p1/items?uri="))
        assertEquals("server://m1/com.plexapp.plugins.library/library/metadata/d", uriOf(changes[2]))
        assertEquals(3, changes.size)
    }

    @Test
    fun `replacing many entries empties the playlist first and renames last`() = runTest {
        playlistItems = (1..30).map { "x$it" to it.toLong() }
        val current = RemotePlaylist(RemotePlaylistInfo("p1", "Summer", 42_000), playlistItems.map { "${it.first}.1" })
        requests.clear()

        source.replacePlaylist(current, "Winter", listOf("y.1"))

        val changes = requests.filter { !it.startsWith("GET") }
        assertEquals("DELETE playlists/p1/items", changes[0])
        assertTrue(changes[1].startsWith("PUT playlists/p1/items?uri="))
        assertEquals("PUT playlists/p1?title=Winter", changes[2])
    }

    @Test
    fun `the cast URL names the file or the item and carries the token`() {
        val original = source.externalStreamUrl("t1.11")
        val converted = source.externalMp3Stream("t1.11", 320)

        assertTrue(original.contains("/plex/library/parts/11/file?X-Plex-Token=tok"))
        assertEquals("audio/mpeg", converted.mimeType)
        assertFalse(converted.reloadable)
        val url = converted.url.toHttpUrl()
        assertTrue(url.encodedPath.endsWith("music/:/transcode/universal/start.mp3"))
        assertEquals("/library/metadata/t1", url.queryParameter("path"))
        assertEquals("320", url.queryParameter("musicBitrate"))
        assertEquals("tok", url.queryParameter("X-Plex-Token"))
    }

    @Test
    fun `a song keeps its session when it is cast again`() {
        fun session(remoteId: String) =
            source.externalMp3Stream(remoteId, 320).url.toHttpUrl().queryParameter("X-Plex-Session-Identifier")

        // Plex answers 400 to the song it converted last under another session.
        assertEquals(session("t1.11"), session("t1.11"))
        assertNotEquals(session("t1.11"), session("t2.12"))
    }

    private fun uriOf(request: String): String? = "http://x/${request.substringAfter(' ')}".toHttpUrl().queryParameter("uri")

    private fun container(items: List<String>, total: Int? = null): String =
        """{"MediaContainer":{"size":${items.size}${total?.let { ",\"totalSize\":$it" } ?: ""},"Metadata":[${items.joinToString(",")}]}}"""

    private fun trackJson(key: String, partId: Long, album: String = "a1", rating: Int? = null, playlistItemId: Long? = null): String =
        """{"ratingKey":"$key","type":"track","title":"Song $key","parentRatingKey":"$album","parentTitle":"Album",""" +
            """"grandparentRatingKey":"ar","grandparentTitle":"Artist","duration":1000,""" +
            (rating?.let { """"userRating":$it,"lastRatedAt":7,""" } ?: "") +
            (playlistItemId?.let { """"playlistItemID":$it,""" } ?: "") +
            """"Media":[{"id":1,"container":"mp3","Part":[{"id":$partId,"size":10}]}]}"""
}
