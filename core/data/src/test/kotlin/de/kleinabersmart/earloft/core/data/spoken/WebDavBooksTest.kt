package de.kleinabersmart.earloft.core.data.spoken

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import de.kleinabersmart.earloft.core.data.repository.ConnectionResult
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.sync.LongScanScheduler
import de.kleinabersmart.earloft.core.data.sync.LongScans
import de.kleinabersmart.earloft.core.data.sync.SweepGuard
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookmarkEntity
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.core.datasource.local.LocalBookScanner
import de.kleinabersmart.earloft.core.datasource.tags.RemoteTagReader
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsApi
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import de.kleinabersmart.earloft.core.network.webdav.WebDavServer
import de.kleinabersmart.earloft.core.network.webdav.WebDavServerRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** The audiobooks of a WebDAV share in the library (`datasource_webdav_plex.md` 5.3), against a share on a mock server. */
@RunWith(RobolectricTestRunner::class)
class WebDavBooksTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mockServer = MockWebServer()
    private val requests = CopyOnWriteArrayList<String>()

    /** Path below `/share/` → content; folders follow from the paths. */
    private val files = ConcurrentHashMap<String, ByteArray>()

    /** Files that answer with this status instead of their content. */
    private val failing = ConcurrentHashMap<String, Int>()

    /** Files whose answer waits until their latch opens; [reachedGate] opens when one is requested. */
    private val gates = ConcurrentHashMap<String, CountDownLatch>()
    private val reachedGate = CountDownLatch(1)
    private val sample: ByteArray = javaClass.getResourceAsStream("/webdav/book.mp3")!!.readBytes()

    private lateinit var db: EarLoftDatabase
    private lateinit var servers: WebDavBookServers
    private lateinit var books: WebDavBooks
    private val scheduler = RecordingScheduler()

    /** Lets Media3 see load errors under Robolectric (see `RemoteTagReaderTest`). */
    private val ticker = Thread {
        try {
            while (true) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(TICK_MS))
                Thread.sleep(TICK_MS / 10)
            }
        } catch (_: InterruptedException) {
            // Test over.
        }
    }.apply { isDaemon = true }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        mockServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.pathSegments.drop(1).filter { it.isNotEmpty() }.joinToString("/")
                requests += "${request.method} $path"
                return when (request.method) {
                    "PROPFIND" -> listing(path)
                    "GET" -> gates[path]?.let { gate ->
                        reachedGate.countDown()
                        gate.await(GATE_S, TimeUnit.SECONDS)
                        null
                    } ?: failing[path]?.let { MockResponse.Builder().code(it).build() }
                        ?: files[path]?.let { ranged(it, request.headers["Range"]) }
                        ?: MockResponse.Builder().code(404).build()
                    else -> MockResponse.Builder().code(405).build()
                }
            }
        }
        mockServer.start()
        ticker.start()
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        val dao = db.bookDao()
        val client = OkHttpClient()
        servers = testWebDavBookServers(context, dao, client = client, longScans = LongScans(context))
        val api = AbsApi(client)
        val covers = BookCovers(
            context, dao, db.podcastDao(), testAudiobookshelfServers(dao, MemorySecrets(), api), api, PodcastFeedApi(client),
            LocalBookScanner(context), servers, RemoteTagReader(context, client),
        )
        books = testWebDavBooks(context, dao, covers, servers, client, scheduler)
    }

    @After
    fun tearDown() {
        ticker.interrupt()
        mockServer.close()
        db.close()
    }

    @Test
    fun `the first sync stores the books with their file addresses and reports none as new`() = io {
        put("books/Anna/Erstes/01.mp3", "books/Anna/Erstes/02.mp3", "books/Zweites.mp3")
        val id = addShare("books")

        val sync = books.syncSafely(id)

        assertTrue(sync.complete)
        assertTrue(sync.result.ok)
        assertTrue(sync.result.newBooks.isEmpty())
        val stored = db.bookDao().booksOf(id).associateBy { it.remoteId }
        assertEquals(setOf("Anna/Erstes/", "Zweites.mp3"), stored.keys)
        val tracks = db.bookDao().tracks(stored.getValue("Anna/Erstes/").bookId)
        assertEquals(
            listOf(url("books/Anna/Erstes/01.mp3"), url("books/Anna/Erstes/02.mp3")),
            tracks.sortedBy { it.trackIndex }.map { it.remoteFileId },
        )
        assertTrue(db.bookDao().webDavServer(id)!!.lastFullSyncAt > 0)
    }

    @Test
    fun `an unchanged share reads no file again and a new book is reported`() = io {
        put("books/Anna/Erstes/01.mp3", "books/Zweites.mp3")
        val id = addShare("books")
        books.syncSafely(id)
        requests.clear()

        val again = books.syncSafely(id)
        assertTrue(again.result.newBooks.isEmpty())
        assertTrue(requests.toString(), requests.none { it.startsWith("GET") })

        put("books/Drittes.mp3")
        val added = books.syncSafely(id)
        assertEquals(1, added.result.newBooks.size)
        assertTrue(requests.filter { it.startsWith("GET") }.all { it == "GET books/Drittes.mp3" })
    }

    @Test
    fun `a removed file takes its book along, the others keep their progress`() = io {
        put("books/Eins.mp3", "books/Zwei.mp3", "books/Drei.mp3")
        val id = addShare("books")
        books.syncSafely(id)
        val eins = db.bookDao().bookByRemote(id, "Eins.mp3")!!
        db.bookDao().upsertProgress(BookProgressEntity(eins.bookId, positionMs = 1234, durationMs = 5000, updatedAt = 1))

        files.remove("books/Drei.mp3")
        books.syncSafely(id)

        assertNull(db.bookDao().bookByRemote(id, "Drei.mp3"))
        assertEquals(eins.bookId, db.bookDao().bookByRemote(id, "Eins.mp3")!!.bookId)
        assertEquals(1234L, db.bookDao().progressOf(listOf(eins.bookId)).single().positionMs)
    }

    @Test
    fun `an unreachable file postpones every removal`() = io {
        put("books/Eins.mp3", "books/Zwei.mp3", "books/Drei.mp3")
        val id = addShare("books")
        books.syncSafely(id)
        val syncedAt = db.bookDao().webDavServer(id)!!.lastFullSyncAt

        files.remove("books/Drei.mp3")
        put("books/Vier.mp3")
        failing["books/Vier.mp3"] = 503
        val sync = books.syncSafely(id)

        assertFalse(sync.complete)
        assertNotNull(db.bookDao().bookByRemote(id, "Drei.mp3"))
        assertEquals(syncedAt, db.bookDao().webDavServer(id)!!.lastFullSyncAt)
    }

    @Test
    fun `a changed file given up on leaves its known book as it was until it comes through`() = io {
        put("books/Anna/Buch/01.mp3", "books/Anna/Buch/02.mp3")
        val id = addShare("books")
        books.syncSafely(id)
        val book = db.bookDao().bookByRemote(id, "Anna/Buch/")!!
        db.bookDao().upsertProgress(BookProgressEntity(book.bookId, positionMs = 1234, durationMs = 5000, updatedAt = 1))

        // Both files retagged; the second one keeps failing while the share answers.
        files["books/Anna/Buch/01.mp3"] = sample + ByteArray(16)
        files["books/Anna/Buch/02.mp3"] = sample + ByteArray(16)
        failing["books/Anna/Buch/02.mp3"] = 503
        givenUpOn("books/Anna/Buch/02.mp3")
        val sync = books.syncSafely(id)

        assertTrue("the file no longer holds the share back", sync.complete)
        assertEquals(book.bookId, db.bookDao().bookByRemote(id, "Anna/Buch/")!!.bookId)
        assertEquals("the book keeps both files", 2, db.bookDao().tracks(book.bookId).size)
        assertEquals(1234L, db.bookDao().progressOf(listOf(book.bookId)).single().positionMs)

        failing.clear()
        requests.clear()
        books.syncSafely(id)
        assertTrue("the unit is read again", requests.any { it == "GET books/Anna/Buch/02.mp3" })
        assertEquals(2, db.bookDao().tracks(book.bookId).size)
        requests.clear()
        books.syncSafely(id)
        assertTrue("and then left alone", requests.none { it.startsWith("GET") })
    }

    @Test
    fun `a new book is stored without a file given up on and read again until the file comes through`() = io {
        put("books/Eins.mp3")
        val id = addShare("books")
        books.syncSafely(id)

        put("books/Anna/Neu/01.mp3", "books/Anna/Neu/02.mp3")
        failing["books/Anna/Neu/02.mp3"] = 503
        givenUpOn("books/Anna/Neu/02.mp3")
        books.syncSafely(id)
        val book = db.bookDao().bookByRemote(id, "Anna/Neu/")!!
        assertEquals(1, db.bookDao().tracks(book.bookId).size)

        // Still failing: the book stays as it is.
        books.syncSafely(id)
        assertEquals(1, db.bookDao().tracks(book.bookId).size)

        failing.clear()
        books.syncSafely(id)
        assertEquals("complete once the file comes through", 2, db.bookDao().tracks(book.bookId).size)
    }

    @Test
    fun `a share gone empty is only emptied by a sync while the app is used, never by the worker`() = io {
        put("books/Eins.mp3", "books/Zwei.mp3")
        val id = addShare("books")
        books.syncSafely(id)
        val eins = db.bookDao().bookByRemote(id, "Eins.mp3")!!
        db.bookDao().upsertProgress(BookProgressEntity(eins.bookId, positionMs = 1234, durationMs = 5000, updatedAt = 1))

        // An empty mount point: the folder is there, without books.
        files.clear()
        put("books/readme.txt")
        books.syncSafely(id)
        assertNotNull("the first sight of the drop removes nothing", db.bookDao().bookByRemote(id, "Eins.mp3"))

        olderPendingDrop(id, CONFIRM_AFTER)
        books.syncAll(background = true)
        assertNotNull("the worker doesn't confirm a drop to nothing", db.bookDao().bookByRemote(id, "Eins.mp3"))
        assertEquals(1234L, db.bookDao().progressOf(listOf(eins.bookId)).single().positionMs)

        // Opening the app syncs the share again despite its recent scan, and that confirms it.
        olderPendingDrop(id, CONFIRM_AFTER)
        requests.clear()
        books.syncStale(maxAgeMs = Long.MAX_VALUE)
        assertTrue(requests.toString(), requests.any { it.startsWith("PROPFIND") })
        assertTrue(db.bookDao().booksOf(id).isEmpty())
    }

    @Test
    fun `a drop seen again only after a long gap starts its waiting anew`() = io {
        put("books/Eins.mp3", "books/Zwei.mp3")
        val id = addShare("books")
        books.syncSafely(id)

        files.clear()
        put("books/readme.txt")
        books.syncSafely(id)
        // Another outage on another day is no confirmation of the first.
        olderPendingDrop(id, LONG_GAP)
        books.syncSafely(id)

        assertEquals(2, db.bookDao().booksOf(id).size)
        olderPendingDrop(id, CONFIRM_AFTER)
        books.syncSafely(id)
        assertTrue(db.bookDao().booksOf(id).isEmpty())
    }

    @Test
    fun `another folder with the same layout keeps the books and moves their addresses`() = io {
        put("alt/Anna/Erstes/01.mp3", "neu/Anna/Erstes/01.mp3")
        val id = addShare("alt")
        books.syncSafely(id)
        val before = db.bookDao().bookByRemote(id, "Anna/Erstes/")!!

        val changed = servers.update(id, "Hörbücher", mockServer.url("/share/neu/").toString(), USER, newPassword = null)
        assertTrue(changed.toString(), changed is ConnectionResult.Success)
        assertEquals(url("neu/Anna/Erstes/01.mp3"), db.bookDao().tracks(before.bookId).single().remoteFileId)
        books.syncSafely(id)

        assertEquals(before.bookId, db.bookDao().bookByRemote(id, "Anna/Erstes/")!!.bookId)
        assertEquals(url("neu/Anna/Erstes/01.mp3"), db.bookDao().tracks(before.bookId).single().remoteFileId)
    }

    @Test
    fun `a renamed book folder keeps progress, bookmarks and downloads and is no new book`() = io {
        put("books/Anna/Erstes/01.mp3", "books/Anna/Erstes/02.mp3", "books/Zweites.mp3")
        val id = addShare("books")
        books.syncSafely(id)
        val before = db.bookDao().bookByRemote(id, "Anna/Erstes/")!!
        startListening(before.bookId)
        val tracks = db.bookDao().tracks(before.bookId)
        db.bookDao().deleteTracks(before.bookId)
        db.bookDao().insertTracks(tracks.map { it.copy(downloadState = TrackDownload.DONE, filePath = "/files/${it.trackIndex}", fileSize = 7) })

        files.keys.filter { it.startsWith("books/Anna/Erstes/") }.forEach { files.remove(it) }
        put("books/Anna/Reihe/Erstes Buch/01.mp3", "books/Anna/Reihe/Erstes Buch/02.mp3")
        val sync = books.syncSafely(id)

        assertTrue(sync.complete)
        assertTrue("a moved book is no new one", sync.result.newBooks.isEmpty())
        assertNull(db.bookDao().bookByRemote(id, "Anna/Erstes/"))
        val after = db.bookDao().bookByRemote(id, "Anna/Reihe/Erstes Buch/")!!
        assertEquals(before.bookId, after.bookId)
        assertEquals(before.addedAt, after.addedAt)
        assertEquals(1234L, db.bookDao().progressOf(listOf(before.bookId)).single().positionMs)
        assertEquals("Kapitel", db.bookDao().bookmarksOf(listOf(before.bookId)).single().title)
        val moved = db.bookDao().tracks(before.bookId).sortedBy { it.trackIndex }
        assertEquals(listOf(url("books/Anna/Reihe/Erstes Buch/01.mp3"), url("books/Anna/Reihe/Erstes Buch/02.mp3")), moved.map { it.remoteFileId })
        assertEquals(listOf("/files/0", "/files/1"), moved.map { it.filePath })
        assertTrue(moved.all { it.downloadState == TrackDownload.DONE })
        assertEquals(2, db.bookDao().booksOf(id).size)
    }

    @Test
    fun `the share set to its parent folder leaves the file addresses and keeps the books with their progress`() = io {
        put("medien/books/Anna/Erstes/01.mp3", "medien/books/Zweites/01.mp3", "medien/books/Zweites/02.mp3")
        val id = addShare("medien/books")
        books.syncSafely(id)
        val before = db.bookDao().bookByRemote(id, "Anna/Erstes/")!!
        startListening(before.bookId)

        val changed = servers.update(id, "Hörbücher", mockServer.url("/share/medien/").toString(), USER, newPassword = null)
        assertTrue(changed.toString(), changed is ConnectionResult.Success)
        assertEquals("the file is where it was", url("medien/books/Anna/Erstes/01.mp3"), db.bookDao().tracks(before.bookId).single().remoteFileId)
        books.syncSafely(id)

        assertEquals(before.bookId, db.bookDao().bookByRemote(id, "books/Anna/Erstes/")!!.bookId)
        assertEquals(1234L, db.bookDao().progressOf(listOf(before.bookId)).single().positionMs)
        assertEquals(url("medien/books/Anna/Erstes/01.mp3"), db.bookDao().tracks(before.bookId).single().remoteFileId)
        assertEquals(setOf("books/Anna/Erstes/", "books/Zweites/"), db.bookDao().booksOf(id).mapTo(HashSet()) { it.remoteId })

        // And back to the child folder.
        servers.update(id, "Hörbücher", mockServer.url("/share/medien/books/").toString(), USER, newPassword = null)
        books.syncSafely(id)
        assertEquals(before.bookId, db.bookDao().bookByRemote(id, "Anna/Erstes/")!!.bookId)
        assertEquals(1234L, db.bookDao().progressOf(listOf(before.bookId)).single().positionMs)
    }

    @Test
    fun `a move seen while removals were postponed is taken over once they go through`() = io {
        put("books/Alt/01.mp3", "books/Zweites.mp3")
        val id = addShare("books")
        books.syncSafely(id)
        val before = db.bookDao().bookByRemote(id, "Alt/")!!
        startListening(before.bookId)

        files.remove("books/Alt/01.mp3")
        // A book with another number of files: no candidate for the move.
        put("books/Neu/01.mp3", "books/Drittes/01.mp3", "books/Drittes/02.mp3")
        failing["books/Drittes/02.mp3"] = 503
        assertFalse(books.syncSafely(id).complete)
        failing.clear()
        books.syncSafely(id)

        assertNull(db.bookDao().bookByRemote(id, "Alt/"))
        assertEquals(before.bookId, db.bookDao().bookByRemote(id, "Neu/")!!.bookId)
        assertEquals(1234L, db.bookDao().progressOf(listOf(before.bookId)).single().positionMs)
    }

    @Test
    fun `a book already started under its new path keeps its own progress`() = io {
        put("books/Alt/01.mp3", "books/Zweites.mp3")
        val id = addShare("books")
        books.syncSafely(id)
        val old = db.bookDao().bookByRemote(id, "Alt/")!!
        startListening(old.bookId)

        files.remove("books/Alt/01.mp3")
        // A book with another number of files: no candidate for the move.
        put("books/Neu/01.mp3", "books/Drittes/01.mp3", "books/Drittes/02.mp3")
        failing["books/Drittes/02.mp3"] = 503
        books.syncSafely(id)
        val started = db.bookDao().bookByRemote(id, "Neu/")!!
        db.bookDao().upsertProgress(BookProgressEntity(started.bookId, positionMs = 99, durationMs = 5000, updatedAt = 2))
        failing.clear()
        books.syncSafely(id)

        assertNull(db.bookDao().bookByRemote(id, "Alt/"))
        assertEquals(started.bookId, db.bookDao().bookByRemote(id, "Neu/")!!.bookId)
        assertEquals(99L, db.bookDao().progressOf(listOf(started.bookId)).single().positionMs)
    }

    @Test
    fun `a new book that could be either of two removed ones takes over neither`() = io {
        put("books/A/01.mp3", "books/B/01.mp3", "books/K1.mp3", "books/K2.mp3", "books/K3.mp3")
        val id = addShare("books")
        books.syncSafely(id)
        val a = db.bookDao().bookByRemote(id, "A/")!!
        startListening(a.bookId)

        files.remove("books/A/01.mp3")
        files.remove("books/B/01.mp3")
        put("books/C/01.mp3")
        val sync = books.syncSafely(id)

        assertNull(db.bookDao().bookByRemote(id, "A/"))
        assertNull(db.bookDao().bookByRemote(id, "B/"))
        val c = db.bookDao().bookByRemote(id, "C/")!!
        assertNotEquals(a.bookId, c.bookId)
        assertEquals(listOf(c.bookId), sync.result.newBooks.map { it.bookId })
        assertTrue(db.bookDao().progressOf(listOf(c.bookId)).isEmpty())
    }

    @Test
    fun `a large first scan goes to the scan worker without reading files`() = io {
        repeat(201) { put("books/Buch $it.mp3") }
        val id = addShare("books")
        requests.clear()

        val sync = books.syncSafely(id)

        assertTrue(sync.result.ok)
        assertFalse(sync.complete)
        assertEquals(listOf(id), scheduler.scheduled)
        assertTrue(requests.none { it.startsWith("GET") })
        assertTrue(db.bookDao().booksOf(id).isEmpty())

        scheduler.pending += id
        requests.clear()
        books.syncSafely(id)
        assertTrue("skipped while the worker has it", requests.isEmpty())
    }

    @Test
    fun `a disabled share is not synced and its books are hidden, also on the watch`() = io {
        put("books/Eins.mp3")
        val id = addShare("books")
        books.syncSafely(id)
        servers.setEnabled(id, false)
        requests.clear()

        assertFalse(books.syncSafely(id).result.ok)
        assertTrue(requests.isEmpty())
        assertTrue(books.syncAll().result().isEmpty())
        // The watch keeps it and hides its books instead of deleting them.
        assertFalse(servers.mirrored.first().single { it.serverId == id }.enabled)
    }

    @Test
    fun `removing a share while it syncs stores none of its books again`() = io {
        put("books/Eins.mp3", "books/Zwei.mp3")
        val id = addShare("books")
        val gate = CountDownLatch(1)
        gates["books/Eins.mp3"] = gate
        gates["books/Zwei.mp3"] = gate

        coroutineScope {
            val sync = async { books.syncSafely(id) }
            assertTrue(reachedGate.await(GATE_S, TimeUnit.SECONDS))
            val removal = async { servers.remove(id) }
            // The removal waits for the sync, which stops at its next book.
            delay(200)
            gate.countDown()
            assertFalse(sync.await().complete)
            removal.await()
        }

        assertNull(db.bookDao().webDavServer(id))
        assertTrue(db.bookDao().booksOf(id).isEmpty())
    }

    @Test
    fun `a music share's password is only taken over for its own host`() = io {
        val secrets = MemorySecrets()
        val registry = WebDavServerRegistry()
        val own = testWebDavBookServers(context, db.bookDao(), secrets, OkHttpClient(), registry)
        registry.replaceAll(listOf(WebDavServer("webdav:music", mockServer.url("/share/"), USER, "music-secret")))
        secrets.put(DataSourceRegistry.passwordKey("webdav:music"), "music-secret")
        put("books/Eins.mp3", "other/Eins.mp3")

        val same = own.add("Hörbücher", mockServer.url("/share/books/").toString(), USER, "", copyFrom = "webdav:music")
        assertEquals("music-secret", own.password((same as ConnectionResult.Success).sourceId!!))

        // The same server under another name is another host for the password.
        val otherHost = if (mockServer.hostName == "127.0.0.1") "localhost" else "127.0.0.1"
        val elsewhere = own.add("Andere", "http://$otherHost:${mockServer.port}/share/other/", USER, "", copyFrom = "webdav:music")
        assertNotEquals("music-secret", own.password((elsewhere as ConnectionResult.Success).sourceId!!))
    }

    private fun BookSyncResult.result() = newBooks

    /** Progress at 1234 ms and a bookmark "Kapitel" for [bookId]. */
    private suspend fun startListening(bookId: Long) {
        db.bookDao().upsertProgress(BookProgressEntity(bookId, positionMs = 1234, durationMs = 5000, updatedAt = 1))
        db.bookDao().insertBookmark(BookmarkEntity(bookId = bookId, positionMs = 500, title = "Kapitel", createdAt = 1, updatedAt = 1))
    }

    /** Moves the pending drop of the share [id] and the last scan that saw it [byMs] into the past. */
    private fun olderPendingDrop(id: String, byMs: Long) {
        val prefs = context.getSharedPreferences("sweep_guard", Context.MODE_PRIVATE)
        val area = SweepGuard.serverArea(id)
        val since = prefs.getLong(area, 0)
        assertTrue("a drop is pending", since > 0)
        val lastSeen = prefs.getLong("$area.last_seen", since)
        prefs.edit().putLong(area, since - byMs).putLong("$area.last_seen", lastSeen - byMs).commit()
    }

    /** Lets the next failed read of [path] be the last one that counts ([RemoteTagReader.settle]): it is then read as unreadable. */
    private fun givenUpOn(path: String) {
        val digest = MessageDigest.getInstance("SHA-256").digest(url(path).toByteArray(Charsets.UTF_8))
        val key = digest.take(12).joinToString("") { "%02x".format(it) }
        context.getSharedPreferences("failed_tag_reads", Context.MODE_PRIVATE).edit().putString(key, "2,0").commit()
    }

    private suspend fun addShare(folder: String): String {
        val result = servers.add("Hörbücher", mockServer.url("/share/$folder/").toString(), USER, "secret")
        return (result as ConnectionResult.Success).sourceId!!
    }

    private fun io(block: suspend () -> Unit) = runBlocking { withContext(Dispatchers.IO) { block() } }

    private fun put(vararg paths: String) = paths.forEach { files[it] = sample }

    private fun url(path: String): String = mockServer.url("/share/").newBuilder().apply { path.split('/').forEach { addPathSegment(it) } }
        .build().toString()

    private fun listing(folder: String): MockResponse {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        if (files.keys.none { it.startsWith(prefix) }) return MockResponse.Builder().code(404).build()
        val children = files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix).substringBefore('/') }.toSortedSet()
        val xml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><D:multistatus xmlns:D="DAV:">""")
            append(response(folder, isFolder = true, size = null))
            children.forEach { name ->
                val path = prefix + name
                val content = files[path]
                append(response(path, isFolder = content == null, size = content?.size?.toLong()))
            }
            append("</D:multistatus>")
        }
        return MockResponse.Builder().code(207).headers(headersOf("Content-Type", "text/xml; charset=UTF-8")).body(xml).build()
    }

    private fun response(path: String, isFolder: Boolean, size: Long?): String {
        val url = mockServer.url("/share/").newBuilder().apply { if (path.isNotEmpty()) path.split('/').forEach { addPathSegment(it) } }
            .apply { if (isFolder && path.isNotEmpty()) addPathSegment("") }.build()
        val type = if (isFolder) "<D:resourcetype><D:collection/></D:resourcetype>" else "<D:resourcetype/>"
        val length = size?.let { "<D:getcontentlength>$it</D:getcontentlength>" }.orEmpty()
        return "<D:response><D:href>${url.encodedPath}</D:href><D:propstat><D:prop>$type$length" +
            "<D:getlastmodified>$MODIFIED</D:getlastmodified></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
    }

    private class RecordingScheduler : LongScanScheduler {
        val scheduled = CopyOnWriteArrayList<String>()
        val pending: MutableSet<String> = ConcurrentHashMap.newKeySet()
        override fun schedule(sourceId: String) {
            scheduled += sourceId
        }

        override suspend fun isPending(sourceId: String): Boolean = sourceId in pending
    }

    private companion object {
        const val TICK_MS = 50L
        const val CONFIRM_AFTER = SweepGuard.CONFIRM_AFTER_MS + 60_000L
        const val LONG_GAP = SweepGuard.SERVER_MAX_GAP_MS + 60 * 60_000L
        const val GATE_S = 20L
        const val USER = "claude"
        val MODIFIED: String = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochSecond(1_765_000_000).atOffset(ZoneOffset.UTC))
        val RANGE = Regex("""bytes=(\d*)-(\d*)""")

        fun ranged(bytes: ByteArray, range: String?): MockResponse {
            val match = range?.let(RANGE::matchEntire)
                ?: return MockResponse.Builder().code(200).headers(headersOf("Accept-Ranges", "bytes")).body(Buffer().write(bytes)).build()
            val (from, to) = match.destructured
            val start = if (from.isEmpty()) bytes.size - to.toInt() else from.toInt()
            val end = if (from.isEmpty() || to.isEmpty()) bytes.size - 1 else minOf(to.toInt(), bytes.size - 1)
            if (start >= bytes.size) return MockResponse.Builder().code(416).build()
            return MockResponse.Builder()
                .code(206)
                .headers(headersOf("Content-Range", "bytes $start-$end/${bytes.size}", "Accept-Ranges", "bytes"))
                .body(Buffer().write(bytes.copyOfRange(start, end + 1)))
                .build()
        }
    }
}
