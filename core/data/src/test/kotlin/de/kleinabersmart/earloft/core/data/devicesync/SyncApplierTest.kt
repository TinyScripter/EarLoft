package de.kleinabersmart.earloft.core.data.devicesync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.RaceSeam
import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import de.kleinabersmart.earloft.core.data.podcast.QueueLists
import de.kleinabersmart.earloft.core.data.spoken.BookKeys
import de.kleinabersmart.earloft.core.data.spoken.PlayingBook
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookmarkEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.database.entity.SpokenServerEntity
import de.kleinabersmart.earloft.core.database.entity.WebDavBookServerEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.FeedQueueMode
import de.kleinabersmart.earloft.core.model.FeedTags
import de.kleinabersmart.earloft.core.model.LOCAL_PODCAST_PREFIX
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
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

@RunWith(RobolectricTestRunner::class)
class SyncApplierTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var seam: RaceSeam
    private lateinit var db: EarLoftDatabase
    private lateinit var queue: EpisodeQueue
    private lateinit var ledger: SyncLedger
    private lateinit var applier: SyncApplier
    private val actions = FakeActions()
    private val clock = ClockOffset()
    private val playing = PlayingBook()

    /** Subscribing creates the row like a fetched feed would; `reachable = false` like no connection. */
    private inner class FakeActions : SyncActions {
        var reachable = true
        var followable = true

        /** "Subscribe new podcasts with automatic download" is on: what subscribing gives a new subscription. */
        var autoDownloadNew = false

        /** The feed asks for a login, as a members' feed does. */
        var loginNeeded = false
        var subscribeCalls = 0
        var followCalls = 0
        val unsubscribed = mutableListOf<String>()
        val archived = mutableListOf<String>()
        val reactivated = mutableListOf<String>()

        override suspend fun subscribe(url: String): String? {
            subscribeCalls++
            if (loginNeeded) throw FeedLoginRequiredException()
            if (!reachable) return null
            db.podcastDao().feedByUrl(url)?.let { return it.feedId }
            val feedId = "new-" + url.hashCode()
            db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = feedId, url = url, title = url, autoDownload = autoDownloadNew))
            return feedId
        }

        override suspend fun follow(feedId: String, newUrl: String): Boolean {
            followCalls++
            if (!followable) return false
            db.podcastDao().upsertFeed(db.podcastDao().feed(feedId)!!.copy(url = newUrl))
            return true
        }

        override suspend fun unsubscribe(feedId: String) {
            unsubscribed += feedId
            db.podcastDao().deleteFeed(feedId)
        }

        override suspend fun archived(feedId: String) {
            archived += feedId
        }

        override suspend fun reactivated(feedId: String) {
            reactivated += feedId
        }

        override suspend fun addArdBook(key: String, addedAt: Long): Long? {
            if (!reachable) throw IOException("offline")
            return book("ardsounds", key, BookKind.BOOK, addedAt = addedAt)
        }

        override suspend fun removeArdBook(bookId: Long) = db.bookDao().deleteBook(bookId)
    }

    @Before
    fun setUp() = runTest {
        seam = RaceSeam.inMemory(context)
        db = seam.db
        queue = EpisodeQueue(context, db.bookDao())
        // The store is one file for the whole test process: never arranged by the user.
        queue.replaceStoredLists(QueueLists(), arrangedAt = 0)
        val identity = DeviceIdentity(context)
        val reader = SyncStateReader(db.podcastDao(), db.bookDao(), queue, db.statsDao(), identity)
        ledger = SyncLedger(db.deviceSyncDao(), reader, identity, clock)
        applier = SyncApplier(db.deviceSyncDao(), reader, db.podcastDao(), db.bookDao(), queue, actions, clock, db.statsDao(), identity, playing)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun later(ms: Long) = System.currentTimeMillis() + ms

    private suspend fun book(serverId: String, remoteId: String, kind: BookKind = BookKind.EPISODE, addedAt: Long = 0) =
        db.bookDao().insertBook(
            BookEntity(
                serverId = serverId, kind = kind, remoteId = remoteId, title = remoteId, normTitle = remoteId, author = "",
                durationMs = 60_000, addedAt = addedAt,
            ),
        )

    private fun feedRecord(url: String, changedAt: Long, payload: FeedPayload = FeedPayload(url), deleted: Boolean = false) =
        SyncRecord(SyncKind.FEED, SyncKeys.feedKey(url), changedAt, deleted, "other", if (deleted) null else FeedPayload.serializer().encode(payload))

    private fun item(url: String, guid: String) = SyncKeys.item(SyncKeys.feedScope(SyncKeys.feedKey(url)), guid)

    private fun progressRecord(url: String, guid: String, changedAt: Long, positionMs: Long, finished: Boolean = false, speed: Float? = null) = SyncRecord(
        SyncKind.PROGRESS, item(url, guid), changedAt, false, "other",
        ProgressPayload.serializer().encode(ProgressPayload(positionMs = positionMs, durationMs = 60_000, finished = finished, speed = speed)),
    )

    @Test
    fun `a new subscription arrives with its settings and its episode progress waits for the feed`() = runTest {
        val url = "https://example.org/feed.xml"
        val result = applier.adopt(
            listOf(
                feedRecord(url, 10, FeedPayload(url, speed = 1.5f, queueMode = "NEWEST_ONLY", autoDownload = true)),
                progressRecord(url, "guid-1", 11, positionMs = 30_000),
            ),
            applyDeletions = false,
        )

        assertEquals(AdoptResult(adopted = 2, applied = 1, pending = 1), result)
        val feed = db.podcastDao().feedByUrl(url)!!
        assertEquals(1.5f, feed.speed)
        assertEquals(FeedQueueMode.NEWEST_ONLY, feed.queueMode)
        assertTrue(feed.autoDownload)

        // The feed sync creates the episode; then the progress finds its place.
        val episode = book(feed.feedId, "guid-1")
        assertEquals(1, applier.retryPending())
        assertEquals(30_000L, db.bookDao().progress(episode)!!.positionMs)
        assertTrue(db.deviceSyncDao().pendingRecords().isEmpty())
    }

    @Test
    fun `an applied state is not recorded again as a change of this device`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        val episode = book(feedId, "guid-1")
        db.bookDao().insertBookmark(BookmarkEntity(bookId = episode, positionMs = 1, title = "x", createdAt = 1, updatedAt = 1))
        ledger.refreshLocked(now = 1_000)

        applier.adopt(
            listOf(
                feedRecord(url, 5_000, FeedPayload(url, speed = 2f, archived = true)),
                progressRecord(url, "guid-1", 5_000, positionMs = 12_000, finished = true),
                SyncRecord(SyncKind.STAR, item(url, "guid-1"), 5_000, false, "other", StarPayload.serializer().encode(StarPayload(4_000))),
                SyncRecord(
                    SyncKind.BOOKMARK, SyncKeys.bookmark(SyncKeys.feedScope(SyncKeys.feedKey(url)), "guid-1", 9_000), 5_000, false, "other",
                    BookmarkPayload.serializer().encode(BookmarkPayload("Mark", "Note", 4_500)),
                ),
            ),
            applyDeletions = true,
        )

        assertEquals(0, ledger.refreshLocked(now = 6_000))
        assertEquals(listOf(feedId), actions.archived)
        assertEquals(4_000L, db.bookDao().book(episode)!!.starredAt)
    }

    @Test
    fun `an own title arrives with the settings, reaches the episodes and goes out again when changed here`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        val ownTitle = db.podcastDao().feed(feedId)!!.title
        val episode = book(feedId, "guid-1")
        ledger.refreshLocked(now = 1_000)

        applier.adopt(listOf(feedRecord(url, 5_000, FeedPayload(url, customTitle = "Mine"))), applyDeletions = true)

        val feed = db.podcastDao().feed(feedId)!!
        assertEquals("Mine", feed.title)
        assertEquals("Mine", feed.customTitle)
        assertEquals(ownTitle, feed.ownTitle)
        assertEquals("Mine", db.bookDao().book(episode)!!.author)
        assertEquals(0, ledger.refreshLocked(now = 6_000))

        db.podcastDao().setCustomTitle(feedId, null)
        assertEquals(1, ledger.refreshLocked(now = 7_000))
        val record = db.deviceSyncDao().record(SyncKind.FEED.name, SyncKeys.feedKey(url))!!
        assertNull(FeedPayload.serializer().decodeOrNull(record.payload)!!.customTitle)
        assertEquals(ownTitle, db.bookDao().book(episode)!!.author)
    }

    @Test
    fun `tags arrive with the settings and go out again when changed here`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        ledger.refreshLocked(now = 1_000)

        // Sorted, as every device sends them (FeedTags.normalize); otherwise the tidied state here would be a change of its own.
        applier.adopt(listOf(feedRecord(url, 5_000, FeedPayload(url, tags = listOf("Kids", "News")))), applyDeletions = true)

        assertEquals(listOf("Kids", "News"), FeedTags.decode(db.podcastDao().feed(feedId)!!.tags))
        assertEquals(0, ledger.refreshLocked(now = 6_000))

        db.podcastDao().replaceTag("News", null)
        assertEquals(1, ledger.refreshLocked(now = 7_000))
        val record = db.deviceSyncDao().record(SyncKind.FEED.name, SyncKeys.feedKey(url))!!
        assertEquals(listOf("Kids"), FeedPayload.serializer().decodeOrNull(record.payload)!!.tags)
    }

    @Test
    fun `from when on episodes count as new arrives with the settings, an older version leaves it alone`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        ledger.refreshLocked(now = 1_000)

        applier.adopt(listOf(feedRecord(url, 5_000, FeedPayload(url, newFrom = 77))), applyDeletions = true)
        assertEquals(77L, db.podcastDao().feed(feedId)!!.newFrom)
        assertEquals(0, ledger.refreshLocked(now = 6_000))

        // As an older version writes it: no key at all. The newer devices get the value back.
        applier.adopt(listOf(feedRecord(url, 7_000, FeedPayload(url, speed = 2f))), applyDeletions = true)
        assertEquals(77L, db.podcastDao().feed(feedId)!!.newFrom)
        assertEquals(1, ledger.refreshLocked(now = 8_000))
        assertEquals(0, ledger.refreshLocked(now = 9_000))
    }

    @Test
    fun `a change of an older version without tags keeps the tags here and sends them out again`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        db.podcastDao().setTags(feedId, FeedTags.encode(listOf("Kids")))
        ledger.refreshLocked(now = 1_000)

        // As an older version writes it: no tags key at all.
        val written = syncJson.parseToJsonElement(FeedPayload.serializer().encode(FeedPayload(url, speed = 2f))).jsonObject
        val old = feedRecord(url, 5_000).copy(payload = JsonObject(written - "tags").toString())
        applier.adopt(listOf(old), applyDeletions = true)

        val feed = db.podcastDao().feed(feedId)!!
        assertEquals(2f, feed.speed)
        assertEquals(listOf("Kids"), FeedTags.decode(feed.tags))
        // The newer devices get the tags back with the speed of the older one.
        assertEquals(1, ledger.refreshLocked(now = 6_000))
        val record = FeedPayload.serializer().decodeOrNull(db.deviceSyncDao().record(SyncKind.FEED.name, SyncKeys.feedKey(url))!!.payload)!!
        assertEquals(listOf("Kids"), record.tags)
        assertEquals(2f, record.speed)
        assertEquals(0, ledger.refreshLocked(now = 7_000))
    }

    @Test
    fun `a change of an older version without tags is no change here if there are none`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        ledger.refreshLocked(now = 1_000)

        val written = syncJson.parseToJsonElement(FeedPayload.serializer().encode(FeedPayload(url, speed = 2f))).jsonObject
        applier.adopt(listOf(feedRecord(url, 5_000).copy(payload = JsonObject(written - "tags").toString())), applyDeletions = true)

        assertEquals(0, ledger.refreshLocked(now = 6_000))
    }

    @Test
    fun `an own title that is the feed's title here stays and is not answered with none`() = runTest {
        // The other device names the subscription as its feed is called here already (renamed since, not synced there yet).
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        val ownTitle = db.podcastDao().feed(feedId)!!.title
        ledger.refreshLocked(now = 1_000)

        applier.adopt(listOf(feedRecord(url, 5_000, FeedPayload(url, customTitle = ownTitle))), applyDeletions = true)

        assertEquals(ownTitle, db.podcastDao().feed(feedId)!!.customTitle)
        assertEquals(0, ledger.refreshLocked(now = 6_000))
        val record = db.deviceSyncDao().record(SyncKind.FEED.name, SyncKeys.feedKey(url))!!
        assertEquals(ownTitle, FeedPayload.serializer().decodeOrNull(record.payload)!!.customTitle)
    }

    @Test
    fun `an older state loses, a removal only counts after the first exchange`() = runTest {
        val url = "https://example.org/feed.xml"
        // Synced before; the subscription is a change of its own (not a state of unknown age from before the first sync).
        ledger.refreshLocked(now = 100)
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        ledger.refreshLocked(now = 1_000)

        assertEquals(0, applier.adopt(listOf(feedRecord(url, 500, FeedPayload(url, speed = 3f))), applyDeletions = true).adopted)
        assertNull(db.podcastDao().feed(feedId)!!.speed)

        assertEquals(0, applier.adopt(listOf(feedRecord(url, 2_000, deleted = true)), applyDeletions = false).adopted)
        assertNotNull(db.podcastDao().feed(feedId))

        // A removal from after the first exchange wins; the one passed over in it lost to the state here for good.
        assertEquals(0, applier.adopt(listOf(feedRecord(url, 2_000, deleted = true)), applyDeletions = true).adopted)
        assertEquals(1, applier.adopt(listOf(feedRecord(url, 3_000, deleted = true)), applyDeletions = true).applied)
        assertEquals(listOf(feedId), actions.unsubscribed)
        assertNull(db.podcastDao().feed(feedId))
        // The subscription is gone here as well: no new tombstone, nothing else to record.
        assertEquals(0, ledger.refreshLocked(now = 3_000))
    }

    @Test
    fun `a removal passed over in the first exchange does not win when it comes again`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        // From before the first sync: unknown age, older than the removal.
        ledger.refreshLocked(now = 1_000)
        val key = SyncKeys.feedKey(url)
        assertEquals(SyncLedger.UNKNOWN_AGE, db.deviceSyncDao().record(SyncKind.FEED.name, key)!!.changedAt)
        val before = db.deviceSyncDao().maxSeq()

        applier.adopt(listOf(feedRecord(url, 2_000, deleted = true)), applyDeletions = false)

        val outlasting = db.deviceSyncDao().record(SyncKind.FEED.name, key)!!
        assertFalse(outlasting.deleted)
        assertEquals(2_001L, outlasting.changedAt)
        assertTrue("goes out with the next exchange", outlasting.seq > before)
        // The other device writes its file again, with the same removal: it no longer wins.
        assertEquals(0, applier.adopt(listOf(feedRecord(url, 2_000, deleted = true)), applyDeletions = true).adopted)
        assertNotNull(db.podcastDao().feed(feedId))
        assertTrue(actions.unsubscribed.isEmpty())
        // And it wins over the removal on the other device.
        assertTrue(SyncMerge.wins(feedRecord(url, 2_000, deleted = true).toEntity(), outlasting.toRecord()!!, applyDeletions = true))
    }

    @Test
    fun `a removal passed over in the first exchange is outlasted even if a third device still has an older state`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        ledger.refreshLocked(now = 1_000)
        val key = SyncKeys.feedKey(url)
        // A device unused for months still lists the subscription in its file.
        val third = feedRecord(url, 500).copy(origin = "third")

        applier.adopt(listOf(third, feedRecord(url, 2_000, deleted = true)), applyDeletions = false)

        assertEquals(2_001L, db.deviceSyncDao().record(SyncKind.FEED.name, key)!!.changedAt)
        applier.adopt(listOf(third, feedRecord(url, 2_000, deleted = true)), applyDeletions = true)
        assertNotNull(db.podcastDao().feed(feedId))
        assertTrue(actions.unsubscribed.isEmpty())
    }

    @Test
    fun `a stale star does not outlast a removal passed over in the first exchange`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val episode = book(db.podcastDao().feedByUrl(url)!!.feedId, "a")
        db.podcastDao().setStarredAt(episode, 100)
        ledger.refreshLocked(now = 1_000)
        val star = SyncRecord(SyncKind.STAR, item(url, "a"), 5_000, true, "other", null)

        applier.adopt(listOf(star), applyDeletions = false)
        assertEquals(100L, db.deviceSyncDao().record(SyncKind.STAR.name, star.key)!!.changedAt)
        assertEquals(100L, db.bookDao().book(episode)!!.starredAt)

        // The removal is the newer decision: it goes through with the next exchange.
        applier.adopt(listOf(star), applyDeletions = true)
        assertNull(db.bookDao().book(episode)!!.starredAt)
    }

    @Test
    fun `a moved subscription follows instead of ending and starting anew`() = runTest {
        val old = "http://example.org/old.xml"
        val new = "https://example.org/new.xml"
        ledger.refreshLocked(now = 100)
        actions.subscribe(old)
        val feedId = db.podcastDao().feedByUrl(old)!!.feedId
        val episode = book(feedId, "guid-1")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 5_000, durationMs = 60_000, updatedAt = 500))
        ledger.refreshLocked(now = 1_000)

        val result = applier.adopt(
            listOf(
                feedRecord(new, 2_000, FeedPayload(new, speed = 1.5f, previousUrls = listOf(old))),
                feedRecord(old, 2_000, deleted = true),
            ),
            applyDeletions = true,
        )

        assertEquals(2, result.applied)
        // The same subscription at the new address: nothing was ended, nothing subscribed anew.
        assertEquals(new, db.podcastDao().feed(feedId)!!.url)
        assertEquals(1.5f, db.podcastDao().feed(feedId)!!.speed)
        assertEquals(feedId, db.podcastDao().feedByUrl(new)!!.feedId)
        assertTrue(actions.unsubscribed.isEmpty())
        assertEquals(5_000L, db.bookDao().progress(episode)!!.positionMs)
    }

    @Test
    fun `a subscription that can't follow a move stays until it can`() = runTest {
        val old = "https://example.org/old.xml"
        val new = "https://example.org/new.xml"
        ledger.refreshLocked(now = 100)
        actions.subscribe(old)
        val feedId = db.podcastDao().feedByUrl(old)!!.feedId
        ledger.refreshLocked(now = 1_000)
        actions.followable = false

        val result = applier.adopt(
            listOf(feedRecord(new, 2_000, FeedPayload(new, previousUrls = listOf(old))), feedRecord(old, 2_000, deleted = true)),
            applyDeletions = true,
        )

        // Neither the removal of the old address nor a second subscription: both wait.
        assertEquals(AdoptResult(adopted = 2, applied = 0, pending = 2), result)
        assertEquals(old, db.podcastDao().feed(feedId)!!.url)
        assertNull(db.podcastDao().feedByUrl(new))
        assertTrue(actions.unsubscribed.isEmpty())

        actions.followable = true
        // A failed move waits before it is tried again (review6 XN9).
        assertEquals(0, applier.retryPending())
        assertEquals(2, applier.retryPending(now = later(SyncApplier.UNREACHABLE_RETRY_MS + 1)))
        assertEquals(new, db.podcastDao().feed(feedId)!!.url)
        assertTrue(actions.unsubscribed.isEmpty())
        assertTrue(db.deviceSyncDao().pendingRecords().isEmpty())
    }

    @Test
    fun `a failed move is not tried again with every run`() = runTest {
        val old = "https://example.org/old.xml"
        val new = "https://example.org/new.xml"
        ledger.refreshLocked(now = 100)
        actions.subscribe(old)
        ledger.refreshLocked(now = 1_000)
        actions.followable = false
        val records = listOf(feedRecord(new, 2_000, FeedPayload(new, previousUrls = listOf(old))), feedRecord(old, 2_000, deleted = true))

        applier.adopt(records, applyDeletions = true)
        applier.retryPending()
        applier.retryPending()

        assertEquals(1, actions.followCalls)
    }

    @Test
    fun `the removal of a moved address is not outlasted in the first exchange`() = runTest {
        val old = "https://example.org/old.xml"
        val new = "https://example.org/new.xml"
        actions.subscribe(old)
        ledger.refreshLocked(now = 1_000)
        actions.followable = false

        applier.adopt(
            listOf(feedRecord(new, 2_000, FeedPayload(new, previousUrls = listOf(old))), feedRecord(old, 2_000, deleted = true)),
            applyDeletions = false,
        )

        // Following failed here; a bumped old address would go out and bring it back on the device that moved.
        assertTrue(db.deviceSyncDao().record(SyncKind.FEED.name, SyncKeys.feedKey(old))!!.changedAt < 2_000)
    }

    @Test
    fun `after a move, what was heard here since keeps its place over the older state of the other device`() = runTest {
        val old = "https://example.org/old.xml"
        val new = "https://example.org/new.xml"
        ledger.refreshLocked(now = 100)
        actions.subscribe(old)
        val episode = book(db.podcastDao().feedByUrl(old)!!.feedId, "guid-1")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 10_000, durationMs = 60_000, updatedAt = 500))
        ledger.refreshLocked(now = 1_000)
        // Heard on after the last exchange; the other device moved meanwhile, its states have keys of the new address.
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 40_000, durationMs = 60_000, updatedAt = 5_000))

        applier.adopt(
            listOf(
                feedRecord(new, 2_000, FeedPayload(new, previousUrls = listOf(old))),
                feedRecord(old, 2_000, deleted = true),
                progressRecord(new, "guid-1", 3_000, positionMs = 20_000),
            ),
            applyDeletions = true,
        )

        assertEquals(40_000L, db.bookDao().progress(episode)!!.positionMs)
        ledger.refreshLocked(now = 6_000)
        val record = db.deviceSyncDao().record(SyncKind.PROGRESS.name, item(new, "guid-1"))!!
        assertEquals(5_000L, record.changedAt)
        assertEquals(40_000L, ProgressPayload.serializer().decodeOrNull(record.payload)!!.positionMs)
    }

    @Test
    fun `previous addresses of another device's record are carried only until the move is old`() = runTest {
        val old = "https://example.org/old.xml"
        val url = "https://example.org/feed.xml"
        ledger.refreshLocked(now = 100)
        applier.adopt(listOf(feedRecord(url, 2_000, FeedPayload(url, previousUrls = listOf(old), movedAt = 1_000))), applyDeletions = true)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        suspend fun recorded() = FeedPayload.serializer().decodeOrNull(db.deviceSyncDao().record(SyncKind.FEED.name, SyncKeys.feedKey(url))!!.payload)!!

        db.podcastDao().upsertFeed(db.podcastDao().feed(feedId)!!.copy(speed = 1.2f))
        ledger.refreshLocked(now = 10_000)
        assertEquals(listOf(old), recorded().previousUrls)
        assertEquals(1_000L, recorded().movedAt)

        db.podcastDao().upsertFeed(db.podcastDao().feed(feedId)!!.copy(speed = 1.4f))
        ledger.refreshLocked(now = 1_000 + FeedMoves.TTL_MS)
        assertTrue(recorded().previousUrls.isEmpty())
    }

    @Test
    fun `a subscription that differs only in the scheme or in a field of another version is no change`() = runTest {
        ledger.refreshLocked(now = 100)
        actions.subscribe("http://example.org/feed.xml")
        val key = SyncKeys.feedKey("http://example.org/feed.xml")
        // The other device holds the https variant and a field of a newer version that this one doesn't know.
        val payload = FeedPayload.serializer().encode(FeedPayload("https://example.org/feed.xml")).dropLast(1) + ",\"future\":1}"
        applier.adopt(listOf(SyncRecord(SyncKind.FEED, key, 500, false, "other", payload)), applyDeletions = true)

        assertEquals(0, ledger.refreshLocked(now = 1_000))
        assertEquals(500L, db.deviceSyncDao().record(SyncKind.FEED.name, key)!!.changedAt)
    }

    @Test
    fun `a waiting state doesn't overwrite what was listened to here in the meantime`() = runTest {
        val url = "https://example.org/feed.xml"
        ledger.refreshLocked(now = 100)
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        ledger.refreshLocked(now = 200)
        // The other device's state waits for its episode.
        assertEquals(1, applier.adopt(listOf(progressRecord(url, "guid-1", 1_000, positionMs = 20_000)), applyDeletions = true).pending)

        // The feed brings the episode, and it is listened to until minute 40 (a time of its own, after the waiting state).
        val episode = book(feedId, "guid-1")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 40_000, durationMs = 60_000, updatedAt = 5_000))
        ledger.refreshLocked(now = 6_000)

        assertEquals(0, applier.retryPending())
        assertEquals(40_000L, db.bookDao().progress(episode)!!.positionMs)
        val record = db.deviceSyncDao().record(SyncKind.PROGRESS.name, item(url, "guid-1"))!!
        assertFalse(record.pending)
        assertEquals(5_000L, record.changedAt)
        assertEquals(40_000L, ProgressPayload.serializer().decodeOrNull(record.payload)!!.positionMs)
    }

    @Test
    fun `a waiting state is applied when it is newer than what was listened to here`() = runTest {
        val url = "https://example.org/feed.xml"
        ledger.refreshLocked(now = 100)
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        ledger.refreshLocked(now = 200)
        applier.adopt(listOf(progressRecord(url, "guid-1", 9_000, positionMs = 50_000)), applyDeletions = true)
        val episode = book(feedId, "guid-1")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 40_000, durationMs = 60_000, updatedAt = 5_000))
        ledger.refreshLocked(now = 10_000)

        assertEquals(1, applier.retryPending())
        assertEquals(50_000L, db.bookDao().progress(episode)!!.positionMs)
    }

    @Test
    fun `progress of a WebDAV share's book arrives at the share with the same address, whatever its local id`() = runTest {
        db.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:here", "NAS", "https://nas.example.org/books/", "me"))
        val book = book("dav:here", "Anna/Book/", BookKind.BOOK)
        val key = SyncKeys.item(SyncKeys.davScope("https://nas.example.org/books/"), "Anna/Book/")

        applier.adopt(
            listOf(
                SyncRecord(SyncKind.PROGRESS, key, 5_000, false, "other", ProgressPayload.serializer().encode(ProgressPayload(positionMs = 42_000, durationMs = 60_000))),
            ),
            applyDeletions = true,
        )

        assertEquals(42_000L, db.bookDao().progress(book)!!.positionMs)
    }

    @Test
    fun `bookmarks of a scope taken over by another share at the same address move to it instead of being removed everywhere`() = runTest {
        val url = "https://nas.example.org/books/"
        db.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:otto", "NAS Otto", url, "otto"))
        val ottos = book("dav:otto", "Anna/Book/", BookKind.BOOK)
        db.bookDao().insertBookmark(BookmarkEntity(bookId = ottos, positionMs = 1_000, title = "Here", createdAt = 60, updatedAt = 60))
        ledger.refreshLocked(now = 1_000)
        val key = SyncKeys.bookmark(SyncKeys.davScope(url), "Anna/Book/", 1_000)

        // A second account on the same folder, with an ID that sorts first: it takes the scope over.
        db.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:anna", "NAS Anna", url, "anna"))
        val annas = book("dav:anna", "Anna/Book/", BookKind.BOOK)
        ledger.refreshLocked(now = 2_000)

        assertFalse("no removal for the other devices", db.deviceSyncDao().record(SyncKind.BOOKMARK.name, key)!!.deleted)
        assertEquals(1, applier.retryPending())
        assertEquals(listOf("Here"), db.bookDao().bookmarksOf(listOf(annas)).map { it.title })

        // Removed again: the scope goes back, and the bookmark is still there.
        db.bookDao().deleteWebDavServer("dav:anna")
        ledger.refreshLocked(now = 3_000)
        applier.retryPending()
        val record = db.deviceSyncDao().record(SyncKind.BOOKMARK.name, key)!!
        assertFalse(record.deleted)
        assertFalse(record.pending)

        // A bookmark deleted by hand afterwards still goes out as a removal.
        db.bookDao().bookmarksOf(listOf(ottos)).forEach { db.bookDao().deleteBookmark(it.bookmarkId) }
        ledger.refreshLocked(now = 4_000)
        assertTrue(db.deviceSyncDao().record(SyncKind.BOOKMARK.name, key)!!.deleted)
    }

    @Test
    fun `the effects of a book from another device don't reset its position`() = runTest {
        db.bookDao().upsertServer(SpokenServerEntity(serverId = "abs-random", name = "ABS", baseUrl = "https://abs.example.org/"))
        val book = book("abs-random", "li_1", BookKind.BOOK)
        db.bookDao().upsertProgress(BookProgressEntity(bookId = book, positionMs = 30_000, durationMs = 60_000, updatedAt = 4_000))
        val key = SyncKeys.item(SyncKeys.absScope("https://abs.example.org"), "li_1")

        applier.adopt(
            listOf(SyncRecord(SyncKind.BOOK_EFFECTS, key, 5_000, false, "other", EffectsPayload.serializer().encode(EffectsPayload(speed = 1.4f, skipSilence = true)))),
            applyDeletions = true,
        )

        val progress = db.bookDao().progress(book)!!
        assertEquals(1.4f, progress.speed)
        assertEquals(true, progress.skipSilence)
        assertEquals(30_000L, progress.positionMs)
        assertEquals(4_000L, progress.updatedAt)
    }

    @Test
    fun `the effects of another device don't undo a position saved while they are applied`() = runTest {
        db.bookDao().upsertServer(SpokenServerEntity(serverId = "abs-random", name = "ABS", baseUrl = "https://abs.example.org/"))
        val book = book("abs-random", "li_1", BookKind.BOOK)
        db.bookDao().upsertProgress(BookProgressEntity(bookId = book, positionMs = 30_000, durationMs = 60_000, updatedAt = 4_000))
        val key = SyncKeys.item(SyncKeys.absScope("https://abs.example.org"), "li_1")
        // The 15-s save of the player lands after the applier has read the state of the book and before it writes (review6 X26).
        seam.arm(after = "SELECT * FROM book_progress WHERE bookId", before = "BEGIN") {
            execSQL("UPDATE book_progress SET positionMs = 45000, updatedAt = 6000 WHERE bookId = $book")
        }

        applier.adopt(
            listOf(SyncRecord(SyncKind.BOOK_EFFECTS, key, 5_000, false, "other", EffectsPayload.serializer().encode(EffectsPayload(speed = 1.4f)))),
            applyDeletions = true,
        )

        assertTrue("no save in between", seam.raced)
        val progress = db.bookDao().progress(book)!!
        assertEquals(1.4f, progress.speed)
        assertEquals(45_000L, progress.positionMs)
        assertEquals(6_000L, progress.updatedAt)
    }

    @Test
    fun `a subscription that can't be fetched stays pending and comes later`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.reachable = false
        assertEquals(1, applier.adopt(listOf(feedRecord(url, 10)), applyDeletions = true).pending)
        // Pending states are not answered with this device's old state.
        assertEquals(1, ledger.refreshLocked(now = 1_000))
        assertFalse(db.deviceSyncDao().record(SyncKind.FEED.name, SyncKeys.feedKey(url))!!.deleted)

        actions.reachable = true
        assertEquals(1, applier.retryPending(now = later(SyncApplier.UNREACHABLE_RETRY_MS)))
        assertNotNull(db.podcastDao().feedByUrl(url))
    }

    @Test
    fun `a subscription that can't be fetched is not asked for again with every run`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.reachable = false
        applier.adopt(listOf(feedRecord(url, 10)), applyDeletions = true)
        val asked = actions.subscribeCalls

        assertEquals(0, applier.retryPending())
        assertEquals(0, applier.retryPending(now = later(SyncApplier.UNREACHABLE_RETRY_MS / 2)))
        assertEquals(asked, actions.subscribeCalls)

        assertEquals(0, applier.retryPending(now = later(SyncApplier.UNREACHABLE_RETRY_MS + 1)))
        assertEquals(asked + 1, actions.subscribeCalls)
    }

    @Test
    fun `a protected feed of another device is reported, waits a day and is let go of once it is subscribed by hand`() = runTest {
        val url = "https://example.org/members.xml"
        actions.loginNeeded = true
        assertEquals(1, applier.adopt(listOf(feedRecord(url, 10)), applyDeletions = true).pending)
        assertEquals(setOf(SyncKeys.feedKey(url)), applier.feedsNeedingLogin.first())
        val asked = actions.subscribeCalls

        applier.retryPending(now = later(SyncApplier.UNREACHABLE_RETRY_MS + 1))
        assertEquals(asked, actions.subscribeCalls)
        applier.retryPending(now = later(SyncApplier.LOGIN_RETRY_MS + 1))
        assertEquals(asked + 1, actions.subscribeCalls)
        assertEquals(1, applier.feedsNeedingLogin.first().size)

        // The user signs in and subscribes: the waiting state applies to that subscription.
        actions.loginNeeded = false
        actions.subscribe(url)
        assertEquals(1, applier.retryPending(now = later(SyncApplier.LOGIN_RETRY_MS + 2)))
        assertTrue(applier.feedsNeedingLogin.first().isEmpty())
    }

    @Test
    fun `the login hint ends when the protected feed of another device is given up on`() = runTest {
        val url = "https://example.org/members.xml"
        actions.loginNeeded = true
        val now = System.currentTimeMillis()
        applier.adopt(listOf(feedRecord(url, 10)), applyDeletions = true, now = now)
        assertEquals(setOf(SyncKeys.feedKey(url)), applier.feedsNeedingLogin.first())

        // No longer tried after 60 days: the hint stood for good, also after subscribing by hand (review6 9.13).
        ledger.prune(now = now + SyncMerge.PENDING_TTL_MS + 1)

        assertTrue(applier.feedsNeedingLogin.first().isEmpty())
    }

    @Test
    fun `the wait and the login hint outlast the process`() = runTest {
        // review6 9.3 (X22): in memory only, a new process asked again at once and the hint was gone until then.
        val waits = MemoryFeedWaits()
        fun newApplier() = SyncApplier(
            db.deviceSyncDao(), SyncStateReader(db.podcastDao(), db.bookDao(), queue, db.statsDao(), DeviceIdentity(context)), db.podcastDao(),
            db.bookDao(), queue, actions, clock, db.statsDao(), DeviceIdentity(context), playing, waits,
        )
        val url = "https://example.org/members.xml"
        actions.loginNeeded = true
        newApplier().adopt(listOf(feedRecord(url, 10)), applyDeletions = true)
        val asked = actions.subscribeCalls

        val restarted = newApplier()
        assertEquals(setOf(SyncKeys.feedKey(url)), restarted.feedsNeedingLogin.first())
        restarted.retryPending()
        assertEquals(asked, actions.subscribeCalls)
    }

    @Test
    fun `http and https of the same feed are one subscription`() = runTest {
        actions.subscribe("https://example.org/feed.xml")
        ledger.refreshLocked(now = 1_000)

        val result = applier.adopt(listOf(feedRecord("http://example.org/feed.xml", 5_000, FeedPayload("http://example.org/feed.xml", speed = 1.2f))), applyDeletions = true)

        assertEquals(1, result.applied)
        assertEquals(1, db.podcastDao().keptFeeds().size)
        assertEquals(1.2f, db.podcastDao().keptFeeds().single().speed)
    }

    @Test
    fun `a removed star and bookmark go, the queue keeps the entries of this device`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        val a = book(feedId, "a")
        book(feedId, "b")
        db.podcastDao().setStarredAt(a, 100)
        db.bookDao().insertBookmark(BookmarkEntity(bookId = a, positionMs = 7_000, title = "x", createdAt = 1, updatedAt = 1))
        val localFeed = LOCAL_PODCAST_PREFIX + "folder"
        db.podcastDao().upsertFeed(PodcastFeedEntity(feedId = localFeed, url = "file:///folder", title = "Folder"))
        queue.replaceStoredLists(QueueLists(order = listOf(BookKeys.encode(feedId, "a"), BookKeys.encode(localFeed, "file.mp3"))))
        ledger.refreshLocked(now = 1_000)

        val scope = SyncKeys.feedScope(SyncKeys.feedKey(url))
        applier.adopt(
            listOf(
                SyncRecord(SyncKind.STAR, item(url, "a"), 5_000, true, "other", null),
                SyncRecord(SyncKind.BOOKMARK, SyncKeys.bookmark(scope, "a", 7_000), 5_000, true, "other", null),
                SyncRecord(
                    SyncKind.QUEUE, SyncKeys.QUEUE, 5_000, false, "other",
                    QueuePayload.serializer().encode(QueuePayload(order = listOf(item(url, "b"), item(url, "a")), hidden = listOf(item("https://elsewhere.org/x", "z")))),
                ),
            ),
            applyDeletions = true,
        )

        assertNull(db.bookDao().book(a)!!.starredAt)
        assertTrue(db.bookDao().bookmarksOf(listOf(a)).isEmpty())
        val lists = queue.storedLists()
        assertEquals(listOf(BookKeys.encode(feedId, "b"), BookKeys.encode(feedId, "a"), BookKeys.encode(localFeed, "file.mp3")), lists.order)
        assertEquals(emptyList<String>(), lists.hidden)
        assertEquals(0, ledger.refreshLocked(now = 6_000))
    }

    @Test
    fun `episodes that arrived here on their own keep their place behind the queue of another device`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        val a = book(feedId, "a")
        val b = book(feedId, "b")
        val c = book(feedId, "c")
        queue.append(a)
        queue.appendArrivals(listOf(b, c), emptyList())
        // Arranged on the other device after it was here.
        val later = queue.storedLists().arrangedAt + 60_000
        ledger.refreshLocked(now = 1_000)
        fun queueRecord(at: Long, payload: QueuePayload) =
            SyncRecord(SyncKind.QUEUE, SyncKeys.QUEUE, at, false, "other", QueuePayload.serializer().encode(payload))

        // A version that left new episodes out of the list (review7 O7), and the user removed "c" there by hand.
        applier.adopt(listOf(queueRecord(later, QueuePayload(order = listOf(item(url, "a")), hidden = listOf(item(url, "c"))))), applyDeletions = true)

        assertEquals(listOf(BookKeys.encode(feedId, "a"), BookKeys.encode(feedId, "b")), queue.storedLists().order)
        assertEquals(setOf(b), queue.arrived())

        // A current version names its arrivals; what it arranged by hand isn't one any more.
        applier.adopt(
            listOf(queueRecord(later + 1_000, QueuePayload(order = listOf(item(url, "b"), item(url, "a")), arrived = emptyList()))),
            applyDeletions = true,
        )

        assertEquals(listOf(BookKeys.encode(feedId, "b"), BookKeys.encode(feedId, "a")), queue.storedLists().order)
        assertEquals(emptySet<Long>(), queue.arrived())
    }

    @Test
    fun `the queue gets the episodes of a subscription that arrives later`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.reachable = false
        applier.adopt(
            listOf(
                feedRecord(url, 10),
                SyncRecord(SyncKind.QUEUE, SyncKeys.QUEUE, 10, false, "other", QueuePayload.serializer().encode(QueuePayload(order = listOf(item(url, "a"))))),
            ),
            applyDeletions = true,
        )
        assertEquals(emptyList<String>(), queue.storedLists().order)

        actions.reachable = true
        applier.retryPending(now = later(SyncApplier.UNREACHABLE_RETRY_MS))

        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        assertEquals(listOf(BookKeys.encode(feedId, "a")), queue.storedLists().order)
    }

    @Test
    fun `books from ARD Sounds wait for a connection`() = runTest {
        actions.reachable = false
        val record = SyncRecord(SyncKind.ARD_BOOK, "group:1", 10, false, "other", ArdBookPayload.serializer().encode(ArdBookPayload(77)))
        assertEquals(1, applier.adopt(listOf(record), applyDeletions = true).pending)

        actions.reachable = true
        assertEquals(1, applier.retryPending())
        assertEquals(77L, db.bookDao().bookByRemote("ardsounds", "group:1")!!.addedAt)
    }

    @Test
    fun `progress keeps the time of the other device on this device's clock`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val episode = book(db.podcastDao().feedByUrl(url)!!.feedId, "guid-1")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 1, durationMs = 60_000, updatedAt = 1))
        clock.sample(serverTimeMs = 100_000, deviceTimeMs = 40_000)

        applier.adopt(listOf(progressRecord(url, "guid-1", 200_000, positionMs = 5_000)), applyDeletions = true)

        assertEquals(200_000 - clock.offsetMs, db.bookDao().progress(episode)!!.updatedAt)
    }

    @Test
    fun `an episode heard on another device moves to the front of the queue, an unchanged position doesn't`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        val (first, second) = listOf("guid-1", "guid-2").map { book(feedId, it) }
        db.bookDao().upsertProgress(BookProgressEntity(bookId = first, positionMs = 1_000, durationMs = 60_000, updatedAt = 1))
        db.bookDao().upsertProgress(BookProgressEntity(bookId = second, positionMs = 2_000, durationMs = 60_000, updatedAt = 1))
        queue.append(first)

        applier.adopt(listOf(progressRecord(url, "guid-2", 200_000, positionMs = 2_000)), applyDeletions = true)
        assertEquals(listOf(first), queue.order.first().filter { it == first || it == second })

        applier.adopt(listOf(progressRecord(url, "guid-2", 300_000, positionMs = 9_000)), applyDeletions = true)
        assertEquals(listOf(second, first), queue.order.first().filter { it == first || it == second })
    }

    @Test
    fun `a state that waited is offered to the channels again when it is applied`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId

        // Another channel's exchange passes it by: the episode isn't known yet.
        assertEquals(1, applier.adopt(listOf(progressRecord(url, "guid-1", 200_000, positionMs = 9_000)), applyDeletions = true).pending)
        val waiting = db.deviceSyncDao().record(SyncKind.PROGRESS.name, item(url, "guid-1"))!!
        assertTrue(waiting.pending)

        book(feedId, "guid-1")
        assertEquals(1, applier.retryPending())

        val applied = db.deviceSyncDao().record(SyncKind.PROGRESS.name, item(url, "guid-1"))!!
        assertFalse(applied.pending)
        assertTrue("a channel that already ran sends it now", applied.seq > waiting.seq)
    }

    @Test
    fun `a subscription that only gpodder knows keeps the defaults of a new subscription`() = runTest {
        actions.autoDownloadNew = true
        val url = "https://example.org/feed.xml"

        applier.adopt(listOf(feedRecord(url, 10, FeedPayload(url, addressOnly = true)).copy(origin = GpodderChannel.ID)), applyDeletions = false)

        assertTrue(db.podcastDao().feedByUrl(url)!!.autoDownload)
    }

    @Test
    fun `gpodder reporting a subscription whose settings from another device wait here keeps those settings`() = runTest {
        actions.autoDownloadNew = true
        val url = "https://example.org/feed.xml"
        // What GpodderChannel.pull makes of the waiting record of another device: its settings, newer, with gpodder as origin.
        val fromGpodder = feedRecord(url, 3_000, FeedPayload(url, autoDownload = false, speed = 1.5f)).copy(origin = GpodderChannel.ID)

        applier.adopt(listOf(fromGpodder), applyDeletions = true)

        val feed = db.podcastDao().feedByUrl(url)!!
        assertEquals(1.5f, feed.speed)
        assertFalse(feed.autoDownload)
    }

    @Test
    fun `a subscription from another device brings its settings, also when they switch automatic download off`() = runTest {
        actions.autoDownloadNew = true
        val url = "https://example.org/feed.xml"

        applier.adopt(listOf(feedRecord(url, 10, FeedPayload(url, autoDownload = false))), applyDeletions = false)

        assertFalse(db.podcastDao().feedByUrl(url)!!.autoDownload)
    }

    @Test
    fun `gpodder adding an archived subscription again reactivates it`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        db.podcastDao().setArchived(feedId, true)
        ledger.refreshLocked(now = 100)

        applier.adopt(listOf(feedRecord(url, 10_000, FeedPayload(url, addressOnly = true)).copy(origin = GpodderChannel.ID)), applyDeletions = true)

        assertFalse(db.podcastDao().feed(feedId)!!.archived)
    }

    @Test
    fun `the episode that is playing keeps its state, the foreign one waits until it stops`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val episode = book(db.podcastDao().feedByUrl(url)!!.feedId, "guid-1")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 1_000, durationMs = 60_000, updatedAt = 1))
        playing.set(episode)

        val result = applier.adopt(listOf(progressRecord(url, "guid-1", 200_000, positionMs = 50_000, finished = true)), applyDeletions = true)

        assertEquals(AdoptResult(adopted = 1, applied = 0, pending = 1), result)
        assertEquals(1_000L, db.bookDao().progress(episode)!!.positionMs)
        assertFalse(db.bookDao().progress(episode)!!.finished)
        assertEquals(0, applier.retryPending())

        playing.set(null)
        assertEquals(1, applier.retryPending())
        assertEquals(50_000L, db.bookDao().progress(episode)!!.positionMs)
        assertTrue(db.bookDao().progress(episode)!!.finished)
        assertTrue(db.deviceSyncDao().pendingRecords().isEmpty())
    }

    @Test
    fun `the speed of another device applies to the playing episode and survives the next save here`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val episode = book(db.podcastDao().feedByUrl(url)!!.feedId, "guid-1")
        db.bookDao().upsertProgress(BookProgressEntity(bookId = episode, positionMs = 1_000, durationMs = 60_000, updatedAt = 1))
        ledger.refreshLocked(now = 2)
        playing.set(episode)

        val result = applier.adopt(listOf(progressRecord(url, "guid-1", 200_000, positionMs = 50_000, speed = 1.5f)), applyDeletions = true)

        assertEquals(1, result.pending)
        assertEquals(1.5f, db.bookDao().progress(episode)!!.speed)
        assertEquals(1_000L, db.bookDao().progress(episode)!!.positionMs)
        // Played on, then paused: the position saved here is newer and replaces the waiting state, with the adopted speed.
        db.bookDao().updatePosition(episode, 9_000, 60_000, false, 300_000, dirty = true, hidden = false)
        playing.set(null)
        ledger.refreshLocked(now = 300_000)
        val record = db.deviceSyncDao().record(SyncKind.PROGRESS.name, item(url, "guid-1"))!!
        assertFalse(record.pending)
        assertEquals(9_000L, ProgressPayload.serializer().decodeOrNull(record.payload)!!.positionMs)
        assertEquals(1.5f, ProgressPayload.serializer().decodeOrNull(record.payload)!!.speed)
    }

    @Test
    fun `the effects of another device apply to the playing book`() = runTest {
        db.bookDao().upsertServer(SpokenServerEntity(serverId = "abs-random", name = "ABS", baseUrl = "https://abs.example.org/"))
        val book = book("abs-random", "li_1", BookKind.BOOK)
        db.bookDao().upsertProgress(BookProgressEntity(bookId = book, positionMs = 30_000, durationMs = 60_000, updatedAt = 4_000))
        playing.set(book)
        val key = SyncKeys.item(SyncKeys.absScope("https://abs.example.org"), "li_1")

        val result = applier.adopt(
            listOf(SyncRecord(SyncKind.BOOK_EFFECTS, key, 5_000, false, "other", EffectsPayload.serializer().encode(EffectsPayload(speed = 1.4f)))),
            applyDeletions = true,
        )

        assertEquals(1, result.applied)
        assertEquals(1.4f, db.bookDao().progress(book)!!.speed)
    }

    @Test
    fun `waiting effects are not replaced by a newer position here`() = runTest {
        db.bookDao().upsertServer(SpokenServerEntity(serverId = "abs-random", name = "ABS", baseUrl = "https://abs.example.org/"))
        val key = SyncKeys.item(SyncKeys.absScope("https://abs.example.org"), "li_1")
        // The book isn't here yet: the speed of the other device waits.
        val effects = SyncRecord(SyncKind.BOOK_EFFECTS, key, 5_000, false, "other", EffectsPayload.serializer().encode(EffectsPayload(speed = 1.4f)))
        assertEquals(1, applier.adopt(listOf(effects), applyDeletions = true).pending)
        // The library sync brings the book with the server's newer position and no effects of its own.
        val book = book("abs-random", "li_1", BookKind.BOOK)
        db.bookDao().upsertProgress(BookProgressEntity(bookId = book, positionMs = 40_000, durationMs = 60_000, updatedAt = 9_000))

        ledger.refreshLocked(now = 10_000)
        assertEquals("other", db.deviceSyncDao().record(SyncKind.BOOK_EFFECTS.name, key)!!.origin)

        assertEquals(1, applier.retryPending())
        assertEquals(1.4f, db.bookDao().progress(book)!!.speed)
        assertEquals(40_000L, db.bookDao().progress(book)!!.positionMs)
    }

    @Test
    fun `effects given up on while their book was missing apply once it is here, instead of the defaults going out`() = runTest {
        db.bookDao().upsertServer(SpokenServerEntity(serverId = "abs-random", name = "ABS", baseUrl = "https://abs.example.org/"))
        val key = SyncKeys.item(SyncKeys.absScope("https://abs.example.org"), "li_1")
        val effects = SyncRecord(SyncKind.BOOK_EFFECTS, key, 5_000, false, "other", EffectsPayload.serializer().encode(EffectsPayload(speed = 1.4f)))
        assertEquals(1, applier.adopt(listOf(effects), applyDeletions = true, now = 5_000).pending)
        ledger.prune(now = SyncMerge.PENDING_TTL_MS * 2)
        assertTrue(db.deviceSyncDao().record(SyncKind.BOOK_EFFECTS.name, key)!!.givenUp)
        // Months later the book comes, played here with the defaults.
        val book = book("abs-random", "li_1", BookKind.BOOK)
        db.bookDao().upsertProgress(BookProgressEntity(bookId = book, positionMs = 40_000, durationMs = 60_000, updatedAt = SyncMerge.PENDING_TTL_MS * 3))

        ledger.refreshLocked(now = SyncMerge.PENDING_TTL_MS * 3)

        val record = db.deviceSyncDao().record(SyncKind.BOOK_EFFECTS.name, key)!!
        assertEquals("other", record.origin)
        assertFalse(record.givenUp)
        assertEquals(1, applier.retryPending())
        assertEquals(1.4f, db.bookDao().progress(book)!!.speed)
    }

    @Test
    fun `effects set here by hand replace effects given up on`() = runTest {
        db.bookDao().upsertServer(SpokenServerEntity(serverId = "abs-random", name = "ABS", baseUrl = "https://abs.example.org/"))
        val key = SyncKeys.item(SyncKeys.absScope("https://abs.example.org"), "li_1")
        val effects = SyncRecord(SyncKind.BOOK_EFFECTS, key, 5_000, false, "other", EffectsPayload.serializer().encode(EffectsPayload(speed = 1.4f)))
        assertEquals(1, applier.adopt(listOf(effects), applyDeletions = true, now = 5_000).pending)
        ledger.prune(now = SyncMerge.PENDING_TTL_MS * 2)
        val book = book("abs-random", "li_1", BookKind.BOOK)
        db.bookDao().upsertProgress(
            BookProgressEntity(bookId = book, positionMs = 40_000, durationMs = 60_000, speed = 0.9f, updatedAt = SyncMerge.PENDING_TTL_MS * 3),
        )

        ledger.refreshLocked(now = SyncMerge.PENDING_TTL_MS * 3)

        val record = db.deviceSyncDao().record(SyncKind.BOOK_EFFECTS.name, key)!!
        assertFalse("the state of this device", record.origin == "other")
        assertFalse(record.pending)
        assertEquals(EffectsPayload(speed = 0.9f), EffectsPayload.serializer().decodeOrNull(record.payload))
    }

    @Test
    fun `another episode is applied while one is playing`() = runTest {
        val url = "https://example.org/feed.xml"
        actions.subscribe(url)
        val feedId = db.podcastDao().feedByUrl(url)!!.feedId
        val playingEpisode = book(feedId, "guid-1")
        val other = book(feedId, "guid-2")
        playing.set(playingEpisode)

        assertEquals(1, applier.adopt(listOf(progressRecord(url, "guid-2", 200_000, positionMs = 7_000)), applyDeletions = true).applied)
        assertEquals(7_000L, db.bookDao().progress(other)!!.positionMs)
    }
}
