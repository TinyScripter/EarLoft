package de.kleinabersmart.earloft.core.download

import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.backup.MusicBackup
import de.kleinabersmart.earloft.core.data.backup.UserDataSnapshot
import de.kleinabersmart.earloft.core.data.repository.CoverFiles
import de.kleinabersmart.earloft.core.data.smart.ServerReachability
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistAvailability
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistRepository
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.data.sync.SyncActivity
import de.kleinabersmart.earloft.core.database.entity.AlbumArtistCrossRef
import de.kleinabersmart.earloft.core.database.entity.ArtistEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadExclusionEntity
import de.kleinabersmart.earloft.core.database.entity.PlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.PlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.PlaylistEntryEntity
import de.kleinabersmart.earloft.core.model.DownloadFailure
import de.kleinabersmart.earloft.core.model.DownloadPins
import de.kleinabersmart.earloft.core.model.DownloadState
import de.kleinabersmart.earloft.core.model.OfflineMark
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import de.kleinabersmart.earloft.core.model.SongOfflineState
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DownloadRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var library: TestLibrary
    private lateinit var storage: DownloadStorage
    private lateinit var scheduler: RecordingScheduler
    private lateinit var repository: DownloadRepository

    @Before
    fun setUp() = runTest {
        library = TestLibrary()
        storage = DownloadStorage(tempFolder.newFolder("downloads"))
        scheduler = RecordingScheduler()
        repository = repositoryFor(library)
        library.source("local", SourceType.LOCAL)
        library.source("home", priority = 0)
        library.source("office", priority = 5)
    }

    @After
    fun tearDown() {
        library.close()
    }

    private fun smartPlaylistsFor(library: TestLibrary) = SmartPlaylistRepository(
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
    )

    private fun repositoryFor(library: TestLibrary, smartPlaylists: SmartPlaylistRepository = smartPlaylistsFor(library)) = DownloadRepository(
        database = library.db,
        downloadDao = library.db.downloadDao(),
        libraryDao = library.db.libraryDao(),
        playlistDao = library.db.playlistDao(),
        smartPlaylists = smartPlaylists,
        storage = storage,
        scheduler = scheduler,
        coverFiles = CoverFiles(ApplicationProvider.getApplicationContext()),
        settings = DownloadSettings(ApplicationProvider.getApplicationContext()),
    )

    @Test
    fun `album download skips local songs and prefers the higher priority server`() = runTest {
        val albumId = library.album("Takk")
        val local = library.song(albumId, "Glósóli", "local" to "1", "home" to "a")
        val remote = library.song(albumId, "Hoppípolla", "home" to "b", "office" to "x")

        assertEquals(1, repository.downloadAlbum(albumId))

        val downloads = library.db.downloadDao().getAll()
        assertEquals(listOf("office:x"), downloads.map { it.sourceUid })
        assertEquals("album:$albumId", downloads.single().pinnedBy)
        assertEquals(1, scheduler.calls)

        val status = repository.albumStatus(albumId).first()
        assertEquals(SongOfflineState.LOCAL, status.songs.getValue(local).state)
        assertEquals(SongOfflineState.QUEUED, status.songs.getValue(remote).state)
        assertEquals(1, status.downloadableCount)
    }

    @Test
    fun `downloading again does not duplicate but retries failed songs`() = runTest {
        val albumId = library.album("Takk")
        val songId = library.song(albumId, "Sæglópur", "home" to "c")
        library.db.downloadDao().insertIfAbsent(listOf(DownloadEntity("home:c", songId, DownloadState.FAILED)))

        assertEquals(1, repository.downloadAlbum(albumId))
        assertEquals(DownloadState.QUEUED, library.db.downloadDao().get("home:c")!!.state)

        assertEquals(0, repository.downloadAlbum(albumId))
        assertEquals(1, library.db.downloadDao().getAll().size)
    }

    @Test
    fun `only what the user asks for starts at once, the automations wait behind a backoff`() = runTest {
        val albumId = library.album("Takk")
        library.song(albumId, "Glósóli", "home" to "a")
        val favorite = library.song(library.album("Kveikur"), "Ísjaki", "home" to "b")
        library.db.syncDao().setSongFavorite(favorite, true, 1)

        repository.reconcileFavoriteDownloads(enabled = true)
        assertEquals(1, scheduler.calls)
        assertEquals(0, scheduler.userCalls)

        repository.downloadAlbum(albumId)
        assertEquals(1, scheduler.userCalls)

        repository.retryFailed()
        assertEquals("nothing failed", 1, scheduler.userCalls)
        library.db.downloadDao().markRunning("home:a")
        library.db.downloadDao().markFailed("home:a", DownloadFailure.NETWORK)
        repository.retryFailed()
        assertEquals(2, scheduler.userCalls)
    }

    @Test
    fun `fully local album needs no download`() = runTest {
        val albumId = library.album("Ágætis byrjun")
        library.song(albumId, "Svefn-g-englar", "local" to "7")

        assertEquals(0, repository.downloadAlbum(albumId))
        assertEquals(0, scheduler.calls)
        assertTrue(repository.albumStatus(albumId).first().isFullyOffline)
    }

    @Test
    fun `removing an album deletes entries and files`() = runTest {
        val albumId = library.album("Takk")
        val songId = library.song(albumId, "Milanó", "home" to "d")
        val file = storage.fileFor("home:d", "audio/flac").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(10))
        }
        library.db.downloadDao().insertIfAbsent(
            listOf(DownloadEntity("home:d", songId, DownloadState.DONE, filePath = file.absolutePath, bytesTotal = 10)),
        )
        assertTrue(repository.albumStatus(albumId).first().isFullyOffline)

        repository.removeAlbum(albumId)

        assertFalse(file.exists())
        assertTrue(library.db.downloadDao().getAll().isEmpty())
        assertEquals(SongOfflineState.NONE, repository.albumStatus(albumId).first().songs.getValue(songId).state)
    }

    @Test
    fun `playlist download queues each song once and removing it deletes them`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        val b = library.song(albumId, "B", "home" to "b")
        val local = library.song(albumId, "C", "local" to "c")
        val playlistId = library.db.playlistDao().insertPlaylist(PlaylistEntity(name = "Mix", updatedAt = 0))
        library.db.playlistDao().insertEntries(
            listOf(a, b, a, local).mapIndexed { i, id -> PlaylistEntryEntity(playlistId = playlistId, songId = id, position = i) },
        )

        assertEquals(2, repository.downloadPlaylist(playlistId))
        assertEquals(setOf("home:a", "home:b"), library.db.downloadDao().getAll().map { it.sourceUid }.toSet())
        assertEquals("playlist:$playlistId", library.db.downloadDao().get("home:a")!!.pinnedBy)

        repository.removePlaylist(playlistId)
        assertTrue(library.db.downloadDao().getAll().isEmpty())
    }

    @Test
    fun `removing a playlist download does not exclude its favorites from automatic downloads`() = runTest {
        val albumId = library.album("Takk")
        val liked = library.song(albumId, "A", "home" to "a")
        val other = library.song(albumId, "B", "home" to "b")
        library.db.syncDao().setSongFavorite(liked, true, 1)
        val playlistId = library.db.playlistDao().insertPlaylist(PlaylistEntity(name = "Mix", updatedAt = 0))
        library.db.playlistDao().insertEntries(
            listOf(liked, other).mapIndexed { i, id -> PlaylistEntryEntity(playlistId = playlistId, songId = id, position = i) },
        )

        repository.reconcileFavoriteDownloads(enabled = true)
        repository.downloadPlaylist(playlistId)
        assertEquals("playlist:$playlistId", library.db.downloadDao().get("home:a")!!.pinnedBy)

        // review5 8.12: the favorite isn't deleted but goes back to its automation, only the other song goes.
        repository.removePlaylist(playlistId)
        assertEquals(listOf("home:a"), library.db.downloadDao().getAll().map { it.sourceUid })
        assertEquals("favorites", library.db.downloadDao().get("home:a")!!.pinnedBy)

        // With the automation off, the playlist takes it along.
        repository.downloadPlaylist(playlistId)
        repository.reconcileFavoriteDownloads(enabled = false)
        repository.removePlaylist(playlistId)
        assertTrue(library.db.downloadDao().getAll().isEmpty())

        // review5 P34: the playlist did not lock out the favorite, so the favorites automation brings it back.
        repository.reconcileFavoriteDownloads(enabled = true)
        assertEquals(listOf("home:a"), library.db.downloadDao().getAll().map { it.sourceUid })
        assertEquals("favorites", library.db.downloadDao().get("home:a")!!.pinnedBy)
    }

    @Test
    fun `removing a playlist download hands songs of automatic albums and servers back to them`() = runTest {
        val newest = library.album("Takk")
        val other = library.album("Valtari")
        val a = library.song(newest, "A", "home" to "a")
        val b = library.song(other, "B", "office" to "b")
        val c = library.song(other, "C", "home" to "c")
        val playlistId = library.db.playlistDao().insertPlaylist(PlaylistEntity(name = "Mix", updatedAt = 0))
        library.db.playlistDao().insertEntries(
            listOf(a, b, c).mapIndexed { i, id -> PlaylistEntryEntity(playlistId = playlistId, songId = id, position = i) },
        )
        repository.reconcileAlbumDownloads(listOf(newest), keepFavorites = false)
        repository.reconcileServerDownloads(setOf("office"))
        repository.downloadPlaylist(playlistId)

        repository.removePlaylist(playlistId)

        assertEquals(
            mapOf("home:a" to "auto-albums", "office:b" to "server:office"),
            library.db.downloadDao().getAll().associate { it.sourceUid to it.pinnedBy },
        )
    }

    @Test
    fun `a smart playlist download is a snapshot, removing it takes only what it fetched`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        val b = library.song(albumId, "B", "office" to "b")
        val local = library.song(albumId, "C", "local" to "c")
        val byHand = library.song(albumId, "D", "home" to "d")
        listOf(a, b, local).forEach { library.db.syncDao().setSongFavorite(it, true, 1) }
        val smartPlaylists = smartPlaylistsFor(library)
        val id = smartPlaylists.create("Favorites", SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(true))))
        val pin = "smart-playlist:$id"

        assertEquals(2, repository.downloadSmartPlaylist(id))
        assertEquals(mapOf("home:a" to pin, "office:b" to pin), library.db.downloadDao().getAll().associate { it.sourceUid to it.pinnedBy })

        // A song that no longer matches stays; one downloaded by hand keeps its own pin when it starts matching.
        library.db.syncDao().setSongFavorite(a, false, 2)
        repository.downloadSongs(listOf(byHand))
        library.db.syncDao().setSongFavorite(byHand, true, 3)
        assertEquals(0, repository.downloadSmartPlaylist(id))
        assertEquals(pin, library.db.downloadDao().get("home:a")!!.pinnedBy)
        assertEquals("manual", library.db.downloadDao().get("home:d")!!.pinnedBy)

        repository.removeSmartPlaylist(id)
        assertEquals(listOf("home:d"), library.db.downloadDao().getAll().map { it.sourceUid })
        // Not excluded: downloading by hand or an automation may fetch them again.
        assertTrue(library.db.downloadDao().getExcluded(listOf(a, b)).isEmpty())
    }

    @Test
    fun `an album or playlist downloaded after a smart playlist keeps its songs when the smart download goes`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        val b = library.song(library.album("Valtari"), "B", "home" to "b")
        val c = library.song(library.album("Kveikur"), "C", "home" to "c")
        listOf(a, b, c).forEach { library.db.syncDao().setSongFavorite(it, true, 1) }
        val id = smartPlaylistsFor(library).create("Favorites", SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(true))))
        val playlistId = library.db.playlistDao().insertPlaylist(PlaylistEntity(name = "Mix", updatedAt = 0))
        library.db.playlistDao().insertEntries(listOf(PlaylistEntryEntity(playlistId = playlistId, songId = b, position = 0)))
        repository.downloadSmartPlaylist(id)

        // The album and the playlist come later; their songs were already there.
        assertEquals(0, repository.downloadAlbum(albumId))
        assertEquals(0, repository.downloadPlaylist(playlistId))
        assertEquals("album:$albumId", library.db.downloadDao().get("home:a")!!.pinnedBy)
        assertEquals("playlist:$playlistId", library.db.downloadDao().get("home:b")!!.pinnedBy)

        repository.removeSmartPlaylist(id)

        assertEquals(setOf("home:a", "home:b"), library.db.downloadDao().getAll().map { it.sourceUid }.toSet())
    }

    @Test
    fun `a song two smart playlists downloaded goes back to the other one, if it still matches`() = runTest {
        val albumId = library.album("Takk")
        val both = library.song(albumId, "Both", "home" to "a")
        val onlyFavorite = library.song(albumId, "Only favorite", "home" to "b")
        val onlyPlayed = library.song(albumId, "Only played", "home" to "c")
        val unliked = library.song(albumId, "Favorite no more", "home" to "d")
        listOf(both, onlyFavorite, unliked).forEach { library.db.syncDao().setSongFavorite(it, true, 1) }
        library.db.backupDao().insertPlayEvents(listOf(both, onlyPlayed, unliked).map { PlayEventEntity(songId = it, playedAt = 1, listenedMs = 1_000) })
        val smartPlaylists = smartPlaylistsFor(library)
        val favorites = smartPlaylists.create("Favorites", SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(true))))
        val played = smartPlaylists.create("Played", SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(1, null))))
        // Matches "Only played" too, but holds no download.
        smartPlaylists.create("Not downloaded", SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(1, null))))
        repository.downloadSmartPlaylist(favorites)

        // The later download takes the shared songs over.
        assertEquals(1, repository.downloadSmartPlaylist(played))
        val favoritesPin = "smart-playlist:$favorites"
        val playedPin = "smart-playlist:$played"
        assertEquals(
            mapOf("home:a" to playedPin, "home:b" to favoritesPin, "home:c" to playedPin, "home:d" to playedPin),
            library.db.downloadDao().getAll().associate { it.sourceUid to it.pinnedBy },
        )

        library.db.syncDao().setSongFavorite(unliked, false, 2)
        repository.removeSmartPlaylist(played)

        // "Favorites" keeps what it still matches; the rest goes.
        assertEquals(
            mapOf("home:a" to favoritesPin, "home:b" to favoritesPin),
            library.db.downloadDao().getAll().associate { it.sourceUid to it.pinnedBy },
        )
    }

    @Test
    fun `a smart playlist in random order is not downloaded`() = runTest {
        val albumId = library.album("Takk")
        library.db.syncDao().setSongFavorite(library.song(albumId, "A", "home" to "a"), true, 1)
        val smartPlaylists = smartPlaylistsFor(library)
        val id = smartPlaylists.create(
            "Random",
            SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(true)), sort = SmartPlaylistSort.RANDOM),
        )

        assertEquals(0, repository.downloadSmartPlaylist(id))
        assertTrue(library.db.downloadDao().getAll().isEmpty())
    }

    @Test
    fun `deleting a smart playlist keeps its downloads as manual ones`() = runTest {
        val albumId = library.album("Takk")
        library.db.syncDao().setSongFavorite(library.song(albumId, "A", "home" to "a"), true, 1)
        val smartPlaylists = smartPlaylistsFor(library)
        val id = smartPlaylists.create("Favorites", SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(true))))
        repository.downloadSmartPlaylist(id)

        smartPlaylists.delete(id)

        assertEquals("manual", library.db.downloadDao().get("home:a")!!.pinnedBy)
        assertEquals(null, smartPlaylists.get(id))
    }

    @Test
    fun `song statuses combine local songs and downloads`() = runTest {
        val albumId = library.album("Takk")
        val local = library.song(albumId, "A", "local" to "a", "home" to "a")
        val queued = library.song(albumId, "B", "home" to "b")
        val streamOnly = library.song(albumId, "C", "home" to "c")
        repository.downloadSongs(listOf(queued))

        val lookup = repository.songStatuses().first()

        assertEquals(SongOfflineState.LOCAL, lookup[local].state)
        assertEquals(SongOfflineState.QUEUED, lookup[queued].state)
        assertEquals(SongOfflineState.NONE, lookup[streamOnly].state)
        assertEquals(1, lookup.statusOf(listOf(local, queued, streamOnly, queued)).pendingCount)
    }

    @Test
    fun `album marks count local songs as present but need a download`() = runTest {
        val full = library.album("Takk")
        library.song(full, "A", "local" to "a")
        val fullRemote = library.song(full, "B", "home" to "b")
        val partial = library.album("Kveikur")
        val partialDone = library.song(partial, "C", "home" to "c")
        library.song(partial, "D", "home" to "d")
        val pending = library.album("Valtari")
        library.song(pending, "E", "home" to "e")
        val failed = library.album("Med sud")
        val failedSong = library.song(failed, "F", "home" to "f")
        val onlyLocal = library.album("( )")
        library.song(onlyLocal, "G", "local" to "g")
        val untouched = library.album("Heima")
        library.song(untouched, "H", "home" to "h")
        library.db.downloadDao().insertIfAbsent(
            listOf(
                DownloadEntity("home:b", fullRemote, DownloadState.DONE),
                DownloadEntity("home:c", partialDone, DownloadState.DONE),
                DownloadEntity("home:f", failedSong, DownloadState.FAILED),
            ),
        )
        repository.downloadAlbum(pending)

        val marks = repository.albumMarks().first()

        assertEquals(
            mapOf(full to OfflineMark.DONE, partial to OfflineMark.PARTIAL, pending to OfflineMark.PENDING, failed to OfflineMark.FAILED),
            marks,
        )
    }

    @Test
    fun `favorites are downloaded automatically and dropped when unstarred`() = runTest {
        val albumId = library.album("Takk")
        val liked = library.song(albumId, "A", "home" to "a")
        library.song(albumId, "B", "home" to "b")
        library.db.syncDao().setSongFavorite(liked, true, 1)

        repository.reconcileFavoriteDownloads(enabled = true)
        assertEquals("favorites", library.db.downloadDao().get("home:a")!!.pinnedBy)
        assertEquals(1, library.db.downloadDao().getAll().size)
        assertEquals(1, scheduler.calls)

        // Unchanged: nothing new, no new job.
        repository.reconcileFavoriteDownloads(enabled = true)
        assertEquals(1, scheduler.calls)

        library.db.syncDao().setSongFavorite(liked, false, 2)
        repository.reconcileFavoriteDownloads(enabled = true)
        assertTrue(library.db.downloadDao().getAll().isEmpty())
    }

    @Test
    fun `a favorite whose download was removed on the old device is not downloaded again on the new one`() = runTest {
        val albumId = library.album("Takk")
        val removed = library.song(albumId, "A", "home" to "a")
        val kept = library.song(albumId, "B", "home" to "b")
        library.db.syncDao().setSongFavorite(removed, true, 1)
        library.db.syncDao().setSongFavorite(kept, true, 1)
        repository.reconcileFavoriteDownloads(enabled = true)
        repository.removeSongs(listOf(removed))
        val saved = UserDataSnapshot.ofMain(
            emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), downloadExclusions = library.db.backupDao().downloadExclusions(),
        )

        val newDevice = TestLibrary()
        try {
            newDevice.source("home")
            // The sync creates the songs in another order, i.e. with other ids; the server keeps both as favorites.
            val newAlbum = newDevice.album("Takk")
            val keptHere = newDevice.song(newAlbum, "B", "home" to "b")
            val removedHere = newDevice.song(newAlbum, "A", "home" to "a")
            newDevice.db.syncDao().setSongFavorite(keptHere, true, 1)
            newDevice.db.syncDao().setSongFavorite(removedHere, true, 1)
            val music = MusicBackup(newDevice.db.backupDao(), newDevice.db.playlistDao(), newDevice.db.syncDao(), newDevice.db.smartPlaylistDao())
            assertTrue(music.applyDownloadExclusions(saved.downloadExclusions.values).isEmpty())

            repositoryFor(newDevice).reconcileFavoriteDownloads(enabled = true)
            assertEquals(listOf("home:b"), newDevice.db.downloadDao().getAll().map { it.sourceUid })
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `a song queued by an automation just before its backed-up exclusion arrived is dropped at the next reconcile`() = runTest {
        // The sync brings the songs in steps; the favorites automation may queue one before the backup's exclusion is applied.
        val albumId = library.album("Takk")
        val removed = library.song(albumId, "A", "home" to "a")
        val kept = library.song(albumId, "B", "home" to "b")
        val manual = library.song(albumId, "C", "home" to "c")
        listOf(removed, kept).forEach { library.db.syncDao().setSongFavorite(it, true, 1) }
        repository.reconcileFavoriteDownloads(enabled = true)
        repository.downloadSongs(listOf(manual))
        library.db.downloadDao().exclude(listOf(DownloadExclusionEntity(removed, 1), DownloadExclusionEntity(manual, 1)))

        repository.reconcileFavoriteDownloads(enabled = true)

        // A song the user downloads themselves is no automation's business.
        assertEquals(listOf("home:b", "home:c"), library.db.downloadDao().getAll().map { it.sourceUid }.sorted())
    }

    @Test
    fun `a favorite album is downloaded whole and dropped when unstarred, its favorite songs stay`() = runTest {
        val albumId = library.album("Takk")
        val liked = library.song(albumId, "A", "home" to "a")
        library.song(albumId, "B", "home" to "b")
        library.song(library.album("Other"), "C", "home" to "c")
        library.db.syncDao().setAlbumFavorite(albumId, true, 1)

        repository.reconcileFavoriteDownloads(enabled = true)
        assertEquals(setOf("home:a", "home:b"), library.db.downloadDao().getAll().map { it.sourceUid }.toSet())

        library.db.syncDao().setSongFavorite(liked, true, 2)
        library.db.syncDao().setAlbumFavorite(albumId, false, 3)
        repository.reconcileFavoriteDownloads(enabled = true)
        assertEquals(listOf("home:a"), library.db.downloadDao().getAll().map { it.sourceUid })
    }

    @Test
    fun `favorite artists are downloaded only when switched on`() = runTest {
        val albumId = library.album("Takk")
        library.song(albumId, "A", "home" to "a")
        val artistId = library.db.mergeDao().insertArtist(ArtistEntity(name = "Sigur Rós", sortName = "Sigur Rós", normName = "sigur ros"))
        library.db.mergeDao().insertAlbumArtist(AlbumArtistCrossRef(albumId, artistId, 0))
        library.db.syncDao().setArtistFavorite(artistId, true, 1)

        repository.reconcileFavoriteDownloads(enabled = true, withArtists = false)
        assertTrue(library.db.downloadDao().getAll().isEmpty())

        repository.reconcileFavoriteDownloads(enabled = true, withArtists = true)
        assertEquals(listOf("home:a"), library.db.downloadDao().getAll().map { it.sourceUid })

        // Off again: what was only downloaded because of the artist goes away.
        repository.reconcileFavoriteDownloads(enabled = true, withArtists = false)
        assertTrue(library.db.downloadDao().getAll().isEmpty())
    }

    @Test
    fun `a removed favorite stays removed until it is downloaded by hand`() = runTest {
        val albumId = library.album("Takk")
        val liked = library.song(albumId, "A", "home" to "a")
        val other = library.song(albumId, "B", "home" to "b")
        library.db.syncDao().setSongFavorite(liked, true, 1)
        library.db.syncDao().setSongFavorite(other, true, 1)
        repository.reconcileFavoriteDownloads(enabled = true)

        repository.removeSongs(listOf(liked))
        repository.reconcileFavoriteDownloads(enabled = true)
        repository.reconcileServerDownloads(setOf("home"))

        // Neither the favorites nor a whole server bring it back; the other favorite is untouched.
        assertEquals(listOf("home:b"), library.db.downloadDao().getAll().map { it.sourceUid })

        // Downloaded by hand it is wanted again: if that file goes some other way (e.g. its source vanished), the
        // automation looks after it as before.
        assertEquals(1, repository.downloadSongs(listOf(liked)))
        assertEquals("manual", library.db.downloadDao().get("home:a")!!.pinnedBy)
        library.db.downloadDao().delete(listOf("home:a"))
        repository.reconcileFavoriteDownloads(enabled = true)
        assertEquals("favorites", library.db.downloadDao().get("home:a")!!.pinnedBy)
    }

    @Test
    fun `removing everything keeps the automations away, their own cleanup does not`() = runTest {
        val albumId = library.album("Takk")
        val liked = library.song(albumId, "A", "home" to "a")
        library.db.syncDao().setSongFavorite(liked, true, 1)
        repository.reconcileFavoriteDownloads(enabled = true)

        // Unstarred and starred again: the automation removed it itself, so it comes back.
        library.db.syncDao().setSongFavorite(liked, false, 2)
        repository.reconcileFavoriteDownloads(enabled = true)
        library.db.syncDao().setSongFavorite(liked, true, 3)
        repository.reconcileFavoriteDownloads(enabled = true)
        assertEquals(listOf("home:a"), library.db.downloadDao().getAll().map { it.sourceUid })

        repository.removeAll()
        repository.reconcileFavoriteDownloads(enabled = true)
        assertTrue(library.db.downloadDao().getAll().isEmpty())
    }

    @Test
    fun `a manual download keeps a song that was fetched as favorite`() = runTest {
        val albumId = library.album("Takk")
        val liked = library.song(albumId, "A", "home" to "a")
        library.db.syncDao().setSongFavorite(liked, true, 1)
        repository.reconcileFavoriteDownloads(enabled = true)

        repository.downloadAlbum(albumId)
        library.db.syncDao().setSongFavorite(liked, false, 2)
        repository.reconcileFavoriteDownloads(enabled = true)

        assertEquals("album:$albumId", library.db.downloadDao().get("home:a")!!.pinnedBy)
    }

    @Test
    fun `switching the automatic downloads off keeps the files`() = runTest {
        val albumId = library.album("Takk")
        val liked = library.song(albumId, "A", "home" to "a")
        library.db.syncDao().setSongFavorite(liked, true, 1)
        repository.reconcileFavoriteDownloads(enabled = true)

        repository.reconcileFavoriteDownloads(enabled = false)
        library.db.syncDao().setSongFavorite(liked, false, 2)
        repository.reconcileFavoriteDownloads(enabled = false)

        assertEquals("manual", library.db.downloadDao().get("home:a")!!.pinnedBy)
    }

    @Test
    fun `failed favorite downloads are not retried on every reconcile`() = runTest {
        val albumId = library.album("Takk")
        val liked = library.song(albumId, "A", "home" to "a")
        library.db.syncDao().setSongFavorite(liked, true, 1)
        library.db.downloadDao().insertIfAbsent(listOf(DownloadEntity("home:a", liked, DownloadState.FAILED, pinnedBy = "favorites")))

        repository.reconcileFavoriteDownloads(enabled = true)

        assertEquals(DownloadState.FAILED, library.db.downloadDao().get("home:a")!!.state)
        assertEquals(0, scheduler.calls)
    }

    @Test
    fun `a fully downloaded server queues all its songs except local ones`() = runTest {
        val albumId = library.album("Takk")
        library.song(albumId, "A", "home" to "a")
        library.song(albumId, "B", "local" to "b", "home" to "b")
        library.song(albumId, "C", "office" to "c")

        repository.reconcileServerDownloads(setOf("home"))

        assertEquals(listOf("home:a"), library.db.downloadDao().getAll().map { it.sourceUid })
        assertEquals("server:home", library.db.downloadDao().get("home:a")!!.pinnedBy)
        assertEquals(1, scheduler.calls)

        // A new song after a sync is added, existing ones don't trigger another job.
        library.song(albumId, "D", "home" to "d")
        repository.reconcileServerDownloads(setOf("home"))
        assertEquals(setOf("home:a", "home:d"), library.db.downloadDao().getAll().map { it.sourceUid }.toSet())
        assertEquals(2, scheduler.calls)
    }

    @Test
    fun `a fully downloaded server takes over favorites and keeps them when unstarred`() = runTest {
        val albumId = library.album("Takk")
        val liked = library.song(albumId, "A", "home" to "a")
        library.db.syncDao().setSongFavorite(liked, true, 1)
        repository.reconcileFavoriteDownloads(enabled = true)

        repository.reconcileServerDownloads(setOf("home"))
        library.db.syncDao().setSongFavorite(liked, false, 2)
        repository.reconcileFavoriteDownloads(enabled = true)

        assertEquals("server:home", library.db.downloadDao().get("home:a")!!.pinnedBy)
    }

    @Test
    fun `switching a server off keeps its files as manual downloads`() = runTest {
        val albumId = library.album("Takk")
        library.song(albumId, "A", "home" to "a")
        library.song(albumId, "B", "office" to "b")
        repository.reconcileServerDownloads(setOf("home", "office"))

        repository.reconcileServerDownloads(setOf("office"))

        assertEquals("manual", library.db.downloadDao().get("home:a")!!.pinnedBy)
        assertEquals("server:office", library.db.downloadDao().get("office:b")!!.pinnedBy)
    }

    @Test
    fun `the newest server albums are downloaded and give way to newer ones`() = runTest {
        val old = library.album("Old")
        library.song(old, "A", "home" to "a", dateAdded = 1)
        val middle = library.album("Middle")
        library.song(middle, "B", "home" to "b", dateAdded = 2)
        // Already on the device: doesn't count among the newest albums to download.
        val onDevice = library.album("On device")
        library.song(onDevice, "C", "local" to "c", "home" to "c", dateAdded = 3)

        val first = repository.autoAlbumIds(newest = 2, mostPlayed = 0).first()
        assertEquals(listOf(middle, old), first)
        repository.reconcileAlbumDownloads(first, keepFavorites = false)
        assertEquals(setOf("home:a", "home:b"), library.db.downloadDao().getAll().map { it.sourceUid }.toSet())
        assertEquals("auto-albums", library.db.downloadDao().get("home:a")!!.pinnedBy)

        val newer = library.album("Newer")
        library.song(newer, "D", "home" to "d", dateAdded = 4)
        val second = repository.autoAlbumIds(newest = 2, mostPlayed = 0).first()
        assertEquals(listOf(newer, middle), second)
        repository.reconcileAlbumDownloads(second, keepFavorites = false)
        assertEquals(setOf("home:b", "home:d"), library.db.downloadDao().getAll().map { it.sourceUid }.toSet())
    }

    @Test
    fun `switching a server off keeps its automatic album downloads`() = runTest {
        val homeAlbum = library.album("Home")
        library.song(homeAlbum, "A", "home" to "a", dateAdded = 1)
        val officeAlbum = library.album("Office")
        library.song(officeAlbum, "B", "office" to "b", dateAdded = 2)
        repository.reconcileAlbumDownloads(repository.autoAlbumIds(newest = 2, mostPlayed = 0).first(), keepFavorites = false)

        library.db.sourceDao().setEnabled("home", false)
        val albumIds = repository.autoAlbumIds(newest = 2, mostPlayed = 0).first()
        assertEquals(listOf(officeAlbum), albumIds)
        repository.reconcileAlbumDownloads(albumIds, keepFavorites = false)

        assertEquals(setOf("home:a", "office:b"), library.db.downloadDao().getAll().map { it.sourceUid }.toSet())
        assertEquals("auto-albums", library.db.downloadDao().get("home:a")!!.pinnedBy)

        // Switched on again and dropped out of the selection in the meantime: then the download goes as usual.
        library.db.sourceDao().setEnabled("home", true)
        repository.reconcileAlbumDownloads(listOf(officeAlbum), keepFavorites = false)
        assertEquals(listOf("office:b"), library.db.downloadDao().getAll().map { it.sourceUid })
    }

    @Test
    fun `most played albums need enough plays and hand favorites back when they drop out`() = runTest {
        val loved = library.album("Loved")
        val liked = library.song(loved, "A", "home" to "a")
        library.song(loved, "B", "home" to "b")
        val rare = library.album("Rare")
        val rareSong = library.song(rare, "C", "home" to "c")
        val now = System.currentTimeMillis()
        library.db.backupDao().insertPlayEvents(
            List(3) { PlayEventEntity(songId = liked, playedAt = now - it, listenedMs = 1_000) } +
                List(2) { PlayEventEntity(songId = rareSong, playedAt = now - it, listenedMs = 1_000) },
        )
        library.db.syncDao().setSongFavorite(liked, true, 1)

        val albumIds = repository.autoAlbumIds(newest = 0, mostPlayed = 10).first()
        assertEquals(listOf(loved), albumIds)
        repository.reconcileAlbumDownloads(albumIds, keepFavorites = true)
        assertEquals("auto-albums", library.db.downloadDao().get("home:a")!!.pinnedBy)

        repository.reconcileAlbumDownloads(emptyList(), keepFavorites = true)
        assertEquals(listOf("home:a"), library.db.downloadDao().getAll().map { it.sourceUid })
        assertEquals("favorites", library.db.downloadDao().get("home:a")!!.pinnedBy)
    }

    @Test
    fun `switching off both album rules hands favorites back and keeps the rest as manual`() = runTest {
        val albumId = library.album("Takk")
        val liked = library.song(albumId, "A", "home" to "a")
        library.song(albumId, "B", "home" to "b")
        library.db.syncDao().setSongFavorite(liked, true, 1)
        repository.reconcileAlbumDownloads(listOf(albumId), keepFavorites = true)
        assertEquals("auto-albums", library.db.downloadDao().get("home:a")!!.pinnedBy)

        repository.reconcileAlbumDownloads(null, keepFavorites = true)

        assertEquals("favorites", library.db.downloadDao().get("home:a")!!.pinnedBy)
        assertEquals("manual", library.db.downloadDao().get("home:b")!!.pinnedBy)
    }

    @Test
    fun `automatic album downloads give way to whole servers and stay when switched off`() = runTest {
        val albumId = library.album("Takk")
        library.song(albumId, "A", "home" to "a")
        library.song(albumId, "B", "office" to "b")
        assertEquals(null, repository.autoAlbumIds(newest = 0, mostPlayed = 0).first())
        repository.reconcileAlbumDownloads(listOf(albumId), keepFavorites = false)

        repository.reconcileServerDownloads(setOf("home"))
        assertEquals("server:home", library.db.downloadDao().get("home:a")!!.pinnedBy)

        repository.reconcileAlbumDownloads(null, keepFavorites = false)
        assertEquals("manual", library.db.downloadDao().get("office:b")!!.pinnedBy)
        assertEquals("server:home", library.db.downloadDao().get("home:a")!!.pinnedBy)
    }

    @Test
    fun `files of removed song sources are cleaned up`() = runTest {
        val albumId = library.album("Takk")
        val songId = library.song(albumId, "Gong", "home" to "e")
        val file = storage.fileFor("home:e", "audio/flac").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(10))
            // A just-finished file would stay (its path may not be in the database yet).
            setLastModified(System.currentTimeMillis() - 2 * DownloadStorage.FRESH_FILE_MS)
        }
        val fresh = storage.fileFor("home:f", "audio/flac").apply { writeBytes(ByteArray(10)) }
        library.db.downloadDao().insertIfAbsent(
            listOf(DownloadEntity("home:e", songId, DownloadState.DONE, filePath = file.absolutePath)),
        )

        library.db.sourceDao().delete("home")
        DownloadFileJanitor(library.db.downloadDao(), storage, scheduler).onSongSourcesRemoved()

        assertTrue(library.db.downloadDao().getAll().isEmpty())
        assertFalse(file.exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun `music limit downloads favorites before a whole server and drops what no longer fits`() = runTest {
        val settings = DownloadSettings(ApplicationProvider.getApplicationContext())
        try {
            settings.setAutoDownloadFavorites(true)
            settings.setAutoDownloadServer("home", true)
            settings.setMusicLimitGb(1)
            val albumId = library.album("Takk")
            library.song(albumId, "Older", "home" to "a", dateAdded = 1, sizeBytes = 400_000_000)
            library.song(albumId, "Newer", "home" to "b", dateAdded = 2, sizeBytes = 400_000_000)
            val liked = library.song(albumId, "Liked", "office" to "c", sizeBytes = 400_000_000)
            library.db.syncDao().setSongFavorite(liked, true, 1)

            repository.reconcileFavoriteDownloads(enabled = true)
            repository.reconcileServerDownloads(setOf("home"))
            // The favorite first, then the server's newest song; the third doesn't fit into 1 GB.
            assertEquals(mapOf("office:c" to "favorites", "home:b" to "server:home"), pins())

            // The user's own download takes its room: the server's song goes, without being locked out.
            val own = library.song(library.album("Hvarf"), "Own", "office" to "d", sizeBytes = 300_000_000)
            repository.downloadSongs(listOf(own))
            assertTrue(repository.applyMusicLimit())
            assertEquals(mapOf("office:c" to "favorites", "office:d" to DownloadPins.MANUAL), pins())
            assertTrue(library.db.downloadDao().getAllExcluded().isEmpty())

            // Without a limit the automations download everything again.
            settings.setMusicLimitGb(0)
            assertFalse(repository.applyMusicLimit())
            repository.reconcileServerDownloads(setOf("home"))
            assertEquals(setOf("home:a", "home:b", "office:c", "office:d"), pins().keys)
        } finally {
            settings.setMusicLimitGb(0)
            settings.setAutoDownloadFavorites(false)
            settings.setAutoDownloadServer("home", false)
        }
    }

    @Test
    fun `music limit keeps the downloads of a rule just switched off before its reconcile ran`() = runTest {
        val settings = DownloadSettings(ApplicationProvider.getApplicationContext())
        try {
            settings.setAutoDownloadFavorites(true)
            settings.setAutoDownloadServer("home", true)
            settings.setMusicLimitGb(1)
            val albumId = library.album("Takk")
            val liked = library.song(albumId, "Liked", "office" to "c", sizeBytes = 100_000_000)
            library.song(albumId, "Server", "home" to "a", sizeBytes = 100_000_000)
            library.db.syncDao().setSongFavorite(liked, true, 1)
            repository.reconcileFavoriteDownloads(enabled = true)
            repository.reconcileServerDownloads(setOf("home"))
            assertEquals(mapOf("office:c" to "favorites", "home:a" to "server:home"), pins())

            // Favorites switched off: another plan (here the trigger) runs before the favorites' reconcile hands them over.
            settings.setAutoDownloadFavorites(false)
            assertTrue(repository.applyMusicLimit())
            assertEquals(mapOf("office:c" to "favorites", "home:a" to "server:home"), pins())
            repository.reconcileFavoriteDownloads(enabled = false)
            assertEquals(mapOf("office:c" to DownloadPins.MANUAL, "home:a" to "server:home"), pins())
        } finally {
            settings.setMusicLimitGb(0)
            settings.setAutoDownloadFavorites(false)
            settings.setAutoDownloadServer("home", false)
        }
    }

    @Test
    fun `music limit keeps a finished automatic download at its real size`() = runTest {
        val settings = DownloadSettings(ApplicationProvider.getApplicationContext())
        try {
            settings.setAutoDownloadFavorites(true)
            settings.setMusicLimitGb(1)
            val albumId = library.album("Takk")
            // The server said 900 MB, the file turned out at 500 MB: the next favorite still fits.
            val first = library.song(albumId, "First", "home" to "a", sizeBytes = 900_000_000)
            val second = library.song(albumId, "Second", "home" to "b", sizeBytes = 400_000_000)
            library.db.syncDao().setSongFavorite(first, true, 2)
            library.db.syncDao().setSongFavorite(second, true, 1)
            library.db.downloadDao().insertIfAbsent(
                listOf(DownloadEntity("home:a", first, DownloadState.DONE, pinnedBy = "favorites", bytesTotal = 500_000_000)),
            )

            repository.reconcileFavoriteDownloads(enabled = true)

            assertEquals(mapOf("home:a" to "favorites", "home:b" to "favorites"), pins())
        } finally {
            settings.setMusicLimitGb(0)
            settings.setAutoDownloadFavorites(false)
        }
    }

    @Test
    fun `music limit does not download a dropped song again whose file was larger than its estimate`() = runTest {
        val settings = DownloadSettings(ApplicationProvider.getApplicationContext())
        try {
            settings.setAutoDownloadFavorites(true)
            settings.setMusicLimitGb(1)
            val albumId = library.album("Takk")
            val first = library.song(albumId, "First", "home" to "a", sizeBytes = 900_000_000)
            // The server gives no size: estimated at a few kB, the file turned out at 300 MB.
            val second = library.song(albumId, "Second", "home" to "b")
            library.db.syncDao().setSongFavorite(first, true, 2)
            library.db.syncDao().setSongFavorite(second, true, 1)
            library.db.downloadDao().insertIfAbsent(
                listOf(DownloadEntity("home:b", second, DownloadState.DONE, pinnedBy = "favorites", bytesTotal = 300_000_000)),
            )

            assertTrue(repository.applyMusicLimit())
            assertEquals(mapOf("home:a" to "favorites"), pins())

            // The next plan knows the real size: by its estimate the song would fit and be downloaded again.
            assertTrue(repository.applyMusicLimit())
            assertEquals(mapOf("home:a" to "favorites"), pins())
        } finally {
            settings.setMusicLimitGb(0)
            settings.setAutoDownloadFavorites(false)
        }
    }

    // --- Smart playlists kept up to date ---

    /** Smart playlists kept up to date; [library]'s songs match while they are favorites. */
    private inner class Kept(limit: Int? = null, sort: SmartPlaylistSort = SmartPlaylistSort.TITLE) {
        val spec = SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(true)), sort = sort, limit = limit)
        val playlists = smartPlaylistsFor(library)
        val downloads = repositoryFor(library, playlists)

        suspend fun create(name: String = "Kept", spec: SmartPlaylistSpec = this.spec): Long =
            playlists.create(name, spec).also { playlists.setKeepDownloaded(it, true) }

        /** Makes the choices of songs older, as if this time had passed. */
        suspend fun pass(hours: Int) {
            val dao = library.db.smartPlaylistDao()
            dao.getKept().filter { it.selectedAt > 0 }.forEach { dao.setSelectedAt(it.smartPlaylistId, it.selectedAt - hours * HOUR_MS) }
        }
    }

    private suspend fun favorite(vararg songIds: Long, on: Boolean = true) =
        songIds.forEach { library.db.syncDao().setSongFavorite(it, on, 1) }

    @Test
    fun `a kept smart playlist swaps its songs once a day, not in between`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        val b = library.song(albumId, "B", "home" to "b")
        val c = library.song(albumId, "C", "home" to "c")
        favorite(a, b)
        val kept = Kept()
        val pin = "smart-auto:${kept.create()}"

        kept.downloads.reconcileSmartPlaylists()
        assertEquals(mapOf("home:a" to pin, "home:b" to pin), pins())

        // As after listening to a song of "Not played for a while": it no longer matches, another one does.
        favorite(a, on = false)
        favorite(c)
        kept.pass(hours = 19)
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(setOf("home:a", "home:b"), pins().keys)

        // Another instance as after an app restart: the choice is stored.
        repositoryFor(library, kept.playlists).reconcileSmartPlaylists()
        assertEquals(setOf("home:a", "home:b"), pins().keys)

        kept.pass(hours = 1)
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(mapOf("home:b" to pin, "home:c" to pin), pins())
        assertTrue(library.db.downloadDao().getAllExcluded().isEmpty())
    }

    @Test
    fun `keeping a smart playlist up to date takes its snapshot over and drops what is outdated in it`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        val b = library.song(albumId, "B", "home" to "b")
        favorite(a, b)
        val kept = Kept()
        val id = kept.playlists.create("Kept", kept.spec)
        kept.downloads.downloadSmartPlaylist(id)
        favorite(a, on = false)

        kept.playlists.setKeepDownloaded(id, true)
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(mapOf<String, String?>("home:b" to "smart-auto:$id"), pins())

        // Switched off the files stay, as a snapshot that can be removed as before.
        kept.playlists.setKeepDownloaded(id, false)
        favorite(b, on = false)
        kept.pass(hours = 48)
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(mapOf<String, String?>("home:b" to "smart-playlist:$id"), pins())
    }

    @Test
    fun `an estimate leaves out what is on the device already`() = runTest {
        val albumId = library.album("Takk")
        val songs = listOf(
            library.song(albumId, "A", "home" to "a", sizeBytes = 5_000_000),
            library.song(albumId, "B", "home" to "b", sizeBytes = 7_000_000),
            library.song(albumId, "C", "home" to "c", sizeBytes = 9_000_000),
            library.song(albumId, "D", "local" to "d", "home" to "d", sizeBytes = 11_000_000),
        )
        library.db.downloadDao().insertIfAbsent(
            listOf(DownloadEntity("home:a", songs[0], DownloadState.DONE), DownloadEntity("home:b", songs[1], DownloadState.QUEUED)),
        )

        assertEquals(DownloadEstimate(songCount = 2, bytes = 16_000_000), repository.estimate(songs))

        // An automation wouldn't fetch what the user removed.
        repository.removeSongs(listOf(songs[1]))
        assertEquals(DownloadEstimate(songCount = 1, bytes = 9_000_000), repository.estimate(songs))
    }

    @Test
    fun `other rules choose the songs at once, another name does not`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        val b = library.song(albumId, "B", "home" to "b")
        favorite(a)
        val kept = Kept()
        val id = kept.create()
        kept.downloads.reconcileSmartPlaylists()

        favorite(b)
        kept.playlists.rename(id, "Renamed")
        kept.playlists.update(id, "Renamed again", kept.spec)
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(setOf("home:a"), pins().keys)

        kept.playlists.update(id, "Renamed again", SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(null, 0))))
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(setOf("home:a", "home:b"), pins().keys)
    }

    @Test
    fun `a random order ends keeping a smart playlist up to date and its files stay`() = runTest {
        val albumId = library.album("Takk")
        favorite(library.song(albumId, "A", "home" to "a"))
        val kept = Kept()
        val id = kept.create()
        kept.downloads.reconcileSmartPlaylists()

        kept.playlists.update(id, "Kept", kept.spec.copy(sort = SmartPlaylistSort.RANDOM))
        assertFalse(kept.playlists.get(id)!!.keepDownloaded)
        kept.playlists.setKeepDownloaded(id, true)
        assertFalse(kept.playlists.get(id)!!.keepDownloaded)
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(mapOf<String, String?>("home:a" to "smart-playlist:$id"), pins())
    }

    @Test
    fun `rules this version cannot read leave the kept downloads alone`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        library.song(albumId, "B", "home" to "b")
        favorite(a)
        val kept = Kept()
        val id = kept.create()
        kept.downloads.reconcileSmartPlaylists()
        val before = pins()
        favorite(a, on = false)

        // Without the unknown rule every song never played would match.
        val unknown = listOf(SmartPlaylistRule.PlayCount(null, 0), SmartPlaylistRule.Unknown("mood", """{"type":"mood"}"""))
        kept.playlists.update(id, "Kept", SmartPlaylistSpec(rules = unknown))
        kept.pass(hours = 48)
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(before, pins())

        library.db.smartPlaylistDao().update(id, "Kept", "{oops", System.currentTimeMillis())
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(before, pins())
    }

    @Test
    fun `a song of the play queue stays until the queue no longer has it`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        val b = library.song(albumId, "B", "home" to "b")
        favorite(a, b)
        val kept = Kept()
        kept.create()
        kept.downloads.reconcileSmartPlaylists()
        library.db.playbackDao().replaceQueue(listOf(a))
        favorite(a, b, on = false)

        kept.pass(hours = 24)
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(setOf("home:a"), pins().keys)

        // Without waiting another day: only choosing the songs is limited to once a day.
        library.db.playbackDao().replaceQueue(listOf(b))
        kept.downloads.reconcileSmartPlaylists()
        assertTrue(pins().isEmpty())
    }

    @Test
    fun `a song that drops out goes to whoever else wants it`() = runTest {
        val albumId = library.album("Takk")
        val newest = library.album("Valtari")
        val both = library.song(albumId, "Both", "home" to "a")
        val snapshot = library.song(albumId, "Snapshot", "home" to "b")
        val ofAlbum = library.song(newest, "Album", "home" to "c")
        val nobody = library.song(albumId, "Nobody", "home" to "d")
        favorite(both, snapshot, ofAlbum, nobody)
        library.db.backupDao().insertPlayEvents(
            listOf(PlayEventEntity(songId = both, playedAt = 1, listenedMs = 1_000)) +
                List(5) { PlayEventEntity(songId = snapshot, playedAt = 1, listenedMs = 1_000) },
        )
        val kept = Kept()
        val first = kept.create("First")
        val second = kept.create("Second", SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(1, 1))))
        val other = kept.playlists.create("Snapshot", SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(5, null))))
        val holder = library.song(albumId, "Holder", "home" to "e")
        library.db.backupDao().insertPlayEvents(List(5) { PlayEventEntity(songId = holder, playedAt = 1, listenedMs = 1_000) })
        kept.downloads.reconcileSmartPlaylists()
        kept.downloads.reconcileAlbumDownloads(listOf(newest), keepFavorites = false)
        kept.downloads.downloadSmartPlaylist(other)
        library.db.downloadDao().repin(listOf("home:b"), "smart-auto:$first")
        // The smart playlist is stronger than the automatic albums.
        assertEquals("smart-auto:$first", pins()["home:c"])

        favorite(both, snapshot, ofAlbum, nobody, on = false)
        kept.pass(hours = 24)
        kept.downloads.reconcileSmartPlaylists()

        assertEquals(
            mapOf<String, String?>(
                "home:a" to "smart-auto:$second",
                "home:b" to "smart-playlist:$other",
                "home:c" to "auto-albums",
                "home:e" to "smart-playlist:$other",
            ),
            pins(),
        )
    }

    @Test
    fun `at startup a song that drops out goes to the favorites before their own reconcile ran`() = runTest {
        val settings = DownloadSettings(ApplicationProvider.getApplicationContext())
        try {
            settings.setAutoDownloadFavorites(true)
            val a = library.song(library.album("Takk"), "A", "home" to "a")
            favorite(a)
            val kept = Kept()
            kept.create(spec = SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(null, 0))))
            kept.downloads.reconcileSmartPlaylists()
            library.db.backupDao().insertPlayEvents(listOf(PlayEventEntity(songId = a, playedAt = 1, listenedMs = 1_000)))
            kept.pass(hours = 24)

            repositoryFor(library, kept.playlists).reconcileSmartPlaylists()

            assertEquals(mapOf<String, String?>("home:a" to "favorites"), pins())
        } finally {
            settings.setAutoDownloadFavorites(false)
        }
    }

    @Test
    fun `a song the user removed stays away from a kept smart playlist until it is downloaded again`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        val b = library.song(albumId, "B", "home" to "b")
        val c = library.song(albumId, "C", "home" to "c")
        favorite(a, b, c)
        val kept = Kept(limit = 2)
        val id = kept.create()
        kept.downloads.reconcileSmartPlaylists()
        kept.downloads.removeSongs(listOf(a))

        kept.pass(hours = 24)
        kept.downloads.reconcileSmartPlaylists()
        // No replacement for its place, and the page doesn't wait for it.
        assertEquals(setOf("home:b"), pins().keys)
        assertEquals(listOf(b), kept.playlists.observeSelection(id).first())

        assertEquals(1, kept.downloads.downloadSmartPlaylist(id))
        assertEquals(mapOf<String, String?>("home:a" to "smart-auto:$id", "home:b" to "smart-auto:$id"), pins())
    }

    @Test
    fun `removing the download of a kept smart playlist switches it off`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        favorite(a)
        val kept = Kept()
        val id = kept.create()
        kept.downloads.reconcileSmartPlaylists()

        kept.downloads.removeSmartPlaylist(id)
        kept.downloads.reconcileSmartPlaylists()

        assertTrue(pins().isEmpty())
        assertFalse(kept.playlists.get(id)!!.keepDownloaded)
        assertTrue(library.db.downloadDao().getAllExcluded().isEmpty())
    }

    @Test
    fun `the user's own download takes over from a kept smart playlist, deleting it keeps the files`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        val b = library.song(library.album("Valtari"), "B", "home" to "b")
        favorite(a, b)
        val kept = Kept()
        val id = kept.create()
        kept.downloads.reconcileSmartPlaylists()
        kept.downloads.downloadAlbum(albumId)
        assertEquals("album:$albumId", pins()["home:a"])

        kept.playlists.delete(id)
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(mapOf<String, String?>("home:a" to "album:$albumId", "home:b" to "manual"), pins())
    }

    @Test
    fun `switching a server off keeps what a smart playlist keeps from it`() = runTest {
        val albumId = library.album("Takk")
        val a = library.song(albumId, "A", "home" to "a")
        val b = library.song(albumId, "B", "office" to "b")
        favorite(a, b)
        val kept = Kept()
        kept.create()
        kept.downloads.reconcileSmartPlaylists()

        library.db.sourceDao().setEnabled("home", false)
        kept.pass(hours = 24)
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(setOf("home:a", "office:b"), pins().keys)

        // Turned on again: the choice made without the server must not delete its downloads now.
        library.db.sourceDao().setEnabled("home", true)
        kept.downloads.reconcileSmartPlaylists()
        assertEquals(setOf("home:a", "office:b"), pins().keys)
    }

    @Test
    fun `music limit serves kept smart playlists after the favorites and before whole servers`() = runTest {
        val settings = DownloadSettings(ApplicationProvider.getApplicationContext())
        try {
            settings.setAutoDownloadFavorites(true)
            settings.setAutoDownloadServer("home", true)
            settings.setMusicLimitGb(1)
            val albumId = library.album("Takk")
            val liked = library.song(albumId, "Liked", "office" to "a", sizeBytes = 400_000_000)
            val played = library.song(albumId, "Played", "office" to "b", sizeBytes = 400_000_000)
            library.song(albumId, "Server", "home" to "c", dateAdded = 9, sizeBytes = 400_000_000)
            favorite(liked)
            library.db.backupDao().insertPlayEvents(listOf(PlayEventEntity(songId = played, playedAt = 1, listenedMs = 1_000)))
            val kept = Kept()
            val id = kept.create(spec = SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(1, null))))

            kept.downloads.reconcileFavoriteDownloads(enabled = true)
            kept.downloads.reconcileServerDownloads(setOf("home"))
            kept.downloads.reconcileSmartPlaylists()
            assertEquals(mapOf<String, String?>("office:a" to "favorites", "office:b" to "smart-auto:$id"), pins())

            // New rules, and another plan comes before the songs are chosen: it leaves the download alone.
            kept.playlists.update(id, "Kept", SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(7, null))))
            assertTrue(kept.downloads.applyMusicLimit())
            assertEquals("smart-auto:$id", pins()["office:b"])
            kept.downloads.reconcileSmartPlaylists()
            assertEquals(mapOf<String, String?>("office:a" to "favorites", "home:c" to "server:home"), pins())
        } finally {
            settings.setMusicLimitGb(0)
            settings.setAutoDownloadFavorites(false)
            settings.setAutoDownloadServer("home", false)
        }
    }

    @Test
    fun `music limit keeps finished downloads of the play queue`() = runTest {
        val settings = DownloadSettings(ApplicationProvider.getApplicationContext())
        try {
            settings.setAutoDownloadServer("home", true)
            settings.setMusicLimitGb(1)
            val albumId = library.album("Takk")
            val playing = library.song(albumId, "Playing", "home" to "a", dateAdded = 1, sizeBytes = 600_000_000)
            library.song(albumId, "Newer", "home" to "b", dateAdded = 2, sizeBytes = 600_000_000)
            library.db.downloadDao().insertIfAbsent(
                listOf(DownloadEntity("home:a", playing, DownloadState.DONE, pinnedBy = "server:home", bytesTotal = 600_000_000)),
            )
            library.db.playbackDao().replaceQueue(listOf(playing))

            // It takes its room, so the newer song has to wait.
            assertTrue(repository.applyMusicLimit())
            assertEquals(setOf("home:a"), pins().keys)

            library.db.playbackDao().replaceQueue(emptyList())
            assertTrue(repository.applyMusicLimit())
            assertEquals(setOf("home:b"), pins().keys)
        } finally {
            settings.setMusicLimitGb(0)
            settings.setAutoDownloadServer("home", false)
        }
    }

    @Test
    fun `under the music limit a queued song outlives its favorite and its automatic album`() = runTest {
        val settings = DownloadSettings(ApplicationProvider.getApplicationContext())
        try {
            settings.setAutoDownloadFavorites(true)
            settings.setAutoDownloadNewestAlbums(1)
            settings.setMusicLimitGb(1)
            val old = library.album("Takk")
            val liked = library.song(old, "Liked", "home" to "a", dateAdded = 1, sizeBytes = 1_000_000)
            val ofAlbum = library.song(old, "Album", "home" to "b", dateAdded = 1, sizeBytes = 1_000_000)
            val new = library.album("Valtari")
            library.song(new, "New", "home" to "c", dateAdded = 9, sizeBytes = 1_000_000)
            library.db.downloadDao().insertIfAbsent(
                listOf(
                    DownloadEntity("home:a", liked, DownloadState.DONE, pinnedBy = "favorites", bytesTotal = 1_000_000),
                    DownloadEntity("home:b", ofAlbum, DownloadState.DONE, pinnedBy = "auto-albums", bytesTotal = 1_000_000),
                ),
            )
            library.db.playbackDao().replaceQueue(listOf(liked, ofAlbum))

            repository.reconcileFavoriteDownloads(enabled = true)
            repository.reconcileAlbumDownloads(listOf(new), keepFavorites = true)
            assertEquals(setOf("home:a", "home:b", "home:c"), pins().keys)

            library.db.playbackDao().replaceQueue(emptyList())
            repository.reconcileFavoriteDownloads(enabled = true)
            repository.reconcileAlbumDownloads(listOf(new), keepFavorites = true)
            assertEquals(setOf("home:c"), pins().keys)
        } finally {
            settings.setMusicLimitGb(0)
            settings.setAutoDownloadNewestAlbums(0)
            settings.setAutoDownloadFavorites(false)
        }
    }

    private companion object {
        const val HOUR_MS = 60 * 60 * 1000L
    }

    private suspend fun pins(): Map<String, String?> = library.db.downloadDao().getAll().associate { it.sourceUid to it.pinnedBy }
}
