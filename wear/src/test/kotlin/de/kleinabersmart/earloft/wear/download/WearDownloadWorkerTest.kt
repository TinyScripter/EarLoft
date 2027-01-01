package de.kleinabersmart.earloft.wear.download

import android.app.Application
import android.content.Context
import android.net.Network
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import androidx.work.Configuration
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import de.kleinabersmart.earloft.core.data.repository.CoverFiles
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.database.entity.SpokenServerEntity
import de.kleinabersmart.earloft.core.download.BookStorage
import de.kleinabersmart.earloft.core.download.DownloadOutcome
import de.kleinabersmart.earloft.core.download.DownloadProfile
import de.kleinabersmart.earloft.core.download.DownloadStorage
import de.kleinabersmart.earloft.core.download.EpisodeStorage
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.DownloadFailure
import de.kleinabersmart.earloft.core.model.DownloadState
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.wearsync.WearDownloadError
import de.kleinabersmart.earloft.core.wearsync.WearSettingsDto
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import java.io.IOException

/**
 * Runs of the [WearDownloadWorker] for an audiobook, with the real database, files and [WatchState]; only Wi-Fi, the
 * server and the phone are fakes ([FakeEdges]). Covers the failed attempts per book (review2 J6), the size of a file from
 * the phone that doesn't fit (J7) and a Wi-Fi that goes away (G30).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WearDownloadWorkerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
    private val bookDao = db.bookDao()
    private val state = WatchState(context)
    private val bookStorage = BookStorage(context)
    private val edges = FakeEdges()

    private val entryPoint = object : WearDownloadWorker.WearDownloadEntryPoint {
        override fun downloadDao() = db.downloadDao()
        override fun wearDao() = db.wearDao()
        override fun storage() = DownloadStorage(context)
        override fun state() = state
        override fun coverFiles() = CoverFiles(context)
        override fun scheduler() = WearDownloadScheduler(context, state)
        override fun podcastDao() = db.podcastDao()
        override fun episodeStorage() = EpisodeStorage(context)
        override fun bookDao() = bookDao
        override fun bookStorage() = bookStorage
        override fun edges(): WearDownloadEdges = edges
    }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `a book the server never delivers comes via the phone after three runs, all files in the same run`() = runTest {
        val bookId = book(files = 3)
        edges.server = { DownloadOutcome.Retry(IOException("Server unreachable")) }

        repeat(2) { run ->
            assertEquals(ListenableWorker.Result.success(), runWorker())
            assertEquals("run ${run + 1} asks the server once", List(run + 1) { 0 }, edges.serverCalls)
            assertTrue("run ${run + 1} doesn't ask the phone", edges.phoneCalls.isEmpty())
            assertTrue("run ${run + 1} schedules the next one", retryScheduled())
            assertEquals(List(3) { TrackDownload.QUEUED }, states(bookId))
        }

        runWorker()

        assertEquals("the third failure is the last server attempt", listOf(0, 0, 0), edges.serverCalls)
        assertEquals("then every file comes via the phone in this run", listOf(0, 1, 2), edges.phoneCalls)
        assertEquals(List(3) { TrackDownload.DONE }, states(bookId))
        assertFalse("the count ends with the book", state.hasServerFailedTooOften(failureKey(bookId)))
        assertEquals("a finished run starts the retries from the short interval", 0, state.retryRuns)
    }

    @Test
    fun `every run reports its end to the phone at once, also one that fails or has nothing to do`() = runTest {
        // Android froze the app seconds after the job, before the throttled report: the phone kept showing "0 of 2".
        runWorker()
        assertEquals("a run without work", 1, edges.statusReports)

        songs("nd:t1", "nd:t2")
        runWorker()
        assertEquals("a run that downloaded", 2, edges.statusReports)
        assertEquals("both songs were transferred", 2, edges.songServerCalls)

        book(files = 1)
        edges.serverCheckError = IllegalStateException("Broken key store")
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals("a run that failed", 3, edges.statusReports)
    }

    @Test
    fun `a login the server keeps refusing is what the watch tells when the phone has no copy either`() = runTest {
        // A3: the storage screen only said "failed", nothing about the login.
        book(files = 1)
        edges.server = { DownloadOutcome.Retry(HttpStatusException(401)) }
        edges.phone = { DownloadOutcome.Failed("Missing on the phone", failure = DownloadFailure.NOT_FOUND) }
        repeat(3) { runWorker() }

        assertEquals(listOf(0), edges.phoneCalls)
        assertEquals(WearDownloadError.SERVER_DENIED, state.lastError.value)
    }

    @Test
    fun `a refused login stays the reason for the other songs of the server that go to the phone in the same run`() = runTest {
        // Each refusal counts for every waiting song of the server, so all of them reach the phone in the third run; only the
        // first had the refusal in hand, the others said "server failed, phone has no copy".
        songs("nd:t1", "nd:t2")
        edges.songServer = { DownloadOutcome.Retry(HttpStatusException(401)) }
        edges.songPhone = { DownloadOutcome.Failed("Missing on the phone", failure = DownloadFailure.NOT_FOUND) }
        repeat(3) { runWorker() }

        assertEquals(listOf("nd:t1", "nd:t2"), edges.songPhoneCalls)
        assertEquals(WearDownloadError.SERVER_DENIED, state.lastError.value)
    }

    @Test
    fun `a refused login stays the reason when the phone was away at the last server attempt`() = runTest {
        book(files = 1)
        edges.server = { DownloadOutcome.Retry(HttpStatusException(401)) }
        edges.phone = { DownloadOutcome.Retry(IOException("Phone unreachable")) }
        repeat(3) { runWorker() }
        assertEquals(WearDownloadError.PHONE_UNREACHABLE, state.lastError.value)

        // The next run goes to the phone right away, without a server attempt of its own.
        edges.phone = { DownloadOutcome.Failed("Missing on the phone", failure = DownloadFailure.NOT_FOUND) }
        runWorker()

        assertEquals(listOf(0, 0), edges.phoneCalls)
        assertEquals(WearDownloadError.SERVER_DENIED, state.lastError.value)
    }

    @Test
    fun `an unreachable server with no copy on the phone says nothing about the login`() = runTest {
        book(files = 1)
        edges.server = { DownloadOutcome.Retry(IOException("Server unreachable")) }
        edges.phone = { DownloadOutcome.Failed("Missing on the phone", failure = DownloadFailure.NOT_FOUND) }
        repeat(3) { runWorker() }

        assertEquals(listOf(0), edges.phoneCalls)
        assertEquals(WearDownloadError.SERVER_NO_PHONE_COPY, state.lastError.value)
    }

    @Test
    fun `a run that failed unexpectedly no longer counts as waiting for Wi-Fi`() = runTest {
        book(files = 1)
        // An earlier run waited for Wi-Fi; this one fails before it looks for it (review5 P65).
        state.setWaitingForWifi(true)
        edges.serverCheckError = IllegalStateException("Unexpected")

        assertEquals(ListenableWorker.Result.success(), runWorker())

        assertTrue(retryScheduled())
        assertFalse(state.waitingForWifi.value)
    }

    @Test
    fun `an unexpected error does not fail the run but schedules the next one`() = runTest {
        // A failed run would take a selection appended to it down with it (review4 8.6 Y29).
        book(files = 1)
        edges.server = { throw IllegalStateException("Unexpected") }

        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertTrue(retryScheduled())
    }

    @Test
    fun `while the phone is away the book keeps its count and the next run asks the phone directly`() = runTest {
        val bookId = book(files = 2)
        edges.server = { DownloadOutcome.Retry(IOException("Server unreachable")) }
        edges.phone = { DownloadOutcome.Retry(IOException("Phone not connected")) }
        repeat(3) { runWorker() }
        assertEquals(listOf(0, 0, 0), edges.serverCalls)
        assertEquals(listOf(0), edges.phoneCalls)

        edges.phone = { DownloadOutcome.Done }
        runWorker()

        assertEquals("no fourth server attempt", 3, edges.serverCalls.size)
        assertEquals(listOf(0, 0, 1), edges.phoneCalls)
        assertEquals(List(2) { TrackDownload.DONE }, states(bookId))
    }

    @Test
    fun `a server that delivers again ends the count without the phone`() = runTest {
        val bookId = book(files = 2)
        edges.server = { DownloadOutcome.Retry(IOException("Timeout")) }
        runWorker()
        assertTrue(state.retryRuns > 0)

        edges.server = { DownloadOutcome.Done }
        runWorker()

        assertEquals(listOf(0, 0, 1), edges.serverCalls)
        assertTrue(edges.phoneCalls.isEmpty())
        assertEquals(List(2) { TrackDownload.DONE }, states(bookId))
        assertFalse(state.hasServerFailedTooOften(failureKey(bookId)))
        assertEquals(0, state.retryRuns)
    }

    @Test
    fun `books of an unreachable server don't hold up the ones behind them`() = runTest {
        // review13 R13-6: every failed attempt ended the run, and each book needs three.
        val dead = listOf(book(files = 2, remoteId = "li-1"), book(files = 1, remoteId = "li-2"))
        val good = book(files = 2, remoteId = "li-3")
        edges.server = { track -> if (track.bookId in dead) DownloadOutcome.Retry(IOException("Unreachable")) else DownloadOutcome.Done }
        edges.phone = { DownloadOutcome.Failed("Missing on the phone", failure = DownloadFailure.NOT_FOUND) }

        runWorker()

        assertEquals("one attempt per book, not per file", dead + good + good, edges.serverBookCalls)
        assertEquals(List(2) { TrackDownload.DONE }, states(good))
        assertEquals(List(2) { TrackDownload.QUEUED }, states(dead.first()))
        assertTrue(retryScheduled())
        assertEquals("something got ahead: the short interval", 1, state.retryRuns)

        repeat(2) { runWorker() }

        assertEquals("all of them settled in the third run", dead.toSet(), edges.phoneBookCalls.toSet())
        assertEquals(0, state.retryRuns)
    }

    @Test
    fun `books without a key don't hold up the ones behind them`() = runTest {
        val withoutKey = book(files = 1, remoteId = "li-1")
        val good = book(files = 1, remoteId = "li-2", serverId = "abs2")
        edges.unknownBookServers = setOf("abs")

        runWorker()

        assertEquals(listOf(good), edges.serverBookCalls)
        assertEquals(listOf(TrackDownload.QUEUED), states(withoutKey))
        assertEquals(listOf(TrackDownload.DONE), states(good))
        assertTrue(retryScheduled())
    }

    @Test
    fun `an episode of an unreachable server doesn't hold up the episodes and books behind it`() = runTest {
        val episodes = listOf(episode("dead"), episode("good"))
        // The worker takes them newest first or in queue order; whichever comes first fails.
        val book = book(files = 1)
        var dead: Long? = null
        edges.episodeServer = { track ->
            if (dead == null) dead = track.bookId
            if (track.bookId == dead) DownloadOutcome.Retry(IOException("Unreachable")) else DownloadOutcome.Done
        }

        runWorker()

        assertEquals("each asked once", episodes.toSet(), edges.episodeCalls.toSet())
        assertEquals(2, edges.episodeCalls.size)
        assertEquals(listOf(TrackDownload.QUEUED), states(dead!!))
        assertEquals(listOf(TrackDownload.DONE), states(episodes.single { it != dead }))
        assertEquals(listOf(TrackDownload.DONE), states(book))
        assertTrue(retryScheduled())
    }

    @Test
    fun `if nothing waiting fits, the watch says so and the planner doesn't queue it again in vain`() = runTest {
        // review13 R13-7: the run ended without a word, the watch went on promising "next".
        songs("nd:t1", "nd:t2")
        val bookId = book(files = 2)
        state.updateSettings(WearSettingsDto(minFreeBytes = 0, storageLimitBytes = 500_000))
        var foregroundStarts = 0

        runWorker(
            ForegroundUpdater { _, _, _ ->
                foregroundStarts++
                Futures.immediateFuture(null)
            },
        )

        assertEquals(WearDownloadError.STORAGE_FULL, state.lastError.value)
        assertEquals(0, foregroundStarts)
        assertEquals(0, edges.songServerCalls + edges.serverCalls.size)
        assertTrue(enqueued("wear-storage-room"))
        assertFalse(retryScheduled())

        // There is some room, just not enough: looking for room must not start the next run in vain, over and over.
        val episodeQueue = EpisodeQueue(context, bookDao).apply { setOrder(listOf(bookId)) }
        WearDownloadPlanner(
            db, db.wearDao(), db.playlistDao(), db.downloadDao(), DownloadStorage(context), state, entryPoint.scheduler(), CoverFiles(context),
            db.podcastDao(), bookDao, episodeQueue,
        ).plan()

        assertEquals(List(2) { TrackDownload.NONE }, states(bookId))
        assertEquals(1, state.missingForStorage.value)
        assertFalse(retryScheduled())
    }

    @Test
    fun `a file whose larger part has already arrived still fits`() = runTest {
        // 60 s are estimated at 960,000 bytes.
        val bookId = book(files = 1)
        bookStorage.ensureDirectory()
        bookStorage.partFileFor(bookId, 0).writeBytes(ByteArray(600_000))
        state.updateSettings(WearSettingsDto(minFreeBytes = 0, storageLimitBytes = 500_000))

        runWorker()

        assertEquals(listOf(TrackDownload.DONE), states(bookId))
    }

    @Test
    fun `a file from the phone that doesn't fit keeps its size and ends the run`() = runTest {
        val bookId = book(files = 3)
        edges.server = { DownloadOutcome.Retry(IOException("Server unreachable")) }
        edges.phone = { DownloadOutcome.NoSpace(totalBytes = 21_569_325) }
        repeat(3) { runWorker() }

        assertEquals("no further transfer after the full storage", listOf(0), edges.phoneCalls)
        assertEquals(listOf(TrackDownload.NONE, TrackDownload.QUEUED, TrackDownload.QUEUED), states(bookId))
        assertEquals(21_569_325L, state.fileSize(bookId, 0))
        assertEquals(WearDownloadError.STORAGE_FULL, state.lastError.value)
    }

    @Test
    fun `a Wi-Fi lost during the download is no server failure`() = runTest {
        val bookId = book(files = 1)
        edges.server = {
            edges.wifiUp = false
            DownloadOutcome.Retry(IOException("Software caused connection abort"))
        }
        repeat(3) { runWorker() }

        assertEquals(3, edges.serverCalls.size)
        assertTrue("never via the phone", edges.phoneCalls.isEmpty())
        assertFalse(state.hasServerFailedTooOften(failureKey(bookId)))
        assertTrue(state.waitingForWifi.value)
        assertEquals(listOf(TrackDownload.QUEUED), states(bookId))
    }

    @Test
    fun `without Wi-Fi nothing counts and the book waits`() = runTest {
        val bookId = book(files = 2)
        edges.wifi = false
        runWorker()

        assertTrue(edges.serverCalls.isEmpty())
        assertTrue(edges.phoneCalls.isEmpty())
        assertTrue(state.waitingForWifi.value)
        assertTrue(retryScheduled())
        assertEquals(List(2) { TrackDownload.QUEUED }, states(bookId))
    }

    @Test
    fun `a book without key on the watch counts as failed attempts, then comes via the phone`() = runTest {
        val bookId = book(files = 1)
        edges.bookServerKnown = false
        repeat(3) { runWorker() }

        assertTrue("no server request without key", edges.serverCalls.isEmpty())
        assertEquals(listOf(0), edges.phoneCalls)
        assertEquals(listOf(TrackDownload.DONE), states(bookId))
    }

    @Test
    fun `without the home network permission nothing counts as a failure and nothing comes over Bluetooth`() = runTest {
        // review6 X84: three timeouts sent the whole selection as originals via the phone.
        val bookId = book(files = 2)
        edges.blockedAtHome = true
        repeat(4) { runWorker() }

        assertTrue(edges.serverCalls.isEmpty())
        assertTrue(edges.phoneCalls.isEmpty())
        assertFalse(state.hasServerFailedTooOften(failureKey(bookId)))
        assertEquals(List(2) { TrackDownload.QUEUED }, states(bookId))
        assertEquals(WearDownloadError.LOCAL_NETWORK_DENIED, state.lastError.value)

        // Allowed: it loads from the server.
        edges.blockedAtHome = false
        runWorker()
        assertEquals(List(2) { TrackDownload.DONE }, states(bookId))
        assertNull(state.lastError.value)
    }

    @Test
    fun `a book on the home network waits alone, the one behind it loads`() = runTest {
        // review6 XN13: the blocked head of the queue held up everything behind it, for good if the permission is denied.
        val atHome = book(files = 1, remoteId = "li-home")
        val elsewhere = book(files = 1, remoteId = "li-elsewhere")
        edges.blockedBooks = setOf(atHome)

        runWorker()

        assertEquals(listOf(TrackDownload.QUEUED), states(atHome))
        assertEquals(listOf(TrackDownload.DONE), states(elsewhere))
        assertEquals(WearDownloadError.LOCAL_NETWORK_DENIED, state.lastError.value)
    }

    @Test
    fun `a book hidden during the run keeps the file it has and fetches no more`() = runTest {
        bookDao.upsertServer(SpokenServerEntity("abs", "Audiobookshelf", "https://books.example.org"))
        val bookId = book(files = 3)
        // Switched off on the phone while the first file arrives.
        edges.server = { track ->
            if (track.trackIndex == 0) runBlocking { bookDao.setServerEnabled("abs", false) }
            DownloadOutcome.Done
        }

        runWorker()

        assertEquals(listOf(0), edges.serverCalls)
        assertTrue(edges.phoneCalls.isEmpty())
        assertEquals(listOf(TrackDownload.DONE, TrackDownload.NONE, TrackDownload.NONE), states(bookId))
        assertEquals(0, bookDao.countPendingBookDownloads())
    }

    @Test
    fun `songs of a server switched off during the run are neither asked of it nor of the phone`() = runTest {
        songs("nd:t1", "nd:t2", "nd:t3")
        // Switched off on the phone while the first song arrives.
        edges.songServer = { download ->
            runBlocking {
                db.sourceDao().setEnabled("nd", false)
                db.downloadDao().markDone(download.sourceUid, "/songs/t1.flac", 1)
            }
            DownloadOutcome.Done
        }

        runWorker()

        assertEquals(1, edges.songServerCalls)
        assertEquals(emptyList<String>(), edges.songPhoneCalls)
        assertEquals(mapOf("nd:t1" to DownloadState.DONE), db.downloadDao().getAll().associate { it.sourceUid to it.state })
    }

    @Test
    fun `a run with only downloads from the home network starts no foreground service`() = runTest {
        // Every sync of the phone starts a run; each showed the download notification for nothing (review6 XN13).
        book(files = 2)
        edges.blockedAtHome = true
        var foregroundStarts = 0
        val updater = ForegroundUpdater { _, _, _ ->
            foregroundStarts++
            Futures.immediateFuture(null)
        }

        runWorker(updater)
        assertEquals(0, foregroundStarts)
        assertEquals(WearDownloadError.LOCAL_NETWORK_DENIED, state.lastError.value)

        edges.blockedAtHome = false
        runWorker(updater)
        assertTrue(foregroundStarts > 0)
    }

    @Test
    fun `an album cover the server cannot deliver comes from the phone, once per album`() = runTest {
        doneSongs("nd:t1", "nd:t2")
        edges.serverAlbumCover = false
        edges.phoneAlbumCover = byteArrayOf(1, 2, 3)

        runWorker()

        val albumId = db.downloadDao().getAlbumIdsWithDoneDownload().single()
        assertEquals(listOf(albumId), edges.albumCoverPhoneCalls)
        assertEquals(listOf(albumId), edges.storedAlbumCovers)
        assertFalse(state.coverRecentlyMissing(WatchState.albumCoverKey(albumId)))
    }

    @Test
    fun `an album cover the phone has neither is only asked for again after a while`() = runTest {
        doneSongs("nd:t1")
        edges.serverAlbumCover = false

        repeat(2) { runWorker() }

        val albumId = db.downloadDao().getAlbumIdsWithDoneDownload().single()
        assertEquals(listOf(albumId), edges.albumCoverPhoneCalls)
        assertTrue(state.coverRecentlyMissing(WatchState.albumCoverKey(albumId)))
    }

    @Test
    fun `an album cover from the server does not ask the phone`() = runTest {
        doneSongs("nd:t1")

        runWorker()

        assertTrue(edges.albumCoverPhoneCalls.isEmpty())
    }

    private suspend fun runWorker(foreground: ForegroundUpdater? = null): ListenableWorker.Result =
        TestListenableWorkerBuilder<WearDownloadWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                    WearDownloadWorker(appContext, workerParameters, entryPoint)
            })
            .apply { foreground?.let { setForegroundUpdater(it) } }
            .build()
            .doWork()

    private fun retryScheduled(): Boolean = enqueued("wear-downloads")

    private fun enqueued(uniqueName: String): Boolean =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(uniqueName).get().any { it.state == WorkInfo.State.ENQUEUED }

    private suspend fun episode(guid: String): Long {
        db.podcastDao().upsertFeed(PodcastFeedEntity("f1", "https://example.org/feed", "Podcast"))
        val bookId = bookDao.insertBook(
            BookEntity(serverId = "f1", kind = BookKind.EPISODE, remoteId = guid, title = guid, normTitle = guid, author = "Podcast", durationMs = 60_000),
        )
        db.podcastDao().insertTracks(
            listOf(BookTrackEntity(bookId, 0, "https://example.org/$guid.mp3", 0, 60_000, downloadState = TrackDownload.QUEUED)),
        )
        return bookId
    }

    private suspend fun book(files: Int, remoteId: String = "li-1", serverId: String = "abs"): Long {
        val bookId = bookDao.insertBook(
            BookEntity(serverId = serverId, remoteId = remoteId, title = "Book", normTitle = "book", author = "Author", durationMs = files * 60_000L),
        )
        bookDao.insertTracks(
            List(files) { index ->
                BookTrackEntity(
                    bookId = bookId,
                    trackIndex = index,
                    remoteFileId = "ino-$index",
                    startMs = index * 60_000L,
                    durationMs = 60_000,
                    mimeType = "audio/mpeg",
                    downloadState = TrackDownload.QUEUED,
                )
            },
        )
        return bookId
    }

    private suspend fun states(bookId: Long) = bookDao.tracks(bookId).map { it.downloadState }

    /** Queued downloads of songs from one Navidrome server, one source each (`nd:<remoteId>`). */
    private suspend fun songs(vararg uids: String) {
        db.sourceDao().upsert(SourceEntity("nd", SourceType.SUBSONIC, "Navidrome"))
        val albumId = db.mergeDao().insertAlbum(
            AlbumEntity(title = "Album", sortTitle = "Album", normTitle = "album", albumArtistDisplay = "Band", normAlbumArtist = "band"),
        )
        val downloads = uids.mapIndexed { index, uid ->
            val songId = db.mergeDao().insertSong(
                SongEntity(
                    albumId = albumId,
                    title = "Track $index",
                    normTitle = "track $index",
                    artistDisplay = "Band",
                    durationMs = 200_000,
                    dateAdded = 0,
                ),
            )
            db.mergeDao().insertSongSource(
                SongSourceEntity(
                    uid = uid,
                    songId = songId,
                    sourceId = "nd",
                    remoteId = uid.substringAfter(':'),
                    mimeType = "audio/flac",
                    seenInGeneration = 1,
                ),
            )
            DownloadEntity(sourceUid = uid, songId = songId, state = DownloadState.QUEUED)
        }
        db.downloadDao().insertIfAbsent(downloads)
    }

    /** Like [songs], already downloaded; their album has no cover file yet. */
    private suspend fun doneSongs(vararg uids: String) {
        songs(*uids)
        uids.forEach {
            db.downloadDao().markRunning(it)
            db.downloadDao().markDone(it, "/songs/$it.flac", 1)
        }
    }

    private fun failureKey(bookId: Long) = "book:$bookId"

    /** Wi-Fi, server and phone; the transfers update the entries like the real ones ([de.kleinabersmart.earloft.core.download.BookDownloader], [PhoneFileFetcher]). */
    private inner class FakeEdges : WearDownloadEdges {
        var wifi = true
        var wifiUp = true
        var bookServerKnown = true
        var blockedAtHome = false

        /** Books on the home network, beside [blockedAtHome] for all. */
        var blockedBooks = emptySet<Long>()

        /** Thrown by [hasBookServer], before the run looks for Wi-Fi. */
        var serverCheckError: Exception? = null
        var server: (BookTrackEntity) -> DownloadOutcome = { DownloadOutcome.Done }
        var phone: (BookTrackEntity) -> DownloadOutcome = { DownloadOutcome.Done }
        val serverCalls = mutableListOf<Int>()
        val phoneCalls = mutableListOf<Int>()

        /** The books of [serverCalls] and [phoneCalls]. */
        val serverBookCalls = mutableListOf<Long>()
        val phoneBookCalls = mutableListOf<Long>()

        /** Servers without a key on the watch, beside [bookServerKnown] for all. */
        var unknownBookServers = emptySet<String>()

        override suspend fun acquireWifi(): WifiLease? {
            if (!wifi) return null
            wifiUp = true
            return WifiLease(ShadowNetwork.newInstance(1), close = {}, isUp = { wifiUp })
        }

        override suspend fun downloadBookTrack(track: BookTrackEntity, network: Network, onProgress: TransferProgress): DownloadOutcome {
            serverCalls += track.trackIndex
            serverBookCalls += track.bookId
            if (bookDao.markBookTrackRunning(track.bookId, track.trackIndex) == 0) return DownloadOutcome.Cancelled
            return server(track).also { if (it == DownloadOutcome.Done) done(track) }
        }

        override suspend fun bookTrackFromPhone(track: BookTrackEntity, onProgress: TransferProgress): DownloadOutcome {
            phoneCalls += track.trackIndex
            phoneBookCalls += track.bookId
            bookDao.requeueBookTrack(track.bookId, track.trackIndex)
            bookDao.queueBookDownload(track.bookId)
            if (bookDao.markBookTrackRunning(track.bookId, track.trackIndex) == 0) return DownloadOutcome.Cancelled
            return when (val outcome = phone(track)) {
                DownloadOutcome.Done -> outcome.also { done(track) }
                is DownloadOutcome.NoSpace -> outcome.also { bookDao.unqueueTrack(track.bookId, track.trackIndex) }
                is DownloadOutcome.Failed -> outcome.also { bookDao.markBookDownloadFailed(track.bookId, it.failure) }
                else -> outcome
            }
        }

        private suspend fun done(track: BookTrackEntity) {
            val file = bookStorage.fileFor(track.bookId, track.trackIndex, track.mimeType)
            file.parentFile?.mkdirs()
            file.writeBytes(ByteArray(16))
            bookDao.markBookTrackDone(track.bookId, track.trackIndex, file.absolutePath, file.length())
        }

        override suspend fun hasBookServer(serverId: String): Boolean {
            serverCheckError?.let { throw it }
            return bookServerKnown && serverId !in unknownBookServers
        }
        override suspend fun expiringBookKeys(withinSeconds: Long) = emptyList<String>()
        override suspend fun requestCredentials(sourceIds: Collection<String>) = Unit
        override suspend fun announcePhoneWait() = Unit
        override suspend fun homeNetworkBlocked(download: DownloadEntity) = false
        override suspend fun homeNetworkBlocked(track: BookTrackEntity) = blockedAtHome || track.bookId in blockedBooks
        override suspend fun coverFromPhone(bookId: Long): ByteArray? = null
        override suspend fun ensureBookCover(bookId: Long) = true
        override suspend fun storeBookCover(bookId: Long, bytes: ByteArray) = Unit
        var serverAlbumCover = true
        var phoneAlbumCover: ByteArray? = null
        val albumCoverPhoneCalls = mutableListOf<Long>()
        val storedAlbumCovers = mutableListOf<Long>()

        override suspend fun cacheAlbumCover(albumId: Long, sizePx: Int) = serverAlbumCover

        override suspend fun albumCoverFromPhone(albumId: Long): ByteArray? {
            albumCoverPhoneCalls += albumId
            return phoneAlbumCover
        }

        override suspend fun storeAlbumCover(albumId: Long, bytes: ByteArray): Boolean {
            storedAlbumCovers += albumId
            return true
        }

        var statusReports = 0

        override suspend fun reportStatus() {
            statusReports++
        }

        var songServer: (DownloadEntity) -> DownloadOutcome = { DownloadOutcome.Done }
        var songPhone: (DownloadEntity) -> DownloadOutcome = { DownloadOutcome.Done }
        val songPhoneCalls = mutableListOf<String>()
        var songServerCalls = 0

        /** Like the watch's `DataSourceRegistry`: a server switched off on the phone is not among its sources. */
        override suspend fun knowsSource(uid: String) = db.sourceDao().get(uid.substringBefore(':'))?.enabled != false

        override suspend fun downloadSong(
            download: DownloadEntity,
            profile: DownloadProfile,
            network: Network,
            onProgress: TransferProgress,
        ): DownloadOutcome {
            songServerCalls++
            if (db.downloadDao().markRunning(download.sourceUid) == 0) return DownloadOutcome.Cancelled
            return songServer(download)
        }

        /** Like [PhoneFileFetcher]: a song missing on the phone ends as failed. */
        override suspend fun songFromPhone(download: DownloadEntity, onProgress: TransferProgress): DownloadOutcome {
            songPhoneCalls += download.sourceUid
            if (db.downloadDao().markRunning(download.sourceUid) == 0) return DownloadOutcome.Cancelled
            return songPhone(download).also {
                if (it is DownloadOutcome.Failed) db.downloadDao().markFailed(download.sourceUid, it.failure)
            }
        }

        var episodeServer: (BookTrackEntity) -> DownloadOutcome = { DownloadOutcome.Done }
        val episodeCalls = mutableListOf<Long>()

        override suspend fun downloadEpisode(track: BookTrackEntity, network: Network, onProgress: TransferProgress): DownloadOutcome {
            episodeCalls += track.bookId
            if (db.podcastDao().markDownloadRunning(track.bookId) == 0) return DownloadOutcome.Cancelled
            return episodeServer(track).also {
                if (it == DownloadOutcome.Done) db.podcastDao().markDownloadDone(track.bookId, "/episodes/${track.bookId}.mp3", 1)
            }
        }

        override suspend fun episodeFromPhone(track: BookTrackEntity, onProgress: TransferProgress) = error("No episodes from the phone in these tests")
    }
}
