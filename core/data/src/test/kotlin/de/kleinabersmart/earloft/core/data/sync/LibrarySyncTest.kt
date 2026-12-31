package de.kleinabersmart.earloft.core.data.sync

import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadExclusionEntity
import de.kleinabersmart.earloft.core.database.entity.LyricsEntity
import de.kleinabersmart.earloft.core.database.entity.PlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.PlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.PlaylistEntryEntity
import de.kleinabersmart.earloft.core.database.entity.SmartPlaylistEntity
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.datasource.RawArtist
import de.kleinabersmart.earloft.core.datasource.RawTrack
import de.kleinabersmart.earloft.core.datasource.SourceBatch
import de.kleinabersmart.earloft.core.model.DownloadState
import de.kleinabersmart.earloft.core.model.Genre
import de.kleinabersmart.earloft.core.model.LyricsKind
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import de.kleinabersmart.earloft.core.data.source.ServerAddressRecovery
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibrarySyncTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var syncer: LibrarySyncer

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            EarLoftDatabase::class.java,
        ).allowMainThreadQueries().build()
        syncer = db.librarySyncer()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `same song from two sources appears once with two sources`() = runTest {
        syncer.syncAdding(db, FakeSource("local", listOf(track("1", "Hoppípolla", track = 3))))
        syncer.syncAdding(db, FakeSource("navidrome", listOf(track("x", "Hoppipolla", track = 3))))

        val songs = db.libraryDao().observeSongRows().first()
        assertEquals(1, songs.size)
        assertEquals(2, db.mergeDao().getSourcesOfSong(songs.single().songId).size)
    }

    @Test
    fun `a server removed while its sync waited does not come back`() = runTest {
        val server = FakeSource("navidrome", listOf(track("x", "Hoppipolla", track = 3)))
        syncer.syncAdding(db, server)
        db.sourceDao().delete("navidrome")

        // The sync still held the old object (waiting on the mutex) when the server was removed.
        syncer.sync(server)

        assertEquals(null, db.sourceDao().get("navidrome"))
        assertTrue(db.libraryDao().observeSongRows().first().isEmpty())
    }

    @Test
    fun `only the first import of a source lets kept smart playlists choose their songs anew`() = runTest {
        // As after restoring a backup: chosen from a library that is still empty.
        val id = db.smartPlaylistDao().insert(SmartPlaylistEntity(name = "Kept", specJson = "{}", updatedAt = 1, backupKey = "k", keepDownloaded = true))
        db.smartPlaylistDao().replaceSelection(id, emptyList(), selectedAt = 5)

        syncer.syncAdding(db, FakeSource("navidrome", listOf(track("x", "Glósóli", track = 2))))
        assertEquals(0L, db.smartPlaylistDao().get(id)!!.selectedAt)

        db.smartPlaylistDao().replaceSelection(id, emptyList(), selectedAt = 5)
        syncer.syncAdding(db, FakeSource("navidrome", listOf(track("x", "Glósóli", track = 2), track("y", "Hoppípolla", track = 3))))
        assertEquals(5L, db.smartPlaylistDao().get(id)!!.selectedAt)
    }

    @Test
    fun `albums with the same name but different years stay separate`() = runTest {
        syncer.syncAdding(db,
            FakeSource(
                "local",
                listOf(
                    track("1", "Buddy Holly", album = "Weezer", artist = "Weezer", year = 1994),
                    track("2", "Island in the Sun", album = "Weezer", artist = "Weezer", year = 2001),
                ),
            ),
        )

        assertEquals(2, db.libraryDao().observeAlbumRows().first().size)
    }

    @Test
    fun `missing year merges with the only candidate`() = runTest {
        syncer.syncAdding(db, FakeSource("local", listOf(track("1", "Glósóli", track = 2, year = 2005))))
        syncer.syncAdding(db, FakeSource("navidrome", listOf(track("x", "Glósóli", track = 2, year = null))))

        val albums = db.libraryDao().observeAlbumRows().first()
        assertEquals(1, albums.size)
        assertEquals(2005, albums.single().year)
    }

    @Test
    fun `different musicbrainz ids are never merged`() = runTest {
        syncer.syncAdding(db, FakeSource("local", listOf(track("1", "Glósóli", mbidAlbum = "release-a"))))
        syncer.syncAdding(db, FakeSource("navidrome", listOf(track("x", "Glósóli", mbidAlbum = "release-b"))))

        assertEquals(2, db.libraryDao().observeAlbumRows().first().size)
    }

    @Test
    fun `second source fills in a missing song musicbrainz id`() = runTest {
        syncer.syncAdding(db, FakeSource("navidrome", listOf(track("x", "Glósóli", track = 2))))
        syncer.syncAdding(db, FakeSource("local", listOf(track("1", "Glósóli", track = 2, mbidTrack = "recording-a"))))

        assertEquals("recording-a", db.mergeDao().getSong(db.libraryDao().observeSongRows().first().single().songId)!!.mbid)
    }

    @Test
    fun `tracks removed from a source disappear after the next full sync`() = runTest {
        syncer.syncAdding(db, FakeSource("local", listOf(track("1", "Glósóli", track = 2), track("2", "Hoppípolla", track = 3))))
        syncer.syncAdding(db, FakeSource("local", listOf(track("2", "Hoppípolla", track = 3))))

        assertEquals(listOf("Hoppípolla"), db.libraryDao().observeSongRows().first().map { it.title })
    }

    @Test
    fun `failed scan deletes nothing`() = runTest {
        syncer.syncAdding(db, FakeSource("local", listOf(track("1", "Glósóli"))))

        val _ = runCatching { syncer.syncAdding(db, FakeSource("local", emptyList(), failAfterFirstBatch = true)) }

        assertEquals(1, db.libraryDao().observeSongRows().first().size)
    }

    @Test
    fun `a server that suddenly lists no music keeps its songs until a later sync confirms it`() = runTest {
        syncer.syncAdding(db, FakeSource("nd", listOf(track("x", "Gong", track = 4), track("y", "Hoppípolla", track = 3))))
        val songId = db.libraryDao().observeSongRows().first().single { it.title == "Gong" }.songId
        db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = songId, playedAt = 1_000, listenedMs = 60_000))

        val syncedAt = 1_000L
        db.sourceDao().setSyncGeneration("nd", db.sourceDao().get("nd")!!.syncGeneration, syncedAt)

        // The share on the server is not mounted: a valid, empty library.
        assertEquals(false, syncer.sync(FakeSource("nd", emptyList())))
        assertEquals(2, db.libraryDao().observeSongRows().first().size)
        // Not a full sync: the next one stays due, instead of only after the whole interval (review5 8.16 D2).
        assertEquals(syncedAt, db.sourceDao().get("nd")!!.lastFullSyncAt)
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM play_events").use { cursor ->
            cursor.moveToFirst()
            assertEquals(1, cursor.getInt(0))
        }

        // Still empty half an hour later.
        ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSharedPreferences("sweep_guard", android.content.Context.MODE_PRIVATE)
            .edit().putLong("server:nd", System.currentTimeMillis() - SweepGuard.CONFIRM_AFTER_MS).commit()
        // The follow-up in the background confirms nothing: the share may sleep all night (review6 XN12).
        assertEquals(false, syncer.sync(FakeSource("nd", emptyList()), background = true))
        assertEquals(2, db.libraryDao().observeSongRows().first().size)
        // The app is opened and the server still lists nothing: it really has no music anymore.
        assertEquals(true, syncer.sync(FakeSource("nd", emptyList())))
        assertTrue(db.libraryDao().observeSongRows().first().isEmpty())
    }

    @Test
    fun `a server that lists its music again cancels the postponed removal`() = runTest {
        val library = listOf(track("x", "Gong", track = 4), track("y", "Hoppípolla", track = 3))
        syncer.syncAdding(db, FakeSource("nd", library))
        syncer.sync(FakeSource("nd", emptyList()))

        assertEquals(true, syncer.sync(FakeSource("nd", library)))
        // A new outage starts its own waiting time instead of confirming the old one.
        assertEquals(false, syncer.sync(FakeSource("nd", emptyList())))
        assertEquals(2, db.libraryDao().observeSongRows().first().size)
    }

    @Test
    fun `retagged file keeps its song id`() = runTest {
        syncer.syncAdding(db, FakeSource("local", listOf(track("1", "Glosoli", lastModified = 1))))
        val before = db.libraryDao().observeSongRows().first().single()

        syncer.syncAdding(db, FakeSource("local", listOf(track("1", "Glósóli", lastModified = 2))))

        val after = db.libraryDao().observeSongRows().first().single()
        assertEquals(before.songId, after.songId)
        assertEquals("Glósóli", after.title)
    }

    @Test
    fun `a song retagged into the same track as a song of another server joins it with its history`() = runTest {
        syncer.syncAdding(db, FakeSource("nd", listOf(track("x", "Glósóli", track = 2))))
        // The second server first names the album differently (its own online data), so the track stands twice.
        val renamed = track("p", "Glósóli", track = 2, album = "Takk (Deluxe)")
        syncer.syncAdding(db, FakeSource("plex", listOf(renamed)))
        val plexSong = db.libraryDao().observeSongRows().first().single { it.albumTitle == "Takk (Deluxe)" }.songId
        db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = plexSong, playedAt = 1_000, listenedMs = 60_000))
        val playlistId = db.playlistDao().insertPlaylist(PlaylistEntity(name = "Mix", updatedAt = 1))
        db.playlistDao().insertEntries(listOf(PlaylistEntryEntity(playlistId = playlistId, songId = plexSong, position = 0)))
        // Two smart playlists keep it downloaded, one of them the other server's song as well.
        val ndSong = db.libraryDao().observeSongRows().first().single { it.songId != plexSong }.songId
        val keptOne = db.smartPlaylistDao().insert(SmartPlaylistEntity(name = "One", specJson = "{}", updatedAt = 1, backupKey = "k1"))
        val keptBoth = db.smartPlaylistDao().insert(SmartPlaylistEntity(name = "Both", specJson = "{}", updatedAt = 1, backupKey = "k2"))
        db.smartPlaylistDao().replaceSelection(keptOne, listOf(plexSong), selectedAt = 1)
        db.smartPlaylistDao().replaceSelection(keptBoth, listOf(plexSong, ndSong), selectedAt = 1)

        // Now it reads the tags of the file.
        syncer.syncAdding(db, FakeSource("plex", listOf(renamed.copy(albumTitle = "Takk...", lastModified = 2))))

        val song = db.libraryDao().observeSongRows().first().single()
        assertEquals(setOf("nd:x", "plex:p"), db.mergeDao().getSourcesOfSong(song.songId).map { it.uid }.toSet())
        db.openHelper.readableDatabase.query("SELECT songId FROM play_events").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(song.songId, cursor.getLong(0))
        }
        assertEquals(listOf("Glósóli"), db.playlistDao().observeEntryRows(playlistId).first().map { it.song.title })
        assertEquals(listOf(song.songId), db.smartPlaylistDao().getSelection(keptOne))
        assertEquals(listOf(song.songId), db.smartPlaylistDao().getSelection(keptBoth))
        assertEquals(1, db.libraryDao().observeAlbumRows().first().size)
    }

    @Test
    fun `a retagged local file hands its favorite to the server song it joins`() = runTest {
        syncer.syncAdding(db, FakeSource("nd", listOf(track("x", "Glósóli", track = 2))))
        syncer.syncAdding(db, FakeSource("local", listOf(track("1", "Glosoli 2", track = 2))))
        val localSong = db.libraryDao().observeSongRows().first().single { it.title == "Glosoli 2" }.songId
        db.syncDao().setSongFavorite(localSong, true, 5_000)

        syncer.syncAdding(db, FakeSource("local", listOf(track("1", "Glósóli", track = 2, lastModified = 2))))

        val song = db.mergeDao().getSong(db.libraryDao().observeSongRows().first().single().songId)!!
        assertTrue(song.isFavorite)
        assertEquals(listOf("nd:x"), db.syncDao().getActions().map { it.targetKey })
    }

    @Test
    fun `a server that doesn't answer at its address is synced again at the new one`() = runTest {
        val away = FakeSource("plex", emptyList(), unreachable = true)
        val moved = FakeSource("plex", listOf(track("p", "Glósóli")))
        val recovering = db.librarySyncer(
            addressRecovery = object : ServerAddressRecovery {
                override suspend fun recover(source: MusicDataSource) = moved.takeIf { source === away }
            },
        )
        db.sourceDao().insertIfAbsent(SourceEntity("plex", SourceType.SUBSONIC, "plex"))

        assertTrue(recovering.syncSafely(away))

        assertEquals(listOf("Glósóli"), db.libraryDao().observeSongRows().first().map { it.title })
        assertTrue(recovering.failures.value.isEmpty())
        // Without a new address the failure stays.
        assertFalse(syncer.syncSafely(away))
        assertEquals(setOf("plex"), syncer.failures.value.keys)
    }

    @Test
    fun `back home the sync runs at the earlier address`() = runTest {
        val relay = FakeSource("plex", listOf(track("p", "Glósóli")))
        val home = FakeSource("plex", listOf(track("p", "Glósóli"), track("q", "Hoppípolla", track = 3)))
        val returning = db.librarySyncer(
            addressRecovery = object : ServerAddressRecovery {
                override suspend fun recover(source: MusicDataSource): MusicDataSource? = null
                override suspend fun returnHome(source: MusicDataSource) = home.takeIf { source === relay }
            },
        )
        db.sourceDao().insertIfAbsent(SourceEntity("plex", SourceType.SUBSONIC, "plex"))

        assertTrue(returning.syncSafely(relay))

        assertEquals(setOf("Glósóli", "Hoppípolla"), db.libraryDao().observeSongRows().first().map { it.title }.toSet())
    }

    @Test
    fun `download is fetched again only when the server file itself changed`() = runTest {
        syncer.syncAdding(db, FakeSource("nd", listOf(track("x", "Gong", lastModified = 1, sizeBytes = 100))))
        val songId = db.libraryDao().observeSongRows().first().single().songId
        db.downloadDao().insertIfAbsent(listOf(DownloadEntity("nd:x", songId, DownloadState.DONE, filePath = "/dl/x.flac")))

        // Only metadata (e.g. album cover) changed: the download stays.
        syncer.syncAdding(db, FakeSource("nd", listOf(track("x", "Gong", lastModified = 2, sizeBytes = 100))))
        assertEquals(DownloadState.DONE, db.downloadDao().get("nd:x")!!.state)

        syncer.syncAdding(db, FakeSource("nd", listOf(track("x", "Gong", lastModified = 3, sizeBytes = 120))))
        assertEquals(DownloadState.QUEUED, db.downloadDao().get("nd:x")!!.state)
    }

    @Test
    fun `stored lyrics of a changed file turn stale, those of unchanged files stay`() = runTest {
        syncer.syncAdding(db, FakeSource("dav", listOf(track("a", "Gong", lastModified = 1), track("b", "Hoppipolla", track = 3, lastModified = 1))))
        val songs = db.libraryDao().observeSongRows().first().associate { it.title to it.songId }
        db.lyricsDao().upsert(LyricsEntity(songs.getValue("Gong"), LyricsKind.PLAIN, "Old", origin = "dav", fetchedAt = 1))
        db.lyricsDao().upsert(LyricsEntity(songs.getValue("Hoppipolla"), LyricsKind.PLAIN, "Text", origin = "dav", fetchedAt = 1))

        // The first file retagged (or only a new cover): its lyrics are asked for again, but kept for offline.
        syncer.syncAdding(db, FakeSource("dav", listOf(track("a", "Gong", lastModified = 2), track("b", "Hoppipolla", track = 3, lastModified = 1))))

        val gong = db.lyricsDao().get(songs.getValue("Gong"))!!
        assertEquals("Old", gong.content)
        assertEquals(LyricsEntity.STALE, gong.fetchedAt)
        assertEquals(1L, db.lyricsDao().get(songs.getValue("Hoppipolla"))!!.fetchedAt)
    }

    @Test
    fun `two tracks of one source with the same title stay two songs`() = runTest {
        val aerosmith = track("8", "Walk This Way", track = 8, album = "Greatest Hits", artist = "Aerosmith")
        val runDmc = aerosmith.copy(remoteId = "22", trackNumber = 22, artistDisplay = "Run-DMC • Aerosmith", durationMs = 299_000)
        syncer.syncAdding(db, FakeSource("nd", listOf(aerosmith, runDmc)))
        assertEquals(2, db.libraryDao().observeSongRows().first().size)

        // A second source with only one of the versions is merged into one of the two.
        syncer.syncAdding(db, FakeSource("local", listOf(aerosmith.copy(remoteId = "1"))))
        assertEquals(2, db.libraryDao().observeSongRows().first().size)
    }

    @Test
    fun `two tracks of one source with the same recording id or the same position stay two songs`() = runTest {
        // The same recording on CD 1 and as a bonus; two "Interlude" without track number.
        val original = track("1", "Hey Jude", track = 3, mbidTrack = "rec-1")
        val bonus = original.copy(remoteId = "2", discNumber = 2, trackNumber = 9)
        val interlude = track("3", "Interlude", track = 0)
        val interlude2 = interlude.copy(remoteId = "4", durationMs = 60_000)
        syncer.syncAdding(db, FakeSource("nd", listOf(original, bonus, interlude, interlude2)))
        assertEquals(4, db.libraryDao().observeSongRows().first().size)

        // A second source with the same tracks merges each track into one of the songs, without new ones.
        syncer.syncAdding(db, FakeSource("local", listOf(original, bonus, interlude, interlude2).map { it.copy(remoteId = "l" + it.remoteId) }))
        assertEquals(4, db.libraryDao().observeSongRows().first().size)
    }

    @Test
    fun `a new server id for the same track keeps history, playlist entries and the download`() = runTest {
        val gong = track("x", "Gong", track = 4, sizeBytes = 100)
        syncer.syncAdding(db, FakeSource("nd", listOf(gong, track("y", "Hoppípolla", track = 3))))
        val songId = db.libraryDao().observeSongRows().first().single { it.title == "Gong" }.songId
        db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = songId, playedAt = 1_000, listenedMs = 60_000))
        val playlistId = db.playlistDao().insertPlaylist(PlaylistEntity(name = "Mix", updatedAt = 1))
        db.playlistDao().insertEntries(listOf(PlaylistEntryEntity(playlistId = playlistId, songId = songId, position = 0)))
        db.downloadDao().insertIfAbsent(listOf(DownloadEntity("nd:x", songId, DownloadState.DONE, filePath = "/dl/x.flac")))

        // The server moved the folder: same track, new ID.
        syncer.syncAdding(db, FakeSource("nd", listOf(gong.copy(remoteId = "x2"), track("y", "Hoppípolla", track = 3))))

        val songs = db.libraryDao().observeSongRows().first()
        assertEquals(2, songs.size)
        val newId = songs.single { it.title == "Gong" }.songId
        assertEquals(listOf("nd:x2"), db.mergeDao().getSourcesOfSong(newId).map { it.uid })
        db.openHelper.readableDatabase.query("SELECT songId FROM play_events").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(newId, cursor.getLong(0))
        }
        assertEquals(listOf("Gong"), db.playlistDao().observeEntryRows(playlistId).first().map { it.song.title })
        val download = db.downloadDao().get("nd:x2")!!
        assertEquals(DownloadState.DONE, download.state)
        assertEquals(newId, download.songId)
    }

    @Test
    fun `a download follows its source when that is retagged into another song`() = runTest {
        val song = track("x", "Glósóli", track = 2)
        syncer.syncAdding(db, FakeSource("nd", listOf(song)))
        syncer.syncAdding(db, FakeSource("plex", listOf(song.copy(remoteId = "p"))))
        val shared = db.libraryDao().observeSongRows().first().single().songId
        db.downloadDao().insertIfAbsent(
            listOf(
                DownloadEntity("nd:x", shared, DownloadState.DONE, filePath = "/dl/x.flac"),
                DownloadEntity("plex:p", shared, DownloadState.DONE, filePath = "/dl/p.flac"),
            ),
        )

        // Retagged only on the second server: its source moves to a song of its own.
        val retagged = song.copy(remoteId = "p", title = "Sæglópur", trackNumber = 6, lastModified = 2)
        syncer.syncAdding(db, FakeSource("plex", listOf(retagged)))

        val own = db.libraryDao().observeSongRows().first().single { it.title == "Sæglópur" }.songId
        assertEquals(own, db.downloadDao().get("plex:p")!!.songId)
        assertEquals(shared, db.downloadDao().get("nd:x")!!.songId)

        // One left behind by an earlier version is put right by the next full sync.
        db.mergeDao().setDownloadSong("plex:p", shared)
        syncer.syncAdding(db, FakeSource("plex", listOf(retagged)))
        assertEquals(own, db.downloadDao().get("plex:p")!!.songId)
    }

    @Test
    fun `a new server id for the same track keeps the removed download removed`() = runTest {
        val gong = track("x", "Gong", track = 4, sizeBytes = 100)
        syncer.syncAdding(db, FakeSource("nd", listOf(gong, track("y", "Hoppípolla", track = 3))))
        val songId = db.libraryDao().observeSongRows().first().single { it.title == "Gong" }.songId
        db.downloadDao().exclude(listOf(DownloadExclusionEntity(songId, excludedAt = 1_000)))

        syncer.syncAdding(db, FakeSource("nd", listOf(gong.copy(remoteId = "x2"), track("y", "Hoppípolla", track = 3))))

        val newId = db.libraryDao().observeSongRows().first().single { it.title == "Gong" }.songId
        assertEquals(listOf(newId), db.downloadDao().getExcluded(listOf(songId, newId)))
    }

    @Test
    fun `a removed track an automation fetched again under its new id before the full sync loses that download`() = runTest {
        // review5 8.16 D4: a quick sync brought the new ID first, and the automation downloaded it without the exclusion.
        val gong = track("x", "Gong", track = 4, sizeBytes = 100)
        val hoppipolla = track("y", "Hoppípolla", track = 3)
        syncer.syncAdding(db, FakeSource("nd", listOf(gong, hoppipolla)))
        val songId = db.libraryDao().observeSongRows().first().single { it.title == "Gong" }.songId
        db.downloadDao().exclude(listOf(DownloadExclusionEntity(songId, excludedAt = 1_000)))
        syncer.syncAdding(db, FakeSource("nd", listOf(gong, gong.copy(remoteId = "x2"), hoppipolla)))
        val twin = db.libraryDao().observeSongRows().first().single { it.title == "Gong" && it.songId != songId }.songId
        val otherId = db.libraryDao().observeSongRows().first().single { it.title == "Hoppípolla" }.songId
        db.downloadDao().insertIfAbsent(
            listOf(
                DownloadEntity("nd:x2", twin, DownloadState.DONE, filePath = "/dl/x2.flac", pinnedBy = "favorites"),
                DownloadEntity("nd:y", otherId, DownloadState.DONE, filePath = "/dl/y.flac", pinnedBy = "favorites"),
            ),
        )

        syncer.syncAdding(db, FakeSource("nd", listOf(gong.copy(remoteId = "x2"), hoppipolla)))

        assertEquals(listOf(twin), db.downloadDao().getExcluded(listOf(songId, twin)))
        assertEquals(null, db.downloadDao().get("nd:x2"))
        assertEquals("other automatic downloads stay", DownloadState.DONE, db.downloadDao().get("nd:y")?.state)
    }

    @Test
    fun `a removed track does not hand its history to a different track of the album`() = runTest {
        syncer.syncAdding(db, FakeSource("nd", listOf(track("x", "Gong", track = 4), track("y", "Hoppípolla", track = 3))))
        val songId = db.libraryDao().observeSongRows().first().single { it.title == "Gong" }.songId
        db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = songId, playedAt = 1_000, listenedMs = 60_000))

        syncer.syncAdding(db, FakeSource("nd", listOf(track("y", "Hoppípolla", track = 3))))

        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM play_events").use { cursor ->
            cursor.moveToFirst()
            assertEquals(0, cursor.getInt(0))
        }
    }

    @Test
    fun `a song with several sources takes its genres from the source with the best quality`() = runTest {
        val mp3 = track("1", "Hoppípolla").copy(genre = "Rock", genres = listOf("Rock", "Pop"), mimeType = "audio/mpeg", bitRate = 320)
        val flac = mp3.copy(remoteId = "2", genre = "Post-Rock", genres = listOf("Post-Rock"), mimeType = "audio/flac", bitRate = 900)
        suspend fun genres() = db.libraryDao().observeGenreRows().first().map { it.name }

        // First the lower-quality source, then the lossless one: its genres apply.
        syncer.syncAdding(db, FakeSource("nd", listOf(mp3)))
        assertEquals(listOf("Pop", "Rock"), genres())
        syncer.syncAdding(db, FakeSource("jf", listOf(flac)))
        assertEquals(1, db.libraryDao().observeSongRows().first().size)
        assertEquals(listOf("Post-Rock"), genres())

        // Another, lower-quality source changes nothing.
        syncer.syncAdding(db, FakeSource("em", listOf(mp3.copy(remoteId = "3", genres = listOf("Schlager"), genre = "Schlager", bitRate = 128))))
        assertEquals(listOf("Post-Rock"), genres())
    }

    @Test
    fun `a song keeps all genres of its source and follows when they change`() = runTest {
        val walk = track("x", "Walk This Way").copy(genre = "Hip-Hop", genres = listOf("Hip-Hop", "Rap", "rap "))
        syncer.syncAdding(db, FakeSource("nd", listOf(walk)))

        val library = db.libraryDao()
        assertEquals(listOf("Hip-Hop", "Rap"), library.observeGenreRows().first().map { it.name })
        assertEquals(listOf("Walk This Way"), library.getSongRowsOfGenre(Genre.key("RAP")).map { it.title })
        assertEquals("Hip-Hop", db.mergeDao().getSong(library.observeSongRows().first().single().songId)!!.genre)

        // Retagged: only Rock now.
        syncer.syncAdding(db, FakeSource("nd", listOf(walk.copy(genre = "Rock", genres = listOf("Rock"), lastModified = 2))))
        assertEquals(listOf("Rock"), library.observeGenreRows().first().map { it.name })
    }

    private fun track(
        remoteId: String,
        title: String,
        track: Int = 1,
        album: String = "Takk...",
        artist: String = "Sigur Rós",
        year: Int? = 2005,
        mbidAlbum: String? = null,
        mbidTrack: String? = null,
        lastModified: Long = 1,
        sizeBytes: Long? = null,
    ) = RawTrack(
        remoteId = remoteId,
        title = title,
        artistDisplay = artist,
        artists = listOf(RawArtist(artist)),
        albumTitle = album,
        albumArtistDisplay = artist,
        albumArtists = listOf(RawArtist(artist)),
        trackNumber = track,
        durationMs = 300_000,
        year = year,
        mbidAlbum = mbidAlbum,
        mbidTrack = mbidTrack,
        lastModified = lastModified,
        sizeBytes = sizeBytes,
    )

    private class FakeSource(
        override val sourceId: String,
        private val tracks: List<RawTrack>,
        private val failAfterFirstBatch: Boolean = false,
        private val unreachable: Boolean = false,
    ) : MusicDataSource {
        override val type = if (sourceId == "local") SourceType.LOCAL else SourceType.SUBSONIC
        override val displayName = sourceId

        override fun fullScan(): Flow<SourceBatch> = flow {
            if (unreachable) throw IOException("No route to host")
            emit(SourceBatch(tracks))
            if (failAfterFirstBatch) error("Connection aborted")
        }

        override suspend fun resolvePlayback(remoteId: String) = PlaybackLocation.LocalFile(Uri.EMPTY)

        override suspend fun loadArtwork(remoteId: String, sizePx: Int): Bitmap? = null
    }
}
