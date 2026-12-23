package de.kleinabersmart.earloft.ui.player

import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.repository.AlbumColorRepository
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.repository.LyricsRepository
import de.kleinabersmart.earloft.core.data.repository.LyricsSettings
import de.kleinabersmart.earloft.core.database.dao.LyricsDao
import de.kleinabersmart.earloft.core.database.dao.MergeDao
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.LyricsEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.model.LyricsKind
import de.kleinabersmart.earloft.core.playback.EndlessMixSettings
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.QueueEntry
import de.kleinabersmart.earloft.core.playback.SpokenEntry
import de.kleinabersmart.earloft.core.playback.waveform.SeekBarSettings
import de.kleinabersmart.earloft.core.playback.waveform.WaveformRepository
import de.kleinabersmart.earloft.testing.FakePlaybackConnection
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject

/** The mini player's visibility follows playback only while the UI is started, and holds no observer otherwise (review T9). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class PlayerViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var playback: FakePlaybackConnection
    @Inject lateinit var favorites: FavoritesRepository
    @Inject lateinit var lyrics: LyricsRepository
    @Inject lateinit var lyricsSettings: LyricsSettings
    @Inject lateinit var albumColors: AlbumColorRepository
    @Inject lateinit var visibility: MiniPlayerVisibility
    @Inject lateinit var library: LibraryRepository
    @Inject lateinit var lyricsDao: LyricsDao
    @Inject lateinit var mergeDao: MergeDao
    @Inject lateinit var endlessMixSettings: EndlessMixSettings
    @Inject lateinit var seekBarSettings: SeekBarSettings
    @Inject lateinit var waveforms: WaveformRepository

    private val viewModel by lazy {
        PlayerViewModel(
            playback, favorites, lyrics, lyricsSettings, albumColors, visibility, library, endlessMixSettings, seekBarSettings, waveforms,
        )
    }

    @Before
    fun setUp() {
        hilt.inject()
    }

    @Test
    fun `the mini player shows synced lyrics as soon as another screen stored them`() = runTest {
        lyricsSettings.setMiniPlayerLyrics(true)
        val albumId = mergeDao.insertAlbum(AlbumEntity(title = "Dawn", sortTitle = "Dawn", normTitle = "dawn", albumArtistDisplay = "B", normAlbumArtist = "b"))
        val songId = mergeDao.insertSong(
            SongEntity(albumId = albumId, title = "Sunrise", normTitle = "sunrise", artistDisplay = "B", durationMs = 1, dateAdded = 0),
        )
        playback.state.value = PlayerState(current = QueueEntry(songId = songId, title = "Sunrise", artist = "B", albumId = albumId))
        val job = launch { viewModel.miniPlayerLyrics.collect {} }
        advanceUntilIdle()
        assertNull(viewModel.miniPlayerLyrics.value)
        // The mini player's first read finds nothing and stores that. It runs on Room's thread; storing the lyrics below before
        // it finished let it overwrite them with "none" (on a slow CI runner). The full player's LRCLIB query comes later anyway.
        awaitReal { lyricsDao.observe(songId).first { it?.kind == LyricsKind.NONE } }

        // The full player (its own view model) found synced lyrics, e.g. on LRCLIB, and stored them.
        lyricsDao.upsert(LyricsEntity(songId, LyricsKind.SYNCED, "1000\tFirst line", origin = "lrclib", fetchedAt = System.currentTimeMillis()))

        // Room reports the change on its own thread.
        val shown = awaitReal { viewModel.miniPlayerLyrics.first { it != null } }
        assertEquals(songId, shown?.songId)
        assertEquals("First line", shown?.lines?.single()?.text)
        job.cancel()
        lyricsSettings.setMiniPlayerLyrics(false)
    }

    @Test
    fun `the lyrics button is greyed out for a song that certainly has none, but not while they are shown`() = runTest {
        val albumId = mergeDao.insertAlbum(AlbumEntity(title = "Dusk", sortTitle = "Dusk", normTitle = "dusk", albumArtistDisplay = "B", normAlbumArtist = "b"))
        // No source at all and LRCLIB off: nobody can have lyrics for it.
        val songId = mergeDao.insertSong(
            SongEntity(albumId = albumId, title = "Sunset", normTitle = "sunset", artistDisplay = "B", durationMs = 1, dateAdded = 0),
        )
        playback.state.value = PlayerState(current = QueueEntry(songId = songId, title = "Sunset", artist = "B", albumId = albumId))
        val job = launch { viewModel.lyricsAvailable.collect {} }

        // The lookup runs on Room's thread.
        awaitReal { viewModel.lyricsAvailable.first { !it } }

        viewModel.toggleLyrics()
        awaitReal { viewModel.lyricsAvailable.first { it } }
        job.cancel()
    }

    @Test
    fun `a created view model holds no observer of the playback state`() {
        viewModel
        // An observer would keep the playback service bound for as long as the activity lives.
        assertEquals(0, playback.state.subscriptionCount.value)
    }

    @Test
    fun `playing again brings back a hidden mini player while the UI keeps it in sync`() = runTest {
        visibility.hide("old", 0)
        assertTrue(visibility.hidden.value)
        val job = launch { viewModel.keepMiniPlayerInSync() }
        advanceUntilIdle()

        playback.state.value = PlayerState(isPlaying = true)
        advanceUntilIdle()

        assertFalse(visibility.hidden.value)
        job.cancel()
        advanceUntilIdle()
        assertEquals(0, playback.state.subscriptionCount.value)
    }

    @Test
    fun `a hidden mini player stays hidden while the player reconnects after the background`() = runTest {
        val paused = PlayerState(spoken = SpokenEntry(bookId = 7, trackIndex = 0, title = "Book", author = "Author"))
        playback.state.value = paused
        playback.currentPositionMs = 5_025_000
        visibility.hide(paused.itemKey, playback.currentPositionMs)
        // Released in the background: the state stays, the position reads 0 until the controller is back.
        playback.connected.value = false
        playback.currentPositionMs = 0

        val job = launch { viewModel.keepMiniPlayerInSync() }
        advanceUntilIdle()
        assertTrue(visibility.hidden.value)

        playback.currentPositionMs = 5_025_000
        playback.connected.value = true
        advanceUntilIdle()
        assertTrue(visibility.hidden.value)
        job.cancel()
    }

    @Test
    fun `a hidden mini player comes back once the reconnected player stands elsewhere`() = runTest {
        val paused = PlayerState(spoken = SpokenEntry(bookId = 7, trackIndex = 0, title = "Book", author = "Author"))
        playback.state.value = paused
        playback.currentPositionMs = 5_025_000
        visibility.hide(paused.itemKey, playback.currentPositionMs)
        playback.connected.value = false
        playback.currentPositionMs = 0
        val job = launch { viewModel.keepMiniPlayerInSync() }
        advanceUntilIdle()

        // Played on the watch meanwhile.
        playback.currentPositionMs = 5_400_000
        playback.connected.value = true
        advanceUntilIdle()
        assertFalse(visibility.hidden.value)
        job.cancel()
    }
}
