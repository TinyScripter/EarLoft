package de.kleinabersmart.earloft.core.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dagger.Lazy
import de.kleinabersmart.earloft.core.data.devicesync.DeviceIdentity
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.UserDatabase
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.AlbumSourceEntity
import de.kleinabersmart.earloft.core.database.entity.ArtistEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadExclusionEntity
import de.kleinabersmart.earloft.core.database.entity.PlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.PlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.PlaylistEntryEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.database.entity.UserCollectionFavoriteEntity
import de.kleinabersmart.earloft.core.database.entity.UserFavoriteEntity
import de.kleinabersmart.earloft.core.database.entity.UserPlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.UserSongKey
import de.kleinabersmart.earloft.core.database.entity.UserWearSelectionEntity
import de.kleinabersmart.earloft.core.database.entity.WearSelectionEntity
import de.kleinabersmart.earloft.core.model.FavoriteKind
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class MusicBackupTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var main: EarLoftDatabase
    private lateinit var user: UserDatabase

    @Before
    fun setUp() {
        main = newDatabase()
        user = Room.inMemoryDatabaseBuilder(context, UserDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        main.close()
        user.close()
    }

    private fun newDatabase() =
        Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()

    private fun backupFor(db: EarLoftDatabase, scope: CoroutineScope = TestScope(), identity: DeviceIdentity = DeviceIdentity(context)) = UserDataBackup(
        context = context,
        database = db,
        userDao = user.userDataDao(),
        sourceDao = db.sourceDao(),
        bookDao = db.bookDao(),
        podcastDao = db.podcastDao(),
        statsDao = db.statsDao(),
        music = MusicBackup(db.backupDao(), db.playlistDao(), db.syncDao(), db.smartPlaylistDao()),
        restoreNotice = RestoreNotice(context, { error("not needed") }, { error("not needed") }, { error("not needed") }),
        registry = Lazy<DataSourceRegistry> { error("not needed") },
        ardBooks = { error("not needed") },
        webDavBooks = { error("not needed") },
        scope = scope,
        identity = identity,
    )

    private suspend fun sources(db: EarLoftDatabase) {
        db.sourceDao().upsert(SourceEntity(sourceId = "local", type = SourceType.LOCAL, name = "Device"))
        db.sourceDao().upsert(SourceEntity(sourceId = "nav", type = SourceType.SUBSONIC, name = "Navidrome"))
    }

    private suspend fun album(db: EarLoftDatabase, artist: String, title: String, year: Int? = null) = db.mergeDao().insertAlbum(
        AlbumEntity(title = title, sortTitle = title, normTitle = title, albumArtistDisplay = artist, normAlbumArtist = artist, year = year),
    )

    /** A song with one source; [sourceId] `local` = file, `nav` = server. */
    private suspend fun song(
        db: EarLoftDatabase,
        albumId: Long,
        track: Int,
        title: String,
        sourceId: String = "local",
        favorite: Boolean = false,
        remoteId: String = title,
    ): Long {
        val songId = db.mergeDao().insertSong(
            SongEntity(
                albumId = albumId, title = title, normTitle = title, artistDisplay = "", trackNumber = track, durationMs = 1_000,
                dateAdded = 0, isFavorite = favorite, favoriteChangedAt = if (favorite) 500 else 0,
            ),
        )
        db.mergeDao().insertSongSource(SongSourceEntity(uid = "$sourceId:$remoteId", songId = songId, sourceId = sourceId, remoteId = remoteId, seenInGeneration = 0))
        return songId
    }

    private suspend fun fillOldDevice() {
        sources(main)
        val album = album(main, "element of crime", "damals hinterm mond")
        val a = song(main, album, 1, "damals hinterm mond", favorite = true)
        val b = song(main, album, 2, "kaffee und karin")
        val c = song(main, album, 3, "nimm mich mit", sourceId = "nav", favorite = true)
        val playlistId = main.playlistDao().insertPlaylist(PlaylistEntity(name = "Evenings", updatedAt = 100))
        main.playlistDao().insertEntries(listOf(b, a, b).mapIndexed { i, id -> PlaylistEntryEntity(playlistId = playlistId, songId = id, position = i) })
        main.playlistDao().insertPlaylist(PlaylistEntity(name = "From server", boundSourceId = "nav", remotePlaylistId = "p1", updatedAt = 100))
        main.backupDao().insertPlayEvents(listOf(PlayEventEntity(songId = a, playedAt = 1_000, listenedMs = 200_000), PlayEventEntity(songId = c, playedAt = 2_000, listenedMs = 1)))
        main.wearDao().upsert(WearSelectionEntity(WearSelectionKind.ALBUM.key(album), WearSelectionKind.ALBUM, album, addedAt = 7))
        main.wearDao().upsert(WearSelectionEntity(WearSelectionKind.PLAYLIST.key(playlistId), WearSelectionKind.PLAYLIST, playlistId, addedAt = 8))
    }

    @Test
    fun `mirror saves local playlists, favorites without server, play history and watch selections by key`() = runTest {
        fillOldDevice()
        backupFor(main).mirror()

        val dao = user.userDataDao()
        val playlist = dao.playlists().single()
        assertEquals("Evenings", playlist.name)
        assertEquals(
            listOf("kaffee und karin", "damals hinterm mond", "kaffee und karin"),
            dao.playlistEntries().sortedBy { it.position }.map { it.song.title },
        )
        // The favorite with a server source comes back with the sync.
        assertEquals(listOf("damals hinterm mond"), dao.favorites().map { it.song.title })
        assertEquals(2, dao.playEvents().size)
        assertEquals(setOf(WearSelectionKind.ALBUM, WearSelectionKind.PLAYLIST), dao.wearSelections().map { it.kind }.toSet())
    }

    @Test
    fun `an original and its remaster keep their favorites, history and watch selection apart on a new device`() = runTest {
        sources(main)
        album(main, "element of crime", "damals hinterm mond", year = 1991)
        val remaster = album(main, "element of crime", "damals hinterm mond", year = 2016)
        val song = song(main, remaster, 1, "damals hinterm mond", favorite = true, remoteId = "remaster")
        main.backupDao().insertPlayEvents(listOf(PlayEventEntity(songId = song, playedAt = 1_000, listenedMs = 1)))
        main.wearDao().upsert(WearSelectionEntity(WearSelectionKind.ALBUM.key(remaster), WearSelectionKind.ALBUM, remaster, addedAt = 7))
        backupFor(main).mirror()
        val saved = user.userDataDao().snapshot()

        // The original comes first here, so it has the lower id.
        val newDevice = newDatabase()
        try {
            sources(newDevice)
            val original = album(newDevice, "element of crime", "damals hinterm mond", year = 1991)
            val originalSong = song(newDevice, original, 1, "damals hinterm mond")
            val remasterHere = album(newDevice, "element of crime", "damals hinterm mond", year = 2016)
            val remasterSong = song(newDevice, remasterHere, 1, "damals hinterm mond", remoteId = "remaster")
            backupFor(newDevice).applySaved(saved, Pending.of(saved))

            assertEquals(listOf(false, true), newDevice.backupDao().favoriteStates(listOf(originalSong, remasterSong)).sortedBy { it.songId }.map { it.isFavorite })
            assertTrue(newDevice.backupDao().playedAt(originalSong).isEmpty())
            assertEquals(listOf(1_000L), newDevice.backupDao().playedAt(remasterSong))
            assertEquals(listOf(remasterHere), newDevice.wearDao().getSelections().map { it.refId })
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `plays keep their device, a new installation takes the old one's plays as that device's`() = runTest {
        // Otherwise they would count twice on the new installation: as its own and from the old device's records in the device sync.
        sources(main)
        val song = song(main, album(main, "element of crime", "damals hinterm mond"), 1, "damals hinterm mond")
        main.backupDao().insertPlayEvents(
            listOf(PlayEventEntity(songId = song, playedAt = 1_000, listenedMs = 1), PlayEventEntity(songId = song, playedAt = 2_000, listenedMs = 1, deviceId = TABLET)),
        )
        backupFor(main, identity = DeviceIdentity(context, OLD_PHONE)).mirror()
        assertEquals(mapOf(1_000L to OLD_PHONE, 2_000L to TABLET), user.userDataDao().playEvents().associate { it.playedAt to it.deviceId })
        val saved = user.userDataDao().snapshot()

        val newDevice = newDatabase()
        try {
            sources(newDevice)
            song(newDevice, album(newDevice, "element of crime", "damals hinterm mond"), 1, "damals hinterm mond")
            backupFor(newDevice, identity = DeviceIdentity(context, NEW_PHONE)).applySaved(saved, Pending.of(saved))
            assertEquals(mapOf(1_000L to OLD_PHONE, 2_000L to TABLET), newDevice.backupDao().playEvents().associate { it.playedAt to it.deviceId })

            // Its own plays, and those of a backup from before plays had a device, are its own.
            val key = saved.playEvents.values.first().song
            val music = MusicBackup(newDevice.backupDao(), newDevice.playlistDao(), newDevice.syncDao(), newDevice.smartPlaylistDao())
            music.applyPlayEvents(listOf(UserPlayEventEntity(key, 3_000, 1), UserPlayEventEntity(key, 4_000, 1, NEW_PHONE)), NEW_PHONE)
            assertEquals(listOf(null, null), newDevice.backupDao().playEvents().filter { it.playedAt >= 3_000 }.map { it.deviceId })
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `while music plays only the new plays are read, and the next full read keeps them`() = runTest {
        fillOldDevice()
        val backup = backupFor(main)
        backup.mirror()
        val song = main.backupDao().songsOfAlbum("element of crime", "damals hinterm mond").first { it.track == 2 }.songId

        main.backupDao().insertPlayEvents(listOf(PlayEventEntity(songId = song, playedAt = 3_000, listenedMs = 5)))
        backup.mirror(setOf("play_events"))
        assertEquals(listOf(1_000L, 2_000L, 3_000L), user.userDataDao().playEvents().map { it.playedAt }.sorted())

        main.backupDao().insertPlayEvents(listOf(PlayEventEntity(songId = song, playedAt = 4_000, listenedMs = 5)))
        backup.mirror(setOf("play_events"))
        backup.mirror()
        assertEquals(listOf(1_000L, 2_000L, 3_000L, 4_000L), user.userDataDao().playEvents().map { it.playedAt }.sorted())
    }

    @Test
    fun `a history that starts over with lower ids is read again from its start`() = runTest {
        fillOldDevice()
        val backup = backupFor(main)
        val song = main.backupDao().songsOfAlbum("element of crime", "damals hinterm mond").first { it.track == 2 }.songId
        main.backupDao().insertPlayEvents(listOf(PlayEventEntity(songId = song, playedAt = 3_000, listenedMs = 5)))
        backup.mirror()

        // As if the main database was created anew while the process ran: its event IDs begin again.
        main.openHelper.writableDatabase.execSQL("DELETE FROM play_events")
        main.openHelper.writableDatabase.execSQL("DELETE FROM sqlite_sequence WHERE name = 'play_events'")
        backup.forgetProgress("none", emptyList())
        main.backupDao().insertPlayEvents(listOf(PlayEventEntity(songId = song, playedAt = 5_000, listenedMs = 5)))
        backup.mirror()
        main.backupDao().insertPlayEvents(listOf(PlayEventEntity(songId = song, playedAt = 6_000, listenedMs = 5)))
        backup.mirror(setOf("play_events"))

        assertEquals(listOf(5_000L, 6_000L), user.userDataDao().playEvents().map { it.playedAt }.sorted())
    }

    @Test
    fun `a watch selection applied after the first mirroring and removed right away leaves user db too`() = runBlocking {
        // review6 X43 on the emulator: the first mirroring ran while the selection still waited for its album. Applied after
        // it and removed before the next one ("Remove everything from the watch"), it stayed in `user.db` and came back with
        // the next start. Real time: the mirroring loop waits on Room's invalidation.
        main.sourceDao().upsert(SourceEntity(sourceId = "local", type = SourceType.LOCAL, name = "Device"))
        val oldAlbum = album(main, "element of crime", "damals hinterm mond")
        song(main, oldAlbum, 1, "damals hinterm mond")
        main.wearDao().upsert(WearSelectionEntity(WearSelectionKind.ALBUM.key(oldAlbum), WearSelectionKind.ALBUM, oldAlbum, addedAt = 7))
        backupFor(main).mirror()
        assertEquals(1, user.userDataDao().wearSelections().size)

        val newDevice = newDatabase()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val marker = File(context.noBackupFilesDir, "user_data_restored")
        marker.delete()
        try {
            val backup = backupFor(newDevice, scope)
            backup.start()
            backup.awaitFirstApply()
            // The first mirroring: the album is not scanned yet.
            delay(1_000)
            newDevice.sourceDao().upsert(SourceEntity(sourceId = "local", type = SourceType.LOCAL, name = "Device"))
            song(newDevice, album(newDevice, "element of crime", "damals hinterm mond"), 1, "damals hinterm mond")
            withTimeout(10_000) { while (newDevice.wearDao().getSelections().isEmpty()) delay(100) }

            newDevice.wearDao().getSelections().forEach { newDevice.wearDao().delete(it.key) }
            // Well within the regular interval of a minute.
            val gone = withTimeoutOrNull(15_000) { while (user.userDataDao().wearSelections().isNotEmpty()) delay(200) }
            assertTrue("still in user.db: ${user.userDataDao().wearSelections().map { it.key }}", gone != null)
        } finally {
            scope.cancel()
            newDevice.close()
            marker.delete()
        }
    }

    @Test
    fun `a new device gets everything back once the songs are there, with new ids`() = runTest {
        fillOldDevice()
        backupFor(main).mirror()
        val saved = UserDataSnapshot.ofUser(
            user.userDataDao().servers(), user.userDataDao().spokenServers(), user.userDataDao().podcasts(),
            user.userDataDao().listeningStats(), user.userDataDao().listeningDays(), user.userDataDao().progress(),
            user.userDataDao().playlists(), user.userDataDao().playlistEntries(), user.userDataDao().favorites(),
            user.userDataDao().playEvents(), user.userDataDao().wearSelections(),
        )

        val newDevice = newDatabase()
        try {
            val backup = backupFor(newDevice)
            backup.restore(saved)
            // Before the scan: the playlist stands empty, everything else waits; the mirror loses nothing.
            val waiting = backup.applySaved(saved, Pending.of(saved))
            assertEquals(1, waiting.playlists.size)
            assertEquals(1, waiting.favorites.size)
            assertEquals(2, waiting.playEvents.size)
            assertEquals(1, waiting.wearSelections.size)
            backup.mirror()
            assertEquals(3, user.userDataDao().playlistEntries().size)
            assertEquals(1, user.userDataDao().favorites().size)
            assertEquals(2, user.userDataDao().playEvents().size)

            // The scan creates the songs in a different order, i.e. with different ids.
            sources(newDevice)
            album(newDevice, "other", "record")
            val album = album(newDevice, "element of crime", "damals hinterm mond")
            val b = song(newDevice, album, 2, "kaffee und karin")
            val a = song(newDevice, album, 1, "damals hinterm mond")
            val rest = backup.applySaved(saved, waiting)

            val playlist = newDevice.backupDao().localPlaylists().single()
            assertEquals("Evenings", playlist.name)
            assertEquals(listOf(b, a, b), newDevice.playlistDao().getSongIds(playlist.playlistId))
            assertTrue(newDevice.backupDao().favoriteStates(listOf(a)).single().isFavorite)
            assertEquals(listOf(1_000L), newDevice.backupDao().playedAt(a))
            val selections = newDevice.wearDao().getSelections().map { it.kind to it.refId }.toSet()
            assertEquals(setOf(WearSelectionKind.ALBUM to album, WearSelectionKind.PLAYLIST to playlist.playlistId), selections)
            // Only the server song is still missing.
            assertTrue(rest.playlists.isEmpty())
            assertEquals(listOf("nimm mich mit"), rest.playEvents.map { it.song.title })

            // Applying again changes nothing (no duplicate entries).
            backup.applySaved(saved, Pending.of(saved))
            assertEquals(listOf(1_000L), newDevice.backupDao().playedAt(a))
            assertEquals(3, newDevice.playlistDao().getSongIds(playlist.playlistId).size)
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `removed song downloads are saved by key, also of server songs, and come back on a new device once their song is there`() = runTest {
        sources(main)
        val album = album(main, "element of crime", "damals hinterm mond", year = 1991)
        val local = song(main, album, 1, "damals hinterm mond")
        val server = song(main, album, 3, "nimm mich mit", sourceId = "nav")
        song(main, album, 2, "kaffee und karin", sourceId = "nav")
        main.downloadDao().exclude(listOf(DownloadExclusionEntity(local, 100), DownloadExclusionEntity(server, 200)))
        val backup = backupFor(main)
        backup.mirror()
        // Unlike favorites also the server song: the server knows nothing about it.
        assertEquals(
            mapOf("damals hinterm mond" to 100L, "nimm mich mit" to 200L),
            user.userDataDao().downloadExclusions().associate { it.song.title to it.excludedAt },
        )
        assertEquals(setOf(1991), user.userDataDao().downloadExclusions().map { it.song.year }.toSet())
        val saved = user.userDataDao().snapshot()

        val newDevice = newDatabase()
        try {
            val restoring = backupFor(newDevice)
            // The servers are restored, their songs not synced yet: everything waits, and the mirror keeps it in `user.db`.
            sources(newDevice)
            val waiting = restoring.applySaved(saved, Pending.of(saved))
            assertEquals(2, waiting.downloadExclusions.size)
            restoring.mirror()
            assertEquals(2, user.userDataDao().downloadExclusions().size)

            // The sync brings the server song first, under another id.
            val albumHere = album(newDevice, "element of crime", "damals hinterm mond", year = 1991)
            song(newDevice, albumHere, 2, "kaffee und karin", sourceId = "nav")
            val serverHere = song(newDevice, albumHere, 3, "nimm mich mit", sourceId = "nav")
            val rest = restoring.applySaved(saved, waiting)
            assertEquals(listOf("damals hinterm mond"), rest.downloadExclusions.map { it.song.title })
            val songsHere = newDevice.backupDao().songsOfAlbum("element of crime", "damals hinterm mond").map { it.songId }
            assertEquals(listOf(serverHere), newDevice.downloadDao().getExcluded(songsHere))
            assertEquals(listOf(200L), newDevice.backupDao().downloadExclusions().map { it.excludedAt })

            // Removed here meanwhile: keeps its own time.
            val localHere = song(newDevice, albumHere, 1, "damals hinterm mond")
            newDevice.downloadDao().exclude(listOf(DownloadExclusionEntity(localHere, 5)))
            assertTrue(restoring.applySaved(saved, rest).downloadExclusions.isEmpty())
            assertEquals(
                mapOf("damals hinterm mond" to 5L, "nimm mich mit" to 200L),
                newDevice.backupDao().downloadExclusions().associate { it.song.title to it.excludedAt },
            )
        } finally {
            newDevice.close()
        }

        // Downloaded again by hand on the old device: the exclusion leaves the backup.
        main.downloadDao().unexclude(listOf(server))
        backup.mirror(setOf("download_exclusions"))
        assertEquals(listOf("damals hinterm mond"), user.userDataDao().downloadExclusions().map { it.song.title })
    }

    @Test
    fun `album and artist favorites without server are saved and come back on a new device`() = runTest {
        sources(main)
        val local = album(main, "element of crime", "damals hinterm mond")
        song(main, local, 1, "damals hinterm mond")
        val fromServer = album(main, "element of crime", "lieblingsfarben und tiere")
        song(main, fromServer, 1, "lieblingsfarben und tiere", sourceId = "nav")
        main.mergeDao().insertAlbumSource(AlbumSourceEntity("nav", "al1", fromServer, seenInGeneration = 0))
        val artist = main.mergeDao().insertArtist(ArtistEntity(name = "Element of Crime", sortName = "", normName = "element of crime"))
        main.syncDao().setAlbumFavorite(local, true, 300)
        main.syncDao().setAlbumFavorite(fromServer, true, 301)
        main.syncDao().setArtistFavorite(artist, true, 302)
        backupFor(main).mirror()

        // The album from the server is held by the server.
        val saved = user.userDataDao().snapshot()
        assertEquals(
            setOf(CollectionKey(FavoriteKind.ALBUM, "element of crime", "damals hinterm mond"), CollectionKey(FavoriteKind.ARTIST, "element of crime", "")),
            saved.collectionFavorites.keys,
        )

        val newDevice = newDatabase()
        try {
            val backup = backupFor(newDevice)
            backup.restore(saved)
            val waiting = backup.applySaved(saved, Pending.of(saved))
            assertEquals(2, waiting.collectionFavorites.size)
            // The mirror doesn't delete what is still waiting for its album or artist.
            backup.mirror()
            assertEquals(2, user.userDataDao().collectionFavorites().size)

            sources(newDevice)
            val album = album(newDevice, "element of crime", "damals hinterm mond")
            song(newDevice, album, 1, "damals hinterm mond")
            val newArtist = newDevice.mergeDao().insertArtist(ArtistEntity(name = "Element of Crime", sortName = "", normName = "element of crime"))
            val rest = backup.applySaved(saved, waiting)

            assertTrue(rest.collectionFavorites.isEmpty())
            assertEquals(true, newDevice.syncDao().isAlbumFavorite(album))
            assertEquals(true, newDevice.syncDao().isArtistFavorite(newArtist))
        } finally {
            newDevice.close()
        }
    }

    @Test
    fun `rows without a year are dropped once rows with a year replace them, others keep waiting`() = runTest {
        sources(main)
        album(main, "element of crime", "damals hinterm mond", year = 1991)
        val remaster = album(main, "element of crime", "damals hinterm mond", year = 2016)
        val song = song(main, remaster, 1, "damals hinterm mond", favorite = true, remoteId = "remaster")
        main.backupDao().insertPlayEvents(listOf(PlayEventEntity(songId = song, playedAt = 1_000, listenedMs = 1)))
        main.wearDao().upsert(WearSelectionEntity(WearSelectionKind.ALBUM.key(remaster), WearSelectionKind.ALBUM, remaster, addedAt = 7))
        main.syncDao().setAlbumFavorite(remaster, true, 300)
        backupFor(main).mirror()
        val withYear = user.userDataDao().snapshot()
        assertEquals(1, withYear.favorites.size)
        assertEquals(1, withYear.collectionFavorites.size)

        // What an older version saved for the same album, and a favorite whose album is not here at all.
        fun key(artist: String, album: String, year: Int) = UserSongKey(artist, album, 1, 1, "damals hinterm mond", year)
        val old = UserDataSnapshot(
            favorites = listOf(UserFavoriteEntity(key("element of crime", "damals hinterm mond", 0), 50), UserFavoriteEntity(key("other", "record", 0), 50))
                .associateBy { it.song },
            playEvents = listOf(UserPlayEventEntity(key("element of crime", "damals hinterm mond", 0), 900, 1), UserPlayEventEntity(key("other", "record", 0), 900, 1))
                .associateBy { PlayKey(it.song, it.playedAt) },
            wearSelections = listOf(
                UserWearSelectionEntity("album:element of crime\u001Fdamals hinterm mond", WearSelectionKind.ALBUM, "element of crime", "damals hinterm mond", null, 7),
                UserWearSelectionEntity("album:other\u001Frecord", WearSelectionKind.ALBUM, "other", "record", null, 7),
            ).associateBy { it.key },
            collectionFavorites = listOf(
                UserCollectionFavoriteEntity(FavoriteKind.ALBUM, "element of crime", "damals hinterm mond", 50),
                UserCollectionFavoriteEntity(FavoriteKind.ALBUM, "other", "record", 50),
            ).associateBy { it.key },
        )
        user.userDataDao().apply(old.changesSince(UserDataSnapshot()))

        // A new process compares against `user.db` as it is.
        backupFor(main).mirror()
        val saved = user.userDataDao().snapshot()
        assertEquals(setOf(2016, 0), saved.favorites.keys.map { it.year }.toSet())
        assertEquals(setOf("damals hinterm mond" to 2016, "record" to 0), saved.favorites.keys.map { it.album to it.year }.toSet())
        assertEquals(setOf(2016, 0), saved.playEvents.values.map { it.song.year }.toSet())
        assertEquals(2, saved.playEvents.size)
        assertEquals(setOf("damals hinterm mond" to 2016, "record" to 0), saved.collectionFavorites.values.map { it.title to it.year }.toSet())
        assertEquals(2, saved.wearSelections.size)
        assertEquals(setOf("damals hinterm mond" to 2016, "record" to 0), saved.wearSelections.values.map { it.album to it.year }.toSet())
    }

    @Test
    fun `a playlist keeps missing songs in the backup until it is changed here`() = runTest {
        fillOldDevice()
        val backup = backupFor(main)
        backup.mirror()
        // The song disappears from the library (file deleted): the backup keeps it.
        val kaffee = main.backupDao().songsOfAlbum("element of crime", "damals hinterm mond").first { it.track == 2 }.songId
        main.openHelper.writableDatabase.execSQL("DELETE FROM songs WHERE songId = $kaffee")
        backup.mirror()
        assertEquals(3, user.userDataDao().playlistEntries().size)

        // Only a change of the playlist here replaces the backed-up version.
        val playlistId = main.backupDao().localPlaylists().single().playlistId
        main.playlistDao().touch(playlistId, 200)
        backup.mirror()
        assertEquals(listOf("damals hinterm mond"), user.userDataDao().playlistEntries().map { it.song.title })
        assertFalse(user.userDataDao().favorites().isEmpty())
    }

    @Test
    fun `a song retagged here stays in an unchanged playlist when the backup is applied at startup`() = runTest {
        fillOldDevice()
        val backup = backupFor(main)
        backup.mirror()
        val kaffee = main.backupDao().songsOfAlbum("element of crime", "damals hinterm mond").first { it.track == 2 }.songId
        // The song keeps its ID and its place in the playlist, but the key from the backup (with the old title) no longer finds it.
        main.openHelper.writableDatabase.execSQL("UPDATE songs SET title = 'kaffee & karin', normTitle = 'kaffee & karin' WHERE songId = $kaffee")
        val playlistId = main.backupDao().localPlaylists().single().playlistId
        val before = main.playlistDao().getSongIds(playlistId)

        backup.applyFirst(user.userDataDao().snapshot())

        assertEquals(before, main.playlistDao().getSongIds(playlistId))
    }

    @Test
    fun `the watch is held while restored selections wait for their songs, until the servers are synced or a day has passed`() = runTest {
        fillOldDevice()
        backupFor(main).mirror()
        val saved = user.userDataDao().snapshot()
        val restoredAt = 1_000_000L
        val day = 24 * 60 * 60_000L
        val marker = File(context.noBackupFilesDir, "user_data_restored")
        val newDevice = newDatabase()
        try {
            marker.createNewFile()
            marker.setLastModified(restoredAt)
            sources(newDevice)
            val backup = backupFor(newDevice)
            backup.restore(saved)
            backup.applyFirst(saved)

            assertEquals(restoredAt + day, backup.watchHoldUntil(now = restoredAt + 1))
            assertNull("a day at most", backup.watchHoldUntil(now = restoredAt + day))
            newDevice.sourceDao().setSyncGeneration("local", 1, restoredAt + 1)
            assertEquals("the server has not synced yet", restoredAt + day, backup.watchHoldUntil(now = restoredAt + 1))
            newDevice.sourceDao().setEnabled("nav", false)
            assertNull("a switched-off server never syncs", backup.watchHoldUntil(now = restoredAt + 1))
            newDevice.sourceDao().setEnabled("nav", true)
            newDevice.sourceDao().setSyncGeneration("nav", 1, restoredAt + 1)
            assertNull("every server synced since the restore", backup.watchHoldUntil(now = restoredAt + 2))
            // Music on the device counts like a server (review5 8.12).
            newDevice.sourceDao().setSyncGeneration("local", 1, 0)
            assertEquals("not scanned since the restore", restoredAt + day, backup.watchHoldUntil(now = restoredAt + 2))

            newDevice.sourceDao().setSyncGeneration("nav", 1, 0)
            val album = album(newDevice, "element of crime", "damals hinterm mond")
            song(newDevice, album, 1, "damals hinterm mond")
            backup.applyFirst(saved)
            // An album found with its first song may still miss the others (review5 8.16 W1).
            assertEquals("all selections are back, the server may still bring songs", restoredAt + day, backup.watchHoldUntil(now = restoredAt + 1))
            newDevice.sourceDao().setSyncGeneration("nav", 1, restoredAt + 1)
            newDevice.sourceDao().setSyncGeneration("local", 1, restoredAt + 1)
            assertNull("every server synced since the restore", backup.watchHoldUntil(now = restoredAt + 2))
        } finally {
            newDevice.close()
            marker.delete()
        }
    }

    @Test
    fun `favorites and a local playlist selected for the watch hold it although they apply at once`() = runTest {
        sources(main)
        val album = album(main, "element of crime", "damals hinterm mond")
        song(main, album, 1, "nimm mich mit", sourceId = "nav", favorite = true)
        val playlistId = main.playlistDao().insertPlaylist(PlaylistEntity(name = "Evenings", updatedAt = 100))
        main.wearDao().upsert(WearSelectionEntity(WearSelectionKind.FAVORITES.key(null), WearSelectionKind.FAVORITES, null, addedAt = 1))
        main.wearDao().upsert(WearSelectionEntity(WearSelectionKind.PLAYLIST.key(playlistId), WearSelectionKind.PLAYLIST, playlistId, addedAt = 2))
        backupFor(main).mirror()
        val saved = user.userDataDao().snapshot()
        val restoredAt = 1_000_000L
        val day = 24 * 60 * 60_000L
        val marker = File(context.noBackupFilesDir, "user_data_restored")
        val newDevice = newDatabase()
        try {
            marker.createNewFile()
            marker.setLastModified(restoredAt)
            sources(newDevice)
            val backup = backupFor(newDevice)
            backup.restore(saved)
            backup.applyFirst(saved)
            assertEquals("both are found here already", 2, newDevice.wearDao().getSelections().size)

            // The favorites come back with the server's sync; until then the watch would learn they are empty.
            assertEquals(restoredAt + day, backup.watchHoldUntil(now = restoredAt + 1))
            newDevice.sourceDao().setSyncGeneration("nav", 1, restoredAt + 1)
            newDevice.sourceDao().setSyncGeneration("local", 1, restoredAt + 1)
            assertNull("every server synced since the restore", backup.watchHoldUntil(now = restoredAt + 2))
        } finally {
            newDevice.close()
            marker.delete()
        }
    }

    @Test
    fun `merging a playlist keeps the songs here and inserts missing ones after their predecessor`() {
        // Same songs: the backup's order applies.
        assertEquals(listOf(3L, 1L, 2L), mergedPlaylistSongs(listOf(1L, 2L, 3L), listOf(3L, 1L, 2L)))
        // 2 is unknown to the backup (retagged), 4 is missing here and follows 1 in the backup.
        assertEquals(listOf(1L, 4L, 2L, 3L), mergedPlaylistSongs(listOf(1L, 2L, 3L), listOf(1L, 4L, 3L)))
        // A missing song at the start of the backup goes to the start, a duplicate stays a duplicate.
        assertEquals(listOf(9L, 1L, 2L, 1L), mergedPlaylistSongs(listOf(1L, 2L, 1L), listOf(9L, 1L, 1L)))
        // Nothing resolves any more: nothing is lost.
        assertEquals(listOf(1L, 2L), mergedPlaylistSongs(listOf(1L, 2L), emptyList()))
    }

    private companion object {
        val OLD_PHONE = "a".repeat(32)
        val NEW_PHONE = "b".repeat(32)
        val TABLET = "c".repeat(32)
    }
}
