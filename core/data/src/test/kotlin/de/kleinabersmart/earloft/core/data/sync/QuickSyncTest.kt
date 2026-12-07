package de.kleinabersmart.earloft.core.data.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.source.ServerAddressRecovery
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.datasource.RawArtist
import de.kleinabersmart.earloft.core.datasource.RawTrack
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
class QuickSyncTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var syncer: LibrarySyncer
    private lateinit var favorites: FavoritesRepository
    private val nd = FakeServer("nd", listOf(track("a", "First")))

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        syncer = db.librarySyncer()
        favorites = FavoritesRepository(db, db.libraryDao(), db.syncDao(), NoScheduler)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `new albums are added without a full scan`() = runTest {
        syncer.syncAdding(db, nd)
        nd.newTracks = listOf(track("b", "Second"))

        assertTrue(syncer.quickSync(nd))

        assertEquals(listOf("First", "Second"), titles())
        val lastFullSyncAt = db.sourceDao().get("nd")!!.lastFullSyncAt
        assertTrue(nd.lastSince < lastFullSyncAt)
    }

    @Test
    fun `quick sync never deletes and keeps the generation`() = runTest {
        syncer.syncAdding(db, nd)
        val before = db.sourceDao().get("nd")!!
        // "First" was replaced on the server (an empty library would only be removed after a second opinion, review P2).
        nd.tracks = listOf(track("b", "Second"))

        assertTrue(syncer.quickSync(nd))

        assertEquals(listOf("First"), titles())
        assertEquals(before.syncGeneration, db.sourceDao().get("nd")!!.syncGeneration)
        // The next full sync cleans up as usual.
        syncer.syncAdding(db, nd)
        assertEquals(listOf("Second"), titles())
    }

    @Test
    fun `quick sync needs a full sync first`() = runTest {
        nd.newTracks = listOf(track("b", "Second"))

        assertFalse(syncer.quickSync(nd))

        assertEquals(-1L, nd.lastSince)
        assertEquals(emptyList<String>(), titles())
    }

    @Test
    fun `sources without quick sync are skipped`() = runTest {
        assertFalse(syncer.quickSync(FakeLocalSource(emptyList())))
    }

    @Test
    fun `favorites changed by another client are picked up`() = runTest {
        nd.tracks = listOf(track("a", "First"), track("b", "Second"), track("c", "Third"))
        syncer.syncAdding(db, nd)

        nd.starred = mapOf("a" to 5_000L, "b" to 5_000L, "c" to 5_000L)
        assertTrue(syncer.quickSync(nd))
        assertEquals(listOf("First", "Second", "Third"), favoriteTitles())
        assertEquals(5_000L, db.syncDao().getSongSource("nd:a")!!.starredAt)
        assertEquals(0, db.syncDao().countActions())

        nd.starred = mapOf("a" to 5_000L, "b" to 5_000L)
        assertTrue(syncer.quickSync(nd))
        assertEquals(listOf("First", "Second"), favoriteTitles())
    }

    @Test
    fun `a favorites list that suddenly is empty is only adopted when a later one confirms it`() = runTest {
        // review6 X12: an account that lost access to the library answers with empty lists and no error.
        nd.tracks = listOf(track("a", "First"), track("b", "Second"), track("c", "Third"))
        syncer.syncAdding(db, nd)
        nd.starred = mapOf("a" to 5_000L, "b" to 5_000L, "c" to 5_000L)
        syncer.quickSync(nd)

        nd.starred = emptyMap()
        assertTrue(syncer.quickSync(nd))
        assertEquals(listOf("First", "Second", "Third"), favoriteTitles())
        assertEquals(0, db.syncDao().countActions())

        // A scan right after the first confirms nothing; one after the waiting time does.
        assertTrue(syncer.quickSync(nd))
        assertEquals(listOf("First", "Second", "Third"), favoriteTitles())
        val now = System.currentTimeMillis()
        guardPrefs().edit().putLong("stars:nd", now - SweepGuard.CONFIRM_AFTER_MS - 1).putLong("stars:nd.last_seen", now - 60_000).commit()
        assertTrue(syncer.quickSync(nd))
        assertEquals(emptyList<String>(), favoriteTitles())
    }

    @Test
    fun `starred albums and artists alone are protected as well`() = runTest {
        // review6 XN6: an account with no starred songs counted as nothing to lose.
        nd.tracks = listOf(track("a", "First").copy(albumRemoteId = "al1", artists = listOf(RawArtist("Sigur Rós", remoteId = "ar1"))))
        syncer.syncAdding(db, nd)
        nd.starredAlbums = mapOf("al1" to 5_000L)
        nd.starredArtists = mapOf("ar1" to 5_000L)
        assertTrue(syncer.quickSync(nd))
        assertEquals(1, favorites.favoriteAlbums().first().size)

        nd.starredAlbums = emptyMap()
        nd.starredArtists = emptyMap()
        assertTrue(syncer.quickSync(nd))

        assertEquals(1, favorites.favoriteAlbums().first().size)
        assertEquals(1, favorites.favoriteArtists().first().size)
        assertEquals(0, db.syncDao().countActions())
    }

    @Test
    fun `one album unstarred beside other favorites is adopted at once`() = runTest {
        nd.tracks = listOf(track("a", "First").copy(albumRemoteId = "al1"), track("b", "Second"), track("c", "Third"))
        syncer.syncAdding(db, nd)
        nd.starred = mapOf("b" to 5_000L, "c" to 5_000L)
        nd.starredAlbums = mapOf("al1" to 5_000L)
        assertTrue(syncer.quickSync(nd))
        assertEquals(1, favorites.favoriteAlbums().first().size)

        nd.starredAlbums = emptyMap()
        assertTrue(syncer.quickSync(nd))

        assertEquals(0, favorites.favoriteAlbums().first().size)
    }

    @Test
    fun `favorites are not adopted while the sweep of the server waits for its confirmation`() = runTest {
        nd.tracks = listOf(track("a", "First"), track("b", "Second"), track("c", "Third"))
        syncer.syncAdding(db, nd)
        nd.starred = mapOf("a" to 5_000L, "b" to 5_000L, "c" to 5_000L)
        syncer.quickSync(nd)
        guardPrefs().edit().putLong("server:nd", System.currentTimeMillis()).commit()

        nd.starred = mapOf("a" to 5_000L)
        assertTrue(syncer.quickSync(nd))

        assertEquals(listOf("First", "Second", "Third"), favoriteTitles())
    }

    @Test
    fun `unsent local favorite change wins over the server`() = runTest {
        nd.tracks = listOf(track("a", "First", starredAt = 1_000))
        syncer.syncAdding(db, nd)
        favorites.setFavorite(song().songId, false)

        nd.starred = mapOf("a" to 2_000L)
        syncer.quickSync(nd)

        assertFalse(song().isFavorite)
        assertEquals(listOf("false"), db.syncDao().getActions().map { it.payloadJson })
    }

    @Test
    fun `server playlists are synced as well`() = runTest {
        syncer.syncAdding(db, nd)
        nd.putPlaylist("Mix", listOf("a"))

        assertTrue(syncer.quickSync(nd))

        assertEquals(1, db.playlistDao().getBoundTo("nd").size)
    }

    @Test
    fun `an unreachable server changes nothing and is not reported as a failure`() = runTest {
        syncer.syncAdding(db, nd)
        nd.newTracks = listOf(track("b", "Second"))
        nd.failure = java.io.IOException("offline")

        assertFalse(syncer.quickSync(nd))

        assertEquals(listOf("First"), titles())
        assertTrue(syncer.failures.value.isEmpty())
    }

    @Test
    fun `looking for a new address doesn't hold up the syncs of other servers`() = runTest {
        val other = FakeServer("other", listOf(track("o", "Other")))
        val moved = FakeServer("nd", listOf(track("a", "First")))
        var otherRan = false
        lateinit var recovering: LibrarySyncer
        recovering = db.librarySyncer(
            addressRecovery = object : ServerAddressRecovery {
                override suspend fun recover(source: MusicDataSource): MusicDataSource? {
                    // Skipped if a sync holds the lock.
                    otherRan = recovering.quickSync(other)
                    return moved.takeIf { source === nd }
                }
            },
        )
        recovering.syncAdding(db, nd)
        recovering.syncAdding(db, other)
        nd.failure = java.io.IOException("offline")
        moved.newTracks = listOf(track("b", "Second"))

        assertTrue(recovering.quickSync(nd))

        assertTrue(otherRan)
        assertEquals(listOf("First", "Other", "Second"), titles())
    }

    private fun guardPrefs() = ApplicationProvider.getApplicationContext<android.content.Context>()
        .getSharedPreferences("sweep_guard", android.content.Context.MODE_PRIVATE)

    private suspend fun favoriteTitles() = db.libraryDao().observeSongRows().first().filter { it.isFavorite }.map { it.title }.sorted()

    private suspend fun titles() = db.libraryDao().observeSongRows().first().map { it.title }.sorted()

    private suspend fun song() = db.libraryDao().observeSongRows().first().single()

    private fun track(remoteId: String, title: String, starredAt: Long? = null) = RawTrack(
        remoteId = remoteId,
        title = title,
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
}
