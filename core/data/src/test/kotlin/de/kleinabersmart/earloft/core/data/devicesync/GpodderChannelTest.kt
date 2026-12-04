package de.kleinabersmart.earloft.core.data.devicesync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import de.kleinabersmart.earloft.core.data.podcast.MemorySecretStore
import de.kleinabersmart.earloft.core.data.podcast.QueueLists
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.network.gpodder.GpEpisodeAction
import de.kleinabersmart.earloft.core.network.gpodder.GpodderApi
import de.kleinabersmart.earloft.core.network.gpodder.GpodderDialect
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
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

@RunWith(RobolectricTestRunner::class)
class GpodderChannelTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: EarLoftDatabase
    private lateinit var mock: MockWebServer
    private val gpodder = FakeGpodder()
    private lateinit var connection: GpodderConnection
    private lateinit var engine: SyncEngine
    private lateinit var channel: GpodderChannel
    private val clock = ClockOffset()

    /** A gpodder API v2 server in memory: subscriptions per device as an event log, actions with the times the clients send. */
    private class FakeGpodder : Dispatcher() {
        data class SubEvent(val device: String, val url: String, val added: Boolean, val ts: Long)

        val subEvents = mutableListOf<SubEvent>()
        val actions = mutableListOf<GpEpisodeAction>()
        val devices = mutableMapOf("phone" to "Other phone")
        var pageLimit = 1000
        private var clock = System.currentTimeMillis() / 1000
        private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

        override fun dispatch(request: RecordedRequest): MockResponse {
            // The API below any base path: another server is the same one under another path.
            val path = request.url.encodedPath.let { it.substring(it.indexOf("api/2/").coerceAtLeast(0)) }
            val since = request.url.queryParameter("since")?.toLong() ?: 0
            return when {
                path.startsWith("api/2/auth/") -> ok("")
                path == "api/2/devices/user.json" ->
                    ok(devices.entries.joinToString(",", "[", "]") { (id, caption) -> """{"id":"$id","caption":"$caption","type":"mobile","subscriptions":${subscriptions(id).size}}""" })
                path.startsWith("api/2/devices/user/") -> {
                    devices[path.substringAfterLast('/').removeSuffix(".json")] = "EarLoft"
                    ok("")
                }
                path.startsWith("api/2/subscriptions/user/") && request.method == "GET" -> {
                    val device = path.substringAfterLast('/').removeSuffix(".json")
                    val latest = subEvents.filter { it.device == device && it.ts > since }.groupBy { it.url }.mapValues { it.value.last() }.values
                    ok(subs(latest.filter { it.added }.map { it.url }, latest.filterNot { it.added }.map { it.url }, ++clock))
                }
                path.startsWith("api/2/subscriptions/user/") -> {
                    val device = path.substringAfterLast('/').removeSuffix(".json")
                    val body = json.parseToJsonElement(request.body!!.utf8()).jsonObject
                    val ts = ++clock
                    body.urls("add").forEach { subEvents += SubEvent(device, it, true, ts) }
                    body.urls("remove").forEach { subEvents += SubEvent(device, it, false, ts) }
                    ok("""{"timestamp":$ts,"update_urls":[]}""")
                }
                path == "api/2/episodes/user.json" && request.method == "GET" -> {
                    val page = actions.filter { (it.timestampMs!! / 1000) >= since }.sortedBy { it.timestampMs }.take(pageLimit)
                    val ts = if (page.size == pageLimit) page.last().timestampMs!! / 1000 else ++clock
                    ok("""{"actions":${json.encodeToString(ListSerializer(GpEpisodeAction.serializer()), page)},"timestamp":$ts}""")
                }
                path == "api/2/episodes/user.json" -> {
                    actions += json.decodeFromString(ListSerializer(GpEpisodeAction.serializer()), request.body!!.utf8())
                    ok("""{"timestamp":${++clock},"update_urls":[]}""")
                }
                else -> MockResponse.Builder().code(404).build()
            }
        }

        fun subscriptions(device: String) =
            subEvents.filter { it.device == device }.groupBy { it.url }.mapValues { it.value.last() }.values.filter { it.added }.map { it.url }

        private fun JsonObject.urls(name: String) = this[name]!!.jsonArray.map { it.jsonPrimitive.content }

        private fun subs(add: List<String>, remove: List<String>, ts: Long) =
            """{"add":${add.joinToString(",", "[", "]") { "\"$it\"" }},"remove":${remove.joinToString(",", "[", "]") { "\"$it\"" }},"timestamp":$ts}"""

        private fun ok(body: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build()
    }

    /** Subscribing creates the feed with two episodes, as a fetched feed would. */
    private inner class Actions : SyncActions {
        override suspend fun subscribe(url: String): String? {
            db.podcastDao().feedByUrl(url)?.let { return it.feedId }
            val feedId = "id-" + url.hashCode()
            feed(feedId, url)
            episode(feedId, "guid-1", "$url/1.mp3")
            episode(feedId, "guid-2", "$url/2.mp3")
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
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        mock = MockWebServer().apply { dispatcher = gpodder; start() }
        val queue = EpisodeQueue(context, db.bookDao())
        queue.replaceStoredLists(QueueLists())
        val identity = DeviceIdentity(context)
        val settings = DeviceSyncSettings(context, MemorySecretStore())
        settings.clearGpodder()
        val reader = SyncStateReader(db.podcastDao(), db.bookDao(), queue, db.statsDao(), identity)
        val ledger = SyncLedger(db.deviceSyncDao(), reader, identity, clock)
        val applier = SyncApplier(db.deviceSyncDao(), reader, db.podcastDao(), db.bookDao(), queue, Actions(), clock, db.statsDao(), identity)
        val api = GpodderApi(OkHttpClient())
        channel = GpodderChannel(api, settings, reader, db.deviceSyncDao(), db.podcastDao(), clock)
        engine = SyncEngine(ledger, applier, db.deviceSyncDao())
        connection = GpodderConnection(api, settings, identity, engine, channel, applier, ledger, reader, clock)
        connection.connect(GpodderDialect.GPODDER, mock.url("/").toString(), "user", "secret")
    }

    @After
    fun tearDown() {
        db.close()
        mock.close()
    }

    private suspend fun feed(feedId: String, url: String) = db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = feedId, url = url, title = feedId))

    private suspend fun episode(feedId: String, guid: String, audio: String): Long {
        val id = db.bookDao().insertBook(
            BookEntity(serverId = feedId, kind = BookKind.EPISODE, remoteId = guid, title = guid, normTitle = guid, author = "", durationMs = 3_600_000),
        )
        db.bookDao().insertTracks(listOf(BookTrackEntity(bookId = id, trackIndex = 0, remoteFileId = audio, startMs = 0, durationMs = 3_600_000)))
        return id
    }

    private fun play(podcast: String, episode: String, position: Int, total: Int, time: Long, device: String = "phone") =
        GpEpisodeAction(podcast, episode, GpEpisodeAction.PLAY, timestamp = GpEpisodeAction.formatTime(time), started = 0, position = position, total = total, device = device)

    @Test
    fun `connecting registers this device`() {
        assertEquals("EarLoft", gpodder.devices[connection.deviceId])
        assertTrue(connection.deviceId.startsWith("earloft-"))
    }

    @Test
    fun `the first exchange sends subscriptions and progress, but removes nothing`() = runTest {
        feed("f", "https://a.org/feed")
        val episode = episode("f", "guid-1", "https://cdn.a.org/1.mp3?token=1")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 61_500, durationMs = 3_600_000, updatedAt = 5_000))
        val untouched = episode("f", "guid-2", "https://cdn.a.org/2.mp3")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = untouched, positionMs = 0, durationMs = 3_600_000, updatedAt = 5_000))

        engine.run(channel)

        assertEquals(listOf("https://a.org/feed"), gpodder.subscriptions(connection.deviceId))
        val sent = gpodder.actions.single()
        assertEquals(GpEpisodeAction.PLAY, sent.action)
        assertEquals("https://cdn.a.org/1.mp3?token=1", sent.episode)
        assertEquals("guid-1", sent.guid)
        assertEquals(61, sent.position)
        assertEquals(3600, sent.total)
        assertEquals(connection.deviceId, sent.device)
    }

    @Test
    fun `progress from another app arrives, finished near the end, own actions are ignored`() = runTest {
        feed("f", "https://a.org/feed")
        val first = episode("f", "guid-1", "https://cdn.a.org/1.mp3")
        val second = episode("f", "guid-2", "https://cdn.a.org/2.mp3")
        engine.run(channel)

        gpodder.actions += play("https://a.org/feed", "https://cdn.a.org/1.mp3", position = 1200, total = 3600, time = NOW)
        // 40 s before the end of an hour: heard (max(30 s, 2 %) = 72 s).
        gpodder.actions += play("http://a.org/feed", "https://tracker.example/cdn.a.org/2.mp3", position = 3560, total = 3600, time = NOW)
        gpodder.actions += play("https://a.org/feed", "https://cdn.a.org/1.mp3", position = 5, total = 3600, time = NOW + 60_000, device = connection.deviceId)
        engine.run(channel)

        assertEquals(1_200_000L, db.bookDao().progress(first)!!.positionMs)
        assertFalse(db.bookDao().progress(first)!!.finished)
        assertTrue(db.bookDao().progress(second)!!.finished)
    }

    @Test
    fun `removed on the server is archived here, archived here is removed there`() = runTest {
        feed("f", "https://a.org/feed")
        feed("g", "https://b.org/feed")
        engine.run(channel)

        gpodder.subEvents += FakeGpodder.SubEvent(connection.deviceId, "https://a.org/feed", added = false, ts = Long.MAX_VALUE / 2)
        db.podcastDao().setArchived("g", true)
        engine.run(channel)

        assertTrue(db.podcastDao().feed("f")!!.archived)
        assertNotNull(db.podcastDao().feed("f"))
        assertEquals(emptyList<String>(), gpodder.subscriptions(connection.deviceId))
    }

    @Test
    fun `a subscription from the server arrives and its progress finds the episodes in the same exchange`() = runTest {
        engine.run(channel)
        gpodder.subEvents += FakeGpodder.SubEvent(connection.deviceId, "https://c.org/feed", added = true, ts = Long.MAX_VALUE / 2)
        gpodder.actions += play("https://c.org/feed", "https://c.org/feed/2.mp3", position = 300, total = 1800, time = NOW)

        engine.run(channel)

        val feed = db.podcastDao().feedByUrl("https://c.org/feed")!!
        val episode = db.bookDao().bookByRemote(feed.feedId, "guid-2")!!
        assertEquals(300_000L, db.bookDao().progress(episode.bookId)!!.positionMs)
    }

    @Test
    fun `a subscription added later gets the older progress of other apps`() = runTest {
        engine.run(channel)
        engine.run(channel)
        // Ten days old: beyond the overlap of a normal fetch.
        gpodder.actions += play("https://e.org/feed", "https://e.org/1.mp3", position = 120, total = 3600, time = NOW - 10L * 24 * 3_600_000)
        feed("e", "https://e.org/feed")
        val episode = episode("e", "guid-1", "https://e.org/1.mp3")

        engine.run(channel)

        assertEquals(120_000L, db.bookDao().progress(episode)!!.positionMs)
    }

    @Test
    fun `pages of actions are fetched one after the other`() = runTest {
        feed("f", "https://a.org/feed")
        val episodes = (1..5).map { episode("f", "guid-$it", "https://cdn.a.org/$it.mp3") }
        gpodder.pageLimit = 2
        (1..5).forEach { gpodder.actions += play("https://a.org/feed", "https://cdn.a.org/$it.mp3", position = it * 10, total = 3600, time = NOW - 3_600_000L + it * 1_000L) }

        engine.run(channel)

        episodes.forEachIndexed { index, id -> assertEquals((index + 1) * 10_000L, db.bookDao().progress(id)!!.positionMs) }
    }

    @Test
    fun `subscriptions of other devices can be taken over`() = runTest {
        gpodder.subEvents += FakeGpodder.SubEvent("phone", "https://d.org/feed", added = true, ts = 1)
        feed("f", "https://a.org/feed")
        gpodder.subEvents += FakeGpodder.SubEvent("phone", "http://a.org/feed", added = true, ts = 1)

        val other = connection.otherDevicesFeeds()

        assertEquals(listOf(OtherDeviceFeeds("phone", "Other phone", listOf("https://d.org/feed"))), other)
        connection.adopt(other.single().urls)
        assertNotNull(db.podcastDao().feedByUrl("https://d.org/feed"))
        engine.run(channel)
        assertTrue("https://d.org/feed" in gpodder.subscriptions(connection.deviceId))
    }

    @Test
    fun `disconnecting forgets the exchange`() = runTest {
        engine.run(channel)
        assertNotNull(db.deviceSyncDao().cursor(GpodderChannel.ID))

        connection.disconnect()

        assertNull(db.deviceSyncDao().cursor(GpodderChannel.ID))
        assertFalse(channel.isConnected())
    }

    @Test
    fun `a new server gets what the old one had brought`() = runTest {
        gpodder.subEvents += FakeGpodder.SubEvent(connection.deviceId, "https://c.org/feed", added = true, ts = Long.MAX_VALUE / 2)
        engine.run(channel)
        val record = db.deviceSyncDao().record(SyncKind.FEED.name, SyncKeys.feedKey("https://c.org/feed"))!!
        assertEquals(GpodderChannel.ID, record.origin)
        assertTrue(FeedPayload.serializer().decodeOrNull(record.payload)!!.addressOnly)

        // Another server (or Nextcloud): nothing of it is there yet.
        connection.disconnect()
        gpodder.subEvents.clear()
        connection.connect(GpodderDialect.GPODDER, mock.url("/other/").toString(), "user", "secret")
        engine.run(channel)

        assertEquals(listOf("https://c.org/feed"), gpodder.subscriptions(connection.deviceId))
    }

    @Test
    fun `the same account connected again doesn't get back what came from it`() = runTest {
        // review6 9.3 (X18): whether the server merges such duplicates is unknown; they aren't sent.
        gpodder.subEvents += FakeGpodder.SubEvent(connection.deviceId, "https://c.org/feed", added = true, ts = Long.MAX_VALUE / 2)
        engine.run(channel)
        connection.disconnect()
        val events = gpodder.subEvents.size

        connection.connect(GpodderDialect.GPODDER, mock.url("/").toString(), "user", "secret")
        engine.run(channel)

        assertEquals(events, gpodder.subEvents.size)
    }

    @Test
    fun `what came from the server is not sent back to it later`() = runTest {
        gpodder.subEvents += FakeGpodder.SubEvent(connection.deviceId, "https://c.org/feed", added = true, ts = Long.MAX_VALUE / 2)
        engine.run(channel)
        gpodder.subEvents.clear()

        engine.run(channel)

        assertEquals(emptyList<String>(), gpodder.subscriptions(connection.deviceId))
    }

    @Test
    fun `connecting again doesn't bring back what was ended or archived meanwhile, a later addition does`() = runTest {
        // review6 9.27: the server still lists both for this device; its list has no times, the own decision is newer.
        feed("f", "https://a.org/feed")
        feed("g", "https://b.org/feed")
        engine.run(channel)
        connection.disconnect()
        db.podcastDao().deleteFeed("f")
        db.podcastDao().setArchived("g", true)

        connection.connect(GpodderDialect.GPODDER, mock.url("/").toString(), "user", "secret")
        engine.run(channel)

        assertNull(db.podcastDao().feedByUrl("https://a.org/feed"))
        assertTrue(db.deviceSyncDao().record(SyncKind.FEED.name, SyncKeys.feedKey("https://a.org/feed"))!!.deleted)
        assertTrue(db.podcastDao().feed("g")!!.archived)

        // Another app subscribes again later: that is newer than the removal here.
        gpodder.subEvents += FakeGpodder.SubEvent(connection.deviceId, "https://a.org/feed", added = true, ts = Long.MAX_VALUE / 2)
        engine.run(channel)

        assertNotNull(db.podcastDao().feedByUrl("https://a.org/feed"))
    }

    @Test
    fun `what the first exchange left out because it was ended or archived here goes from the account`() = runTest {
        feed("f", "https://a.org/feed")
        feed("g", "https://b.org/feed")
        feed("h", "https://c.org/feed")
        engine.run(channel)
        connection.disconnect()
        db.podcastDao().deleteFeed("f")
        db.podcastDao().setArchived("g", true)

        connection.connect(GpodderDialect.GPODDER, mock.url("/").toString(), "user", "secret")
        engine.run(channel)
        assertEquals(listOf("https://c.org/feed"), gpodder.subscriptions(connection.deviceId))

        // The next exchange gets the removal back: nothing changes here.
        engine.run(channel)
        assertEquals(listOf("https://c.org/feed"), gpodder.subscriptions(connection.deviceId))
        assertTrue(db.podcastDao().feed("g")!!.archived)
        assertNull(db.podcastDao().feedByUrl("https://a.org/feed"))
    }

    private companion object {
        val NOW = System.currentTimeMillis() - 60_000
    }
}
