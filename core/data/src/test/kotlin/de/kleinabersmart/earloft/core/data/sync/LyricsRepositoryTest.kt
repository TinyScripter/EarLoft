package de.kleinabersmart.earloft.core.data.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.repository.LrclibClient
import de.kleinabersmart.earloft.core.data.repository.LyricsRepository
import de.kleinabersmart.earloft.core.data.repository.LyricsSettings
import de.kleinabersmart.earloft.core.data.repository.SongLyrics
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.LyricsEntity
import de.kleinabersmart.earloft.core.datasource.RawArtist
import de.kleinabersmart.earloft.core.datasource.RawTrack
import de.kleinabersmart.earloft.core.model.LyricLine
import de.kleinabersmart.earloft.core.model.Lyrics
import de.kleinabersmart.earloft.core.model.LyricsKind
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
class LyricsRepositoryTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var lyrics: LyricsRepository
    private lateinit var settings: LyricsSettings
    private val nd = FakeServer("nd", listOf(track("a"), track("b", artist = "Band feat. Guest"), track("c")))
    private val synced = Lyrics.Synced(listOf(LyricLine(0, "One"), LyricLine(5_000, "Two café")))

    // Fake LRCLIB: responses per path, all requests recorded for inspection.
    private val lrclib = MockWebServer()
    private val lrclibResponses = mutableMapOf<String, MockResponse>()
    private val lrclibRequests = CopyOnWriteArrayList<RecordedRequest>()

    /** Answered in order before [lrclibResponses]. */
    private val lrclibFirst = java.util.concurrent.ConcurrentLinkedQueue<MockResponse>()

    /** Runs while LRCLIB receives a request (the query is then in flight). */
    @Volatile
    private var onLrclibRequest: (() -> Unit)? = null

    @Before
    fun setUp() = runTest {
        lrclib.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                lrclibRequests += request
                onLrclibRequest?.invoke()
                lrclibFirst.poll()?.let { return it }
                return lrclibResponses[request.url.encodedPath] ?: MockResponse.Builder().code(404).build()
            }
        }
        lrclib.start()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        db.librarySyncer().syncAdding(db, nd)
        settings = LyricsSettings(context)
        val client = LrclibClient(OkHttpClient(), lrclib.url("/").toString().trimEnd('/'))
        lyrics = LyricsRepository(db.lyricsDao(), db.mergeDao(), FixedSources(nd), settings, client)
        lyrics.setOnlineLyrics(false)
    }

    @After
    fun tearDown() {
        db.close()
        lrclib.close()
    }

    @Test
    fun `found lyrics are cached and not fetched twice`() = runTest {
        nd.lyrics["a"] = synced

        assertEquals(synced, lyrics.lyrics(songId("a")))
        assertEquals(synced, lyrics.lyrics(songId("a")))

        assertEquals(listOf("lyrics a"), nd.calls)
    }

    @Test
    fun `plain lyrics survive the round trip`() = runTest {
        nd.lyrics["a"] = Lyrics.Plain("Line 1\nLine 2")

        lyrics.lyrics(songId("a"))

        assertEquals(Lyrics.Plain("Line 1\nLine 2"), lyrics.lyrics(songId("a")))
        assertEquals(1, nd.calls.size)
    }

    @Test
    fun `missing lyrics are remembered for a while and then asked again`() = runTest {
        val id = songId("b")

        assertEquals(Lyrics.None, lyrics.lyrics(id))
        assertEquals(Lyrics.None, lyrics.lyrics(id))
        assertEquals(1, nd.calls.size)

        // Let the entry age: after expiry it is queried again and the lyrics added in the meantime are found.
        db.lyricsDao().upsert(LyricsEntity(id, LyricsKind.NONE, "", "", fetchedAt = 0))
        nd.lyrics["b"] = synced
        assertEquals(synced, lyrics.lyrics(id))
        assertEquals(2, nd.calls.size)
    }

    @Test
    fun `unreachable server is not cached as missing`() = runTest {
        val id = songId("a")
        nd.failure = IOException("offline")

        assertEquals(Lyrics.Unavailable, lyrics.lyrics(id))

        nd.failure = null
        nd.lyrics["a"] = synced
        assertEquals(synced, lyrics.lyrics(id))
    }

    @Test
    fun `stale lyrics are asked for again and still shown while no source answers`() = runTest {
        val id = songId("a")
        nd.lyrics["a"] = Lyrics.Plain("Old")
        lyrics.lyrics(id)
        // The song changed (maybe only its cover) and the server is out of reach.
        db.mergeDao().markLyricsStale(listOf(id))
        nd.failure = IOException("offline")

        assertEquals(Lyrics.Plain("Old"), lyrics.lyrics(id))
        assertEquals(LyricsEntity.STALE, db.lyricsDao().get(id)!!.fetchedAt)

        nd.failure = null
        nd.lyrics["a"] = synced
        assertEquals(synced, lyrics.lyrics(id))
        assertEquals("stored again, no longer stale", synced, lyrics.lyrics(id))
        assertEquals("the first lookup and the one after the change; the stored one counts again", 2, nd.calls.size)
    }

    @Test
    fun `stale lyrics go once the sources answer that there are none`() = runTest {
        val id = songId("a")
        nd.lyrics["a"] = Lyrics.Plain("Old")
        lyrics.lyrics(id)
        db.mergeDao().markLyricsStale(listOf(id))

        // Removed from the file.
        nd.lyrics.remove("a")

        assertEquals(Lyrics.None, lyrics.lyrics(id))
        assertEquals(LyricsKind.NONE, db.lyricsDao().get(id)!!.kind)
    }

    @Test
    fun `song without server source has no lyrics and asks nobody`() = runTest {
        val id = songId("a")
        db.openHelper.writableDatabase.execSQL("DELETE FROM song_sources")

        assertEquals(Lyrics.None, lyrics.lyrics(id))
        assertEquals(emptyList<String>(), nd.calls)
        assertEquals(0, lrclibRequests.size)
    }

    @Test
    fun `switched off, LRCLIB is not asked`() = runTest {
        lrclibResponses["/api/get"] = entry(synced = "[00:01.00] Online")

        assertEquals(Lyrics.None, lyrics.lyrics(songId("b")))
        assertEquals(0, lrclibRequests.size)
    }

    @Test
    fun `LRCLIB fills in what the servers lack, asked with title, artist and duration`() = runTest {
        lyrics.setOnlineLyrics(true)
        lrclibResponses["/api/get"] = entry(synced = "[00:01.00] Online\n[00:04.50] Two")
        val id = songId("b")

        val expected = Lyrics.Synced(listOf(LyricLine(1_000, "Online"), LyricLine(4_500, "Two")))
        assertEquals(SongLyrics(expected, fromLrclib = true), lyrics.songLyrics(id))
        // From the cache, too, with source.
        assertEquals(SongLyrics(expected, fromLrclib = true), lyrics.songLyrics(id))

        val request = lrclibRequests.single().url
        assertEquals("Title b", request.queryParameter("track_name"))
        assertEquals("Band feat. Guest", request.queryParameter("artist_name"))
        assertEquals("100", request.queryParameter("duration"))
        assertEquals("lrclib", db.lyricsDao().get(id)!!.origin)
    }

    @Test
    fun `without asking online, LRCLIB stays silent and plain or missing lyrics are not stored while it is enabled`() = runTest {
        lyrics.setOnlineLyrics(true)
        lrclibResponses["/api/get"] = entry(synced = "[00:01.00] Online")
        nd.lyrics["a"] = Lyrics.Plain("From the server")

        assertEquals(SongLyrics(Lyrics.Plain("From the server")), lyrics.songLyrics(songId("a"), askOnline = false))
        assertEquals(SongLyrics(Lyrics.None), lyrics.songLyrics(songId("b"), askOnline = false))
        assertEquals(0, lrclibRequests.size)
        assertNull(db.lyricsDao().get(songId("a")))
        assertNull(db.lyricsDao().get(songId("b")))

        // The player still asks LRCLIB afterwards; what it found then also serves the mini player.
        val online = Lyrics.Synced(listOf(LyricLine(1_000, "Online")))
        assertEquals(SongLyrics(online, fromLrclib = true), lyrics.songLyrics(songId("b")))
        assertEquals(SongLyrics(online, fromLrclib = true), lyrics.songLyrics(songId("b"), askOnline = false))
        assertEquals(1, lrclibRequests.size)
    }

    @Test
    fun `without asking online, synced server lyrics are stored as usual`() = runTest {
        lyrics.setOnlineLyrics(true)
        nd.lyrics["a"] = synced

        assertEquals(SongLyrics(synced), lyrics.songLyrics(songId("a"), askOnline = false))
        assertEquals("nd", db.lyricsDao().get(songId("a"))!!.origin)
        assertEquals(0, lrclibRequests.size)
    }

    @Test
    fun `without asking online and LRCLIB off, everything is stored as usual`() = runTest {
        assertEquals(SongLyrics(Lyrics.None), lyrics.songLyrics(songId("b"), askOnline = false))
        assertEquals(LyricsKind.NONE, db.lyricsDao().get(songId("b"))!!.kind)
    }

    @Test
    fun `certainly none only when every enabled source answered that there are none`() = runTest {
        nd.lyrics["a"] = synced
        assertFalse(lyrics.certainlyNone(songId("a")))
        assertTrue(lyrics.certainlyNone(songId("b")))

        // A server that doesn't answer proves nothing.
        nd.failure = IOException("offline")
        assertFalse(lyrics.certainlyNone(songId("c")))
        nd.failure = null

        // Expired "none" is looked up again (here with lyrics added meanwhile).
        db.lyricsDao().upsert(LyricsEntity(songId("b"), LyricsKind.NONE, "", "", fetchedAt = 1))
        nd.lyrics["b"] = Lyrics.Plain("Added")
        assertFalse(lyrics.certainlyNone(songId("b")))
        assertEquals(0, lrclibRequests.size)
    }

    @Test
    fun `with LRCLIB enabled, certainly none only once the player asked it, and the check never asks it`() = runTest {
        lyrics.setOnlineLyrics(true)
        val id = songId("b")

        assertFalse(lyrics.certainlyNone(id))
        assertEquals(0, lrclibRequests.size)

        // The player shows the lyrics: LRCLIB has none either.
        assertEquals(Lyrics.None, lyrics.lyrics(id))
        val asked = lrclibRequests.size
        assertTrue(lyrics.certainlyNone(id))
        assertEquals(asked, lrclibRequests.size)
    }

    @Test
    fun `a server that can't be loaded is no proof of none and nothing is stored`() = runTest {
        // The song's server is in the database, but without its password (after a restore) the registry doesn't load it.
        val withoutServer = LyricsRepository(db.lyricsDao(), db.mergeDao(), FixedSources(), settings, LrclibClient(OkHttpClient(), lrclib.url("/").toString().trimEnd('/')))
        val id = songId("b")

        assertEquals(Lyrics.Unavailable, withoutServer.lyrics(id))
        assertFalse(withoutServer.certainlyNone(id))
        assertNull(db.lyricsDao().get(id))

        // Loaded again: its answer counts.
        assertTrue(lyrics.certainlyNone(id))
    }

    @Test
    fun `stored changes also report lyrics marked stale by a sync`() = runBlocking {
        val id = songId("b")
        assertTrue(lyrics.certainlyNone(id))
        val emissions = Channel<Unit>(Channel.UNLIMITED)
        val collecting = launch { lyrics.storedChanges(id).collect { emissions.send(it) } }
        withTimeout(5.seconds) { emissions.receive() }

        db.mergeDao().markLyricsStale(listOf(id))

        withTimeout(5.seconds) { emissions.receive() }
        collecting.cancel()
        // Checked again: the stale "none" no longer counts, and the server now has lyrics.
        nd.lyrics["b"] = Lyrics.Plain("Added")
        assertFalse(lyrics.certainlyNone(id))
    }

    @Test
    fun `without a hit for the full artist the first one is asked`() = runTest {
        lyrics.setOnlineLyrics(true)
        lrclibResponses["/api/get"] = MockResponse.Builder().code(404).build()

        assertEquals(Lyrics.None, lyrics.lyrics(songId("b")))

        val asked = lrclibRequests.filter { it.url.encodedPath == "/api/get" }.map { it.url.queryParameter("artist_name") }
        assertEquals(listOf("Band feat. Guest", "Band"), asked)
    }

    @Test
    fun `synced lyrics from LRCLIB beat plain ones from the server, plain ones do not`() = runTest {
        lyrics.setOnlineLyrics(true)
        nd.lyrics["a"] = Lyrics.Plain("From the server")
        nd.lyrics["b"] = Lyrics.Plain("Also from the server")
        lrclibResponses["/api/get"] = entry(synced = "[00:01.00] Online")

        assertEquals(Lyrics.Synced(listOf(LyricLine(1_000, "Online"))), lyrics.lyrics(songId("a")))

        lrclibResponses["/api/get"] = entry(plain = "Online static")
        assertEquals(SongLyrics(Lyrics.Plain("Also from the server")), lyrics.songLyrics(songId("b")))
        assertEquals("nd", db.lyricsDao().get(songId("b"))!!.origin)
    }

    @Test
    fun `search results only count with the same title and artist and only as plain text`() = runTest {
        lyrics.setOnlineLyrics(true)
        lrclibResponses["/api/search"] = json(
            """
            [
              {"trackName":"Other song","artistName":"Band","instrumental":false,"plainLyrics":"Wrong","syncedLyrics":null},
              {"trackName":"Title A","artistName":"band","instrumental":false,"plainLyrics":"Right\nLine 2","syncedLyrics":"[00:01.00] Live"}
            ]
            """,
        )

        assertEquals(Lyrics.Plain("Right\nLine 2"), lyrics.lyrics(songId("a")))
    }

    @Test
    fun `instrumental entries have no lyrics`() = runTest {
        lyrics.setOnlineLyrics(true)
        lrclibResponses["/api/get"] = json("""{"instrumental":true,"plainLyrics":null,"syncedLyrics":null}""")

        assertEquals(Lyrics.None, lyrics.lyrics(songId("a")))
    }

    @Test
    fun `unreachable LRCLIB is not cached as missing`() = runTest {
        lyrics.setOnlineLyrics(true)
        lrclibResponses["/api/get"] = MockResponse.Builder().code(503).build()
        val id = songId("a")

        assertEquals(Lyrics.Unavailable, lyrics.lyrics(id))
        assertNull(db.lyricsDao().get(id))

        lrclibResponses["/api/get"] = json("not json")
        assertEquals(Lyrics.Unavailable, lyrics.lyrics(id))
    }

    @Test
    fun `a plain server text is not stored while LRCLIB was unreachable`() = runTest {
        lyrics.setOnlineLyrics(true)
        nd.lyrics["a"] = Lyrics.Plain("From the server")
        lrclibResponses["/api/get"] = MockResponse.Builder().code(503).build()
        val id = songId("a")

        assertEquals(Lyrics.Plain("From the server"), lyrics.lyrics(id))
        assertNull(db.lyricsDao().get(id))

        lrclibResponses["/api/get"] = entry(synced = "[00:01.00] Online")
        assertEquals(SongLyrics(Lyrics.Synced(listOf(LyricLine(1_000, "Online"))), fromLrclib = true), lyrics.songLyrics(id))
    }

    @Test
    fun `a LRCLIB answer arriving after switching off is neither shown nor stored`() = runTest {
        lyrics.setOnlineLyrics(true)
        lrclibResponses["/api/get"] = entry(synced = "[00:01.00] Online")
        onLrclibRequest = { runBlocking { lyrics.setOnlineLyrics(false) } }
        val id = songId("a")

        assertEquals(SongLyrics(Lyrics.None), lyrics.songLyrics(id))

        assertEquals("", db.lyricsDao().get(id)!!.origin)
        assertEquals(LyricsKind.NONE, db.lyricsDao().get(id)!!.kind)
    }

    @Test
    fun `switched on during a server query, plain lyrics are not stored so LRCLIB is asked next time`() = runTest {
        nd.lyrics["a"] = Lyrics.Plain("From the server")
        nd.onLyrics = { lyrics.setOnlineLyrics(true) }
        val id = songId("a")

        assertEquals(Lyrics.Plain("From the server"), lyrics.lyrics(id))
        assertNull(db.lyricsDao().get(id))
    }

    @Test
    fun `a short rate limit is waited out once, a long one counts as unreachable`() = runTest {
        lyrics.setOnlineLyrics(true)
        lrclibFirst += MockResponse.Builder().code(429).addHeader("Retry-After", "0").build()
        lrclibResponses["/api/get"] = entry(plain = "Online")

        assertEquals(Lyrics.Plain("Online"), lyrics.lyrics(songId("a")))
        assertEquals(2, lrclibRequests.size)

        lrclibFirst += MockResponse.Builder().code(429).addHeader("Retry-After", "60").build()
        assertEquals(Lyrics.Unavailable, lyrics.lyrics(songId("c")))
        assertEquals(3, lrclibRequests.size)
    }

    @Test
    fun `LRCLIB requests carry the app ID and a User-Agent with the project link`() = runTest {
        lyrics.setOnlineLyrics(true)
        lrclibResponses["/api/get"] = entry(plain = "Online")

        lyrics.lyrics(songId("a"))

        val request = lrclibRequests.single()
        assertEquals("q4z9gOt2recwZnWBv6JIvmu8SkE9mNd7v0IkCA_1G_c", request.headers["Lrclib-App-Id"])
        assertTrue(request.headers["User-Agent"]!!.contains("https://github.com/TinyScripter/EarLoft"))
    }

    @Test
    fun `a rejected app ID is dropped and the request repeated without it`() = runTest {
        lyrics.setOnlineLyrics(true)
        lrclibFirst += MockResponse.Builder().code(401).build()
        lrclibResponses["/api/get"] = entry(plain = "Online")

        assertEquals(Lyrics.Plain("Online"), lyrics.lyrics(songId("a")))
        assertEquals(listOf(true, false), lrclibRequests.map { it.headers["Lrclib-App-Id"] != null })

        // Later requests leave it out from the start.
        lyrics.lyrics(songId("c"))
        assertNull(lrclibRequests.last().headers["Lrclib-App-Id"])
        assertEquals(3, lrclibRequests.size)
    }

    @Test
    fun `local songs are looked up online too`() = runTest {
        lyrics.setOnlineLyrics(true)
        val id = songId("a")
        db.openHelper.writableDatabase.execSQL("DELETE FROM song_sources")
        lrclibResponses["/api/get"] = entry(plain = "Online")

        assertEquals(Lyrics.Plain("Online"), lyrics.lyrics(id))
        assertEquals(emptyList<String>(), nd.calls)
    }

    @Test
    fun `switching on forgets missing and plain server lyrics, switching off forgets those from LRCLIB`() = runTest {
        val a = songId("a")
        val b = songId("b")
        val c = songId("c")
        nd.lyrics["a"] = Lyrics.Plain("From the server")
        lyrics.lyrics(a)
        lyrics.lyrics(b)
        db.lyricsDao().upsert(LyricsEntity(c, LyricsKind.PLAIN, "File", "embedded", fetchedAt = 1))

        lyrics.setOnlineLyrics(true)
        assertNull(db.lyricsDao().get(a))
        assertNull(db.lyricsDao().get(b))
        assertEquals("embedded", db.lyricsDao().get(c)!!.origin)

        lrclibResponses["/api/get"] = entry(synced = "[00:01.00] Online")
        lyrics.lyrics(b)
        lyrics.setOnlineLyrics(false)
        assertNull(db.lyricsDao().get(b))
        assertEquals(Lyrics.None, lyrics.lyrics(b))
    }

    private fun entry(synced: String? = null, plain: String? = null): MockResponse {
        val body = org.json.JSONObject()
            .put("trackName", "Title")
            .put("artistName", "Band")
            .put("instrumental", false)
            .put("syncedLyrics", synced ?: org.json.JSONObject.NULL)
            .put("plainLyrics", plain ?: org.json.JSONObject.NULL)
        return json(body.toString())
    }

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body.trimIndent()).build()

    private suspend fun songId(remoteId: String) = db.syncDao().getSongSource("nd:$remoteId")!!.songId

    private fun track(remoteId: String, artist: String = "Band") = RawTrack(
        remoteId = remoteId,
        title = "Title $remoteId",
        artistDisplay = artist,
        artists = listOf(RawArtist("Band")),
        albumTitle = "Album",
        albumArtistDisplay = "Band",
        albumArtists = listOf(RawArtist("Band")),
        durationMs = 100_000,
        lastModified = 1,
    )
}
