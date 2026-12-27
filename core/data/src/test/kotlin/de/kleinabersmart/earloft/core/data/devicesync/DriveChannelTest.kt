package de.kleinabersmart.earloft.core.data.devicesync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.backup.MusicBackup
import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import de.kleinabersmart.earloft.core.data.podcast.MemorySecretStore
import de.kleinabersmart.earloft.core.data.podcast.QueueLists
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningStatEntity
import de.kleinabersmart.earloft.core.database.entity.PlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.database.entity.SyncCursorEntity
import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity
import de.kleinabersmart.earloft.core.database.entity.UserSongKey
import de.kleinabersmart.earloft.core.database.entity.WebDavBookServerEntity
import de.kleinabersmart.earloft.core.model.ARD_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.LOCAL_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.network.drive.DriveApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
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
import java.util.concurrent.atomic.AtomicInteger

/** Two devices (two databases, two identities) syncing through one Drive app folder in memory. */
@RunWith(RobolectricTestRunner::class)
class DriveChannelTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var mock: MockWebServer
    private val drive = FakeDrive()
    private lateinit var phone: Device
    private lateinit var tablet: Device

    /** The app folder of Drive: files by ID with name, contents and properties. */
    private class FakeDrive : Dispatcher() {
        class StoredFile(val id: String, val name: String, var bytes: ByteArray, var props: Map<String, String>, var version: Int = 1, var modified: String = "2026-11-30T12:00:00.000Z")

        val files = linkedMapOf<String, StoredFile>()
        private val ids = AtomicInteger()
        var rejectToken: String? = null
        var downloads = 0
        var uploads = 0

        /** Names of the files written and read, in this order. */
        val written = ArrayList<String>()
        val read = ArrayList<String>()

        val names: Set<String> get() = files.values.map { it.name }.toSet()

        fun put(name: String, bytes: ByteArray, modified: String = "2026-11-30T12:00:00.000Z") {
            val id = "f${ids.incrementAndGet()}"
            files[id] = StoredFile(id, name, bytes, emptyMap(), modified = modified)
        }

        fun records(name: String) = SyncFiles.decode(files.values.single { it.name == name }.bytes).records

        /** What `about` answers; `null`: it fails. */
        var account: String? = null
        var accountQuestions = 0
        private val json = Json { ignoreUnknownKeys = true }

        override fun dispatch(request: RecordedRequest): MockResponse {
            if (request.headers["Authorization"] == "Bearer $rejectToken") return MockResponse.Builder().code(401).build()
            val path = request.url.encodedPath
            val id = path.substringAfterLast('/')
            return when {
                path == "/drive/v3/about" -> {
                    accountQuestions++
                    account?.let { ok("""{"user":{"emailAddress":"$it"}}""") } ?: MockResponse.Builder().code(500).build()
                }
                request.method == "GET" && path == "/drive/v3/files" -> ok(
                    files.values.joinToString(",", """{"files":[""", "]}") { f ->
                        val props = f.props.entries.joinToString(",") { (k, v) -> "\"$k\":\"$v\"" }
                        """{"id":"${f.id}","name":"${f.name}","md5Checksum":"${f.id}-${f.version}","modifiedTime":"${f.modified}","appProperties":{$props}}"""
                    },
                )
                request.method == "GET" -> files[id]?.let {
                    downloads++
                    read += it.name
                    MockResponse.Builder().body(Buffer().write(it.bytes)).build()
                } ?: MockResponse.Builder().code(404).build()
                request.method == "POST" -> {
                    uploads++
                    val body = request.body!!.toByteArray()
                    val text = String(body, Charsets.ISO_8859_1)
                    val meta = json.parseToJsonElement(text.substring(text.indexOf('{'), text.indexOf("}\r\n") + 1)).jsonObject
                    val gzipStart = body.indices.first { body[it] == 0x1f.toByte() && body[it + 1] == 0x8b.toByte() }
                    val boundary = text.lastIndexOf("\r\n--")
                    val newId = "f${ids.incrementAndGet()}"
                    val props = meta["appProperties"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
                    files[newId] = StoredFile(newId, meta["name"]!!.jsonPrimitive.content, body.copyOfRange(gzipStart, boundary), props)
                    written += files[newId]!!.name
                    ok("""{"id":"$newId","name":"${files[newId]!!.name}","md5Checksum":"$newId-1"}""")
                }
                request.method == "PATCH" && path.startsWith("/upload/") -> files[id]?.let {
                    uploads++
                    it.bytes = request.body!!.toByteArray()
                    it.version++
                    written += it.name
                    ok("""{"id":"$id","name":"${it.name}","md5Checksum":"$id-${it.version}"}""")
                } ?: MockResponse.Builder().code(404).build()
                // Metadata only: the app properties are merged.
                request.method == "PATCH" -> files[id]?.let {
                    val meta = json.parseToJsonElement(request.body!!.utf8()).jsonObject
                    it.props = it.props + meta["appProperties"]!!.jsonObject.mapValues { p -> p.value.jsonPrimitive.content }
                    ok("""{"id":"$id","name":"${it.name}"}""")
                } ?: MockResponse.Builder().code(404).build()
                request.method == "DELETE" -> if (files.remove(id) != null) MockResponse.Builder().code(204).build() else MockResponse.Builder().code(404).build()
                else -> MockResponse.Builder().code(400).build()
            }
        }

        private fun ok(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
    }

    private inner class Device(name: String) {
        val db: EarLoftDatabase = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        var deviceName = "Pixel"
        private val identity = DeviceIdentity(context, name.padEnd(32, '0')) { deviceName }
        var token: String? = "token-$name"
        val clock = ClockOffset()
        val queue = EpisodeQueue(context, db.bookDao())
        val settings = DeviceSyncSettings(context, MemorySecretStore())
        val musicPlays = MusicPlaysSync(db.backupDao(), MusicBackup(db.backupDao(), db.playlistDao(), db.syncDao(), db.smartPlaylistDao()))
        val reader = SyncStateReader(db.podcastDao(), db.bookDao(), queue, db.statsDao(), identity, musicPlays = musicPlays)
        val ledger = SyncLedger(db.deviceSyncDao(), reader, identity, clock)
        val applier = SyncApplier(
            db.deviceSyncDao(), reader, db.podcastDao(), db.bookDao(), queue, FeedActions(db), clock, db.statsDao(), identity, musicPlays = musicPlays,
        )
        val id: String get() = identity.deviceId

        /** A song from the device in the album [album] of [artist] (normalized names, as merging stores them). */
        suspend fun song(artist: String, album: String, track: Int, title: String): Long {
            if (db.sourceDao().get("local") == null) db.sourceDao().upsert(SourceEntity(sourceId = "local", type = SourceType.LOCAL, name = "Device"))
            val albumId = db.backupDao().songsOfAlbum(artist, album).firstOrNull()?.albumId ?: db.mergeDao().insertAlbum(
                AlbumEntity(title = album, sortTitle = album, normTitle = album, albumArtistDisplay = artist, normAlbumArtist = artist),
            )
            val songId = db.mergeDao().insertSong(
                SongEntity(albumId = albumId, title = title, normTitle = title, artistDisplay = artist, trackNumber = track, durationMs = 200_000, dateAdded = 0),
            )
            db.mergeDao().insertSongSource(SongSourceEntity(uid = "local:$title", songId = songId, sourceId = "local", remoteId = title, seenInGeneration = 0))
            return songId
        }

        suspend fun play(songId: Long, at: Long, ms: Long = 180_000) =
            db.backupDao().insertPlayEvents(listOf(PlayEventEntity(songId = songId, playedAt = at, listenedMs = ms)))

        /** Start, song title and device of every play here, by start. */
        fun plays(): List<Triple<Long, String, String?>> =
            db.openHelper.readableDatabase.query(
                "SELECT pe.playedAt, s.title, pe.deviceId FROM play_events pe JOIN songs s ON s.songId = pe.songId ORDER BY pe.playedAt",
            ).use { cursor ->
                buildList { while (cursor.moveToNext()) add(Triple(cursor.getLong(0), cursor.getString(1), if (cursor.isNull(2)) null else cursor.getString(2))) }
            }

        suspend fun musicRecords() = db.deviceSyncDao().recordsOf(SyncKind.MUSIC_PLAYS.name)
        val auth = object : DriveAuth {
            override suspend fun token(): String? = token
            override suspend fun clearToken(token: String) {
                this@Device.token = "fresh-$name"
            }
        }
        val channel = DriveChannel(DriveApi(OkHttpClient(), mock.url("/")), auth, settings, identity, db.deviceSyncDao(), clock)
        val engine = SyncEngine(ledger, applier, db.deviceSyncDao())
        val connection = DriveConnection(settings, engine, channel, ledger)
    }

    /** Subscribing creates the feed with one episode, as a fetched feed would. */
    private class FeedActions(val db: EarLoftDatabase) : SyncActions {
        override suspend fun subscribe(url: String): String {
            db.podcastDao().feedByUrl(url)?.let { return it.feedId }
            val feedId = "id-" + url.hashCode()
            db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = feedId, url = url, title = url))
            db.bookDao().insertBook(BookEntity(serverId = feedId, kind = BookKind.EPISODE, remoteId = "guid-1", title = "x", normTitle = "x", author = "", durationMs = 60_000))
            return feedId
        }

        override suspend fun unsubscribe(feedId: String) = db.podcastDao().deleteFeed(feedId)
        override suspend fun archived(feedId: String) = Unit
        override suspend fun reactivated(feedId: String) = Unit
        override suspend fun addArdBook(key: String, addedAt: Long): Long? = null
        override suspend fun removeArdBook(bookId: Long) = Unit
    }

    @Before
    fun setUp() = runTest {
        mock = MockWebServer().apply { dispatcher = drive; start() }
        phone = Device("aaaa")
        tablet = Device("bbbb")
        phone.queue.replaceStoredLists(QueueLists())
        phone.connection.enable()
    }

    @After
    fun tearDown() {
        phone.db.close()
        tablet.db.close()
        mock.close()
    }

    @Test
    fun `the account shown is forgotten with a new consent and asked for at most hourly`() = runTest {
        // review6 9.3 (X25): consent for another account with a failing question left the old one standing.
        drive.account = "old@example.org"
        phone.connection.refreshAccount(consented = true)
        assertEquals("old@example.org", phone.settings.driveAccount.first())

        drive.account = null
        phone.connection.refreshAccount(consented = true)
        assertNull(phone.settings.driveAccount.first())

        // Unknown: opening the sync page again doesn't ask every time.
        val before = drive.accountQuestions
        phone.connection.refreshAccount(now = 1_000)
        phone.connection.refreshAccount(now = 2_000)
        assertEquals(before + 1, drive.accountQuestions)
        phone.connection.refreshAccount(now = 1_000 + DriveConnection.ACCOUNT_RETRY_MS)
        assertEquals(before + 2, drive.accountQuestions)
    }

    @Test
    fun `a subscription with its settings and progress reaches the other device`() = runTest {
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "p", url = "https://a.org/feed", title = "A", speed = 1.4f))
        val episode = phone.db.bookDao().insertBook(BookEntity(serverId = "p", kind = BookKind.EPISODE, remoteId = "guid-1", title = "x", normTitle = "x", author = "", durationMs = 60_000))
        phone.db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 30_000, durationMs = 60_000, updatedAt = System.currentTimeMillis()))
        phone.engine.run(phone.channel)
        assertEquals(1, drive.files.size)

        tablet.engine.run(tablet.channel)

        val feed = tablet.db.podcastDao().feedByUrl("https://a.org/feed")!!
        assertEquals(1.4f, feed.speed)
        val tabletEpisode = tablet.db.bookDao().bookByRemote(feed.feedId, "guid-1")!!
        assertEquals(30_000L, tablet.db.bookDao().progress(tabletEpisode.bookId)!!.positionMs)
        assertEquals(2, drive.files.size)
    }

    @Test
    fun `an unchanged state is neither written nor read again`() = runTest {
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "p", url = "https://a.org/feed", title = "A"))
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        val uploads = drive.uploads
        val downloads = drive.downloads

        phone.engine.run(phone.channel)

        assertEquals(uploads, drive.uploads)
        // The tablet's file is new to the phone once, then not again.
        phone.engine.run(phone.channel)
        assertEquals(downloads + 1, drive.downloads)
    }

    @Test
    fun `a removed file is written anew, a rejected token is replaced once`() = runTest {
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "p", url = "https://a.org/feed", title = "A"))
        phone.engine.run(phone.channel)
        drive.files.clear()
        drive.rejectToken = "token-aaaa"
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "p", url = "https://a.org/feed", title = "A", speed = 2f))

        phone.engine.run(phone.channel)

        assertEquals(1, drive.files.size)
        assertEquals("fresh-aaaa", phone.token)
    }

    @Test
    fun `without consent the exchange fails as a login problem`() = runTest {
        phone.token = null
        try {
            phone.engine.run(phone.channel)
        } catch (_: DriveAuthRequiredException) {
        }
        val cursor = phone.db.deviceSyncDao().cursor(DriveChannel.ID)!!
        assertEquals(SyncEngine.ERROR_AUTH, cursor.lastError)
    }

    @Test
    fun `devices are listed, removed and everything can be deleted`() = runTest {
        tablet.connection.enable()
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)

        val devices = phone.connection.devices()
        assertEquals(2, devices.size)
        assertTrue(devices.first().isThis)
        phone.connection.removeDevice(devices.last().fileId)
        assertEquals(1, drive.files.size)

        phone.connection.deleteAll()
        assertTrue(drive.files.isEmpty())
        assertFalse(phone.settings.currentDriveEnabled())
    }

    @Test
    fun `two devices of the same name are told apart, a renamed device shows its new name`() = runTest {
        tablet.connection.enable()
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        assertEquals(listOf("Pixel (aaaa)", "Pixel (bbbb)"), phone.connection.devices().map { it.name })

        // Nothing else changed: only the name is written.
        val uploads = drive.uploads
        tablet.deviceName = "Kitchen tablet"
        tablet.engine.run(tablet.channel)
        assertEquals(uploads, drive.uploads)
        assertEquals(listOf("Pixel", "Kitchen tablet"), phone.connection.devices().map { it.name })
    }

    /** Counts [ms] of episode [guid] of the podcast [url] on [day], as listening does. */
    private suspend fun Device.listen(url: String, guid: String, ms: Long, day: Long = DAY, at: Long = System.currentTimeMillis()) {
        db.statsDao().addListening(
            ListeningStatEntity(
                source = ListeningStatEntity.SOURCE_APP, kind = BookKind.EPISODE, groupKey = url, groupTitle = "Podcast", itemKey = guid,
                itemTitle = "Episode $guid", listenedMs = ms, lastListenedAt = at,
            ),
            day,
        )
    }

    private suspend fun Device.totalMs() = db.statsDao().observeTotalListenedMs(BookKind.EPISODE).first()

    @Test
    fun `the listening time of both devices adds up on each of them`() = runTest {
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "p", url = "https://a.org/feed", title = "A"))
        phone.listen("https://a.org/feed", "guid-1", 30 * MINUTE)
        // The tablet holds the http variant of the address and listens to two episodes.
        tablet.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "t", url = "http://a.org/feed", title = "A"))
        tablet.listen("http://a.org/feed", "guid-1", 20 * MINUTE)
        tablet.listen("http://a.org/feed", "guid-2", 10 * MINUTE)
        tablet.connection.enable()

        // Each file also carries what its device adopted; after that, both have written everything.
        repeat(2) {
            phone.engine.run(phone.channel)
            tablet.engine.run(tablet.channel)
        }
        phone.engine.run(phone.channel)

        assertEquals(60 * MINUTE, phone.totalMs())
        assertEquals(60 * MINUTE, tablet.totalMs())
        // One podcast with two episodes on each device, under the address of its own subscription.
        val phoneGroups = phone.db.statsDao().observeByGroup(BookKind.EPISODE).first()
        assertEquals(listOf("https://a.org/feed"), phoneGroups.map { it.groupKey })
        assertEquals(2, phoneGroups.single().items)
        assertEquals(listOf("http://a.org/feed"), tablet.db.statsDao().observeByGroup(BookKind.EPISODE).first().map { it.groupKey })
        assertEquals(60 * MINUTE, phone.db.statsDao().observeDays(BookKind.EPISODE, 0).first().single().listenedMs)

        // Nothing bounces back: another exchange writes nothing.
        val uploads = drive.uploads
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        assertEquals(uploads, drive.uploads)

        // More listening on the tablet replaces its share on the phone instead of adding to it.
        tablet.listen("http://a.org/feed", "guid-2", 5 * MINUTE)
        tablet.engine.run(tablet.channel)
        phone.engine.run(phone.channel)
        assertEquals(65 * MINUTE, phone.totalMs())
    }

    /** Counts [ms] of book [remoteId] from [serverId] (the group of book statistics), as listening does. */
    private suspend fun Device.listenBook(serverId: String, remoteId: String, ms: Long, at: Long = System.currentTimeMillis()) {
        db.statsDao().addListening(
            ListeningStatEntity(
                source = ListeningStatEntity.SOURCE_APP, kind = BookKind.BOOK, groupKey = serverId, groupTitle = serverId, itemKey = remoteId,
                itemTitle = "Book $remoteId", listenedMs = ms, lastListenedAt = at,
            ),
            DAY,
        )
    }

    private suspend fun Device.bookMs() = db.statsDao().observeTotalListenedMs(BookKind.BOOK).first()

    @Test
    fun `the listening time of books from the device, ARD Sounds and WebDAV adds up, Audiobookshelf books stay on their device`() = runTest {
        // The same share under a different local ID on each device; the tablet's second share is unknown to the phone.
        phone.db.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:p1", "Share", "https://nas.example/books/", "me"))
        tablet.db.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:t1", "Share", "https://nas.example/books/", "me"))
        tablet.db.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:t2", "Other", "https://other.example/", "me"))
        phone.listenBook(LOCAL_BOOK_SERVER_ID, "Author/Book/", 30 * MINUTE)
        phone.listenBook("abs-server-phone", "li_1", 40 * MINUTE)
        tablet.listenBook(LOCAL_BOOK_SERVER_ID, "Author/Book/", 10 * MINUTE)
        tablet.listenBook(ARD_BOOK_SERVER_ID, "group:7", 5 * MINUTE)
        tablet.listenBook("dav:t1", "Shared/", 3 * MINUTE)
        tablet.listenBook("dav:t2", "Elsewhere/", 2 * MINUTE)
        tablet.listenBook("abs-server-tablet", "li_1", 50 * MINUTE)
        tablet.connection.enable()

        repeat(2) {
            phone.engine.run(phone.channel)
            tablet.engine.run(tablet.channel)
        }
        phone.engine.run(phone.channel)

        // Each device: its own Audiobookshelf time plus everything else of both.
        assertEquals((30 + 40 + 10 + 5 + 3 + 2) * MINUTE, phone.bookMs())
        assertEquals((30 + 10 + 5 + 3 + 2 + 50) * MINUTE, tablet.bookMs())
        val phoneGroups = phone.db.statsDao().groupKeysOf(BookKind.BOOK).toSet()
        // The known share under its local ID, the unknown one under its address.
        assertEquals(
            setOf(LOCAL_BOOK_SERVER_ID, ARD_BOOK_SERVER_ID, "dav:p1", SyncKeys.davScope("https://other.example/"), "abs-server-phone"),
            phoneGroups,
        )
        // No podcast numbers came out of it.
        assertEquals(0L, phone.totalMs())

        // Nothing bounces back.
        val uploads = drive.uploads
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        assertEquals(uploads, drive.uploads)

        // A reset on the phone resets the synced books on the tablet; its Audiobookshelf time stays.
        phone.db.statsDao().clear(BookKind.BOOK)
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        assertEquals(50 * MINUTE, tablet.bookMs())
    }

    @Test
    fun `removing a WebDAV share on one device keeps its listening time on every device`() = runTest {
        phone.db.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:p1", "Share", "https://nas.example/books/", "me"))
        tablet.db.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:t1", "Share", "https://nas.example/books/", "me"))
        phone.listenBook("dav:p1", "Shared/", 4 * MINUTE, at = System.currentTimeMillis() - 60_000)
        tablet.listenBook("dav:t1", "Shared/", 3 * MINUTE, at = System.currentTimeMillis() - 60_000)
        tablet.connection.enable()
        repeat(2) {
            phone.engine.run(phone.channel)
            tablet.engine.run(tablet.channel)
        }
        assertEquals(7 * MINUTE, phone.bookMs())
        assertEquals(7 * MINUTE, tablet.bookMs())

        // Time of the same book already under the address (from before the share was set up here): added up on the move.
        tablet.listenBook(SyncKeys.davScope("https://nas.example/books/"), "Shared/", 1 * MINUTE, at = System.currentTimeMillis() - 30_000)

        // As WebDavBookServers.remove: the time moves from the share's local ID to its address.
        tablet.db.bookDao().deleteWebDavServer("dav:t1", statsGroup = SyncKeys.davScope("https://nas.example/books/"))
        assertEquals(8 * MINUTE, tablet.bookMs())
        repeat(2) {
            tablet.engine.run(tablet.channel)
            phone.engine.run(phone.channel)
        }

        // Not taken for a reset: the phone keeps both devices' time, the tablet too.
        assertEquals(8 * MINUTE, phone.bookMs())
        assertEquals(8 * MINUTE, tablet.bookMs())
        assertEquals(setOf(SyncKeys.davScope("https://nas.example/books/")), tablet.db.statsDao().groupKeysOf(BookKind.BOOK).toSet())
    }

    @Test
    fun `music plays reach the other device as that device's, and nothing bounces back`() = runTest {
        val phoneSong = phone.song("element of crime", "damals hinterm mond", 1, "damals hinterm mond")
        val tabletSong = tablet.song("element of crime", "damals hinterm mond", 1, "damals hinterm mond")
        phone.play(phoneSong, at = NOV_30)
        phone.play(phoneSong, at = DEC_1, ms = 90_000)
        tablet.play(tabletSong, at = DEC_1 + HOUR)
        tablet.connection.enable()
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        phone.engine.run(phone.channel)

        val expected = listOf(
            Triple(NOV_30, "damals hinterm mond", phone.id),
            Triple(DEC_1, "damals hinterm mond", phone.id),
            Triple(DEC_1 + HOUR, "damals hinterm mond", null),
        )
        assertEquals(expected, tablet.plays())
        assertEquals(expected.map { it.copy(third = if (it.third == null) tablet.id else null) }, phone.plays())
        // One record per device and month (UTC).
        assertEquals(
            setOf(SyncKeys.musicPlays(phone.id, "2026-11"), SyncKeys.musicPlays(phone.id, "2026-12"), SyncKeys.musicPlays(tablet.id, "2026-12")),
            tablet.musicRecords().map { it.key }.toSet(),
        )

        val uploads = drive.uploads
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        assertEquals(uploads, drive.uploads)
        assertEquals(3, tablet.plays().size)
    }

    private fun musicFile(device: Device, month: String) = DriveChannel.musicFileName(SyncKeys.musicPlays(device.id, month))!!

    private fun FakeDrive.playsIn(name: String): List<Long> =
        MusicPlaysPayload.serializer().decodeOrNull(records(name).single().payload)!!.plays.map { it.at }

    /** The file of a device with version 1.1.1: all its records, the music among them. */
    private suspend fun Device.oldFile(): ByteArray =
        SyncFiles.encode(SyncFile(deviceId = id, writtenAt = DEC_1, records = SyncFiles.of(db.deviceSyncDao().records())))

    @Test
    fun `a play costs the current month only, and no echo from the other device`() = runTest {
        val phoneSong = phone.song("element of crime", "damals hinterm mond", 1, "damals hinterm mond")
        tablet.song("element of crime", "damals hinterm mond", 1, "damals hinterm mond")
        phone.play(phoneSong, at = NOV_30)
        phone.play(phoneSong, at = DEC_1)
        tablet.connection.enable()
        repeat(2) {
            phone.engine.run(phone.channel)
            tablet.engine.run(tablet.channel)
        }
        assertEquals(
            setOf(DriveChannel.fileName(phone.id), DriveChannel.fileName(tablet.id), musicFile(phone, "2026-11"), musicFile(phone, "2026-12")),
            drive.names,
        )
        assertTrue(drive.records(DriveChannel.fileName(phone.id)).none { it.kind == SyncKind.MUSIC_PLAYS.name })
        assertTrue(drive.records(DriveChannel.fileName(tablet.id)).none { it.kind == SyncKind.MUSIC_PLAYS.name })
        drive.written.clear()
        drive.read.clear()

        phone.play(phoneSong, at = DEC_1 + HOUR)
        repeat(2) {
            phone.engine.run(phone.channel)
            tablet.engine.run(tablet.channel)
        }

        assertEquals(listOf(musicFile(phone, "2026-12")), drive.written)
        // Only the tablet: the phone knows what it wrote.
        assertEquals(listOf(musicFile(phone, "2026-12")), drive.read)
        assertEquals(3, tablet.plays().size)
    }

    @Test
    fun `the history of a device that is gone reaches a new one, however old the months are`() = runTest {
        val song = phone.song("sigur ros", "takk", 1, "glosoli")
        phone.play(song, at = NOV_30)
        phone.engine.run(phone.channel)
        drive.files.values.forEach { it.modified = "2020-01-01T00:00:00.000Z" }
        tablet.song("sigur ros", "takk", 1, "glosoli")
        tablet.connection.enable()

        tablet.engine.run(tablet.channel)

        // The file of the device goes after half a year, its music stays.
        assertEquals(setOf(DriveChannel.fileName(tablet.id), musicFile(phone, "2026-11")), drive.names)
        assertEquals(listOf(Triple(NOV_30, "glosoli", phone.id)), tablet.plays())
    }

    @Test
    fun `the music in the file of an older version is taken over into months`() = runTest {
        val song = tablet.song("sigur ros", "takk", 1, "glosoli")
        tablet.play(song, at = NOV_30)
        tablet.play(song, at = DEC_1)
        tablet.ledger.refresh()
        drive.put(DriveChannel.fileName(tablet.id), tablet.oldFile(), modified = java.time.Instant.now().toString())
        phone.song("sigur ros", "takk", 1, "glosoli")

        phone.engine.run(phone.channel)

        assertEquals(listOf(NOV_30, DEC_1), phone.plays().map { it.first })
        assertEquals(listOf(NOV_30), drive.playsIn(musicFile(tablet, "2026-11")))
        assertEquals(listOf(DEC_1), drive.playsIn(musicFile(tablet, "2026-12")))

        // The tablet is updated: its file shrinks, its months are there already.
        tablet.connection.enable()
        drive.written.clear()
        tablet.engine.run(tablet.channel)
        assertEquals(listOf(DriveChannel.fileName(tablet.id)), drive.written)
        assertTrue(drive.records(DriveChannel.fileName(tablet.id)).none { it.kind == SyncKind.MUSIC_PLAYS.name })
    }

    @Test
    fun `music in a file that an older version had read without understanding it is caught up on`() = runTest {
        val song = tablet.song("sigur ros", "takk", 1, "glosoli")
        tablet.play(song, at = DEC_1)
        tablet.ledger.refresh()
        drive.put(DriveChannel.fileName(tablet.id), tablet.oldFile(), modified = java.time.Instant.now().toString())
        val file = drive.files.values.single()
        phone.song("sigur ros", "takk", 1, "glosoli")
        // The state 1.1.0 left behind: the file is seen, its music was skipped.
        phone.db.deviceSyncDao().upsertCursor(
            SyncCursorEntity(
                DriveChannel.ID, firstSyncDone = true,
                state = DriveState.serializer().encode(DriveState(seen = mapOf(file.id to "${file.id}-${file.version}"))),
            ),
        )

        phone.engine.run(phone.channel)
        assertEquals(listOf(DEC_1), phone.plays().map { it.first })

        // Once only.
        drive.read.clear()
        phone.engine.run(phone.channel)
        assertTrue(drive.read.isEmpty())
    }

    @Test
    fun `plays overwritten by another device come back, and both settle on the same month`() = runTest {
        val song = phone.song("sigur ros", "takk", 1, "glosoli")
        phone.play(song, at = DEC_1)
        phone.engine.run(phone.channel)
        val name = musicFile(phone, "2026-12")
        val before = drive.files.values.single { it.name == name }.bytes
        phone.play(song, at = DEC_1 + HOUR)
        phone.engine.run(phone.channel)

        // Another device wrote the month from what it knew: the first play and one the phone never had (its song isn't here either).
        val old = SyncFiles.decode(before).records.single()
        val other = MusicPlays.payload(
            MusicPlays.plays(MusicPlaysPayload.serializer().decodeOrNull(old.payload)!!) +
                KeyedPlay(UserSongKey("tocotronic", "pure vernunft", 1, 2, "aber hier leben", 0), DEC_1 + 2 * HOUR, 1_000),
        )
        drive.files.values.single { it.name == name }.apply {
            bytes = SyncFiles.encode(SyncFile(deviceId = "other", records = listOf(old.copy(changedAt = DEC_1 + 2 * HOUR, payload = MusicPlaysPayload.serializer().encode(other)))))
            version++
        }
        tablet.connection.enable()
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)

        val all = listOf(DEC_1, DEC_1 + HOUR, DEC_1 + 2 * HOUR)
        assertEquals(all, drive.playsIn(name))
        assertEquals(phone.musicRecords().single().payload, tablet.musicRecords().single().payload)

        val uploads = drive.uploads
        repeat(2) {
            phone.engine.run(phone.channel)
            tablet.engine.run(tablet.channel)
        }
        assertEquals(uploads, drive.uploads)
    }

    @Test
    fun `a month fetched by a run that failed before taking it over is fetched again`() = runTest {
        val song = phone.song("sigur ros", "takk", 1, "glosoli")
        phone.play(song, at = NOV_30)
        phone.engine.run(phone.channel)
        tablet.song("sigur ros", "takk", 1, "glosoli")
        tablet.connection.enable()
        val sql = tablet.db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail BEFORE INSERT ON sync_records WHEN NEW.kind = 'MUSIC_PLAYS' BEGIN SELECT RAISE(ABORT, 'disk'); END")
        assertTrue(runCatching { tablet.engine.run(tablet.channel) }.isFailure)
        assertTrue(musicFile(phone, "2026-11") in drive.read)
        sql.execSQL("DROP TRIGGER fail")

        // Nobody writes the month again: it is over, and the phone finds its file as it left it.
        tablet.engine.run(tablet.channel)

        assertEquals(listOf(Triple(NOV_30, "glosoli", phone.id)), tablet.plays())
    }

    @Test
    fun `two files of the same month become one with the plays of both`() = runTest {
        val song = phone.song("sigur ros", "takk", 1, "glosoli")
        phone.play(song, at = DEC_1)
        phone.engine.run(phone.channel)
        val name = musicFile(phone, "2026-12")
        val month = drive.records(name).single()
        val more = MusicPlays.payload(listOf(KeyedPlay(UserSongKey("sigur ros", "takk", 1, 1, "glosoli", 0), DEC_1 + HOUR, 1_000)))
        drive.put(name, SyncFiles.encode(SyncFile(deviceId = "other", records = listOf(month.copy(payload = MusicPlaysPayload.serializer().encode(more))))))

        phone.engine.run(phone.channel)

        assertEquals(1, drive.files.values.count { it.name == name })
        assertEquals(listOf(DEC_1, DEC_1 + HOUR), drive.playsIn(name))
        assertEquals(listOf(DEC_1, DEC_1 + HOUR), phone.plays().map { it.first })
    }

    @Test
    fun `a month of a newer version is left alone, a damaged or deleted one is written anew`() = runTest {
        val song = phone.song("sigur ros", "takk", 1, "glosoli")
        phone.play(song, at = NOV_30)
        phone.play(song, at = DEC_1)
        phone.engine.run(phone.channel)
        val november = drive.files.values.single { it.name == musicFile(phone, "2026-11") }
        val december = drive.files.values.single { it.name == musicFile(phone, "2026-12") }
        val newer = SyncFiles.encode(SyncFile(format = SyncFile.FORMAT + 1, deviceId = "future"))
        november.apply { bytes = newer; version++ }
        december.apply { bytes = byteArrayOf(1, 2, 3); version++ }

        phone.engine.run(phone.channel)
        assertTrue(newer.contentEquals(november.bytes))
        assertEquals(listOf(DEC_1), drive.playsIn(december.name))

        drive.files.remove(december.id)
        phone.engine.run(phone.channel)
        assertEquals(listOf(DEC_1), drive.playsIn(december.name))
    }

    @Test
    fun `turning off with deletion removes the own months, the last device those of all`() = runTest {
        val phoneSong = phone.song("sigur ros", "takk", 1, "glosoli")
        val tabletSong = tablet.song("sigur ros", "takk", 1, "glosoli")
        phone.play(phoneSong, at = DEC_1)
        tablet.play(tabletSong, at = DEC_1 + HOUR)
        tablet.connection.enable()
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)

        assertTrue(tablet.connection.disable(deleteOwnFile = true))
        assertEquals(setOf(DriveChannel.fileName(phone.id), musicFile(phone, "2026-12")), drive.names)

        // The phone never saw the tablet's month; a month of a device long gone is there, too.
        drive.put(musicFile(tablet, "2026-11"), byteArrayOf(1))
        assertTrue(phone.connection.disable(deleteOwnFile = true))
        assertTrue(drive.files.isEmpty())
    }

    @Test
    fun `a device that only plays music does not count as gone`() = runTest {
        val song = phone.song("sigur ros", "takk", 1, "glosoli")
        phone.play(song, at = DEC_1)
        phone.engine.run(phone.channel)
        // The list of devices goes by the newest of its files.
        drive.files.values.single { it.name == musicFile(phone, "2026-12") }.modified = "2026-12-05T12:00:00.000Z"
        assertEquals(java.time.Instant.parse("2026-12-05T12:00:00.000Z").toEpochMilli(), phone.connection.devices().single().writtenAt)

        // A month later its own file is written again, though nothing in it changed.
        drive.written.clear()
        phone.engine.run(phone.channel)
        assertTrue(drive.written.isEmpty())
        val cursor = phone.db.deviceSyncDao().cursor(DriveChannel.ID)!!
        val state = DriveState.serializer().decodeOrNull(cursor.state)!!
        phone.db.deviceSyncDao().upsertCursor(
            cursor.copy(state = DriveState.serializer().encode(state.copy(writtenAt = state.writtenAt - DriveChannel.REWRITE_MS))),
        )
        phone.engine.run(phone.channel)
        assertEquals(listOf(DriveChannel.fileName(phone.id)), drive.written)
    }

    @Test
    fun `a play waits for its song, and a song removed on one device takes no play from the others`() = runTest {
        val shared = phone.song("sigur ros", "takk", 1, "glosoli")
        val phoneOnly = phone.song("tocotronic", "pure vernunft", 2, "aber hier leben")
        tablet.song("sigur ros", "takk", 1, "glosoli")
        phone.play(shared, at = DEC_1)
        phone.play(phoneOnly, at = DEC_1 + HOUR)
        tablet.connection.enable()
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        assertEquals(listOf(DEC_1), tablet.plays().map { it.first })

        // The album arrives on the tablet (a server sync): the next run adds the play.
        tablet.song("tocotronic", "pure vernunft", 2, "aber hier leben")
        tablet.engine.run(tablet.channel)
        assertEquals(listOf(DEC_1, DEC_1 + HOUR), tablet.plays().map { it.first })
        assertTrue(tablet.plays().all { it.third == phone.id })

        // The phone loses the song with its play; the record keeps it, the tablet too.
        phone.db.openHelper.writableDatabase.execSQL("DELETE FROM songs WHERE songId = $phoneOnly")
        assertEquals(1, phone.plays().size)
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        assertEquals(listOf(DEC_1, DEC_1 + HOUR), tablet.plays().map { it.first })
        val record = phone.musicRecords().single { it.key == SyncKeys.musicPlays(phone.id, "2026-12") }
        assertEquals(2, MusicPlaysPayload.serializer().decodeOrNull(record.payload)!!.plays.size)

        // Back on the phone, it gets its play back as its own.
        phone.song("tocotronic", "pure vernunft", 2, "aber hier leben")
        phone.engine.run(phone.channel)
        assertEquals(listOf(Triple(DEC_1, "glosoli", null), Triple(DEC_1 + HOUR, "aber hier leben", null)), phone.plays())
    }

    @Test
    fun `resetting the statistics on one device resets them on the others, later listening counts`() = runTest {
        phone.listen("https://a.org/feed", "guid-1", 30 * MINUTE, at = System.currentTimeMillis() - 60_000)
        tablet.listen("https://b.org/feed", "guid-9", 20 * MINUTE, at = System.currentTimeMillis() - 60_000)
        tablet.connection.enable()
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        phone.engine.run(phone.channel)
        assertEquals(50 * MINUTE, phone.totalMs())

        tablet.db.statsDao().clear(BookKind.EPISODE)
        tablet.engine.run(tablet.channel)
        phone.engine.run(phone.channel)
        assertEquals(0L, phone.totalMs())

        phone.listen("https://a.org/feed", "guid-1", 5 * MINUTE, at = System.currentTimeMillis() + 1_000)
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        assertEquals(5 * MINUTE, tablet.totalMs())
        assertEquals(5 * MINUTE, phone.totalMs())
    }

    @Test
    fun `a reset of the statistics stays when another device turns the sync on again`() = runTest {
        phone.listen("https://a.org/feed", "guid-1", 30 * MINUTE, at = System.currentTimeMillis() - 60_000)
        tablet.listen("https://b.org/feed", "guid-9", 20 * MINUTE, at = System.currentTimeMillis() - 60_000)
        tablet.connection.enable()
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        phone.engine.run(phone.channel)
        assertEquals(50 * MINUTE, tablet.totalMs())

        // The tablet turns the sync off and keeps its copies; meanwhile the phone resets the statistics.
        tablet.connection.disable(deleteOwnFile = false)
        // Both devices share one settings file here: the phone stays on, the tablet just doesn't run.
        phone.settings.setDriveEnabled(true)
        phone.db.statsDao().clear(BookKind.EPISODE)
        phone.engine.run(phone.channel)
        assertEquals(0L, phone.totalMs())
        assertTrue(phone.db.deviceSyncDao().records().filter { it.kind == SyncKind.LISTENING.name }.all { it.deleted })

        tablet.connection.enable()
        repeat(2) {
            tablet.engine.run(tablet.channel)
            phone.engine.run(phone.channel)
        }
        assertEquals(0L, phone.totalMs())

        // The stale copies on the tablet go once the phone writes its file again.
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "q", url = "https://q.org/feed", title = "Q"))
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        phone.engine.run(phone.channel)
        assertEquals(0L, tablet.totalMs())
        assertEquals(0L, phone.totalMs())
    }

    @Test
    fun `a device joining later keeps its subscription against an old removal and brings it back`() = runTest {
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "p", url = "https://a.org/feed", title = "A"))
        phone.engine.run(phone.channel)
        phone.db.podcastDao().deleteFeed("p")
        phone.engine.run(phone.channel)
        // The tablet still has it and only now turns Drive on.
        tablet.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "t", url = "https://a.org/feed", title = "A"))
        tablet.connection.enable()
        tablet.engine.run(tablet.channel)

        // The phone writes its file again, with the removal still in it.
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "q", url = "https://q.org/feed", title = "Q"))
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        assertNotNull(tablet.db.podcastDao().feedByUrl("https://a.org/feed"))

        // The tablet's file brings the subscription back to the phone.
        phone.engine.run(phone.channel)
        assertNotNull(phone.db.podcastDao().feedByUrl("https://a.org/feed"))
        tablet.engine.run(tablet.channel)
        assertNotNull(tablet.db.podcastDao().feedByUrl("https://a.org/feed"))
    }

    @Test
    fun `subscriptions ended while Drive was off don't end on the other devices`() = runTest {
        tablet.connection.enable()
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "p", url = "https://a.org/feed", title = "A"))
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        assertNotNull(tablet.db.podcastDao().feedByUrl("https://a.org/feed"))

        tablet.connection.disable(deleteOwnFile = false)
        tablet.db.podcastDao().deleteFeed(tablet.db.podcastDao().feedByUrl("https://a.org/feed")!!.feedId)
        tablet.connection.enable()
        tablet.engine.run(tablet.channel)
        phone.engine.run(phone.channel)

        assertNotNull(phone.db.podcastDao().feedByUrl("https://a.org/feed"))
        // The first exchange didn't carry the tombstone; the subscription returns to the tablet instead.
        assertNotNull(tablet.db.podcastDao().feedByUrl("https://a.org/feed"))
        assertTrue(tablet.db.deviceSyncDao().records().none { it.deleted })
    }

    /** A channel that only sends changes, like gpodder, connected for the first time; its server keeps nothing. */
    private class ChangesChannel : SyncChannel {
        override val id = "changes"
        override suspend fun isConnected() = true
        override suspend fun push(records: List<SyncRecordEntity>, state: String, firstSync: Boolean) = state

        override suspend fun pull(state: String, firstSync: Boolean) = ChannelPull(emptyList(), state)
    }

    @Test
    fun `connecting a channel that only sends changes keeps the removals in the Drive file`() = runTest {
        tablet.connection.enable()
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "p", url = "https://a.org/feed", title = "A"))
        phone.engine.run(phone.channel)
        tablet.engine.run(tablet.channel)
        assertNotNull(tablet.db.podcastDao().feedByUrl("https://a.org/feed"))

        // The phone ends the subscription; the tablet doesn't sync for a while.
        phone.db.podcastDao().deleteFeed("p")
        phone.engine.run(phone.channel)
        // gpodder is connected on the phone, then the phone writes its file again.
        phone.engine.run(ChangesChannel())
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "q", url = "https://q.org/feed", title = "Q"))
        phone.engine.run(phone.channel)

        assertTrue(phone.db.deviceSyncDao().records().any { it.deleted })
        tablet.engine.run(tablet.channel)
        assertNull(tablet.db.podcastDao().feedByUrl("https://a.org/feed"))
        assertNotNull(tablet.db.podcastDao().feedByUrl("https://q.org/feed"))
    }

    @Test
    fun `turning off with deletion removes the own file, and a run that comes after does not write it again`() = runTest {
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "p", url = "https://a.org/feed", title = "A"))
        phone.engine.run(phone.channel)
        assertEquals(1, drive.files.size)

        assertTrue(phone.connection.disable(deleteOwnFile = true))
        // A run that waited for the lock while this happened.
        phone.engine.run(phone.channel)

        assertTrue(drive.files.isEmpty())
        assertFalse(phone.channel.isConnected())
    }

    @Test
    fun `turning off without access is off all the same and says that the file stayed`() = runTest {
        phone.db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "p", url = "https://a.org/feed", title = "A"))
        phone.engine.run(phone.channel)
        phone.token = null

        assertFalse(phone.connection.disable(deleteOwnFile = true))

        assertEquals(1, drive.files.size)
        assertFalse(phone.channel.isConnected())
        assertNull(phone.db.deviceSyncDao().cursor(DriveChannel.ID))
    }

    @Test
    fun `a file of a newer version is skipped`() = runTest {
        val newer = SyncFiles.encode(SyncFile(format = SyncFile.FORMAT + 1, deviceId = "future"))
        drive.files["x"] = FakeDrive.StoredFile("x", "device-future.json.gz", newer, emptyMap())

        phone.engine.run(phone.channel)

        assertNotNull(phone.db.deviceSyncDao().cursor(DriveChannel.ID)!!.lastSuccessAt.takeIf { it > 0 })
    }

    @Test
    fun `the file format reads back what it wrote`() {
        val file = SyncFile(deviceId = "d", deviceName = "Pixel", writtenAt = 5, records = listOf(SyncFileRecord("FEED", "//a.org/feed", 1, false, "d", "{}")))
        assertEquals(file, SyncFiles.decode(SyncFiles.encode(file)))
        try {
            SyncFiles.decode(byteArrayOf(1, 2, 3))
            throw AssertionError("not damaged")
        } catch (_: IOException) {
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE

        /** 2026-11-30 23:30 UTC: still November there, though December in Berlin. */
        const val NOV_30 = 1_796_081_400_000L

        /** 2026-12-01 10:00 UTC. */
        const val DEC_1 = 1_796_119_200_000L
        const val DAY = 20_000L
    }
}
