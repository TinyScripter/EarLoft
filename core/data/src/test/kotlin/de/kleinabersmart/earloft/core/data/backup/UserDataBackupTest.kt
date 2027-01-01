package de.kleinabersmart.earloft.core.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dagger.Lazy
import de.kleinabersmart.earloft.core.data.devicesync.DeviceIdentity
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.spoken.ArdBooks
import de.kleinabersmart.earloft.core.data.spoken.DeviceScans
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.data.spoken.WebDavBookServers
import de.kleinabersmart.earloft.core.data.spoken.testArdBooks
import de.kleinabersmart.earloft.core.data.spoken.testWebDavBookServers
import de.kleinabersmart.earloft.core.data.sync.SweepGuard
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.UserDatabase
import de.kleinabersmart.earloft.core.database.dao.RowChanges
import de.kleinabersmart.earloft.core.database.dao.UserDataChanges
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.database.entity.BookmarkEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadExclusionEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningDayEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningStatEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.database.entity.SmartPlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.database.entity.SpokenLibraryEntity
import de.kleinabersmart.earloft.core.database.entity.SpokenServerEntity
import de.kleinabersmart.earloft.core.database.entity.UserArdBookEntity
import de.kleinabersmart.earloft.core.database.entity.UserSmartPlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.UserWearBookEntity
import de.kleinabersmart.earloft.core.database.entity.UserWearSelectionEntity
import de.kleinabersmart.earloft.core.database.entity.UserWebDavBookServerEntity
import de.kleinabersmart.earloft.core.database.entity.WearBookEntity
import de.kleinabersmart.earloft.core.database.entity.WebDavBookServerEntity
import de.kleinabersmart.earloft.core.model.ARD_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.LOCAL_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.LOCAL_PODCAST_PREFIX
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class UserDataBackupTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var main: EarLoftDatabase
    private lateinit var user: UserDatabase

    @Before
    fun setUp() {
        main = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        user = Room.inMemoryDatabaseBuilder(context, UserDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        main.close()
        user.close()
    }

    /** A device: main database [db] and the same [user] database (which comes along when switching devices). */
    private fun backupFor(
        db: EarLoftDatabase,
        ard: ArdBooks? = null,
        scope: CoroutineScope = TestScope(),
        identity: DeviceIdentity = DeviceIdentity(context),
        webDav: WebDavBookServers? = null,
    ) = UserDataBackup(
        context = context,
        database = db,
        userDao = user.userDataDao(),
        sourceDao = db.sourceDao(),
        bookDao = db.bookDao(),
        podcastDao = db.podcastDao(),
        statsDao = db.statsDao(),
        music = MusicBackup(db.backupDao(), db.playlistDao(), db.syncDao(), db.smartPlaylistDao()),
        restoreNotice = RestoreNotice(context, { error("not needed") }, { error("not needed") }, { error("not needed") }),
        registry = Lazy<DataSourceRegistry> { error("not needed") },
        ardBooks = { ard ?: error("not needed") },
        webDavBooks = { webDav ?: error("not needed") },
        scope = scope,
        identity = identity,
    )

    private fun ardAnswer(group: String = "urn:ard:show:gs") = MockResponse.Builder().body(
        """{"data":{"items":{"nodes":[{"id":"1","coreId":"urn:ard:publication:1","title":"Goldstrand (1/1)","groupId":"$group",
         "episodeNumber":1,"maxGroupNumber":1,"duration":1000,"publishDate":"2026-11-01T10:00:00+01:00",
         "group":{"type":"MULTIPART","title":"Katerina Poladjan: Goldstrand","count":1},
         "audios":[{"url":"https://a.example/1.mp3","downloadUrl":null,"allowDownload":false,"mimeType":"audio/mp3"}],
         "programSet":{"id":"1","coreId":"urn:ard:show:gs","title":"Katerina Poladjan: Goldstrand","publicationService":{"title":"MDR KULTUR"},
                       "editorialCategoryId":"42914713","editorialCategoriesList":[{"id":"42914713"}]}}]}}}""",
    ).build()

    private suspend fun fillMain() {
        main.sourceDao().upsert(
            SourceEntity(
                sourceId = "nav", type = SourceType.SUBSONIC, name = "Navidrome", baseUrl = "https://nav.example",
                username = "sebi", priority = 2, syncGeneration = 7, lastFullSyncAt = 123,
            ),
        )
        main.sourceDao().upsert(SourceEntity(sourceId = "local", type = SourceType.LOCAL, name = "Device"))
        main.bookDao().upsertServer(SpokenServerEntity("abs", "ABS", "https://abs.example", libraryId = "lib", syncGeneration = 3))
        main.podcastDao().upsertFeed(
            PodcastFeedEntity("feed-1", "https://example.org/feed", "Logbook", etag = "\"x\"", lastRefreshAt = 999, autoDownload = true),
        )
        main.podcastDao().upsertFeed(PodcastFeedEntity("${LOCAL_PODCAST_PREFIX}own", "${LOCAL_PODCAST_PREFIX}own", "Own folder"))
        main.statsDao().addListening(
            ListeningStatEntity(
                source = ListeningStatEntity.SOURCE_APP, kind = BookKind.EPISODE, groupKey = "https://example.org/feed",
                groupTitle = "Logbook", itemKey = "guid-1", itemTitle = "Episode 1", listenedMs = 60_000, lastListenedAt = 1_000,
            ),
            day = 20_000,
        )
    }

    @Test
    fun `mirror copies servers, feeds and statistics without sync state, local entries left out`() = runTest {
        fillMain()
        backupFor(main).mirror()

        val dao = user.userDataDao()
        assertEquals(listOf("nav"), dao.servers().map { it.sourceId })
        assertEquals("sebi", dao.servers().single().username)
        assertEquals(listOf("abs"), dao.spokenServers().map { it.serverId })
        assertEquals(listOf("feed-1"), dao.podcasts().map { it.feedId })
        assertTrue(dao.podcasts().single().autoDownload)
        assertEquals(60_000L, dao.listeningStats().single().listenedMs)
        assertEquals(60_000L, dao.listeningDays().single().listenedMs)
    }

    @Test
    fun `later mirrors write changes and deletions`() = runTest {
        fillMain()
        val backup = backupFor(main)
        backup.mirror()

        main.statsDao().addListening(
            ListeningStatEntity(
                source = ListeningStatEntity.SOURCE_APP, kind = BookKind.EPISODE, groupKey = "https://example.org/feed",
                groupTitle = "Logbook", itemKey = "guid-1", itemTitle = "Episode 1", listenedMs = 30_000, lastListenedAt = 2_000,
            ),
            day = 20_000,
        )
        main.podcastDao().deleteFeed("feed-1")
        main.sourceDao().setSyncGeneration("nav", 8, 456)
        backup.mirror()

        val dao = user.userDataDao()
        assertEquals(90_000L, dao.listeningStats().single().listenedMs)
        assertEquals(90_000L, dao.listeningDays().single().listenedMs)
        assertTrue(dao.podcasts().isEmpty())
        assertEquals(1, dao.servers().size)
    }

    @Test
    fun `a removal is mirrored right away, an addition waits for the interval`() = runBlocking {
        fillMain()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            backupFor(main, scope = scope).start()
            val dao = user.userDataDao()
            withTimeout(10_000) { while (dao.podcasts().isEmpty()) delay(50) }

            main.statsDao().addListening(
                ListeningStatEntity(
                    source = ListeningStatEntity.SOURCE_APP, kind = BookKind.EPISODE, groupKey = "https://example.org/feed",
                    groupTitle = "Logbook", itemKey = "guid-1", itemTitle = "Episode 1", listenedMs = 30_000, lastListenedAt = 2_000,
                ),
                day = 20_000,
            )
            // Longer than the delay after a removal (2 s), far shorter than the interval (60 s).
            delay(3_000)
            assertEquals(60_000L, dao.listeningStats().single().listenedMs)

            main.podcastDao().deleteFeed("feed-1")
            withTimeout(7_000) { while (dao.podcasts().isNotEmpty()) delay(50) }
            // The waiting addition goes along.
            assertEquals(90_000L, dao.listeningStats().single().listenedMs)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `waiting for a removal does not count the rows on every change`() = runBlocking {
        fillMain()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val backup = backupFor(main, scope = scope)
            backup.start()
            val dao = user.userDataDao()
            withTimeout(10_000) { while (dao.podcasts().isEmpty()) delay(50) }
            // Past the delay after mirroring: from now on it waits for a removal.
            delay(2_500)
            val before = backup.rowCountsRead.get()

            // Like a large sync: a change every 20 ms for a second and a half.
            repeat(75) { day ->
                main.statsDao().addListening(
                    ListeningStatEntity(
                        source = ListeningStatEntity.SOURCE_APP, kind = BookKind.EPISODE, groupKey = "https://example.org/feed",
                        groupTitle = "Logbook", itemKey = "guid-1", itemTitle = "Episode 1", listenedMs = 1_000, lastListenedAt = 2_000,
                    ),
                    day = 20_000L + day,
                )
                delay(20)
            }

            assertTrue("Counted ${backup.rowCountsRead.get() - before} times", backup.rowCountsRead.get() - before <= 4)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a mirror after a change reads only the changed parts`() = runTest {
        fillMain()
        val backup = backupFor(main)
        backup.mirror()

        main.statsDao().addListening(
            ListeningStatEntity(
                source = ListeningStatEntity.SOURCE_APP, kind = BookKind.EPISODE, groupKey = "https://example.org/feed",
                groupTitle = "Logbook", itemKey = "guid-1", itemTitle = "Episode 1", listenedMs = 30_000, lastListenedAt = 2_000,
            ),
            day = 20_000,
        )
        main.podcastDao().deleteFeed("feed-1")
        backup.mirror(setOf("listening_stats", "listening_days"))

        val dao = user.userDataDao()
        assertEquals(90_000L, dao.listeningStats().single().listenedMs)
        // The subscriptions weren't re-read; the next change to them or the next full sync catches up.
        assertEquals(listOf("feed-1"), dao.podcasts().map { it.feedId })
        backup.mirror(setOf("podcast_feeds"))
        assertTrue(dao.podcasts().isEmpty())
    }

    @Test
    fun `restored on another installation, the listening time stays the old device's share`() = runTest {
        main.statsDao().addListening(
            ListeningStatEntity(
                source = ListeningStatEntity.SOURCE_APP, kind = BookKind.EPISODE, groupKey = "https://example.org/feed",
                groupTitle = "Logbook", itemKey = "guid-1", itemTitle = "Episode 1", listenedMs = 30_000, lastListenedAt = 2_000,
            ),
            day = 20_000,
        )
        val old = DeviceIdentity(context, "a".repeat(32))
        backupFor(main, identity = old).mirror()
        assertEquals(listOf("app@" + "a".repeat(32)), user.userDataDao().listeningStats().map { it.source })

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            backupFor(newDevice, identity = DeviceIdentity(context, "b".repeat(32))).restore(
                UserDataSnapshot.ofUser(
                    emptyList(), emptyList(), emptyList(), user.userDataDao().listeningStats(), user.userDataDao().listeningDays(),
                ),
            )

            val share = ListeningStatEntity.deviceSource("a".repeat(32))
            assertEquals(listOf(share to 30_000L), newDevice.statsDao().all().map { it.source to it.listenedMs })
            assertEquals(listOf(share), newDevice.statsDao().allDays().map { it.source })
            // Back on the old device (its main database rebuilt), it is its own again.
            val rebuilt = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
            try {
                backupFor(rebuilt, identity = old).restore(
                    UserDataSnapshot.ofUser(
                        emptyList(), emptyList(), emptyList(), user.userDataDao().listeningStats(), user.userDataDao().listeningDays(),
                    ),
                )
                assertEquals(listOf(ListeningStatEntity.SOURCE_APP), rebuilt.statsDao().all().map { it.source })
            } finally {
                rebuilt.close()
            }
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `a new device gets the saved data back with fresh sync state`() = runTest {
        fillMain()
        main.podcastDao().setCustomTitle("feed-1", "My log")
        main.podcastDao().setTags("feed-1", "Kids\nNews")
        main.podcastDao().setNewFrom("feed-1", 1_700_000_000_000)
        backupFor(main).mirror()

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val backup = backupFor(newDevice)
            backup.restore(UserDataSnapshot.ofUser(
                user.userDataDao().servers(),
                user.userDataDao().spokenServers(),
                user.userDataDao().podcasts(),
                user.userDataDao().listeningStats(),
                user.userDataDao().listeningDays(),
            ))

            val source = newDevice.sourceDao().get("nav")!!
            assertEquals("https://nav.example", source.baseUrl)
            assertEquals(2, source.priority)
            assertEquals(0L, source.syncGeneration)
            assertEquals(0L, source.lastFullSyncAt)
            assertNull(newDevice.sourceDao().get("local"))
            assertEquals(0L, newDevice.bookDao().server("abs")!!.syncGeneration)
            val feed = newDevice.podcastDao().feed("feed-1")!!
            assertTrue(feed.autoDownload)
            assertNull(feed.etag)
            assertEquals(0L, feed.lastRefreshAt)
            // The own title is shown again, the feed's stays beside it (the reset in the dialog brings that one back).
            assertEquals("My log", feed.title)
            assertEquals("My log", feed.customTitle)
            assertEquals("Logbook", feed.ownTitle)
            assertEquals("Kids\nNews", feed.tags)
            assertEquals(1_700_000_000_000L, feed.newFrom)
            assertEquals(60_000L, newDevice.statsDao().all().single().listenedMs)
            assertEquals(60_000L, newDevice.statsDao().allDays().single().listenedMs)
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `WebDAV book shares are saved without password and come back with their progress, removing one drops it`() = runTest {
        main.bookDao().upsertWebDavServer(WebDavBookServerEntity("dav:1", "NAS", "https://nas.example/books/", "u", lastFullSyncAt = 5))
        main.bookDao().upsertProgress(progress(book(main, "dav:1", "Anna/Erstes/", BookKind.BOOK), 300, updatedAt = 30))
        val mainBackup = backupFor(main)
        mainBackup.mirror()
        assertEquals(listOf("NAS"), user.userDataDao().webDavBookServers().map { it.name })
        assertEquals(listOf("Anna/Erstes/"), user.userDataDao().progress().map { it.remoteId })

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val backup = backupFor(newDevice, webDav = testWebDavBookServers(context, newDevice.bookDao()))
            backup.restore(user.userDataDao().snapshot())
            val share = newDevice.bookDao().webDavServer("dav:1")!!
            assertEquals("https://nas.example/books/", share.baseUrl)
            assertEquals("u", share.username)
            assertEquals(0L, share.lastFullSyncAt)
            // The share's books come with its first sync; until then the progress waits, and the mirror keeps it.
            assertEquals(1, backup.applyProgress(user.userDataDao().progress()).size)
            backup.mirror()
            assertEquals(1, user.userDataDao().progress().size)

            val bookId = book(newDevice, "dav:1", "Anna/Erstes/", BookKind.BOOK)
            assertTrue(backup.applyProgress(user.userDataDao().progress()).isEmpty())
            assertEquals(300L, newDevice.bookDao().progress(bookId)!!.positionMs)
        } finally {
            newDevice.close()
        }

        main.bookDao().deleteWebDavServer("dav:1")
        mainBackup.mirror()
        assertTrue(user.userDataDao().webDavBookServers().isEmpty())
        assertTrue(user.userDataDao().progress().isEmpty())
    }

    @Test
    fun `progress of a WebDAV share that is gone is orphaned, of one that is backed up not`() {
        val snapshot = UserDataSnapshot.ofUser(
            servers = emptyList(), spokenServers = emptyList(), podcasts = emptyList(), listeningStats = emptyList(), listeningDays = emptyList(),
            webDavBookServers = listOf(UserWebDavBookServerEntity("dav:1", "NAS", "https://nas.example/books/", "u", enabled = true)),
        )
        assertFalse(snapshot.isOrphan("dav:1"))
        assertTrue(snapshot.isOrphan("dav:2"))
        assertFalse(snapshot.isOrphan(LOCAL_BOOK_SERVER_ID))
    }

    @Test
    fun `smart playlists are mirrored and restored complete at once, a second restore adds nothing`() = runTest {
        val dao = main.smartPlaylistDao()
        val id = dao.insert(SmartPlaylistEntity(name = "Not played for a while", specJson = SPEC, updatedAt = 5, backupKey = "k1"))
        val backup = backupFor(main)
        backup.mirror()
        assertEquals(listOf(UserSmartPlaylistEntity("k1", "Not played for a while", SPEC, 5)), user.userDataDao().smartPlaylists())

        dao.update(id, "Wiederentdecken", SPEC, 6)
        dao.setKeepDownloaded(id, true)
        dao.setSelectedAt(id, 8)
        backup.mirror()
        assertEquals(listOf("Wiederentdecken" to true), user.userDataDao().smartPlaylists().map { it.name to it.keepDownloaded })

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val saved = user.userDataDao().snapshot()
            backupFor(newDevice).restore(saved)
            backupFor(newDevice).restore(saved)
            val restored = newDevice.smartPlaylistDao().getAll().single()
            assertEquals("Wiederentdecken", restored.name)
            assertEquals(SPEC, restored.specJson)
            assertEquals("k1", restored.backupKey)
            // Kept up to date here too, but the songs are chosen anew.
            assertTrue(restored.keepDownloaded)
            assertEquals(0, restored.selectedAt)
        } finally {
            newDevice.close()
        }

        dao.delete(id)
        backup.mirror()
        assertTrue(user.userDataDao().smartPlaylists().isEmpty())
    }

    @Test
    fun `only subscriptions a restore created count as restored, also after a restart`() = runTest {
        fillMain()
        // Added here (OPML import offline) and not synced yet: no restored subscription.
        main.podcastDao().upsertFeed(PodcastFeedEntity("feed-2", "https://example.org/other", "Other"))
        val backup = backupFor(main)
        backup.mirror()
        val saved = UserDataSnapshot.ofUser(
            user.userDataDao().servers(),
            user.userDataDao().spokenServers(),
            user.userDataDao().podcasts(),
            user.userDataDao().listeningStats(),
            user.userDataDao().listeningDays(),
        )
        assertEquals(emptyList<String>(), backup.pendingOf(saved).restoredFeeds)

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            backupFor(newDevice).restore(saved)
            // A new instance, as after a restart before the first sync.
            assertEquals(setOf("feed-1", "feed-2"), backupFor(newDevice).pendingOf(saved).restoredFeeds.toSet())
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `a trial subscription with the address of a backed-up one becomes a real subscription`() = runTest {
        fillMain()
        backupFor(main).mirror()
        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            newDevice.podcastDao().upsertFeed(PodcastFeedEntity("trial", "https://example.org/feed", "Logbook", subscribed = false))
            // The trial already has its episodes: the automation must not take them before the backed-up progress is applied.
            val episode = book(newDevice, "trial", "guid-x")
            newDevice.bookDao().replaceDetails(episode, listOf(BookTrackEntity(episode, 0, "https://example.org/x.mp3", 0, 1_000_000)), emptyList())

            backupFor(newDevice).restore(UserDataSnapshot.ofUser(
                user.userDataDao().servers(),
                user.userDataDao().spokenServers(),
                user.userDataDao().podcasts(),
                user.userDataDao().listeningStats(),
                user.userDataDao().listeningDays(),
            ))

            val feed = newDevice.podcastDao().feed("trial")!!
            assertTrue(feed.subscribed)
            assertTrue("Automatic download from the backup", feed.autoDownload)
            assertEquals("From when on episodes are new, from the backup", 0L, feed.newFrom)
            assertNull(newDevice.podcastDao().feed("feed-1"))
            assertEquals(TrackDownload.REMOVED, newDevice.bookDao().tracks(episode).single().downloadState)
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `a restore matches subscriptions whose address differs only in http and https`() = runTest {
        fillMain()
        backupFor(main).mirror()
        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            newDevice.podcastDao().upsertFeed(PodcastFeedEntity("trial", "http://example.org/feed", "Logbook", subscribed = false))

            backupFor(newDevice).restore(UserDataSnapshot.ofUser(
                user.userDataDao().servers(),
                user.userDataDao().spokenServers(),
                user.userDataDao().podcasts(),
                user.userDataDao().listeningStats(),
                user.userDataDao().listeningDays(),
            ))

            assertEquals(listOf("trial"), newDevice.podcastDao().allFeeds().map { it.feedId })
            assertTrue(newDevice.podcastDao().feed("trial")!!.subscribed)
            // The episode statistics are grouped by address: they follow to the subscription here, as with the sync.
            assertEquals(setOf("http://example.org/feed"), newDevice.statsDao().all().filter { it.kind == BookKind.EPISODE }.mapTo(HashSet()) { it.groupKey })
            assertEquals(setOf("http://example.org/feed"), newDevice.statsDao().allDays().filter { it.kind == BookKind.EPISODE }.mapTo(HashSet()) { it.groupKey })
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `two backed-up subscriptions with the same sync key are both restored`() = runTest {
        fillMain()
        // A device on which an earlier restore had created the other variant as a second subscription.
        main.podcastDao().upsertFeed(PodcastFeedEntity("feed-http", "http://example.org/feed", "Logbook"))
        backupFor(main).mirror()
        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            backupFor(newDevice).restore(UserDataSnapshot.ofUser(
                user.userDataDao().servers(),
                user.userDataDao().spokenServers(),
                user.userDataDao().podcasts(),
                user.userDataDao().listeningStats(),
                user.userDataDao().listeningDays(),
            ))

            // Otherwise the second would match the first and its progress would wait for good.
            assertEquals(setOf("feed-1", "feed-http"), newDevice.podcastDao().allFeeds().mapTo(HashSet()) { it.feedId })
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `restoring keeps what the main database already has`() = runTest {
        fillMain()
        backupFor(main).mirror()
        main.sourceDao().upsert(main.sourceDao().get("nav")!!.copy(name = "Renamed"))
        main.statsDao().clear(BookKind.EPISODE)
        main.statsDao().addListening(
            ListeningStatEntity(
                source = ListeningStatEntity.SOURCE_APP, kind = BookKind.EPISODE, groupKey = "https://example.org/feed",
                groupTitle = "Logbook", itemKey = "guid-1", itemTitle = "Episode 1", listenedMs = 5_000, lastListenedAt = 3_000,
            ),
            day = 20_001,
        )

        backupFor(main).restore(UserDataSnapshot.ofUser(
            user.userDataDao().servers(),
            user.userDataDao().spokenServers(),
            user.userDataDao().podcasts(),
            user.userDataDao().listeningStats(),
            user.userDataDao().listeningDays(),
        ))

        assertEquals("Renamed", main.sourceDao().get("nav")!!.name)
        assertEquals(5_000L, main.statsDao().all().single().listenedMs)
        // The day from the backup was missing and is added; the new one stays.
        assertEquals(setOf(20_000L, 20_001L), main.statsDao().allDays().map { it.day }.toSet())
    }

    @Test
    fun `books from ARD Sounds are saved with progress and come back on a new device`() = runTest {
        val ardKey = "group:urn:ard:show:gs"
        val bookId = book(main, ARD_BOOK_SERVER_ID, ardKey, BookKind.BOOK)
        main.bookDao().updateBook(main.bookDao().book(bookId)!!.copy(addedAt = 4_242))
        main.bookDao().upsertProgress(progress(bookId, 500, updatedAt = 50))
        backupFor(main).mirror()

        val dao = user.userDataDao()
        assertEquals(listOf(ardKey to 4_242L), dao.ardBooks().map { it.remoteId to it.addedAt })
        assertEquals(500L, dao.progress().single().positionMs)

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(ardAnswer())
            val backup = backupFor(newDevice, testArdBooks(context, newDevice, server.url("/graphql")))
            val saved = dao.snapshot()
            // The book is still missing: it waits along with its progress.
            assertEquals(1, backup.applyArdBooks(saved.ardBooks.values).size)
            assertEquals(1, backup.applyProgress(saved.progress.values).size)

            assertTrue(backup.fetchArdBooks(saved.ardBooks.values))

            assertTrue(backup.applyArdBooks(saved.ardBooks.values).isEmpty())
            assertTrue(backup.applyProgress(saved.progress.values).isEmpty())
            val restored = newDevice.bookDao().keyedBooksOf(ARD_BOOK_SERVER_ID).single()
            assertEquals(ardKey, restored.remoteId)
            assertEquals(4_242L, restored.addedAt)
            val restoredId = newDevice.bookDao().bookByRemote(ARD_BOOK_SERVER_ID, ardKey)!!.bookId
            assertEquals(500L, newDevice.bookDao().progressOf(listOf(restoredId)).single().positionMs)
        } finally {
            newDevice.close()
            server.close()
        }
    }

    @Test
    fun `an ARD book whose group got a new id comes back with its progress`() = runTest {
        val ardKey = "group:urn:ard:show:gs"
        val bookId = book(main, ARD_BOOK_SERVER_ID, ardKey, BookKind.BOOK)
        main.bookDao().insertTracks(
            listOf(BookTrackEntity(bookId, 0, "https://a.example/1.mp3", 0, 1_000_000, "audio/mpeg", remoteItemId = "urn:ard:publication:1")),
        )
        main.bookDao().upsertProgress(progress(bookId, 500, updatedAt = 50))
        backupFor(main).mirror()

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        val server = MockWebServer().apply { start() }
        try {
            // Nothing under the old group; the backed-up title is now in a different one.
            server.enqueue(MockResponse.Builder().body("""{"data":{"items":{"nodes":[]}}}""").build())
            server.enqueue(ardAnswer(group = "urn:ard:show:new"))
            server.enqueue(ardAnswer(group = "urn:ard:show:new"))
            val backup = backupFor(newDevice, testArdBooks(context, newDevice, server.url("/graphql")))
            val saved = user.userDataDao().snapshot()

            assertTrue(backup.fetchArdBooks(saved.ardBooks.values))

            assertEquals(3, server.requestCount)
            assertTrue(backup.applyArdBooks(saved.ardBooks.values).isEmpty())
            assertTrue(backup.applyProgress(saved.progress.values).isEmpty())
            val restored = newDevice.bookDao().bookByRemote(ARD_BOOK_SERVER_ID, ardKey)!!
            assertEquals(500L, newDevice.bookDao().progressOf(listOf(restored.bookId)).single().positionMs)
        } finally {
            newDevice.close()
            server.close()
        }
    }

    @Test
    fun `ARD books are only fetched once the source is switched on`() = runTest {
        book(main, ARD_BOOK_SERVER_ID, "group:urn:ard:show:gs", BookKind.BOOK)
        backupFor(main).mirror()

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(ardAnswer())
            val settings = SpokenSettings(context)
            settings.setArdSoundsBooks(false)
            val backup = backupFor(newDevice, testArdBooks(context, newDevice, server.url("/graphql"), settings))
            val saved = user.userDataDao().snapshot().ardBooks.values

            withContext(Dispatchers.Default) {
                val restoring = launch { backup.restoreArdBooks { saved } }
                delay(300)
                // Off: ARD Sounds isn't queried, the restore waits.
                assertEquals(0, server.requestCount)
                assertTrue(restoring.isActive)

                settings.setArdSoundsBooks(true)
                withTimeout(10_000) { restoring.join() }
            }
            assertEquals(1, server.requestCount)
            assertEquals(1, newDevice.bookDao().keyedBooksOf(ARD_BOOK_SERVER_ID).size)
        } finally {
            newDevice.close()
            server.close()
        }
    }

    @Test
    fun `without a connection the ARD book is not fetched and stays to be restored`() = runTest {
        val dao = user.userDataDao()
        book(main, ARD_BOOK_SERVER_ID, "group:urn:ard:show:gs", BookKind.BOOK)
        backupFor(main).mirror()

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        val server = MockWebServer().apply { start() }
        val url = server.url("/graphql")
        server.close()
        try {
            val backup = backupFor(newDevice, testArdBooks(context, newDevice, url))
            val saved = dao.snapshot()

            assertFalse(backup.fetchArdBooks(saved.ardBooks.values))

            assertEquals(1, backup.applyArdBooks(saved.ardBooks.values).size)
            assertTrue(newDevice.bookDao().keyedBooksOf(ARD_BOOK_SERVER_ID).isEmpty())
            // A missing connection doesn't mean "the book no longer exists": it is queried again next time.
            assertTrue(SpokenSettings(context).ardGoneChecks().isEmpty())
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `an ARD book that ARD Sounds no longer has is asked for once a week, not at every start`() = runTest {
        val ardKey = "group:urn:ard:show:gs"
        book(main, ARD_BOOK_SERVER_ID, ardKey, BookKind.BOOK)
        backupFor(main).mirror()

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        val server = MockWebServer().apply { start() }
        try {
            val settings = SpokenSettings(context)
            val backup = backupFor(newDevice, testArdBooks(context, newDevice, server.url("/graphql"), settings))
            val saved = user.userDataDao().snapshot().ardBooks.values
            val empty = MockResponse.Builder().body("""{"data":{"items":{"nodes":[]}}}""").build()
            server.enqueue(empty)

            // An empty response alone can be a hiccup: it is queried again on the next start (review F6).
            assertTrue(backup.fetchArdBooks(saved))
            assertTrue(server.requestCount > 0)
            assertTrue(settings.ardGoneChecks().isEmpty())
            assertTrue(ardKey in settings.ardMissing())
            // If a later one confirms it, the book counts as gone.
            settings.setArdMissing(ardKey, System.currentTimeMillis() - 7 * 60 * 60 * 1000L)
            server.enqueue(empty)
            assertTrue(backup.fetchArdBooks(saved))
            val asked = server.requestCount
            assertTrue(ardKey in settings.ardGoneChecks())
            assertTrue(settings.ardMissing().isEmpty())

            // Next start: no query, the book stays backed up.
            assertTrue(backup.fetchArdBooks(saved))
            assertEquals(asked, server.requestCount)
            assertEquals(1, backup.applyArdBooks(saved).size)

            // After a week it's queried again; if the book is back, it comes and the marker disappears.
            settings.setArdGoneCheck(ardKey, 0L)
            server.enqueue(ardAnswer())
            assertTrue(backup.fetchArdBooks(saved))
            assertTrue(server.requestCount > asked)
            assertTrue(backup.applyArdBooks(saved).isEmpty())
            assertTrue(settings.ardGoneChecks().isEmpty())
        } finally {
            newDevice.close()
            server.close()
        }
    }

    @Test
    fun `removing an ARD book here also removes it, its progress and bookmarks from the backup`() = runTest {
        val ardKey = "group:urn:ard:show:gs"
        val bookId = book(main, ARD_BOOK_SERVER_ID, ardKey, BookKind.BOOK)
        main.bookDao().upsertProgress(progress(bookId, 5_000, updatedAt = 10))
        main.bookDao().insertBookmark(BookmarkEntity(bookId = bookId, positionMs = 4_000, title = "Here", createdAt = 1, updatedAt = 1))
        val backup = backupFor(main)
        backup.mirror()
        assertEquals(1, user.userDataDao().progress().size)
        assertEquals(1, user.userDataDao().bookmarks().size)

        main.bookDao().deleteBook(bookId)
        backup.mirror()

        assertTrue(user.userDataDao().ardBooks().isEmpty())
        // Otherwise they would apply again if the book is added months later (review2 J24).
        assertTrue(user.userDataDao().progress().isEmpty())
        assertTrue(user.userDataDao().bookmarks().isEmpty())
    }

    @Test
    fun `a first apply that fails keeps the backup waiting, the mirror deletes nothing that isn't here yet`() = runTest {
        val ardKey = "group:urn:ard:show:gs"
        val bookId = book(main, ARD_BOOK_SERVER_ID, ardKey, BookKind.BOOK)
        main.bookDao().upsertProgress(progress(bookId, 5_000, updatedAt = 10))
        backupFor(main).mirror()

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val backup = backupFor(newDevice)
            // The ARD book isn't fetched yet, and the first apply at startup fails (e.g. full disk).
            backup.applyFirst(user.userDataDao().snapshot()) { throw android.database.sqlite.SQLiteFullException("full") }
            backup.mirror()

            // review3 Q7: without anything waiting the mirror deleted the book along with its progress.
            assertEquals(listOf(ardKey), user.userDataDao().ardBooks().map { it.remoteId })
            assertEquals(5_000L, user.userDataDao().progress().single().positionMs)
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `a removed download still waiting stays backed up when its song arrives before the next apply`() = runTest {
        fillMain()
        main.downloadDao().exclude(listOf(DownloadExclusionEntity(serverSong(main, "kaffee"), excludedAt = 42)))
        backupFor(main).mirror()
        assertEquals(1, user.userDataDao().downloadExclusions().size)

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val backup = backupFor(newDevice)
            // Before the first sync the song isn't here: the exclusion waits.
            backup.applyFirst(user.userDataDao().snapshot())
            // The sync brings the song, and the mirror runs before the next apply.
            serverSong(newDevice, "kaffee")
            backup.mirror()

            // Otherwise it was gone from user.db, and with the end of the process from the waiting list too.
            assertEquals(listOf(42L), user.userDataDao().downloadExclusions().map { it.excludedAt })
        } finally {
            newDevice.close()
        }
    }

    /** A song of the Navidrome server, as the sync creates it. */
    private suspend fun serverSong(db: EarLoftDatabase, title: String): Long {
        if (db.sourceDao().get("nav") == null) db.sourceDao().upsert(SourceEntity(sourceId = "nav", type = SourceType.SUBSONIC, name = "Navidrome"))
        val albumId = db.mergeDao().insertAlbum(
            AlbumEntity(title = "rot", sortTitle = "rot", normTitle = "rot", albumArtistDisplay = "element of crime", normAlbumArtist = "element of crime"),
        )
        val songId = db.mergeDao().insertSong(
            SongEntity(albumId = albumId, title = title, normTitle = title, artistDisplay = "", trackNumber = 1, durationMs = 1_000, dateAdded = 0),
        )
        db.mergeDao().insertSongSource(SongSourceEntity(uid = "nav:$title", songId = songId, sourceId = "nav", remoteId = title, seenInGeneration = 0))
        return songId
    }

    private suspend fun book(db: EarLoftDatabase, serverId: String, remoteId: String, kind: BookKind = BookKind.EPISODE) =
        db.bookDao().upsertBook(
            BookEntity(serverId = serverId, kind = kind, remoteId = remoteId, title = remoteId, normTitle = remoteId, author = "", durationMs = 1_000_000),
        )

    private fun progress(bookId: Long, positionMs: Long, updatedAt: Long, dirty: Boolean = false) =
        BookProgressEntity(bookId, positionMs = positionMs, durationMs = 1_000_000, updatedAt = updatedAt, dirty = dirty)

    @Test
    fun `progress is saved by book key, Audiobookshelf only while not reported`() = runTest {
        fillMain()
        val episode = book(main, "feed-1", "guid-1")
        val local = book(main, LOCAL_BOOK_SERVER_ID, "Author/Book", BookKind.BOOK)
        val reported = book(main, "abs", "item-1", BookKind.BOOK)
        val unreported = book(main, "abs", "item-2", BookKind.BOOK)
        main.bookDao().upsertProgress(progress(episode, 100, updatedAt = 10))
        main.bookDao().upsertProgress(progress(local, 200, updatedAt = 20))
        main.bookDao().upsertProgress(progress(reported, 300, updatedAt = 30))
        main.bookDao().upsertProgress(progress(unreported, 400, updatedAt = 40, dirty = true))
        val backup = backupFor(main)
        backup.mirror()

        val saved = user.userDataDao().progress().associate { (it.serverId to it.remoteId) to it.positionMs }
        assertEquals(
            mapOf(("feed-1" to "guid-1") to 100L, (LOCAL_BOOK_SERVER_ID to "Author/Book") to 200L, ("abs" to "item-2") to 400L),
            saved,
        )

        // Reported: the server has it, the backup no longer needs it.
        main.bookDao().markClean(unreported, updatedAt = 40)
        backup.mirror()
        assertFalse(user.userDataDao().progress().any { it.remoteId == "item-2" })
    }

    @Test
    fun `a reported Audiobookshelf book keeps its own speed and effects in the backup`() = runTest {
        // review5 P28: the server knows the position, but not the book's own speed, "skip silence" and volume.
        fillMain()
        val faster = book(main, "abs", "item-1", BookKind.BOOK)
        val louder = book(main, "abs", "item-2", BookKind.BOOK)
        main.bookDao().upsertProgress(progress(faster, 300, updatedAt = 30).copy(speed = 1.4f, skipSilence = true))
        main.bookDao().upsertProgress(progress(louder, 400, updatedAt = 40).copy(volumeBoostDb = 6))
        backupFor(main).mirror()

        val saved = user.userDataDao().progress().associateBy { it.remoteId }
        assertEquals(setOf("item-1", "item-2"), saved.keys)
        assertEquals(1.4f, saved.getValue("item-1").speed)
        assertEquals(true, saved.getValue("item-1").skipSilence)
        assertEquals(6, saved.getValue("item-2").volumeBoostDb)
    }

    @Test
    fun `a book deleted on a synced Audiobookshelf server takes its kept progress and bookmarks along`() = runTest {
        // review5 8.16 D5: they stayed in user.db for good, and after a restore waited forever.
        fillMain()
        val gone = book(main, "abs", "item-1", BookKind.BOOK)
        main.bookDao().upsertProgress(progress(gone, 300, updatedAt = 30).copy(speed = 1.4f))
        main.bookDao().insertBookmark(bookmark(gone, 30_000, "New", dirty = true))
        val backup = backupFor(main)
        backup.mirror()
        val saved = user.userDataDao().snapshot()
        assertEquals(1, saved.progress.size)
        assertEquals(1, saved.bookmarks.size)

        // Not synced on this device yet: the book may still come.
        main.bookDao().deleteBook(gone)
        backup.mirror()
        assertEquals(1, user.userDataDao().progress().size)
        assertEquals(1, user.userDataDao().bookmarks().size)

        // Kept rows are looked at again when user.db is read anew, at the next start. One full sync that lacks the book is no
        // proof (review6 X8): a second one, at least half an hour later, confirms it.
        main.bookDao().upsertServer(main.bookDao().server("abs")!!.copy(lastFullSyncAt = 1_000))
        backupFor(main).mirror()
        assertEquals(1, user.userDataDao().progress().size)
        assertEquals(1, user.userDataDao().bookmarks().size)
        main.bookDao().upsertServer(main.bookDao().server("abs")!!.copy(lastFullSyncAt = 1_000 + SweepGuard.CONFIRM_AFTER_MS))
        backupFor(main).mirror()
        assertTrue(user.userDataDao().progress().isEmpty())
        assertTrue(user.userDataDao().bookmarks().isEmpty())

        // After a restore: they wait until the restored server has synced here, then no longer.
        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val restoring = backupFor(newDevice)
            restoring.restore(saved)
            val pending = restoring.pendingOf(saved)
            assertEquals(1, restoring.applySaved(saved, pending).progress.size)
            // The first full sync here that lacks the book (remembered from above, 1 000) is too recent to confirm.
            newDevice.bookDao().upsertServer(newDevice.bookDao().server("abs")!!.copy(lastFullSyncAt = 2_000))
            assertEquals(1, restoring.applySaved(saved, pending).progress.size)
            newDevice.bookDao().upsertServer(newDevice.bookDao().server("abs")!!.copy(lastFullSyncAt = 2_000 + SweepGuard.CONFIRM_AFTER_MS))
            val rest = restoring.applySaved(saved, pending)
            assertTrue(rest.progress.isEmpty())
            assertTrue(rest.bookmarks.isEmpty())
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `books of a server with hidden libraries are never taken for deleted`() = runTest {
        // review6 X8: a sync never reads hidden libraries; their bookmarks with notes and their own speed must stay.
        fillMain()
        val hiddenBook = book(main, "abs", "item-1", BookKind.BOOK)
        main.bookDao().upsertProgress(progress(hiddenBook, 300, updatedAt = 30).copy(speed = 1.4f))
        main.bookDao().insertBookmark(bookmark(hiddenBook, 30_000, "Note", dirty = true))
        val backup = backupFor(main)
        backup.mirror()
        main.bookDao().deleteBook(hiddenBook)

        main.bookDao().replaceLibraries("abs", listOf(SpokenLibraryEntity("abs", "main", "Audiobooks", 0), SpokenLibraryEntity("abs", "kids", "Kids", 1)))
        main.bookDao().upsertServer(main.bookDao().server("abs")!!.copy(lastFullSyncAt = 1_000, hiddenLibraries = "kids"))
        backupFor(main).mirror()
        main.bookDao().upsertServer(main.bookDao().server("abs")!!.copy(lastFullSyncAt = 1_000 + 2 * SweepGuard.CONFIRM_AFTER_MS))
        backupFor(main).mirror()

        assertEquals(1, user.userDataDao().progress().size)
        assertEquals(1, user.userDataDao().bookmarks().size)

        // Shown again and still missing after two full syncs: now it is gone.
        main.bookDao().upsertServer(main.bookDao().server("abs")!!.copy(lastFullSyncAt = 5_000_000, hiddenLibraries = ""))
        backupFor(main).mirror()
        main.bookDao().upsertServer(main.bookDao().server("abs")!!.copy(lastFullSyncAt = 5_000_000 + SweepGuard.CONFIRM_AFTER_MS))
        backupFor(main).mirror()
        assertTrue(user.userDataDao().progress().isEmpty())
    }

    @Test
    fun `a hidden library the server no longer lists does not keep its deleted books`() = runTest {
        // review6 XN11, 9.13: the deselection stays (access may come back), but it no longer keeps D5 off for good.
        fillMain()
        val gone = book(main, "abs", "item-1", BookKind.BOOK)
        main.bookDao().upsertProgress(progress(gone, 300, updatedAt = 30).copy(speed = 1.4f))
        backupFor(main).mirror()
        main.bookDao().deleteBook(gone)
        main.bookDao().replaceLibraries("abs", listOf(SpokenLibraryEntity("abs", "main", "Audiobooks", 0)))

        main.bookDao().upsertServer(main.bookDao().server("abs")!!.copy(lastFullSyncAt = 1_000, hiddenLibraries = "kids"))
        backupFor(main).mirror()
        assertEquals(1, user.userDataDao().progress().size)
        main.bookDao().upsertServer(main.bookDao().server("abs")!!.copy(lastFullSyncAt = 1_000 + SweepGuard.CONFIRM_AFTER_MS))
        backupFor(main).mirror()

        assertTrue(user.userDataDao().progress().isEmpty())
    }

    @Test
    fun `a book deleted later on the same server waits for its own second sync`() = runTest {
        fillMain()
        val first = book(main, "abs", "item-1", BookKind.BOOK)
        val second = book(main, "abs", "item-2", BookKind.BOOK)
        // With a speed of their own: only then does user.db keep the progress of an Audiobookshelf book.
        main.bookDao().upsertProgress(progress(first, 300, updatedAt = 30).copy(speed = 1.4f))
        main.bookDao().upsertProgress(progress(second, 300, updatedAt = 30).copy(speed = 1.4f))
        backupFor(main).mirror()
        assertEquals(2, user.userDataDao().progress().size)
        suspend fun synced(at: Long) {
            main.bookDao().upsertServer(main.bookDao().server("abs")!!.copy(lastFullSyncAt = at))
            backupFor(main).mirror()
        }

        main.bookDao().deleteBook(first)
        synced(1_000)
        synced(1_000 + SweepGuard.CONFIRM_AFTER_MS)
        assertEquals(1, user.userDataDao().progress().size)

        // Months later the second one goes: the first sync that lacks it proves nothing yet (review6 XN11).
        main.bookDao().deleteBook(second)
        synced(9_000_000_000)
        assertEquals(1, user.userDataDao().progress().size)
        synced(9_000_000_000 + SweepGuard.CONFIRM_AFTER_MS)
        assertTrue(user.userDataDao().progress().isEmpty())
    }

    @Test
    fun `own speed and effects come back even when the server's position is newer`() = runTest {
        fillMain()
        main.bookDao().upsertProgress(
            progress(book(main, "abs", "item-1", BookKind.BOOK), 300, updatedAt = 30).copy(speed = 1.4f, skipSilence = true, volumeBoostDb = 6),
        )
        main.bookDao().upsertProgress(progress(book(main, "abs", "item-2", BookKind.BOOK), 300, updatedAt = 30).copy(speed = 1.4f))
        backupFor(main).mirror()

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            // The sync already brought the books with a newer position from the server; item-2 got its own speed here meanwhile.
            newDevice.bookDao().upsertServer(SpokenServerEntity("abs", "ABS", "https://abs.example", libraryId = "lib"))
            val first = book(newDevice, "abs", "item-1", BookKind.BOOK)
            val second = book(newDevice, "abs", "item-2", BookKind.BOOK)
            newDevice.bookDao().upsertProgress(progress(first, 900, updatedAt = 90))
            newDevice.bookDao().upsertProgress(progress(second, 900, updatedAt = 90).copy(speed = 0.8f))

            assertTrue(backupFor(newDevice).applyProgress(user.userDataDao().progress()).isEmpty())

            val restored = newDevice.bookDao().progress(first)!!
            assertEquals(900L, restored.positionMs)
            assertEquals(90L, restored.updatedAt)
            assertEquals(1.4f, restored.speed)
            assertEquals(true, restored.skipSilence)
            assertEquals(6, restored.volumeBoostDb)
            assertEquals(0.8f, newDevice.bookDao().progress(second)!!.speed)
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `a speed reset on a book without server is not brought back by an older backup`() = runTest {
        val local = book(main, LOCAL_BOOK_SERVER_ID, "Audiobooks/Buch/", BookKind.BOOK)
        main.bookDao().upsertProgress(progress(local, 300, updatedAt = 30).copy(speed = 1.4f))
        backupFor(main).mirror()
        // Reset to the default here before the next mirror; the time of the progress stays.
        main.bookDao().upsertProgress(progress(local, 300, updatedAt = 30))

        backupFor(main).applyProgress(user.userDataDao().progress())

        assertNull(main.bookDao().progress(local)!!.speed)
    }

    @Test
    fun `progress waits for its book on a new device and only wins when newer`() = runTest {
        fillMain()
        main.bookDao().upsertProgress(progress(book(main, "feed-1", "guid-1"), 100, updatedAt = 10))
        main.bookDao().upsertProgress(progress(book(main, "feed-1", "guid-2"), 200, updatedAt = 20))
        main.bookDao().upsertProgress(progress(book(main, "abs", "item-1", BookKind.BOOK), 300, updatedAt = 30, dirty = true))
        backupFor(main).mirror()

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val backup = backupFor(newDevice)
            backup.restore(UserDataSnapshot.ofUser(
                user.userDataDao().servers(),
                user.userDataDao().spokenServers(),
                user.userDataDao().podcasts(),
                user.userDataDao().listeningStats(),
                user.userDataDao().listeningDays(),
            ))
            // Before the first sync there are no episodes: nothing is applied, and the mirror deletes nothing.
            assertEquals(3, backup.applyProgress(user.userDataDao().progress()).size)
            backup.mirror()
            assertEquals(3, user.userDataDao().progress().size)

            // The sync creates the episodes with new ids; one of them was already played further here.
            book(newDevice, "feed-0", "other")
            val first = book(newDevice, "feed-1", "guid-1")
            val second = book(newDevice, "feed-1", "guid-2")
            newDevice.bookDao().upsertProgress(progress(second, 999, updatedAt = 99))
            val pending = backup.applyProgress(user.userDataDao().progress())

            assertEquals(listOf("item-1"), pending.map { it.remoteId })
            assertEquals(100L, newDevice.bookDao().progress(first)!!.positionMs)
            assertEquals(999L, newDevice.bookDao().progress(second)!!.positionMs)

            // The Audiobookshelf state wasn't reported yet and stays so even after applying.
            val absBook = book(newDevice, "abs", "item-1", BookKind.BOOK)
            assertTrue(backup.applyProgress(pending).isEmpty())
            assertTrue(newDevice.bookDao().progress(absBook)!!.dirty)
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `a book taken out of continue listening stays out on a new device`() = runTest {
        fillMain()
        val local = book(main, LOCAL_BOOK_SERVER_ID, "Author/Book", BookKind.BOOK)
        main.bookDao().upsertProgress(progress(local, 200, updatedAt = 20).copy(hidden = true))
        backupFor(main).mirror()
        assertTrue(user.userDataDao().progress().single().hidden)

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val again = book(newDevice, LOCAL_BOOK_SERVER_ID, "Author/Book", BookKind.BOOK)
            assertTrue(backupFor(newDevice).applyProgress(user.userDataDao().progress()).isEmpty())
            assertTrue(newDevice.bookDao().progress(again)!!.hidden)
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `ending a subscription drops its saved progress, also the not yet applied`() = runTest {
        fillMain()
        val backup = backupFor(main)
        main.bookDao().upsertProgress(progress(book(main, "feed-1", "guid-1"), 100, updatedAt = 10))
        backup.mirror()
        // The episode drops out of the feed: its progress stays backed up in case it comes back.
        main.podcastDao().deleteEpisodesOf("feed-1")
        backup.mirror()
        assertEquals(1, user.userDataDao().progress().size)

        main.podcastDao().deleteFeed("feed-1")
        backup.mirror()
        assertTrue(user.userDataDao().progress().isEmpty())
    }

    @Test
    fun `progress of trial subscriptions is not backed up, and the leftovers of a deleted trial are dropped`() = runTest {
        fillMain()
        main.podcastDao().upsertFeed(PodcastFeedEntity("trial", "https://example.org/trial", "Trial", subscribed = false))
        main.bookDao().upsertProgress(progress(book(main, "trial", "guid-t"), 100, updatedAt = 10))
        main.bookDao().upsertProgress(progress(book(main, "feed-1", "guid-1"), 100, updatedAt = 10))
        // Left over from an older version: progress of a trial the cleaner has deleted since.
        user.openHelper.writableDatabase.execSQL(
            "INSERT INTO book_progress (serverId, remoteId, positionMs, durationMs, finished, speed, updatedAt, dirty, hidden) " +
                "VALUES ('gone', 'guid-g', 5, 1000, 0, NULL, 1, 0, 0)",
        )

        backupFor(main).mirror()

        assertEquals(listOf("feed-1"), user.userDataDao().progress().map { it.serverId })
    }

    @Test
    fun `bookmarks of trial subscriptions are not backed up, and the leftovers of a deleted trial neither wait nor stay`() = runTest {
        fillMain()
        main.podcastDao().upsertFeed(PodcastFeedEntity("trial", "https://example.org/trial", "Trial", subscribed = false))
        main.bookDao().insertBookmark(BookmarkEntity(bookId = book(main, "trial", "guid-t"), positionMs = 4_000, title = "T", createdAt = 1, updatedAt = 1))
        main.bookDao().insertBookmark(BookmarkEntity(bookId = book(main, "feed-1", "guid-1"), positionMs = 4_000, title = "S", createdAt = 1, updatedAt = 1))
        // Left over from an older version: a bookmark in an episode of a trial the cleaner has deleted since (review5 P31).
        user.openHelper.writableDatabase.execSQL(
            "INSERT INTO bookmarks (serverId, remoteId, positionMs, title, note, createdAt, updatedAt, remoteTime) " +
                "VALUES ('gone', 'guid-g', 5, 'G', '', 1, 1, NULL)",
        )
        val backup = backupFor(main)

        assertTrue("nothing waits for the gone trial", backup.pendingOf(user.userDataDao().snapshot()).bookmarks.none { it.serverId == "gone" })
        backup.mirror()

        assertEquals(listOf("feed-1"), user.userDataDao().bookmarks().map { it.serverId })
    }

    @Test
    fun `a watch selection of a deleted trial neither waits nor stays`() = runTest {
        fillMain()
        main.wearDao().insertBook(WearBookEntity(book(main, "feed-1", "guid-1"), 100))
        user.openHelper.writableDatabase.execSQL("INSERT INTO wear_books (serverId, remoteId, addedAt) VALUES ('gone', 'guid-g', 5)")
        val backup = backupFor(main)

        assertTrue("nothing waits for the gone trial", backup.pendingOf(user.userDataDao().snapshot()).wearBooks.none { it.serverId == "gone" })
        backup.mirror()

        assertEquals(listOf("feed-1"), user.userDataDao().wearBooks().map { it.serverId })
    }

    @Test
    fun `a trial that becomes a subscription brings its progress into the backup at once`() = runTest {
        fillMain()
        main.podcastDao().upsertFeed(PodcastFeedEntity("trial", "https://example.org/trial", "Trial", subscribed = false))
        main.bookDao().upsertProgress(progress(book(main, "trial", "guid-t"), 100, updatedAt = 10))
        val backup = backupFor(main)
        backup.mirror()
        assertTrue(user.userDataDao().progress().none { it.serverId == "trial" })

        // Subscribed: only the feeds table changes, not the progress.
        main.podcastDao().upsertFeed(PodcastFeedEntity("trial", "https://example.org/trial", "Trial", subscribed = true))
        backup.mirror(setOf("podcast_feeds"))

        assertEquals(listOf("guid-t"), user.userDataDao().progress().filter { it.serverId == "trial" }.map { it.remoteId })
    }

    @Test
    fun `starred episodes are saved, wait for their episode on a new device and go with their subscription`() = runTest {
        fillMain()
        val first = book(main, "feed-1", "guid-1")
        val second = book(main, "feed-1", "guid-2")
        main.podcastDao().setStarred(listOf(first), 100)
        main.podcastDao().setStarred(listOf(second), 200)
        val backup = backupFor(main)
        backup.mirror()
        assertEquals(mapOf("guid-1" to 100L, "guid-2" to 200L), user.userDataDao().episodeStars().associate { it.remoteId to it.starredAt })

        // No longer remembered: drops out of the backup (only the `books` part read).
        main.podcastDao().setStarred(listOf(second), null)
        backup.mirror(setOf("books"))
        assertEquals(listOf("guid-1"), user.userDataDao().episodeStars().map { it.remoteId })

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val restoring = backupFor(newDevice)
            val saved = user.userDataDao().episodeStars()
            // No episode yet: waits.
            assertEquals(saved, restoring.applyEpisodeStars(saved))
            val again = book(newDevice, "feed-1", "guid-1")
            assertTrue(restoring.applyEpisodeStars(saved).isEmpty())
            assertEquals(100L, newDevice.bookDao().book(again)!!.starredAt)
        } finally {
            newDevice.close()
        }

        main.podcastDao().deleteFeed("feed-1")
        backup.mirror()
        assertTrue(user.userDataDao().episodeStars().isEmpty())
    }

    @Test
    fun `watch episodes and books are saved by key, wait for their book on a new device and go with their subscription or server`() = runTest {
        fillMain()
        main.podcastDao().upsertFeed(PodcastFeedEntity("trial", "https://example.org/trial", "Trial", subscribed = false))
        val first = book(main, "feed-1", "guid-1")
        val second = book(main, "feed-1", "guid-2")
        val absBook = book(main, "abs", "item-1", BookKind.BOOK)
        val trial = book(main, "trial", "guid-t")
        listOf(first to 100L, second to 200L, absBook to 300L, trial to 400L).forEach { (bookId, addedAt) ->
            main.wearDao().insertBook(WearBookEntity(bookId, addedAt))
        }
        val backup = backupFor(main)
        backup.mirror()
        // A trial subscription is not backed up: its selection would never find its episode again.
        assertEquals(
            mapOf(("feed-1" to "guid-1") to 100L, ("feed-1" to "guid-2") to 200L, ("abs" to "item-1") to 300L),
            user.userDataDao().wearBooks().associate { (it.serverId to it.remoteId) to it.addedAt },
        )

        // Taken off the watch: drops out of the backup (only the `wear_books` part read).
        main.wearDao().deleteBook(second)
        backup.mirror(setOf("wear_books"))
        assertEquals(setOf("guid-1", "item-1"), user.userDataDao().wearBooks().map { it.remoteId }.toSet())

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val restoring = backupFor(newDevice)
            val saved = user.userDataDao().wearBooks()
            // No episode or book yet: they wait.
            assertEquals(saved, restoring.applyWearBooks(saved))
            val again = book(newDevice, "feed-1", "guid-1")
            assertEquals(listOf("item-1"), restoring.applyWearBooks(saved).map { it.remoteId })
            assertEquals(listOf(again), newDevice.wearDao().observeBookIds().first())
            assertEquals(listOf(100L), newDevice.wearDao().keyedBooks().map { it.addedAt })
            // Selected here meanwhile: keeps its own timestamp.
            val book = book(newDevice, "abs", "item-1", BookKind.BOOK)
            newDevice.wearDao().insertBook(WearBookEntity(book, 5))
            assertTrue(restoring.applyWearBooks(saved).isEmpty())
            assertEquals(mapOf("guid-1" to 100L, "item-1" to 5L), newDevice.wearDao().keyedBooks().associate { it.remoteId to it.addedAt })
        } finally {
            newDevice.close()
        }

        // The episode drops out of the feed: its selection stays backed up in case it comes back.
        main.podcastDao().deleteEpisodesOf("feed-1")
        backup.mirror()
        assertEquals(setOf("guid-1", "item-1"), user.userDataDao().wearBooks().map { it.remoteId }.toSet())

        main.podcastDao().deleteFeed("feed-1")
        backup.mirror()
        assertEquals(listOf("item-1"), user.userDataDao().wearBooks().map { it.remoteId })
        main.bookDao().deleteServer("abs")
        backup.mirror()
        assertTrue(user.userDataDao().wearBooks().isEmpty())
    }

    @Test
    fun `the watch is held while restored watch episodes wait, until the servers and restored subscriptions are synced or a day has passed`() = runTest {
        fillMain()
        main.wearDao().insertBook(WearBookEntity(book(main, "feed-1", "guid-1"), 100))
        backupFor(main).mirror()
        val saved = user.userDataDao().snapshot()
        val restoredAt = 1_000_000L
        val day = 24 * 60 * 60_000L
        val marker = noBackupFile("user_data_restored")
        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            marker.createNewFile()
            marker.setLastModified(restoredAt)
            val backup = backupFor(newDevice)
            backup.restore(saved)
            backup.applyFirst(saved)

            assertEquals(restoredAt + day, backup.watchHoldUntil(now = restoredAt + 1))
            assertNull("a day at most", backup.watchHoldUntil(now = restoredAt + day))
            val abs = newDevice.bookDao().server("abs")!!
            newDevice.bookDao().upsertServer(abs.copy(lastFullSyncAt = restoredAt + 1))
            assertEquals("the restored subscription has not fetched its episodes yet", restoredAt + day, backup.watchHoldUntil(now = restoredAt + 1))
            val feed = newDevice.podcastDao().feed("feed-1")!!
            newDevice.podcastDao().upsertFeed(feed.copy(lastRefreshAt = restoredAt + 1))
            assertNull("every server and restored subscription synced", backup.watchHoldUntil(now = restoredAt + 2))

            newDevice.podcastDao().upsertFeed(feed)
            book(newDevice, "feed-1", "guid-1")
            backup.applyFirst(saved)
            assertNull("the episode is back", backup.watchHoldUntil(now = restoredAt + 1))
            assertEquals(listOf("guid-1"), newDevice.wearDao().keyedBooks().map { it.remoteId })
        } finally {
            newDevice.close()
            marker.delete()
            noBackupFile("restored_feeds").delete()
        }
    }

    @Test
    fun `removing everything from the watch also drops the restored selections that still wait, in user db as well`() = runTest {
        // review6 X43: right after a restore the album and the books are not here yet; they would be created later otherwise.
        val local = BookKey(LOCAL_BOOK_SERVER_ID, "Author/Book")
        val podcast = BookKey("${LOCAL_PODCAST_PREFIX}feed", "Podcast/Episode.mp3")
        val selection = UserWearSelectionEntity("album:Artist/Album", WearSelectionKind.ALBUM, "Artist", "Album", null, 1)
        val saved = UserDataSnapshot(
            wearSelections = mapOf(selection.key to selection),
            wearBooks = listOf(local, podcast).associateWith { UserWearBookEntity(it.serverId, it.remoteId, 1) },
        )
        user.userDataDao().apply(
            UserDataChanges(
                wearSelections = RowChanges(upserts = listOf(selection)),
                wearBooks = RowChanges(upserts = saved.wearBooks.values.toList()),
            ),
        )
        val backup = backupFor(main)
        backup.applyFirst(saved)

        // Only the episodes: the book and the music selection keep waiting.
        backup.forgetWaitingWatchSelections(selections = false, episodes = true, books = false)
        assertEquals(listOf(local.remoteId), user.userDataDao().wearBooks().map { it.remoteId })
        assertEquals(listOf(selection.key), user.userDataDao().wearSelections().map { it.key })

        backup.forgetWaitingWatchSelections(selections = true, episodes = false, books = true)
        assertTrue(user.userDataDao().wearBooks().isEmpty())
        assertTrue(user.userDataDao().wearSelections().isEmpty())

        // Nothing is left to wait for; asking again changes nothing.
        backup.forgetWaitingWatchSelections(selections = true, episodes = true, books = true)
        assertTrue(user.userDataDao().wearBooks().isEmpty())
    }

    @Test
    fun `the watch is held for books on the device until their scan and for books from ARD Sounds until they are fetched`() = runTest {
        val restoredAt = 1_000_000L
        val day = 24 * 60 * 60_000L
        val ardKey = "urn:ard:show:gs"
        val local = BookKey(LOCAL_BOOK_SERVER_ID, "Author/Book")
        val podcast = BookKey("${LOCAL_PODCAST_PREFIX}feed", "Podcast/Episode.mp3")
        val ard = BookKey(ARD_BOOK_SERVER_ID, ardKey)
        fun saved(vararg keys: BookKey) = UserDataSnapshot(
            ardBooks = mapOf(ardKey to UserArdBookEntity(ardKey, 1)),
            wearBooks = keys.associateWith { UserWearBookEntity(it.serverId, it.remoteId, 1) },
        )
        val marker = noBackupFile("user_data_restored")
        val settings = SpokenSettings(context)
        // Process-wide: another test in the same JVM may have left a later scan behind.
        DeviceScans.books.value = 0
        DeviceScans.podcasts.value = 0
        try {
            marker.createNewFile()
            marker.setLastModified(restoredAt)
            val backup = backupFor(main, testArdBooks(context, main, "https://ard.example/graphql".toHttpUrl(), settings))

            backup.applyFirst(saved(local))
            assertEquals("not scanned since the restore", restoredAt + day, backup.watchHoldUntil(now = restoredAt + 1))
            DeviceScans.books.value = restoredAt + 1
            assertNull("scanned: what is missing is gone", backup.watchHoldUntil(now = restoredAt + 2))

            // review5 8.16 W2: episodes of podcasts on the device wait for their scan as well.
            backup.applyFirst(saved(podcast))
            assertEquals("podcasts not scanned since the restore", restoredAt + day, backup.watchHoldUntil(now = restoredAt + 1))
            DeviceScans.podcasts.value = restoredAt + 1
            assertNull("podcasts scanned", backup.watchHoldUntil(now = restoredAt + 2))

            backup.applyFirst(saved(ard))
            assertNull("ARD Sounds switched off: it never comes", backup.watchHoldUntil(now = restoredAt + 1))
            settings.setArdSoundsBooks(true)
            assertEquals("not fetched yet", restoredAt + day, backup.watchHoldUntil(now = restoredAt + 1))
            backup.applyFirst(saved(ard).copy(ardBooks = emptyMap()))
            assertNull("nothing left to fetch", backup.watchHoldUntil(now = restoredAt + 1))
        } finally {
            DeviceScans.books.value = 0
            DeviceScans.podcasts.value = 0
            marker.delete()
        }
    }

    @Test
    fun `a scan on the device that finds nothing or switching ARD Sounds still wakes the watch hold`() = runBlocking {
        // review5 8.16 W3: neither writes a table, and the hold slept until its deadline a day later.
        val settings = SpokenSettings(context)
        settings.setArdSoundsBooks(true)
        val backup = backupFor(main, testArdBooks(context, main, "https://ard.example/graphql".toHttpUrl(), settings))
        fun signals() = UserDataBackup.HoldSignals(DeviceScans.books.value, DeviceScans.podcasts.value, ardOn = true)
        suspend fun CoroutineScope.assertWakes(signals: UserDataBackup.HoldSignals, change: suspend () -> Unit) {
            val waiting = async(Dispatchers.Default) { backup.awaitWatchHoldChange(timeoutMs = 60_000, signals) }
            delay(200)
            assertFalse("nothing happened yet", waiting.isCompleted)
            change()
            withTimeout(10_000) { waiting.await() }
        }
        try {
            assertWakes(signals()) { DeviceScans.books.value += 1 }
            assertWakes(signals()) { DeviceScans.podcasts.value += 1 }
            assertWakes(signals()) { settings.setArdSoundsBooks(false) }

            val started = System.nanoTime()
            backup.awaitWatchHoldChange(timeoutMs = 300, signals().copy(ardOn = null))
            assertTrue("the deadline ends it", (System.nanoTime() - started) / 1_000_000 >= 300)
        } finally {
            settings.setArdSoundsBooks(false)
            DeviceScans.books.value = 0
            DeviceScans.podcasts.value = 0
        }
    }

    @Test
    fun `a failed restore holds a fresh installation's watch for a day`() = runTest {
        val createdAt = 2_000_000L
        val day = 24 * 60 * 60_000L
        val created = noBackupFile(EarLoftDatabase.CREATED_MARKER)
        val backup = backupFor(main)
        backup.restoreFailed = true
        try {
            assertNull("an older database without a marker", backup.watchHoldUntil(now = createdAt + 1))
            created.createNewFile()
            created.setLastModified(createdAt)

            assertEquals(createdAt + day, backup.watchHoldUntil(now = createdAt + 1))
            assertNull("a day at most", backup.watchHoldUntil(now = createdAt + day))
        } finally {
            created.delete()
        }
    }

    private fun bookmark(
        bookId: Long,
        positionMs: Long,
        title: String,
        note: String = "",
        remoteTime: Double? = null,
        dirty: Boolean = false,
        deleted: Boolean = false,
    ) = BookmarkEntity(
        bookId = bookId, positionMs = positionMs, title = title, note = note, createdAt = positionMs, updatedAt = positionMs,
        remoteTime = remoteTime, dirty = dirty, deleted = deleted,
    )

    @Test
    fun `bookmarks are saved by book key, Audiobookshelf only what the server does not fully know`() = runTest {
        fillMain()
        val episode = book(main, "feed-1", "guid-1")
        val absBook = book(main, "abs", "item-1", BookKind.BOOK)
        main.bookDao().insertBookmark(bookmark(episode, 10_000, "Episode", note = "Note"))
        main.bookDao().insertBookmark(bookmark(episode, 20_000, "Deleted", deleted = true))
        main.bookDao().insertBookmark(bookmark(absBook, 30_000, "New", dirty = true))
        val known = main.bookDao().insertBookmark(bookmark(absBook, 40_000, "Known", remoteTime = 40.0))
        main.bookDao().insertBookmark(bookmark(absBook, 50_000, "With note", note = "only here", remoteTime = 50.0))
        main.bookDao().insertBookmark(bookmark(absBook, 60_000, "Renamed", remoteTime = 60.0, dirty = true))
        val backup = backupFor(main)
        backup.mirror()

        assertEquals(
            setOf(
                BookmarkKey("feed-1", "guid-1", 10_000),
                BookmarkKey("abs", "item-1", 30_000),
                BookmarkKey("abs", "item-1", 50_000),
                BookmarkKey("abs", "item-1", 60_000),
            ),
            user.userDataDao().bookmarks().map { it.key }.toSet(),
        )
        assertEquals("Note", user.userDataDao().bookmarks().single { it.remoteId == "guid-1" }.note)

        // Deleted here: also from the backup. If the known one gets a note, it's added.
        main.bookDao().deleteBookmark(main.bookDao().bookmarksOf(listOf(episode)).single { it.positionMs == 10_000L }.bookmarkId)
        main.bookDao().updateBookmark(main.bookDao().bookmark(known)!!.copy(note = "later"))
        backup.mirror(setOf("bookmarks"))
        val saved = user.userDataDao().bookmarks().map { it.key }.toSet()
        assertFalse(BookmarkKey("feed-1", "guid-1", 10_000) in saved)
        assertTrue(BookmarkKey("abs", "item-1", 40_000) in saved)

        // With the server, its bookmarks drop out of the backup.
        main.bookDao().deleteServer("abs")
        backup.mirror()
        assertTrue(user.userDataDao().bookmarks().none { it.serverId == "abs" })
    }

    @Test
    fun `bookmarks wait for their book on a new device, Audiobookshelf ones not yet on the server are reported again`() = runTest {
        fillMain()
        val episode = book(main, "feed-1", "guid-1")
        val absBook = book(main, "abs", "item-1", BookKind.BOOK)
        main.bookDao().insertBookmark(bookmark(episode, 10_000, "Episode", note = "Note"))
        main.bookDao().insertBookmark(bookmark(absBook, 30_000, "New", dirty = true))
        main.bookDao().insertBookmark(bookmark(absBook, 50_000, "With note", note = "only here", remoteTime = 50.0))
        backupFor(main).mirror()

        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val backup = backupFor(newDevice)
            val saved = user.userDataDao().snapshot()
            backup.restore(saved)
            // Before the sync the books don't exist: everything waits, and the mirror deletes nothing.
            assertEquals(3, backup.applyBookmarks(saved.bookmarks.values).size)
            backup.mirror()
            assertEquals(3, user.userDataDao().bookmarks().size)

            // The books come with new ids; the sync already fetched the bookmark with a note, without the note.
            book(newDevice, "feed-0", "other")
            val newEpisode = book(newDevice, "feed-1", "guid-1")
            val newAbsBook = book(newDevice, "abs", "item-1", BookKind.BOOK)
            newDevice.bookDao().insertBookmark(bookmark(newAbsBook, 50_000, "From server", remoteTime = 50.0))
            assertTrue(backup.applyBookmarks(saved.bookmarks.values).isEmpty())

            val episodeMarks = newDevice.bookDao().bookmarksOf(listOf(newEpisode))
            assertEquals(listOf("Episode" to "Note"), episodeMarks.map { it.title to it.note })
            assertFalse(episodeMarks.single().dirty)
            val absMarks = newDevice.bookDao().bookmarksOf(listOf(newAbsBook)).associateBy { it.positionMs }
            assertEquals(2, absMarks.size)
            // Not yet on the server: gets reported again.
            assertTrue(absMarks.getValue(30_000).dirty)
            assertNull(absMarks.getValue(30_000).remoteTime)
            // Already on the server: stays, only gets the note.
            assertEquals("From server", absMarks.getValue(50_000).title)
            assertEquals("only here", absMarks.getValue(50_000).note)
            assertFalse(absMarks.getValue(50_000).dirty)

            // Applying a second time creates nothing twice.
            assertTrue(backup.applyBookmarks(saved.bookmarks.values).isEmpty())
            assertEquals(3, newDevice.bookDao().bookmarksOf(listOf(newEpisode, newAbsBook)).size)
        } finally {
            newDevice.close()
        }
    }

    /** [fillMain] without the music server: restoring that one would reload the source registry, which these tests leave out. */
    private suspend fun fillMainWithoutMusic() {
        fillMain()
        main.sourceDao().delete("nav")
    }

    private fun noBackupFile(name: String) = File(context.noBackupFilesDir, name)

    @Test
    fun `a main database recreated empty does not empty the backup, it gets the backup back`() = runTest {
        fillMainWithoutMusic()
        backupFor(main).mirror()

        // Room recreated the main database (e.g. after corruption) without the creation time telling: the first mirror of the
        // next start finds no server, subscription or statistics at all.
        val recreated = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            backupFor(recreated).mirror()

            val dao = user.userDataDao()
            assertEquals(listOf("abs"), dao.spokenServers().map { it.serverId })
            assertEquals(listOf("feed-1"), dao.podcasts().map { it.feedId })
            assertEquals(60_000L, dao.listeningStats().single().listenedMs)
            assertEquals("https://abs.example", recreated.bookDao().server("abs")!!.baseUrl)
            assertEquals("https://example.org/feed", recreated.podcastDao().feed("feed-1")!!.url)
            assertEquals(60_000L, recreated.statsDao().all().single().listenedMs)
        } finally {
            recreated.close()
        }
    }

    @Test
    fun `a main database created after the last restore gets the backup back instead of being mirrored`() = runTest {
        fillMainWithoutMusic()
        val backup = backupFor(main)
        backup.mirror()
        val restored = noBackupFile("user_data_restored")
        val created = noBackupFile(EarLoftDatabase.CREATED_MARKER)
        try {
            restored.createNewFile()
            restored.setLastModified(1_000_000)
            // Recreated while the app runs: the earlier mirror in this process does not hold the backup back.
            main.podcastDao().deleteFeed("feed-1")
            main.bookDao().deleteServer("abs")
            created.createNewFile()
            created.setLastModified(2_000_000)

            backup.mirror()

            val dao = user.userDataDao()
            assertEquals(listOf("feed-1"), dao.podcasts().map { it.feedId })
            assertEquals(listOf("abs"), dao.spokenServers().map { it.serverId })
            assertTrue(main.podcastDao().feed("feed-1") != null)
            assertTrue(main.bookDao().server("abs") != null)
            assertTrue(restored.lastModified() > created.lastModified())

            // Restored once: from now on removals are mirrored again.
            main.podcastDao().deleteFeed("feed-1")
            backup.mirror()
            assertTrue(dao.podcasts().isEmpty())
        } finally {
            restored.delete()
            created.delete()
        }
    }

    @Test
    fun `removing everything while the app runs is mirrored`() = runTest {
        fillMainWithoutMusic()
        val backup = backupFor(main)
        backup.mirror()

        main.podcastDao().deleteFeed("feed-1")
        main.bookDao().deleteServer("abs")
        main.statsDao().clear(BookKind.EPISODE)
        backup.mirror()

        val dao = user.userDataDao()
        assertTrue(dao.podcasts().isEmpty())
        assertTrue(dao.spokenServers().isEmpty())
        assertTrue(dao.listeningStats().isEmpty())
        assertTrue(main.podcastDao().feed("feed-1") == null)
    }

    @Test
    fun `unchanged data produces no changes`() {
        val snapshot = UserDataSnapshot.ofMain(
            sources = listOf(SourceEntity(sourceId = "nav", type = SourceType.SUBSONIC, name = "Navidrome")),
            spokenServers = emptyList(),
            feeds = emptyList(),
            listeningStats = emptyList(),
            listeningDays = listOf(ListeningDayEntity(1, BookKind.BOOK, "abs", 10)),
        )
        val synced = snapshot.copy(
            servers = snapshot.servers.mapValues { it.value.copy() },
        )
        assertTrue(synced.changesSince(snapshot).isEmpty)
    }
}

/** Rules as stored (`SmartPlaylistSpecJson`); the backup carries them as they are. */
private const val SPEC = """{"version":1,"match":"ALL","sort":"LAST_PLAYED_ASC","limit":100,"rules":[{"type":"lastPlayed","mode":"OLDER_THAN_DAYS","days":90}]}"""
