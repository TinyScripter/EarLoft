package de.kleinabersmart.earloft.ui.components

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.wear.WatchSpoken
import de.kleinabersmart.earloft.core.data.wear.WearSelectionRepository
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import de.kleinabersmart.earloft.wear.WatchConnection
import de.kleinabersmart.earloft.wear.WatchStatusRepository
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.dao.DownloadDao
import de.kleinabersmart.earloft.core.database.dao.MergeDao
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.ArtistEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.download.DownloadStorage
import de.kleinabersmart.earloft.core.model.DownloadState
import de.kleinabersmart.earloft.core.model.FavoriteKind
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import de.kleinabersmart.earloft.core.ui.snackbar.SnackbarMessage
import de.kleinabersmart.earloft.core.ui.snackbar.Snackbars
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

/** Removing a song download or a favorite offers Undo; the song file stays until the snackbar expires (review5 P58). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class OfflineAndFavoritesUndoTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var downloadRepository: DownloadRepository
    @Inject lateinit var downloadStorage: DownloadStorage
    @Inject lateinit var downloadDao: DownloadDao
    @Inject lateinit var favoritesRepository: FavoritesRepository
    @Inject lateinit var mergeDao: MergeDao
    @Inject lateinit var sourceDao: SourceDao
    @Inject lateinit var snackbars: Snackbars
    @Inject lateinit var deferredRemovals: DeferredRemovals
    @Inject lateinit var watchSelections: WearSelectionRepository
    @Inject lateinit var watchSpoken: WatchSpoken
    @Inject lateinit var watchConnection: WatchConnection
    @Inject lateinit var watchStatus: WatchStatusRepository
    @Inject lateinit var database: EarLoftDatabase

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val appScope = CoroutineScope(Dispatchers.Unconfined)

    private val offlineViewModel by lazy { OfflineViewModel(downloadRepository, snackbars, context, appScope, deferredRemovals) }
    private val favoritesViewModel by lazy { CollectionFavoritesViewModel(favoritesRepository, snackbars, context, appScope, deferredRemovals) }

    /** What the next process start finds: a fresh instance reads the removals left on disk. */
    private fun nextStart() = DeferredRemovals(context, downloadRepository, favoritesRepository, watchSelections, watchSpoken)

    @Before
    fun setUp() {
        // A song's heart is sent to its server by a job.
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        hilt.inject()
    }

    private fun TestScope.collectMessages(): Channel<SnackbarMessage> {
        val channel = Channel<SnackbarMessage>(Channel.UNLIMITED)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { snackbars.messages.collect { channel.trySend(it) } }
        return channel
    }

    private suspend fun insertDownloadedSong(title: String, state: DownloadState = DownloadState.DONE): Pair<Long, File> {
        sourceDao.upsert(SourceEntity("home", SourceType.SUBSONIC, "Home"))
        val albumId = mergeDao.insertAlbum(AlbumEntity(title = "Takk", sortTitle = "Takk", normTitle = "takk", albumArtistDisplay = "A", normAlbumArtist = "a"))
        val songId = mergeDao.insertSong(
            SongEntity(albumId = albumId, title = title, normTitle = title.lowercase(), artistDisplay = "A", durationMs = 1_000, dateAdded = 0),
        )
        val uid = "home:$songId"
        mergeDao.insertSongSource(SongSourceEntity(uid = uid, songId = songId, sourceId = "home", remoteId = "$songId", seenInGeneration = 1))
        val file = downloadStorage.fileFor(uid, "audio/flac").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(16))
        }
        downloadDao.insertIfAbsent(listOf(DownloadEntity(uid, songId, state, filePath = file.absolutePath, pinnedBy = "manual")))
        return songId to file
    }

    @Test
    fun `removing a downloaded song defers file deletion until snackbar expiry and undo keeps the file`() = runTest {
        val (songId, file) = insertDownloadedSong("Hoppípolla")
        val messages = collectMessages()

        offlineViewModel.removeDownload(songId, "Hoppípolla", downloaded = true)

        // Hidden immediately in UI, file and DB row stay intact while the Undo snackbar is visible.
        assertTrue(songId in offlineViewModel.pendingRemovals.value)
        assertTrue(file.exists())
        assertNotNull(downloadDao.get("home:$songId"))
        val undoMessage = awaitReal { messages.receive() }
        assertTrue(undoMessage.text, "Hoppípolla" in undoMessage.text)
        assertNotNull(undoMessage.actionLabel)

        // Undo brings it back without re-downloading.
        undoMessage.onAction!!.invoke()
        assertFalse(songId in offlineViewModel.pendingRemovals.value)
        assertTrue(file.exists())
        assertNotNull(downloadDao.get("home:$songId"))

        // Remove again and let the snackbar expire: now the DB row and file are deleted.
        offlineViewModel.removeDownload(songId, "Hoppípolla", downloaded = true)
        awaitReal { messages.receive() }.onDismissed!!.invoke()
        awaitReal { while (downloadDao.get("home:$songId") != null || file.exists()) delay(10.milliseconds) }
        assertNull(downloadDao.get("home:$songId"))
        assertFalse(file.exists())
    }

    @Test
    fun `requesting download while removal is pending withdraws the snackbar and keeps the file`() = runTest {
        val (songId, file) = insertDownloadedSong("Glósóli")
        val messages = collectMessages()
        val withdrawn = Channel<SnackbarMessage>(Channel.UNLIMITED)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { snackbars.withdrawn.collect { withdrawn.trySend(it) } }

        offlineViewModel.removeDownload(songId, "Glósóli", downloaded = true)
        val shown = awaitReal { messages.receive() }
        offlineViewModel.download(songId)

        assertFalse(songId in offlineViewModel.pendingRemovals.value)
        assertEquals(shown, awaitReal { withdrawn.receive() })
        assertTrue(file.exists())
        assertNotNull(downloadDao.get("home:$songId"))
    }

    @Test
    fun `downloading the album again while the removal waits keeps the song`() = runTest {
        val (songId, file) = insertDownloadedSong("Andvari")
        val messages = collectMessages()

        offlineViewModel.removeDownload(songId, "Andvari", downloaded = true)
        val shown = awaitReal { messages.receive() }
        // The album, an artist or a playlist with this song is downloaded meanwhile (review5 8.12).
        downloadRepository.downloadSongs(listOf(songId))
        shown.onDismissed!!.invoke()

        // The removal would run on the database's threads: give it real time.
        Thread.sleep(500)
        assertNotNull(downloadDao.get("home:$songId"))
        assertTrue(file.exists())
        assertFalse(songId in offlineViewModel.pendingRemovals.value)
    }

    @Test
    fun `removals still waiting for their snackbar when the process ends are carried out at the next start`() = runTest {
        // review5 8.16 U5: they lived only in the ViewModels, and the download and the heart stayed.
        val (songId, file) = insertDownloadedSong("Ára bátur")
        val (undone, undoneFile) = insertDownloadedSong("Gobbledigook")
        val albumId = mergeDao.insertAlbum(AlbumEntity(title = "Með suð", sortTitle = "Með suð", normTitle = "med sud", albumArtistDisplay = "A", normAlbumArtist = "a"))
        favoritesRepository.setCollectionFavorite(FavoriteKind.ALBUM, albumId, true)
        favoritesRepository.setFavorite(undone, true)
        val messages = collectMessages()

        offlineViewModel.removeDownload(songId, "Ára bátur", downloaded = true)
        awaitReal { messages.receive() }
        offlineViewModel.removeDownload(undone, "Gobbledigook", downloaded = true)
        awaitReal { messages.receive() }.onAction!!.invoke()
        favoritesViewModel.toggle(FavoriteKind.ALBUM, albumId, "Með suð")
        awaitReal { messages.receive() }
        favoritesViewModel.removeSongFavorite(undone, "Gobbledigook")
        awaitReal { messages.receive() }
        favoritesViewModel.keepSongFavorite(undone)

        // The process ends here: neither snackbar was dismissed, neither ViewModel cleared.
        val next = nextStart()
        next.applyLeftovers()

        awaitReal { while (downloadDao.get("home:$songId") != null || file.exists()) delay(10.milliseconds) }
        assertFalse(favoritesRepository.isAlbumFavorite(albumId).first())
        assertNotNull("undone", downloadDao.get("home:$undone"))
        assertTrue(undoneFile.exists())
        assertTrue("kept", favoritesRepository.isFavorite(undone).first())

        // Carried out once: a start after that finds nothing left.
        favoritesRepository.setCollectionFavorite(FavoriteKind.ALBUM, albumId, true)
        nextStart().applyLeftovers()
        assertTrue(favoritesRepository.isAlbumFavorite(albumId).first())
    }

    @Test
    fun `a removal carried out or undone in time leaves nothing for the next start`() = runTest {
        val (songId, file) = insertDownloadedSong("Inní mér syngur vitleysingur")
        val messages = collectMessages()

        offlineViewModel.removeDownload(songId, "Inní mér syngur vitleysingur", downloaded = true)
        awaitReal { messages.receive() }.onDismissed!!.invoke()
        // The file goes after the entry.
        awaitReal { while (downloadDao.get("home:$songId") != null || file.exists()) delay(10.milliseconds) }

        val noted = context.getSharedPreferences("deferred_removals", Context.MODE_PRIVATE)
        awaitReal { while (noted.all.isNotEmpty()) delay(10.milliseconds) }
    }

    @Test
    fun `taking something off the watch waits for the snackbar, undo keeps it, the next start carries it out`() = runTest {
        // review6 X74: it went at once, the watch deleted the files and had to load them again.
        val target = WatchTarget.Selection(WearSelectionKind.FAVORITES, null)
        val key = WearSelectionKind.FAVORITES.key(null)
        watchSelections.setSelected(target.kind, target.refId, selected = true)
        val viewModel = WatchViewModel(watchConnection, watchSelections, watchSpoken, watchStatus, snackbars, context, appScope, deferredRemovals)
        val messages = collectMessages()

        viewModel.setSelected(target, false)
        awaitReal { messages.receive() }.onAction!!.invoke()
        assertTrue(key in watchSelections.selectedKeys().first())

        viewModel.setSelected(target, false)
        val shown = awaitReal { messages.receive() }
        assertTrue("not before the snackbar is over", key in watchSelections.selectedKeys().first())
        shown.onDismissed!!.invoke()
        awaitReal { watchSelections.selectedKeys().first { key !in it } }

        // The process ends while the snackbar still shows.
        watchSelections.setSelected(target.kind, target.refId, selected = true)
        viewModel.setSelected(target, false)
        awaitReal { messages.receive() }
        nextStart().applyLeftovers()
        awaitReal { watchSelections.selectedKeys().first { key !in it } }
    }

    @Test
    fun `cancelling a queued download removes it right away without waiting for a snackbar`() = runTest {
        val (songId, _) = insertDownloadedSong("Sæglópur", state = DownloadState.QUEUED)
        val messages = collectMessages()

        offlineViewModel.removeDownload(songId, "Sæglópur", downloaded = false)

        awaitReal { while (downloadDao.get("home:$songId") != null) delay(10.milliseconds) }
        assertTrue(messages.tryReceive().isFailure)
    }

    @Test
    fun `removing an album or artist favorite offers undo that restores it`() = runTest {
        val albumId = mergeDao.insertAlbum(AlbumEntity(title = "Takk", sortTitle = "Takk", normTitle = "takk", albumArtistDisplay = "A", normAlbumArtist = "a"))
        val artistId = mergeDao.insertArtist(ArtistEntity(name = "Sigur Rós", sortName = "Sigur Rós", normName = "sigur ros"))
        favoritesRepository.setCollectionFavorite(FavoriteKind.ALBUM, albumId, true)
        favoritesRepository.setCollectionFavorite(FavoriteKind.ARTIST, artistId, true)
        val messages = collectMessages()

        favoritesViewModel.toggle(FavoriteKind.ALBUM, albumId, "Takk")
        val albumUndo = awaitReal { messages.receive() }
        // Shown as removed, but the favorite (and its automatic downloads) only goes once the snackbar expires (review5 8.12).
        awaitReal { favoritesViewModel.albums.first { albumId !in it } }
        assertTrue(favoritesRepository.isAlbumFavorite(albumId).first())
        assertTrue(albumUndo.text, "Takk" in albumUndo.text)
        assertNotNull(albumUndo.actionLabel)

        albumUndo.onAction!!.invoke()
        awaitReal { favoritesViewModel.albums.first { albumId in it } }
        assertTrue(favoritesRepository.isAlbumFavorite(albumId).first())

        favoritesViewModel.toggle(FavoriteKind.ARTIST, artistId, "Sigur Rós")
        val artistGone = awaitReal { messages.receive() }
        assertTrue(favoritesRepository.isArtistFavorite(artistId).first())
        artistGone.onDismissed!!.invoke()
        awaitReal { favoritesRepository.isArtistFavorite(artistId).first { !it } }
    }

    @Test
    fun `a song's heart goes when the snackbar expires, tapping again keeps it`() = runTest {
        val (songId, _) = insertDownloadedSong("Svefn-g-englar")
        favoritesRepository.setFavorite(songId, true)
        val messages = collectMessages()

        favoritesViewModel.removeSongFavorite(songId, "Svefn-g-englar")
        awaitReal { messages.receive() }
        assertTrue(songId in favoritesViewModel.pendingSongRemovals.value)
        favoritesViewModel.keepSongFavorite(songId)
        assertFalse(songId in favoritesViewModel.pendingSongRemovals.value)

        favoritesViewModel.removeSongFavorite(songId, "Svefn-g-englar")
        val gone = awaitReal { messages.receive() }
        assertTrue(favoritesRepository.isFavorite(songId).first())
        // Another write holds the database, so the removal can't be written yet.
        val holding = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val holder = Thread {
            val writable = database.openHelper.writableDatabase
            writable.beginTransaction()
            holding.countDown()
            release.await()
            writable.endTransaction()
        }.apply { start() }
        holding.await()

        gone.onDismissed!!.invoke()
        Thread.sleep(100)

        // Until the removal is written, the heart keeps showing as removed instead of flickering back (review6 9.3, X42).
        assertTrue("shown as set again before the removal was written", songId in favoritesViewModel.pendingSongRemovals.value)
        release.countDown()
        holder.join()
        awaitReal { favoritesRepository.isFavorite(songId).first { !it } }
        awaitReal { while (songId in favoritesViewModel.pendingSongRemovals.value) delay(10.milliseconds) }
    }
}
