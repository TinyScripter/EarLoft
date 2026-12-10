package de.kleinabersmart.earloft.core.data.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.RawArtist
import de.kleinabersmart.earloft.core.datasource.RawTrack
import de.kleinabersmart.earloft.core.model.SyncActionType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FavoritesSyncTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var syncer: LibrarySyncer
    private lateinit var favorites: FavoritesRepository
    private val scheduler = CountingScheduler()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        syncer = db.librarySyncer(scheduler)
        favorites = FavoritesRepository(db, db.libraryDao(), db.syncDao(), scheduler)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `server star becomes a favorite and unstarring removes it`() = runTest {
        syncer.syncAdding(db, source("nd", track("a", starredAt = 1_000)))
        assertTrue(song().isFavorite)

        syncer.syncAdding(db, source("nd", track("a", starredAt = null)))
        assertFalse(song().isFavorite)
    }

    @Test
    fun `server unstar is applied after a sent local star`() = runTest {
        val nd = source("nd", track("a"))
        syncer.syncAdding(db, nd)
        favorites.setFavorite(song().songId, true)
        assertTrue(db.syncQueueProcessor(nd).process())
        assertEquals(0, db.syncDao().countActions())

        // Unstarred again on the server: it returns the same track as in the first sync.
        syncer.syncAdding(db, nd)

        assertFalse(song().isFavorite)
        assertEquals(0, db.syncDao().countActions())
    }

    @Test
    fun `unsent local change wins over the server`() = runTest {
        syncer.syncAdding(db, source("nd", track("a", starredAt = 1_000)))
        favorites.setFavorite(song().songId, false)

        syncer.syncAdding(db, source("nd", track("a", starredAt = 2_000)))

        assertFalse(song().isFavorite)
        assertEquals(listOf("false"), db.syncDao().getActions().map { it.payloadJson })
    }

    @Test
    fun `starring and unstarring before sending sends nothing`() = runTest {
        syncer.syncAdding(db, source("nd", track("a")))
        val songId = song().songId

        favorites.setFavorite(songId, true)
        assertEquals(1, db.syncDao().countActions())
        favorites.setFavorite(songId, false)

        assertEquals(0, db.syncDao().countActions())
    }

    @Test
    fun `favorite goes to every server of the song`() = runTest {
        syncer.syncAdding(db, source("nd", track("a")))
        syncer.syncAdding(db, source("office", track("x")))

        favorites.setFavorite(song().songId, true)

        val actions = db.syncDao().getActions()
        assertEquals(setOf("nd:a", "office:x"), actions.map { it.targetKey }.toSet())
        assertTrue(actions.all { it.actionType == SyncActionType.SET_FAVORITE && it.payloadJson == "true" })
    }

    @Test
    fun `local favorite is kept and sent when a server adds the song`() = runTest {
        syncer.syncAdding(db, source("local", track("1")))
        favorites.setFavorite(song().songId, true)
        assertEquals(0, db.syncDao().countActions())
        val scheduledBefore = scheduler.calls

        syncer.syncAdding(db, source("nd", track("a")))

        assertTrue(song().isFavorite)
        assertEquals(listOf("nd:a"), db.syncDao().getActions().map { it.targetKey })
        assertTrue(scheduler.calls > scheduledBefore)
    }

    @Test
    fun `a file share neither changes the favorite nor is sent one`() = runTest {
        syncer.syncAdding(db, source("nd", track("a", starredAt = 1_000)))

        // A star from the share (it has none of its own) is ignored, and the share does not take the app's favorite.
        syncer.syncAdding(db, FakeFileShare("share", listOf(track("Music/a.flac", starredAt = null))))
        assertTrue(song().isFavorite)
        assertEquals(0, db.syncDao().countActions())

        favorites.setFavorite(song().songId, false)
        assertEquals(listOf("nd:a"), db.syncDao().getActions().map { it.targetKey })

        syncer.syncAdding(db, FakeFileShare("share", listOf(track("Music/a.flac", starredAt = 5_000).copy(lastModified = 2))))
        assertFalse(song().isFavorite)
        assertEquals(listOf("nd:a"), db.syncDao().getActions().map { it.targetKey })
    }

    @Test
    fun `star on one server is passed on to the others`() = runTest {
        syncer.syncAdding(db, source("nd", track("a")))
        syncer.syncAdding(db, source("office", track("x")))

        syncer.syncAdding(db, source("nd", track("a", starredAt = 5_000)))

        assertTrue(song().isFavorite)
        assertEquals(listOf("office:x"), db.syncDao().getActions().map { it.targetKey })
    }

    @Test
    fun `a source that splits off to its own song takes its star along`() = runTest {
        syncer.syncAdding(db, source("nd", track("a", starredAt = 1_000)))
        syncer.syncAdding(db, source("office", track("x", starredAt = 1_000)))
        assertTrue(song().isFavorite)

        // Retagged to "nd": the track is now a different song, its star on the server stays.
        syncer.syncAdding(db, source("nd", track("a", starredAt = 1_000).copy(title = "Hoppípolla (Live)", lastModified = 2)))

        val songs = db.libraryDao().observeSongRows().first()
        assertEquals(2, songs.size)
        assertTrue(songs.all { it.isFavorite })
    }

    private suspend fun song() = db.libraryDao().observeSongRows().first().single()

    private fun track(remoteId: String, starredAt: Long? = null) = RawTrack(
        remoteId = remoteId,
        title = "Hoppípolla",
        artistDisplay = "Sigur Rós",
        artists = listOf(RawArtist("Sigur Rós")),
        albumTitle = "Takk...",
        albumArtistDisplay = "Sigur Rós",
        albumArtists = listOf(RawArtist("Sigur Rós")),
        trackNumber = 3,
        durationMs = 270_000,
        year = 2005,
        lastModified = 1,
        starredAt = starredAt,
    )

    private fun source(sourceId: String, vararg tracks: RawTrack): MusicDataSource =
        if (sourceId == "local") FakeLocalSource(tracks.toList()) else FakeServer(sourceId, tracks.toList())

    private class CountingScheduler : SyncScheduler {
        var calls = 0
        override suspend fun enqueue() {
            calls++
        }
    }

}
