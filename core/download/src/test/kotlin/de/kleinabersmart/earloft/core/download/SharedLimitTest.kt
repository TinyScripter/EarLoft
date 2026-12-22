package de.kleinabersmart.earloft.core.download

import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.repository.CoverFiles
import de.kleinabersmart.earloft.core.data.smart.ServerReachability
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistAvailability
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistRepository
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.data.sync.SyncActivity
import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import de.kleinabersmart.earloft.core.model.DownloadPins
import de.kleinabersmart.earloft.core.model.DownloadState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The car's downloads under one limit (concept 18.8): the plan, the size estimates and the favorites' selection. */
@RunWith(RobolectricTestRunner::class)
class SharedLimitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var library: TestLibrary
    private lateinit var storage: DownloadStorage
    private lateinit var repository: DownloadRepository

    @Before
    fun setUp() = runTest {
        library = TestLibrary()
        storage = DownloadStorage(tempFolder.newFolder("downloads"))
        repository = DownloadRepository(
            database = library.db,
            downloadDao = library.db.downloadDao(),
            libraryDao = library.db.libraryDao(),
            playlistDao = library.db.playlistDao(),
            smartPlaylists = SmartPlaylistRepository(
                database = library.db,
                dao = library.db.smartPlaylistDao(),
                downloadDao = library.db.downloadDao(),
                availability = SmartPlaylistAvailability(
                    ApplicationProvider.getApplicationContext(),
                    LibrarySettings(ApplicationProvider.getApplicationContext()),
                    library.db.sourceDao(),
                    ServerReachability(),
                ),
                syncActivity = SyncActivity(),
            ),
            storage = storage,
            scheduler = RecordingScheduler(),
            coverFiles = CoverFiles(ApplicationProvider.getApplicationContext()),
            settings = DownloadSettings(ApplicationProvider.getApplicationContext()),
        )
        library.source("home")
    }

    @After
    fun tearDown() {
        library.close()
    }

    @Test
    fun `continue listening comes first, then the newest favorites up to the first that does not fit`() {
        val plan = planSharedLimit(
            episodes = listOf(SizedCandidate(1, 100), SizedCandidate(2, 100)),
            books = listOf(SizedCandidate(10, 900), SizedCandidate(11, 300)),
            songs = listOf(SizedCandidate(20, 200), SizedCandidate(21, 400), SizedCandidate(22, 10)),
            limitBytes = 1_000,
        )

        // The first book doesn't fit next to the episodes, the smaller second one does; the second song no longer fits, and the
        // small third one doesn't fill the gap: the newest favorites come complete.
        assertEquals(listOf(1L, 2L), plan.episodes)
        assertEquals(listOf(11L), plan.books)
        assertEquals(listOf(20L), plan.songs)
    }

    @Test
    fun `a book that turned out larger than estimated is not downloaded again once it had to go`() {
        // Two books of 12 hours: estimated 691 MB each at 128 kbit/s, really 1037 MB each at 192 kbit/s; the limit is 2 GB.
        val hours12 = 12 * 60 * 60 * 1000L
        val real = 1_036_800_000L
        val limit = 2 * BYTES_PER_GB
        fun plan(second: Long) = planSharedLimit(emptyList(), listOf(SizedCandidate(10, real), SizedCandidate(11, second)), emptyList(), limit)

        // Both fit as long as the second is estimated; finished, it doesn't.
        assertEquals(listOf(10L, 11L), plan(spokenBytes(hours12, files = 1, done = 0, doneBytes = 0)).books)
        val finished = SizedCandidate(11, spokenBytes(hours12, files = 1, done = 1, doneBytes = real))
        val dropped = plan(finished.bytes)
        assertEquals(listOf(10L), dropped.books)

        // Its size is remembered before its files go ...
        val learned = sizesToRemember(listOf(SizedCandidate(10, real), finished), dropped.bookIds, { real }, known = emptyMap())
        assertEquals(mapOf(11L to real), learned)
        // ... so the next plan, with its files gone, leaves it out instead of fetching it again.
        val again = spokenBytes(hours12, files = 1, done = 0, doneBytes = 0, knownBytes = learned.getValue(11))
        assertEquals(listOf(10L), plan(again).books)
        // Nothing new to remember then, and nothing for a candidate that never had a file.
        assertTrue(sizesToRemember(listOf(SizedCandidate(11, again)), emptySet(), { 0 }, learned).isEmpty())
        assertTrue(sizesToRemember(listOf(SizedCandidate(11, again)), emptySet(), { real }, learned).isEmpty())
    }

    @Test
    fun `the known sizes are kept and go with their candidates`() = runTest {
        val settings = SharedLimitSettings(ApplicationProvider.getApplicationContext(), java.util.Optional.empty())
        settings.updateKnownSizes(mapOf(1L to 100L, 2L to 200L), keep = setOf(1L, 2L))
        assertEquals(mapOf(1L to 100L, 2L to 200L), settings.knownSizes())

        settings.updateKnownSizes(mapOf(3L to 300L), keep = setOf(2L, 3L))
        assertEquals(mapOf(2L to 200L, 3L to 300L), settings.knownSizes())
        // The other settings stay untouched.
        assertEquals(SharedDownloadLimit.CAR.defaultGb, settings.choice.first().limitGb)
    }

    @Test
    fun `an area that is off leaves its room to the others`() {
        val plan = planSharedLimit(
            episodes = emptyList(),
            books = emptyList(),
            songs = listOf(SizedCandidate(20, 600), SizedCandidate(21, 400)),
            limitBytes = 1_000,
        )
        assertEquals(listOf(20L, 21L), plan.songs)
    }

    @Test
    fun `finished files count with their size, the rest is estimated`() {
        // One hour at 128 kbit/s.
        val hour = 60 * 60 * 1000L
        assertEquals(57_600_000L, spokenBytes(hour, files = 0, done = 0, doneBytes = 0))
        assertEquals(30_000_000L, spokenBytes(hour, files = 2, done = 2, doneBytes = 30_000_000))
        // Partly done: at least what is there.
        assertEquals(70_000_000L, spokenBytes(hour, files = 2, done = 1, doneBytes = 70_000_000))

        assertEquals(9_000_000L, songBytes(hour, sizeBytes = 9_000_000, bitRateKbps = 320))
        assertEquals(144_000_000L, songBytes(hour, sizeBytes = null, bitRateKbps = 320))
        assertEquals(144_000_000L, songBytes(hour, sizeBytes = 0, bitRateKbps = null))
    }

    @Test
    fun `favorites come newest first, the songs of a favorited album in their order`() = runTest {
        val album = library.album("Album")
        val first = library.song(album, "First", "home" to "a")
        val second = library.song(album, "Second", "home" to "b")
        val single = library.song(library.album("Other"), "Single", "home" to "c")
        library.song(library.album("Not liked"), "Not liked", "home" to "d")
        library.db.syncDao().setAlbumFavorite(album, true, 1)
        library.db.syncDao().setSongFavorite(single, true, 2)

        assertEquals(listOf(single, first, second), repository.favoritesNewestFirst().first().map { it.songId })
    }

    @Test
    fun `the selection downloads exactly what is chosen and excludes nothing`() = runTest {
        val album = library.album("Album")
        val kept = library.song(album, "Kept", "home" to "a")
        val dropped = library.song(album, "Dropped", "home" to "b")
        val added = library.song(album, "Added", "home" to "c")
        val dao = library.db.downloadDao()
        dao.insertIfAbsent(
            listOf(
                DownloadEntity(sourceUid = "home:a", songId = kept, state = DownloadState.DONE, pinnedBy = "favorites"),
                DownloadEntity(sourceUid = "home:b", songId = dropped, state = DownloadState.DONE, pinnedBy = DownloadPins.MANUAL),
            ),
        )

        repository.reconcileSelection(listOf(kept, added))

        assertEquals(setOf("home:a", "home:c"), dao.getAll().map { it.sourceUid }.toSet())
        assertTrue(dao.getExcluded(listOf(dropped)).isEmpty())

        // Chosen again later, it comes back: it was not excluded.
        repository.reconcileSelection(listOf(dropped))
        assertEquals(setOf("home:b"), dao.getAll().map { it.sourceUid }.toSet())
        assertTrue(repository.hasPending())
    }
}
