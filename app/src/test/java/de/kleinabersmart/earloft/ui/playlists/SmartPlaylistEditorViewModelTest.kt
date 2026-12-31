package de.kleinabersmart.earloft.ui.playlists

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistRepository
import de.kleinabersmart.earloft.core.database.dao.MergeDao
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.download.DownloadEstimate
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.model.AgeMode
import de.kleinabersmart.earloft.core.model.SmartMatchMode
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import de.kleinabersmart.earloft.core.model.SmartPlaylistSummary
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject

/**
 * The editor of dynamic playlists: loading, templates, rules, saving, process death and the live preview; and the numbers of the
 * list of playlists ([SmartPlaylistListViewModel]).
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class SmartPlaylistEditorViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var repository: SmartPlaylistRepository
    @Inject lateinit var libraryRepository: LibraryRepository
    @Inject lateinit var downloadRepository: DownloadRepository
    @Inject @ApplicationScope lateinit var applicationScope: CoroutineScope
    @Inject lateinit var mergeDao: MergeDao
    @Inject lateinit var sourceDao: SourceDao

    @Before
    fun setUp() {
        hilt.inject()
    }

    private fun viewModel(id: Long?, state: SavedStateHandle = SavedStateHandle()) =
        SmartPlaylistEditorViewModel(id, repository, libraryRepository, downloadRepository, applicationScope, state)

    private suspend fun SmartPlaylistEditorViewModel.loaded(): SmartPlaylistDraft = awaitReal { draft.first { it != null }!! }

    private suspend fun SmartPlaylistEditorViewModel.saved(): Long? {
        val result = CompletableDeferred<Long?>()
        save { result.complete(it) }
        return awaitReal { result.await() }
    }

    @Test
    fun `a new playlist starts empty, takes a template and is saved`() = runTest {
        val editor = viewModel(null)
        val empty = editor.loaded()
        assertEquals(SmartPlaylistDraft(), empty)
        assertEquals(empty, editor.original.value)
        assertFalse(empty.canSave)

        editor.applyTemplate(SmartPlaylistTemplate.NEVER_PLAYED, "Never played")
        val draft = editor.draft.value!!
        assertEquals("Never played", draft.name)
        assertEquals(SmartPlaylistTemplate.NEVER_PLAYED.spec, draft.spec)
        assertNotEquals(editor.original.value, draft)
        // A typed name stays when another template is chosen.
        editor.setName("Mine")
        editor.applyTemplate(SmartPlaylistTemplate.NEW, "New additions")
        assertEquals("Mine", editor.draft.value!!.name)

        val id = editor.saved()!!
        assertEquals(SmartPlaylistTemplate.NEW.spec, repository.get(id)!!.spec)
        assertEquals("Mine", repository.get(id)!!.name)
        // Saved: leaving doesn't ask any more.
        assertEquals(editor.draft.value, editor.original.value)
    }

    @Test
    fun `rules are added, replaced and removed, and the playlist is updated`() = runTest {
        val id = repository.create("Faves", FAVORITES)
        val editor = viewModel(id)
        assertEquals(SmartPlaylistDraft("Faves", FAVORITES), editor.loaded())

        editor.putRule(null, SmartPlaylistRule.Year(1990, 1999))
        editor.putRule(0, SmartPlaylistRule.Favorite(false))
        editor.setMatchMode(SmartMatchMode.ANY)
        editor.setSort(SmartPlaylistSort.YEAR_DESC)
        editor.setLimit(50)
        val expected = SmartPlaylistSpec(
            matchMode = SmartMatchMode.ANY,
            rules = listOf(SmartPlaylistRule.Favorite(false), SmartPlaylistRule.Year(1990, 1999)),
            sort = SmartPlaylistSort.YEAR_DESC,
            limit = 50,
        )
        assertEquals(expected, editor.draft.value!!.spec)

        editor.removeRule(0)
        assertEquals(listOf(SmartPlaylistRule.Year(1990, 1999)), editor.draft.value!!.spec.rules)
        assertEquals(id, editor.saved())
        assertEquals(expected.copy(rules = listOf(SmartPlaylistRule.Year(1990, 1999))), repository.get(id)!!.spec)
    }

    @Test
    fun `without a rule or a limit, or without a name, it can't be saved`() = runTest {
        val editor = viewModel(null)
        editor.loaded()
        editor.setName("Empty")
        assertFalse(editor.draft.value!!.canSave)
        editor.setLimit(100)
        assertTrue(editor.draft.value!!.canSave)
        editor.setName("  ")
        assertFalse(editor.draft.value!!.canSave)
        // Nothing happens, no crash in the repository's checks.
        editor.save { error("must not be saved") }
        assertTrue(repository.getAll().isEmpty())
    }

    @Test
    fun `a second tap on save creates no second playlist`() = runTest {
        val editor = viewModel(null)
        editor.loaded()
        editor.applyTemplate(SmartPlaylistTemplate.NEW, "New additions")
        assertFalse(editor.saving.value)
        val second = CompletableDeferred<Long?>()

        val id = editor.run {
            val first = CompletableDeferred<Long?>()
            save { first.complete(it) }
            save { second.complete(it) }
            awaitReal { first.await() }
        }
        // Also once the first save is done (the page is still leaving).
        editor.save { second.complete(it) }
        // Everything the taps started in the app scope has finished.
        awaitReal { applicationScope.coroutineContext.job.children.toList().joinAll() }

        assertTrue(editor.saving.value)
        assertEquals(listOf(id), repository.getAll().map { it.id })
        assertFalse(second.isCompleted)
    }

    @Test
    fun `the draft and what it started from survive the end of the process`() = runTest {
        val id = repository.create("Faves", FAVORITES)
        val state = SavedStateHandle()
        val before = viewModel(id, state)
        before.loaded()
        before.putRule(null, SmartPlaylistRule.LastPlayed(AgeMode.OLDER_THAN_DAYS, 90))
        before.setName("Faves, older")

        // The playlist changes meanwhile; the restored editor keeps the user's draft instead of loading it again.
        repository.rename(id, "Elsewhere")
        val after = viewModel(id, SavedStateHandle(state.keys().associateWith { state.get<Any>(it) }))
        assertEquals(before.draft.value, after.draft.value)
        assertEquals(SmartPlaylistDraft("Faves", FAVORITES), after.original.value)
    }

    @Test
    fun `a playlist deleted meanwhile is missing, and saving it reports that`() = runTest {
        val id = repository.create("Faves", FAVORITES)
        repository.delete(id)
        val editor = viewModel(id)
        awaitReal { editor.missing.first { it } }
        assertNull(editor.draft.value)

        val other = repository.create("Other", FAVORITES)
        val open = viewModel(other)
        open.loaded()
        repository.delete(other)
        assertNull(open.saved())
    }

    @Test
    fun `removing the limit of a playlist kept up to date asks before saving`() = runTest {
        song("Liked", favorite = true, durationMs = 1_000, sourceType = SourceType.SUBSONIC, sizeBytes = 5_000_000)
        val limited = FAVORITES.copy(limit = 25)
        val id = repository.create("Faves", limited)
        repository.setKeepDownloaded(id, true)
        val editor = viewModel(id)
        editor.loaded()
        editor.setLimit(null)

        editor.save { error("must ask first") }
        assertEquals(DownloadEstimate(songCount = 1, bytes = 5_000_000), awaitReal { editor.keepConfirmation.first { it != null } })
        awaitReal { editor.saving.first { !it } }
        editor.answerKeepConfirmation(false) { error("must not be saved") }
        assertNull(editor.keepConfirmation.value)
        assertEquals(limited, repository.get(id)!!.spec)
        assertEquals(FAVORITES, editor.draft.value!!.spec)

        editor.save { error("must ask again") }
        awaitReal { editor.keepConfirmation.first { it != null } }
        awaitReal { editor.saving.first { !it } }
        val saved = CompletableDeferred<Long?>()
        editor.answerKeepConfirmation(true) { saved.complete(it) }
        assertEquals(id, awaitReal { saved.await() })
        assertNull(editor.keepConfirmation.value)
        assertEquals(FAVORITES, repository.get(id)!!.spec)
        assertTrue(repository.get(id)!!.keepDownloaded)
    }

    @Test
    fun `saving doesn't ask if the playlist isn't kept, had no limit or nothing is left to download`() = runTest {
        song("Here", favorite = true, durationMs = 1_000)
        val local = repository.create("Local", FAVORITES.copy(limit = 25))
        repository.setKeepDownloaded(local, true)
        suspend fun saveWithoutLimit(id: Long) = viewModel(id).run {
            loaded()
            setName("Renamed")
            setLimit(null)
            assertEquals(id, saved())
        }
        saveWithoutLimit(local)

        song("Liked", favorite = true, durationMs = 1_000, sourceType = SourceType.SUBSONIC, sizeBytes = 5_000_000)
        saveWithoutLimit(repository.create("Not kept", FAVORITES.copy(limit = 25)))
        saveWithoutLimit(repository.create("Never limited", FAVORITES).also { repository.setKeepDownloaded(it, true) })
    }

    @Test
    fun `the preview counts the songs of the draft`() = runTest {
        song("Liked", favorite = true, durationMs = 1_000)
        song("Other", favorite = false, durationMs = 2_000)
        val editor = viewModel(null)
        backgroundScope.launch(Dispatchers.Unconfined) { editor.preview.collect {} }
        editor.loaded()
        editor.putRule(null, SmartPlaylistRule.Favorite(true))
        assertEquals(SmartPlaylistSummary(1, 1_000), awaitReal { editor.preview.first { it != null } })
        editor.putRule(0, SmartPlaylistRule.Favorite(false))
        assertEquals(SmartPlaylistSummary(1, 2_000), awaitReal { editor.preview.first { it?.durationMs == 2_000L } })
        editor.removeRule(0)
        // Without a rule nothing is counted (the bottom bar asks for one instead).
        awaitReal { editor.preview.first { it == null } }
    }

    @Test
    fun `the list counts every playlist and a rename keeps the numbers`() = runTest {
        song("Liked", favorite = true, durationMs = 1_000)
        val faves = repository.create("Faves", FAVORITES)
        repository.create("Everything", SmartPlaylistSpec(limit = 10))
        val list = SmartPlaylistListViewModel(repository)
        backgroundScope.launch(Dispatchers.Unconfined) { list.playlists.collect {} }

        val counted = awaitReal { list.playlists.first { items -> items.size == 2 && items.all { it.summary != null } } }
        assertEquals(listOf("Everything" to 1, "Faves" to 1), counted.map { it.playlist.name to it.summary!!.songCount }.sortedBy { it.first })

        // The first list after the rename already has its numbers (before, every row went back to "counting").
        repository.rename(faves, "Liked songs")
        val renamed = awaitReal { list.playlists.first { items -> items.any { it.playlist.name == "Liked songs" } } }
        assertTrue(renamed.all { it.summary != null })

        // Changed rules are counted again.
        repository.update(faves, "Liked songs", SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(false))))
        awaitReal { list.playlists.first { items -> items.any { it.playlist.id == faves && it.summary?.songCount == 0 } } }
    }

    /** On the device unless [sourceType] says otherwise: there it can always play, whatever the test's network says. */
    private suspend fun song(title: String, favorite: Boolean, durationMs: Long, sourceType: SourceType = SourceType.LOCAL, sizeBytes: Long? = null) {
        val sourceId = if (sourceType == SourceType.LOCAL) "local" else "home"
        sourceDao.upsert(SourceEntity(sourceId, sourceType, sourceId))
        val albumId = mergeDao.insertAlbum(
            AlbumEntity(title = title, sortTitle = title, normTitle = title.lowercase(), albumArtistDisplay = "A", normAlbumArtist = "a"),
        )
        val songId = mergeDao.insertSong(
            SongEntity(
                albumId = albumId, title = title, normTitle = title.lowercase(), artistDisplay = "A", durationMs = durationMs,
                isFavorite = favorite, dateAdded = 0,
            ),
        )
        mergeDao.insertSongSource(
            SongSourceEntity(
                uid = "$sourceId:$songId", songId = songId, sourceId = sourceId, remoteId = "$songId", seenInGeneration = 1, sizeBytes = sizeBytes,
            ),
        )
    }

    private companion object {
        val FAVORITES = SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(true)))
    }
}
