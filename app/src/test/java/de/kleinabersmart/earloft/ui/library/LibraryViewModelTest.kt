package de.kleinabersmart.earloft.ui.library

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.repository.AlbumColorRepository
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.repository.PlaylistRepository
import de.kleinabersmart.earloft.core.data.repository.ServerRepository
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.database.dao.MergeDao
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.testing.FakePlaybackConnection
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import de.kleinabersmart.earloft.core.ui.LoadState

/** The library tabs with their chips. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class LibraryViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var libraryRepository: LibraryRepository
    @Inject lateinit var serverRepository: ServerRepository
    @Inject lateinit var librarySettings: LibrarySettings
    @Inject lateinit var playlistRepository: PlaylistRepository
    @Inject lateinit var playback: FakePlaybackConnection
    @Inject lateinit var favoritesRepository: FavoritesRepository
    @Inject lateinit var albumColorRepository: AlbumColorRepository
    @Inject lateinit var mergeDao: MergeDao
    @Inject lateinit var sourceDao: SourceDao

    @Before
    fun setUp() {
        hilt.inject()
    }

    private suspend fun album(title: String, year: Int? = null): Long {
        val albumId = mergeDao.insertAlbum(
            AlbumEntity(title = title, sortTitle = title, normTitle = title.lowercase(), albumArtistDisplay = "A", normAlbumArtist = "a", year = year),
        )
        val songId = mergeDao.insertSong(
            SongEntity(albumId = albumId, title = "$title 1", normTitle = "$title 1", artistDisplay = "A", durationMs = 1_000, dateAdded = 0),
        )
        sourceDao.upsert(SourceEntity("home", SourceType.SUBSONIC, "Home"))
        mergeDao.insertSongSource(SongSourceEntity(uid = "home:$songId", songId = songId, sourceId = "home", remoteId = "$songId", seenInGeneration = 1))
        return albumId
    }

    @Test
    fun `with the favorites chip on after the end of the process, the albums wait for the favorites instead of showing none`() = runTest {
        // review5 P59: the albums came first and were filtered against no favorites; \"No matches\" flashed and the lists lost their place.
        val favorite = album("Favorite")
        album("Other")
        val favorites = MutableSharedFlow<Set<Long>>(replay = 1)
        val viewModel = LibraryViewModel(
            libraryRepository, serverRepository, librarySettings, playlistRepository, playback, favoritesRepository, albumColorRepository,
            SavedStateHandle(mapOf("favorites" to arrayListOf(FavoritesChip.ALBUMS.name))),
            favoriteAlbumIdsSource = favorites,
            favoriteArtistIdsSource = MutableSharedFlow(replay = 1),
        )
        val shown = CopyOnWriteArrayList<LoadState<List<*>>>()
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.albumsOfDecades.collect { shown += it } }
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.albums.collect {} }
        awaitReal { viewModel.albums.first { it is LoadState.Ready && it.value.size == 2 } }

        assertTrue("$shown", shown.all { it is LoadState.Loading })

        favorites.emit(setOf(favorite))
        val ready = awaitReal { viewModel.albumsOfDecades.first { it is LoadState.Ready } } as LoadState.Ready
        assertEquals(listOf(favorite), ready.value.map { it.id })
    }

    private fun viewModel(state: SavedStateHandle = SavedStateHandle()) = LibraryViewModel(
        libraryRepository, serverRepository, librarySettings, playlistRepository, playback, favoritesRepository, albumColorRepository,
        state, favoriteAlbumIdsSource = MutableSharedFlow(replay = 1), favoriteArtistIdsSource = MutableSharedFlow(replay = 1),
    )

    @Test
    fun `the chosen chips come back after a restart and the albums wait for them`() = runTest {
        // A3: kept in the saved state only, a restart (not just the end of the process) lost the decades and the favorites chip.
        val eighties = album("Eighties", year = 1984)
        album("Nineties", year = 1994)
        val before = viewModel()
        backgroundScope.launch(Dispatchers.Unconfined) { before.selectedDecades.collect {} }
        awaitReal { before.selectedDecades.first { it != null } }
        before.toggleDecade(1980)
        before.toggleFavoritesOnly(FavoritesChip.SONGS)
        awaitReal { librarySettings.libraryChips.first { it.decades == setOf(1980) && it.favorites == setOf("SONGS") } }

        // A new start: nothing in the saved state.
        val after = viewModel()
        val shown = CopyOnWriteArrayList<LoadState<List<*>>>()
        backgroundScope.launch(Dispatchers.Unconfined) { after.albumsOfDecades.collect { shown += it } }
        val ready = awaitReal { after.albumsOfDecades.first { it is LoadState.Ready } } as LoadState.Ready

        assertEquals(listOf(eighties), ready.value.map { it.id })
        // Never the unfiltered list first.
        assertTrue("$shown", shown.all { it !is LoadState.Ready || it.value.size == 1 })
        assertEquals(setOf(FavoritesChip.SONGS), after.favoritesOnly.value)
    }
}
