package de.kleinabersmart.earloft.ui.playlists

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.repository.PlaylistRepository
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistRepository
import de.kleinabersmart.earloft.core.database.dao.MergeDao
import de.kleinabersmart.earloft.core.database.dao.SmartPlaylistDao
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.download.DownloadEstimate
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.testing.FakePlaybackConnection
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject

/** The page of a dynamic playlist: keeping it downloaded and up to date. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class SmartPlaylistViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var repository: SmartPlaylistRepository
    @Inject lateinit var playlistRepository: PlaylistRepository
    @Inject lateinit var favoritesRepository: FavoritesRepository
    @Inject lateinit var playbackConnection: FakePlaybackConnection
    @Inject lateinit var downloadRepository: DownloadRepository
    @Inject @ApplicationScope lateinit var applicationScope: CoroutineScope
    @Inject lateinit var mergeDao: MergeDao
    @Inject lateinit var sourceDao: SourceDao
    @Inject lateinit var smartPlaylistDao: SmartPlaylistDao

    @Before
    fun setUp() {
        hilt.inject()
    }

    private fun viewModel(id: Long) = SmartPlaylistViewModel(
        id, repository, playlistRepository, favoritesRepository, playbackConnection, downloadRepository, applicationScope, SavedStateHandle(),
    )

    private suspend fun awaitKept(id: Long, keep: Boolean) = awaitReal { repository.observe(id).first { it?.keepDownloaded == keep } }

    @Test
    fun `a playlist without a limit is kept only after asking with what it takes`() = runTest {
        song("A", sizeBytes = 5_000_000)
        song("B", sizeBytes = 7_000_000)
        val id = repository.create("Faves", FAVORITES)
        val page = viewModel(id)

        page.setKeepDownloaded(true)
        assertEquals(DownloadEstimate(songCount = 2, bytes = 12_000_000), awaitReal { page.keepConfirmation.first { it != null } })
        assertFalse(repository.get(id)!!.keepDownloaded)

        page.answerKeepConfirmation(false)
        assertNull(page.keepConfirmation.value)
        assertFalse(repository.get(id)!!.keepDownloaded)

        page.setKeepDownloaded(true)
        awaitReal { page.keepConfirmation.first { it != null } }
        page.answerKeepConfirmation(true)
        awaitKept(id, keep = true)
        assertNull(page.keepConfirmation.value)

        // Switching it off never asks.
        page.setKeepDownloaded(false)
        awaitKept(id, keep = false)
        assertNull(page.keepConfirmation.value)
    }

    @Test
    fun `a playlist with a limit is kept without asking`() = runTest {
        song("A", sizeBytes = 5_000_000)
        val id = repository.create("Faves", FAVORITES.copy(limit = 25))
        val page = viewModel(id)

        page.setKeepDownloaded(true)
        awaitKept(id, keep = true)
        assertNull(page.keepConfirmation.value)
    }

    @Test
    fun `the download status of a kept playlist counts the chosen songs, not the current matches`() = runTest {
        val chosen = song("A", sizeBytes = 5_000_000)
        val match = song("B", sizeBytes = 5_000_000)
        val id = repository.create("Faves", FAVORITES.copy(limit = 25))
        val page = viewModel(id)
        awaitReal { page.offline.first { it.songs.keys == setOf(chosen, match) } }

        repository.setKeepDownloaded(id, true)
        smartPlaylistDao.replaceSelection(id, listOf(chosen), selectedAt = 1)
        awaitReal { page.offline.first { it.songs.keys == setOf(chosen) } }
    }

    private suspend fun song(title: String, sizeBytes: Long): Long {
        sourceDao.upsert(SourceEntity("home", SourceType.SUBSONIC, "Home"))
        val albumId = mergeDao.insertAlbum(
            AlbumEntity(title = title, sortTitle = title, normTitle = title.lowercase(), albumArtistDisplay = "A", normAlbumArtist = "a"),
        )
        val songId = mergeDao.insertSong(
            SongEntity(
                albumId = albumId, title = title, normTitle = title.lowercase(), artistDisplay = "A", durationMs = 1_000,
                isFavorite = true, dateAdded = 0,
            ),
        )
        mergeDao.insertSongSource(
            SongSourceEntity(uid = "home:$songId", songId = songId, sourceId = "home", remoteId = "$songId", seenInGeneration = 1, sizeBytes = sizeBytes),
        )
        return songId
    }

    private companion object {
        val FAVORITES = SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(true)))
    }
}
