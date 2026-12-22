package de.kleinabersmart.earloft.core.data.mix

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistRepository
import de.kleinabersmart.earloft.core.data.source.MusicDataSources
import de.kleinabersmart.earloft.core.data.sync.FakeServer
import de.kleinabersmart.earloft.core.data.sync.librarySyncer
import de.kleinabersmart.earloft.core.data.sync.syncAdding
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.PlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.PlaylistEntryEntity
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.RawArtist
import de.kleinabersmart.earloft.core.datasource.RawTrack
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import javax.inject.Provider
import kotlin.random.Random

/** The mix from a genre ([MixSeed.Genre]) and a playlist ([MixSeed.Playlist]) against a real database. */
@RunWith(RobolectricTestRunner::class)
class MixRepositoryTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var mixes: MixRepository
    private val askedSources = mutableListOf<String>()
    private val jazz = (1..5).map { track("j$it", "Jazz $it", genre = "Jazz", year = 1955 + it) }
    private val rock = (1..40).map { track("r$it", "Rock $it", genre = "Rock", year = 2000 + it % 10) }

    // Two albums of one band: the limits per album and artist would let only eight of them in.
    private val metal = (1..20).map { track("m$it", "Metal $it", genre = "Metal", year = 1996, album = "Metal ${it % 2}", artist = "Band") }

    @Before
    fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        db.librarySyncer().syncAdding(db, FakeServer("nd", jazz + rock + metal))
        val sources = object : MusicDataSources {
            override suspend fun all(): List<MusicDataSource> = emptyList()

            override suspend fun get(sourceId: String): MusicDataSource? {
                askedSources += sourceId
                return null
            }
        }
        mixes = MixRepository(
            db.libraryDao(),
            LibraryRepository(db.libraryDao()),
            sources,
            db.playlistDao(),
            Provider<SmartPlaylistRepository> { error("No dynamic playlists in these tests") },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `a genre mix starts in the genre and takes all of it, whatever the spelling`() = runTest {
        repeat(5) { round ->
            val titles = mixes.mix(MixSeed.Genre("JAZZ"), Random(round)).map { it.title }

            assertTrue(titles.first(), titles.first().startsWith("Jazz"))
            assertTrue(titles.containsAll(jazz.map { it.title }))
        }
    }

    @Test
    // Real time: the server suggestions have a timeout, which the virtual clock of runTest would end at once.
    fun `a genre mix asks no server for suggestions, a song mix does`() = runBlocking {
        mixes.mix(MixSeed.Genre("Jazz"))
        assertEquals(emptyList<String>(), askedSources)

        val songId = db.libraryDao().getSongRowsOfGenre("jazz").first().songId
        mixes.mix(MixSeed.Song(songId))
        assertEquals(listOf("nd"), askedSources)
    }

    @Test
    fun `a genre of few albums fills the mix with all its songs before any other`() = runTest {
        val titles = mixes.mix(MixSeed.Genre("Metal"), Random(1)).map { it.title }

        assertEquals(MixRepository.MIX_SIZE, titles.size)
        assertEquals(20, titles.count { it.startsWith("Metal") })
    }

    @Test
    fun `a song mix keeps the limits per album and artist`() = runTest {
        val songId = db.libraryDao().getSongRowsOfGenre("metal").first().songId
        val titles = runBlocking { mixes.mix(MixSeed.Song(songId), Random(1)) }.map { it.title }

        assertTrue(titles.count { it.startsWith("Metal") } < 20)
    }

    @Test
    fun `an unknown genre gives no mix`() = runTest {
        assertEquals(emptyList<String>(), mixes.mix(MixSeed.Genre("Polka")).map { it.title })
    }

    @Test
    fun `a playlist mix starts with one of its songs and leans towards them`() = runTest {
        val dao = db.playlistDao()
        val playlistId = dao.insertPlaylist(PlaylistEntity(name = "Late night", updatedAt = 1))
        val jazzIds = db.libraryDao().getSongRowsOfGenre("jazz").map { it.songId }
        dao.insertEntries(jazzIds.mapIndexed { index, songId -> PlaylistEntryEntity(playlistId = playlistId, songId = songId, position = index) })

        repeat(5) { round ->
            val titles = mixes.mix(MixSeed.Playlist(playlistId), Random(round)).map { it.title }

            assertTrue(titles.first(), titles.first().startsWith("Jazz"))
            assertTrue(titles.toString(), titles.count { it.startsWith("Jazz") } >= 3)
        }
    }

    @Test
    fun `an empty or unknown playlist gives no mix`() = runTest {
        val playlistId = db.playlistDao().insertPlaylist(PlaylistEntity(name = "Empty", updatedAt = 1))

        assertEquals(emptyList<String>(), mixes.mix(MixSeed.Playlist(playlistId)).map { it.title })
        assertEquals(emptyList<String>(), mixes.mix(MixSeed.Playlist(playlistId + 1)).map { it.title })
    }

    // By default every song on its own album by its own artist, so the per-album and per-artist limits don't interfere.
    private fun track(
        remoteId: String,
        title: String,
        genre: String,
        year: Int,
        album: String = "Album $remoteId",
        artist: String = "Artist $remoteId",
    ) = RawTrack(
        remoteId = remoteId,
        title = title,
        artistDisplay = artist,
        artists = listOf(RawArtist(artist)),
        albumTitle = album,
        albumArtistDisplay = artist,
        albumArtists = listOf(RawArtist(artist)),
        trackNumber = 1,
        durationMs = 200_000,
        year = year,
        genre = genre,
        lastModified = 1,
    )
}
