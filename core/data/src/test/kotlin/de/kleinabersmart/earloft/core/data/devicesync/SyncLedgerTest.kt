package de.kleinabersmart.earloft.core.data.devicesync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import de.kleinabersmart.earloft.core.data.podcast.QueueLists
import de.kleinabersmart.earloft.core.data.spoken.BookKeys
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookmarkEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.database.entity.SpokenServerEntity
import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity
import de.kleinabersmart.earloft.core.database.entity.WebDavBookServerEntity
import de.kleinabersmart.earloft.core.model.ARD_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.LOCAL_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.LOCAL_PODCAST_PREFIX
import kotlinx.coroutines.test.runTest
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
class SyncLedgerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: EarLoftDatabase
    private lateinit var queue: EpisodeQueue
    private lateinit var ledger: SyncLedger
    private val clock = ClockOffset()
    private val identity = DeviceIdentity(context)

    @Before
    fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        queue = EpisodeQueue(context, db.bookDao())
        // The store is one file for the whole test process: never arranged by the user.
        queue.replaceStoredLists(QueueLists(), arrangedAt = 0)
        ledger = SyncLedger(db.deviceSyncDao(), SyncStateReader(db.podcastDao(), db.bookDao(), queue, db.statsDao(), identity), identity, clock)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private val dao get() = db.deviceSyncDao()

    private suspend fun feed(feedId: String, url: String, subscribed: Boolean = true, speed: Float? = null) =
        db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = feedId, url = url, title = feedId, subscribed = subscribed, speed = speed))

    private suspend fun book(serverId: String, remoteId: String, kind: BookKind = BookKind.EPISODE, starredAt: Long? = null) =
        db.bookDao().insertBook(
            BookEntity(
                serverId = serverId, kind = kind, remoteId = remoteId, title = remoteId, normTitle = remoteId, author = "",
                durationMs = 60_000, starredAt = starredAt,
            ),
        )

    private suspend fun record(kind: SyncKind, key: String) = dao.record(kind.name, key)

    @Test
    fun `subscriptions are keyed by their address, not by the local id`() = runTest {
        feed("random-1", "https://example.org/feed.xml", speed = 1.5f)
        feed("trial", "https://example.org/trial.xml", subscribed = false)
        feed(LOCAL_PODCAST_PREFIX + "folder", "file:///storage/Podcasts/folder")

        ledger.refreshLocked(now = 1_000)

        val records = dao.records()
        assertEquals(listOf(SyncKind.FEED.name, SyncKind.QUEUE.name), records.map { it.kind }.sorted())
        val feed = record(SyncKind.FEED, FEED_KEY)!!
        val payload = FeedPayload.serializer().decodeOrNull(feed.payload)!!
        assertEquals(1.5f, payload.speed)
        assertEquals(identity.deviceId, feed.origin)
        assertEquals(SyncLedger.UNKNOWN_AGE, feed.changedAt)
    }

    @Test
    fun `states from before the first sync lose against synced ones, later changes win`() = runTest {
        feed("f", "https://example.org/feed.xml")
        ledger.refreshLocked(now = 1_000)
        // Without a time of their own: not changed just now.
        assertEquals(SyncLedger.UNKNOWN_AGE, record(SyncKind.QUEUE, SyncKeys.QUEUE)!!.changedAt)
        assertEquals(SyncLedger.UNKNOWN_AGE, record(SyncKind.FEED, FEED_KEY)!!.changedAt)
        // The empty queue of a device that just joined doesn't replace the queue another device synced.
        val synced = SyncRecord(SyncKind.QUEUE, SyncKeys.QUEUE, 500, false, "other", QueuePayload.serializer().encode(QueuePayload(order = listOf("x"))))
        assertTrue(SyncMerge.wins(record(SyncKind.QUEUE, SyncKeys.QUEUE), synced, applyDeletions = true))

        feed("g", "https://example.org/other.xml")
        feed("f", "https://example.org/feed.xml", speed = 2f)
        ledger.refreshLocked(now = 2_000)
        assertEquals(2_000, record(SyncKind.FEED, SyncKeys.feedKey("https://example.org/other.xml"))!!.changedAt)
        assertEquals(2_000, record(SyncKind.FEED, FEED_KEY)!!.changedAt)
    }

    @Test
    fun `the queue carries the time the user arranged it and a change of the device itself comes just after the last record`() = runTest {
        feed("f", "https://example.org/feed.xml")
        val a = book("f", "a")
        val b = book("f", "b")
        queue.append(a)
        val arranged = queue.storedLists().arrangedAt
        ledger.refreshLocked(now = 1_000)
        assertEquals(arranged, record(SyncKind.QUEUE, SyncKeys.QUEUE)!!.changedAt)

        // Another device arranged the queue just after; this device took it over.
        val adopted = record(SyncKind.QUEUE, SyncKeys.QUEUE)!!.copy(changedAt = arranged + 1, origin = "other")
        dao.write(listOf(adopted))

        // A new episode arrives here: not newer than what the other device arranged later (review7 O6).
        queue.appendArrivals(listOf(b), emptyList())
        assertEquals(1, ledger.refreshLocked(now = arranged + 60_000))
        assertEquals(arranged + 2, record(SyncKind.QUEUE, SyncKeys.QUEUE)!!.changedAt)

        Thread.sleep(5)
        queue.moveToFront(b)
        assertEquals(1, ledger.refreshLocked(now = arranged + 60_000))
        assertEquals(queue.storedLists().arrangedAt, record(SyncKind.QUEUE, SyncKeys.QUEUE)!!.changedAt)
    }

    @Test
    fun `the previous addresses of a subscription are no change and stay when this device writes it anew`() = runTest {
        feed("f", "https://example.org/feed.xml")
        ledger.refreshLocked(now = 1_000)
        val old = "https://old.example/feed.xml"
        val moved = FeedPayload.serializer().encode(FeedPayload("https://example.org/feed.xml", previousUrls = listOf(old)))
        dao.write(listOf(record(SyncKind.FEED, FEED_KEY)!!.copy(payload = moved, changedAt = 2_000, origin = "other")))

        // This device doesn't know the move, and doesn't answer the record with a new one for that.
        assertEquals(0, ledger.refreshLocked(now = 3_000))

        feed("f", "https://example.org/feed.xml", speed = 2f)
        assertEquals(1, ledger.refreshLocked(now = 4_000))
        val written = FeedPayload.serializer().decodeOrNull(record(SyncKind.FEED, FEED_KEY)!!.payload)!!
        assertEquals(2f, written.speed)
        assertEquals(listOf(old), written.previousUrls)
    }

    @Test
    fun `two devices give the same keys for the same state`() = runTest {
        feed("id-on-this-device", "https://example.org/feed.xml")
        val episode = book("id-on-this-device", "guid-1")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 5_000, durationMs = 60_000, updatedAt = 10))

        val other = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            other.podcastDao().upsertFeed(PodcastFeedEntity(feedId = "other-id", url = "https://example.org/feed.xml", title = "x"))
            val otherEpisode = other.bookDao().insertBook(
                BookEntity(serverId = "other-id", kind = BookKind.EPISODE, remoteId = "guid-1", title = "x", normTitle = "x", author = "", durationMs = 60_000),
            )
            other.bookDao().upsertProgress(BookProgressEntity(bookId = otherEpisode, positionMs = 5_000, durationMs = 60_000, updatedAt = 99))

            val mine = SyncStateReader(db.podcastDao(), db.bookDao(), queue, db.statsDao(), identity).read().items
            val theirs = SyncStateReader(other.podcastDao(), other.bookDao(), queue, other.statsDao(), identity).read().items
            assertEquals(mine.keys, theirs.keys)
            assertEquals(mine.mapValues { it.value.payload }, theirs.mapValues { it.value.payload })
        } finally {
            other.close()
        }
    }

    @Test
    fun `progress uses the time of its row, audiobookshelf only its effects, device books not at all`() = runTest {
        feed("f", "https://example.org/feed.xml")
        val episode = book("f", "guid-1")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 5_000, durationMs = 60_000, updatedAt = 500))
        db.bookDao().upsertServer(SpokenServerEntity(serverId = "abs-random", name = "ABS", baseUrl = "https://abs.example.org/"))
        val absBook = book("abs-random", "li_1", BookKind.BOOK)
        db.bookDao().upsertProgress(BookProgressEntity(bookId = absBook, positionMs = 7_000, durationMs = 60_000, speed = 1.3f, updatedAt = 600))
        val localBook = book(LOCAL_BOOK_SERVER_ID, "/storage/book", BookKind.BOOK)
        db.bookDao().upsertProgress(BookProgressEntity(bookId = localBook, positionMs = 1, durationMs = 2, updatedAt = 700))
        val ardBook = book(ARD_BOOK_SERVER_ID, "group:42", BookKind.BOOK)
        db.bookDao().upsertProgress(BookProgressEntity(bookId = ardBook, positionMs = 3, durationMs = 4, updatedAt = 800))

        ledger.refreshLocked(now = 1_000)

        val progress = record(SyncKind.PROGRESS, SyncKeys.item(SyncKeys.feedScope(FEED_KEY), "guid-1"))!!
        assertEquals(500, progress.changedAt)
        assertEquals(5_000L, ProgressPayload.serializer().decodeOrNull(progress.payload)!!.positionMs)
        val effects = record(SyncKind.BOOK_EFFECTS, SyncKeys.item(SyncKeys.absScope("https://abs.example.org"), "li_1"))!!
        assertEquals(EffectsPayload(speed = 1.3f), EffectsPayload.serializer().decodeOrNull(effects.payload))
        assertNull(record(SyncKind.PROGRESS, SyncKeys.item(SyncKeys.absScope("https://abs.example.org"), "li_1")))
        assertNotNull(record(SyncKind.PROGRESS, SyncKeys.item(SyncKeys.ardScope, "group:42")))
        assertNotNull(record(SyncKind.ARD_BOOK, "group:42"))
        assertEquals(0, dao.records().count { it.key.contains("/storage/book") })
    }

    @Test
    fun `progress of a WebDAV share syncs under its address`() = runTest {
        db.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:random", "NAS", "https://nas.example.org/books/", "me"))
        val book = book("dav:random", "Anna/Book/", BookKind.BOOK)
        db.bookDao().upsertProgress(BookProgressEntity(bookId = book, positionMs = 7_000, durationMs = 60_000, updatedAt = 600))

        ledger.refreshLocked(now = 1_000)

        val progress = record(SyncKind.PROGRESS, SyncKeys.item(SyncKeys.davScope("https://nas.example.org/books"), "Anna/Book/"))!!
        assertEquals(600, progress.changedAt)
        assertEquals(7_000L, ProgressPayload.serializer().decodeOrNull(progress.payload)!!.positionMs)
        assertEquals(0, dao.records().count { it.key.contains("dav:random") })
    }

    @Test
    fun `bookmarks of a WebDAV share removed or moved here leave no tombstones, a deleted bookmark does`() = runTest {
        val share = WebDavBookServerEntity("dav:random", "NAS", "https://nas.example.org/books/", "me")
        db.bookDao().upsertWebDavServer(share)
        val book = book("dav:random", "Anna/Book/", BookKind.BOOK)
        val first = db.bookDao().insertBookmark(BookmarkEntity(bookId = book, positionMs = 1_000, title = "A", createdAt = 60, updatedAt = 60))
        db.bookDao().insertBookmark(BookmarkEntity(bookId = book, positionMs = 2_000, title = "B", createdAt = 61, updatedAt = 61))
        ledger.refreshLocked(now = 1_000)
        val scope = SyncKeys.davScope("https://nas.example.org/books")

        // A bookmark deleted by hand is a decision for every device.
        db.bookDao().deleteBookmark(first)
        ledger.refreshLocked(now = 2_000)
        assertTrue(record(SyncKind.BOOKMARK, SyncKeys.bookmark(scope, "Anna/Book/", 1_000))!!.deleted)

        // A new address here: the other devices still have the share at the old one and keep its bookmarks.
        db.bookDao().upsertWebDavServer(share.copy(baseUrl = "https://nas.lan/books/"))
        ledger.refreshLocked(now = 3_000)
        assertFalse(record(SyncKind.BOOKMARK, SyncKeys.bookmark(scope, "Anna/Book/", 2_000))!!.deleted)
        assertNotNull(record(SyncKind.BOOKMARK, SyncKeys.bookmark(SyncKeys.davScope("https://nas.lan/books"), "Anna/Book/", 2_000)))

        // Likewise when the share is removed here.
        db.bookDao().deleteWebDavServer("dav:random")
        ledger.refreshLocked(now = 4_000)
        assertEquals(0, dao.records().count { it.kind == SyncKind.BOOKMARK.name && it.deleted && !it.key.contains("1000") })
    }

    @Test
    fun `two shares at the same address keep their scope in a fixed order, whatever their names`() = runTest {
        db.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:b", "A first by name", "https://nas.example.org/books/", "anna"))
        db.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:a", "Z last by name", "https://nas.example.org/books", "otto"))

        val state = SyncStateReader(db.podcastDao(), db.bookDao(), queue, db.statsDao(), identity).read()

        assertEquals("dav:a", state.serverIdOf(SyncKeys.davScope("https://nas.example.org/books")))
    }

    @Test
    fun `an unchanged state writes nothing, a change writes once`() = runTest {
        feed("f", "https://example.org/feed.xml")
        assertEquals(2, ledger.refreshLocked(now = 1_000))
        assertEquals(0, ledger.refreshLocked(now = 2_000))

        feed("f", "https://example.org/feed.xml", speed = 2f)
        assertEquals(1, ledger.refreshLocked(now = 3_000))
        assertEquals(3_000, record(SyncKind.FEED, FEED_KEY)!!.changedAt)
        assertTrue(dao.recordsAfter(2).any { it.kind == SyncKind.FEED.name })
    }

    @Test
    fun `removed subscriptions, stars and bookmarks leave tombstones, dropped progress does not`() = runTest {
        feed("f", "https://example.org/feed.xml")
        val episode = book("f", "guid-1", starredAt = 50)
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 5_000, durationMs = 60_000, updatedAt = 500))
        db.bookDao().insertBookmark(BookmarkEntity(bookId = episode, positionMs = 1_000, title = "Mark", createdAt = 60, updatedAt = 60))
        ledger.refreshLocked(now = 1_000)

        db.podcastDao().deleteFeed("f")
        db.bookDao().deleteBook(episode)
        ledger.refreshLocked(now = 2_000)

        val scope = SyncKeys.feedScope(FEED_KEY)
        assertTrue(record(SyncKind.FEED, FEED_KEY)!!.deleted)
        assertTrue(record(SyncKind.STAR, SyncKeys.item(scope, "guid-1"))!!.deleted)
        assertTrue(record(SyncKind.BOOKMARK, SyncKeys.bookmark(scope, "guid-1", 1_000))!!.deleted)
        assertEquals(2_000, record(SyncKind.FEED, FEED_KEY)!!.changedAt)
        assertFalse(record(SyncKind.PROGRESS, SyncKeys.item(scope, "guid-1"))!!.deleted)
    }

    @Test
    fun `a local change after an adopted newer state still wins`() = runTest {
        feed("f", "https://example.org/feed.xml")
        // Adopted from a device whose clock is ahead.
        dao.write(
            listOf(
                SyncRecordEntity(
                    SyncKind.FEED.name, FEED_KEY, changedAt = 9_000, deleted = false, origin = "other",
                    payload = FeedPayload.serializer().encode(FeedPayload(url = "https://example.org/feed.xml")), seq = 0,
                ),
            ),
        )
        feed("f", "https://example.org/feed.xml", speed = 1.2f)

        ledger.refreshLocked(now = 1_000)

        val record = record(SyncKind.FEED, FEED_KEY)!!
        assertEquals(9_001, record.changedAt)
        assertEquals(identity.deviceId, record.origin)
    }

    @Test
    fun `pending records are left alone`() = runTest {
        val key = SyncKeys.item(SyncKeys.feedScope(SyncKeys.feedKey("https://example.org/missing.xml")), "guid")
        dao.write(listOf(SyncRecordEntity(SyncKind.STAR.name, key, 5, false, "other", "{}", 0, pending = true, pendingSince = 5)))

        ledger.refreshLocked(now = 1_000)

        val record = record(SyncKind.STAR, key)!!
        assertFalse(record.deleted)
        assertEquals("other", record.origin)
    }

    @Test
    fun `the queue keeps entries of subscriptions that are missing here`() = runTest {
        feed("f", "https://example.org/feed.xml")
        book("f", "a")
        book("f", "b")
        val known = SyncKeys.feedScope(FEED_KEY)
        val unknown = SyncKeys.feedScope(SyncKeys.feedKey("https://example.org/elsewhere.xml"))
        val adopted = QueuePayload(order = listOf(SyncKeys.item(unknown, "x"), SyncKeys.item(known, "a")))
        dao.write(listOf(SyncRecordEntity(SyncKind.QUEUE.name, SyncKeys.QUEUE, 5, false, "other", QueuePayload.serializer().encode(adopted), 0)))
        queue.replaceStoredLists(QueueLists(order = listOf(BookKeys.encode("f", "a"))))

        // Same as far as this device can tell: only the subscription is new.
        assertEquals(1, ledger.refreshLocked(now = 1_000))
        assertEquals("other", record(SyncKind.QUEUE, SyncKeys.QUEUE)!!.origin)

        queue.replaceStoredLists(QueueLists(order = listOf(BookKeys.encode("f", "b"), BookKeys.encode("f", "a"))))
        assertEquals(1, ledger.refreshLocked(now = 2_000))
        val payload = QueuePayload.serializer().decodeOrNull(record(SyncKind.QUEUE, SyncKeys.QUEUE)!!.payload)!!
        assertEquals(listOf(SyncKeys.item(known, "b"), SyncKeys.item(known, "a"), SyncKeys.item(unknown, "x")), payload.order)
    }

    @Test
    fun `old tombstones and long pending states are pruned`() = runTest {
        val now = SyncMerge.TOMBSTONE_TTL_MS * 2
        dao.write(
            listOf(
                SyncRecordEntity(SyncKind.STAR.name, "old", changedAt = 1, deleted = true, origin = "o", payload = null, seq = 0),
                SyncRecordEntity(SyncKind.STAR.name, "new", changedAt = now - 1, deleted = true, origin = "o", payload = null, seq = 0),
                SyncRecordEntity(SyncKind.PROGRESS.name, "lost", 1, false, "o", "{}", 0, pending = true, pendingSince = 1),
            ),
        )

        ledger.prune(now)

        // The tombstone goes; the state that waited too long stays as known, but is no longer retried.
        assertEquals(listOf("lost", "new"), dao.records().map { it.key }.sorted())
        assertTrue(record(SyncKind.PROGRESS, "lost")!!.givenUp)
        assertTrue(dao.pendingRecords().isEmpty())
    }

    @Test
    fun `a state given up on does not come back with the same state, only with a newer one`() = runTest {
        val reader = SyncStateReader(db.podcastDao(), db.bookDao(), queue, db.statsDao(), identity)
        val actions = object : SyncActions {
            override suspend fun subscribe(url: String): String? = null
            override suspend fun unsubscribe(feedId: String) = Unit
            override suspend fun archived(feedId: String) = Unit
            override suspend fun reactivated(feedId: String) = Unit
            override suspend fun addArdBook(key: String, addedAt: Long): Long? = null
            override suspend fun removeArdBook(bookId: Long) = Unit
        }
        val applier = SyncApplier(dao, reader, db.podcastDao(), db.bookDao(), queue, actions, clock, db.statsDao(), identity)
        val key = SyncKeys.item(SyncKeys.feedScope(SyncKeys.feedKey("https://example.org/gone.xml")), "guid")
        fun remote(changedAt: Long, positionMs: Long = 5_000) = SyncRecord(
            SyncKind.PROGRESS, key, changedAt, false, "other",
            ProgressPayload.serializer().encode(ProgressPayload(positionMs = positionMs, durationMs = 60_000)),
        )
        assertEquals(1, applier.adopt(listOf(remote(10)), applyDeletions = true, now = 1_000).pending)
        ledger.prune(now = SyncMerge.PENDING_TTL_MS * 2)
        assertTrue(record(SyncKind.PROGRESS, key)!!.givenUp)

        // The file of another device still carries it: nothing is adopted, nothing is looked up again.
        assertEquals(0, applier.adopt(listOf(remote(10)), applyDeletions = true).adopted)
        assertEquals(0, applier.retryPending())
        assertTrue(record(SyncKind.PROGRESS, key)!!.givenUp)

        // A newer state waits again.
        assertEquals(1, applier.adopt(listOf(remote(20, positionMs = 6_000)), applyDeletions = true).adopted)
        assertFalse(record(SyncKind.PROGRESS, key)!!.givenUp)
        assertEquals(1, dao.pendingRecords().size)
    }

    @Test
    fun `a subscription given up on and then subscribed by hand syncs again, its settings and its removal`() = runTest {
        val foreign = FeedPayload.serializer().encode(FeedPayload(url = "https://example.org/feed.xml", speed = 2f))
        dao.write(listOf(SyncRecordEntity(SyncKind.FEED.name, FEED_KEY, 5, false, "other", foreign, 0, pending = true, pendingSince = 5)))
        ledger.prune(now = SyncMerge.PENDING_TTL_MS * 2)
        assertTrue(record(SyncKind.FEED, FEED_KEY)!!.givenUp)
        // Still missing here: no tombstone for what this device never had.
        ledger.refreshLocked(now = SyncMerge.PENDING_TTL_MS * 2)
        assertEquals("other", record(SyncKind.FEED, FEED_KEY)!!.origin)

        feed("mine", "https://example.org/feed.xml", speed = 1.2f)
        ledger.refreshLocked(now = SyncMerge.PENDING_TTL_MS * 3)

        val mine = record(SyncKind.FEED, FEED_KEY)!!
        assertEquals(identity.deviceId, mine.origin)
        assertFalse(mine.pending)
        assertEquals(1.2f, FeedPayload.serializer().decodeOrNull(mine.payload)!!.speed)

        db.podcastDao().deleteFeed("mine")
        ledger.refreshLocked(now = SyncMerge.PENDING_TTL_MS * 3 + 1)
        assertTrue(record(SyncKind.FEED, FEED_KEY)!!.deleted)
    }

    @Test
    fun `progress given up on keeps the comparison by time`() = runTest {
        feed("f", "https://example.org/feed.xml")
        val episode = book("f", "guid")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 1_000, durationMs = 60_000, updatedAt = 50))
        val key = SyncKeys.item(SyncKeys.feedScope(FEED_KEY), "guid")
        val foreign = ProgressPayload.serializer().encode(ProgressPayload(positionMs = 30_000, durationMs = 60_000))
        dao.write(listOf(SyncRecordEntity(SyncKind.PROGRESS.name, key, 100, false, "other", foreign, 0, pending = true, pendingSince = -1)))

        ledger.refreshLocked(now = 1_000)

        assertEquals("other", record(SyncKind.PROGRESS, key)!!.origin)
    }

    private companion object {
        val FEED_KEY = SyncKeys.feedKey("https://example.org/feed.xml")
    }
}
