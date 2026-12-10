package de.kleinabersmart.earloft.core.database

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.dao.LibraryDao
import de.kleinabersmart.earloft.core.database.dao.MergeDao
import de.kleinabersmart.earloft.core.database.dao.NOT_SERVER_TYPES
import de.kleinabersmart.earloft.core.database.dao.NO_USER_DATA_TYPES
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.entity.AlbumArtistCrossRef
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.ArtistEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import de.kleinabersmart.earloft.core.database.entity.PlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.SongArtistCrossRef
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongGenreEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.database.model.SongLastPlayedRow
import de.kleinabersmart.earloft.core.model.DownloadState
import de.kleinabersmart.earloft.core.model.Genre
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryDaoTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var sourceDao: SourceDao
    private lateinit var libraryDao: LibraryDao
    private lateinit var mergeDao: MergeDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            EarLoftDatabase::class.java,
        ).allowMainThreadQueries().build()
        sourceDao = db.sourceDao()
        libraryDao = db.libraryDao()
        mergeDao = db.mergeDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun strings(sql: String): List<String> = db.query(sql, null).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

    @Test
    fun `removing a source keeps songs that another source still provides`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        sourceDao.upsert(SourceEntity(sourceId = NAVIDROME, type = SourceType.SUBSONIC, name = "Navidrome"))
        val albumId = mergeDao.insertAlbum(album("Ágætis byrjun", "Sigur Rós"))
        val shared = insertSong(song(albumId, "Svefn-g-englar", track = 1))
        val localOnly = insertSong(song(albumId, "Starálfur", track = 2))
        mergeDao.insertSongSource(songSource(shared, LOCAL, "1"))
        mergeDao.insertSongSource(songSource(shared, NAVIDROME, "a"))
        mergeDao.insertSongSource(songSource(localOnly, LOCAL, "2"))

        sourceDao.delete(LOCAL)
        libraryDao.cleanupOrphans()

        assertEquals(listOf("Svefn-g-englar"), strings("SELECT title FROM songs WHERE albumId = $albumId"))
        assertEquals(listOf("$NAVIDROME:a"), mergeDao.getSourcesOfSong(shared).map { it.uid })
    }

    @Test
    fun `server queries skip the device sources and follow isServer and hasUserData`() = runTest {
        assertEquals(
            SourceType.entries.filterNot { it.isServer }.joinToString(", ", "(", ")") { "'${it.name}'" },
            NOT_SERVER_TYPES,
        )
        assertEquals(
            SourceType.entries.filterNot { it.hasUserData }.joinToString(", ", "(", ")") { "'${it.name}'" },
            NO_USER_DATA_TYPES,
        )
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        sourceDao.upsert(SourceEntity(sourceId = PHONE, type = SourceType.PHONE, name = "Phone"))
        sourceDao.upsert(SourceEntity(sourceId = NAVIDROME, type = SourceType.SUBSONIC, name = "Navidrome"))
        sourceDao.upsert(SourceEntity(sourceId = WEBDAV, type = SourceType.WEBDAV, name = "File share"))
        val albumId = mergeDao.insertAlbum(album("Ágætis byrjun", "Sigur Rós"))
        val songId = insertSong(song(albumId, "Svefn-g-englar", track = 1))
        mergeDao.insertSongSource(songSource(songId, LOCAL, "1"))
        mergeDao.insertSongSource(songSource(songId, PHONE, "local:1"))
        mergeDao.insertSongSource(songSource(songId, NAVIDROME, "a"))
        mergeDao.insertSongSource(songSource(songId, WEBDAV, "Music/a.flac"))

        // The file share is a server, but it keeps no favorites.
        assertEquals(setOf(NAVIDROME, WEBDAV), sourceDao.getServers().map { it.sourceId }.toSet())
        assertEquals(listOf("$NAVIDROME:a"), db.syncDao().getServerSources(songId).map { it.uid })
        assertEquals(
            setOf("$NAVIDROME:a", "$WEBDAV:Music/a.flac"),
            db.lyricsDao().getServerSources(songId).map { it.uid }.toSet(),
        )

        // A disabled server is not asked for lyrics.
        sourceDao.upsert(SourceEntity(sourceId = NAVIDROME, type = SourceType.SUBSONIC, name = "Navidrome", enabled = false))
        assertEquals(listOf("$WEBDAV:Music/a.flac"), db.lyricsDao().getServerSources(songId).map { it.uid })
    }

    @Test
    fun `cleanup removes empty albums and unreferenced artists`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        val artistId = mergeDao.insertArtist(
            ArtistEntity(name = "Sigur Rós", sortName = "Sigur Rós", normName = "sigurros"),
        )
        val albumId = mergeDao.insertAlbum(album("Takk...", "Sigur Rós"))
        val songId = insertSong(song(albumId, "Hoppípolla", track = 3))
        mergeDao.insertSongSource(songSource(songId, LOCAL, "7"))
        mergeDao.insertSongArtist(SongArtistCrossRef(songId, artistId, position = 0))
        mergeDao.insertAlbumArtist(AlbumArtistCrossRef(albumId, artistId, position = 0))

        sourceDao.delete(LOCAL)
        libraryDao.cleanupOrphans()

        assertTrue(strings("SELECT title FROM albums").isEmpty())
        assertTrue(strings("SELECT name FROM artists").isEmpty())
    }

    @Test(expected = SQLiteConstraintException::class)
    fun `the same remote id cannot be stored twice for one source`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = NAVIDROME, type = SourceType.SUBSONIC, name = "Navidrome"))
        val albumId = mergeDao.insertAlbum(album("Takk...", "Sigur Rós"))
        val songId = insertSong(song(albumId, "Glósóli", track = 2))
        mergeDao.insertSongSource(songSource(songId, NAVIDROME, "x"))
        mergeDao.insertSongSource(songSource(songId, NAVIDROME, "x").copy(uid = "other"))
    }

    @Test
    fun `full text search ignores case and diacritics`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        val artistId = mergeDao.insertArtist(
            ArtistEntity(name = "Sigur Rós", sortName = "Sigur Rós", normName = "sigurros"),
        )
        val albumId = mergeDao.insertAlbum(album("Takk...", "Sigur Rós"))
        mergeDao.insertAlbumArtist(AlbumArtistCrossRef(albumId, artistId, position = 0))
        val songId = insertSong(song(albumId, "Hoppípolla", track = 3))
        mergeDao.insertSongSource(songSource(songId, LOCAL, "7"))

        assertEquals(listOf("Hoppípolla"), libraryDao.searchSongRows("HOPPI*", 10).map { it.title })
        assertEquals(listOf("Takk..."), libraryDao.searchAlbumRows("takk*", 10).map { it.title })
        assertEquals(listOf("Sigur Rós"), libraryDao.searchArtistRows("sigur* ros*", 10).map { it.name })
        assertTrue(libraryDao.searchSongRows("glosoli*", 10).isEmpty())
    }

    @Test
    fun `album rows count songs and queue skips unknown songs`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        val albumId = mergeDao.insertAlbum(album("Takk...", "Sigur Rós"))
        val first = insertSong(song(albumId, "Glósóli", track = 2))
        val second = insertSong(song(albumId, "Hoppípolla", track = 3))
        mergeDao.insertSongSource(songSource(first, LOCAL, "1"))
        mergeDao.insertSongSource(songSource(second, LOCAL, "2"))

        assertEquals(2, libraryDao.observeAlbumRows().first().single().songCount)

        val playbackDao = db.playbackDao()
        playbackDao.replaceQueue(listOf(second, 999L, first))
        assertEquals(listOf(second, first), playbackDao.getQueueSongIds())
    }

    @Test
    fun `genres merge spellings, count visible songs and list their albums`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        sourceDao.upsert(SourceEntity(sourceId = NAVIDROME, type = SourceType.SUBSONIC, name = "Navidrome", enabled = false))
        val takk = mergeDao.insertAlbum(album("Takk...", "Sigur Rós"))
        val agaetis = mergeDao.insertAlbum(album("Ágætis byrjun", "Sigur Rós"))
        val hidden = mergeDao.insertAlbum(album("Kveikur", "Sigur Rós"))
        val songs = listOf(
            insertSong(song(takk, "Glósóli", track = 2).copy(genre = "Post-Rock")),
            insertSong(song(takk, "Hoppípolla", track = 3).copy(genre = "post-rock")),
            insertSong(song(agaetis, "Svefn-g-englar", track = 1).copy(genre = "Post-Rock")),
            // Two genres: counts for both.
            insertSong(song(agaetis, "Starálfur", track = 2).copy(genre = "Ambient|post-rock")),
            insertSong(song(agaetis, "Flugufrelsarinn", track = 3).copy(genre = " ")),
        )
        songs.forEachIndexed { index, songId -> mergeDao.insertSongSource(songSource(songId, LOCAL, "$index")) }
        // Only on a disabled server: doesn't count.
        val hiddenSong = insertSong(song(hidden, "Brennisteinn", track = 1).copy(genre = "Post-Rock"))
        mergeDao.insertSongSource(songSource(hiddenSong, NAVIDROME, "k"))

        val genres = libraryDao.observeGenreRows().first()
        assertEquals(listOf("Ambient", "Post-Rock"), genres.map { it.name })
        assertEquals(2, genres[1].albumCount)
        assertEquals(4, genres[1].songCount)

        assertEquals(
            setOf(takk to "Post-Rock", takk to "post-rock", agaetis to "Post-Rock", agaetis to "Ambient", agaetis to "post-rock"),
            libraryDao.observeAlbumGenreRows().first().map { it.albumId to it.genre }.toSet(),
        )

        assertEquals(
            listOf("Glósóli", "Hoppípolla", "Svefn-g-englar", "Starálfur", "Flugufrelsarinn"),
            libraryDao.getSongRowsOfAlbums(listOf(agaetis, takk)).sortedBy { it.albumId != takk }.map { it.title },
        )

        val albums = libraryDao.observeAlbumRowsOfGenre(Genre.key("POST-ROCK")).first()
        assertEquals(listOf("Takk...", "Ágætis byrjun").sorted(), albums.map { it.title }.sorted())
        // The song count applies to the whole album, not just the genre.
        assertEquals(3, albums.single { it.albumId == agaetis }.songCount)
        assertEquals(
            listOf("Glósóli", "Hoppípolla", "Svefn-g-englar", "Starálfur").sorted(),
            libraryDao.getSongRowsOfGenre("post-rock").map { it.title }.sorted(),
        )
    }

    @Test
    fun `decades group visible albums by year`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        sourceDao.upsert(SourceEntity(sourceId = NAVIDROME, type = SourceType.SUBSONIC, name = "Navidrome", enabled = false))
        val takk = mergeDao.insertAlbum(album("Takk...", "Sigur Rós").copy(year = 2005))
        val agaetis = mergeDao.insertAlbum(album("Ágætis byrjun", "Sigur Rós").copy(year = 1999))
        val von = mergeDao.insertAlbum(album("Von", "Sigur Rós").copy(year = 1997))
        val noYear = mergeDao.insertAlbum(album("Demo", "Sigur Rós").copy(year = 0))
        val hidden = mergeDao.insertAlbum(album("Kveikur", "Sigur Rós").copy(year = 2013))
        listOf(takk, agaetis, von, noYear).forEachIndexed { index, albumId ->
            val songId = insertSong(song(albumId, "Song $index", track = 1))
            mergeDao.insertSongSource(songSource(songId, LOCAL, "$index"))
        }
        // Only on a disabled server: doesn't count.
        val hiddenSong = insertSong(song(hidden, "Brennisteinn", track = 1))
        mergeDao.insertSongSource(songSource(hiddenSong, NAVIDROME, "k"))

        val decades = libraryDao.observeDecadeRows().first()
        assertEquals(listOf(1990 to 2, 2000 to 1), decades.map { it.startYear to it.albumCount })
    }

    @Test
    fun `albums, artists and songs follow the chosen order`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        val beatles = mergeDao.insertArtist(ArtistEntity(name = "The Beatles", sortName = "Beatles", normName = "thebeatles"))
        val abba = mergeDao.insertArtist(ArtistEntity(name = "ABBA", sortName = "ABBA", normName = "abba"))
        val help = mergeDao.insertAlbum(album("Help!", "The Beatles").copy(year = 1965))
        val arrival = mergeDao.insertAlbum(album("Arrival", "ABBA").copy(year = 1976))
        val abbeyRoad = mergeDao.insertAlbum(album("Abbey Road", "The Beatles").copy(year = 1969))
        mergeDao.insertAlbumArtist(AlbumArtistCrossRef(help, beatles, 0))
        mergeDao.insertAlbumArtist(AlbumArtistCrossRef(abbeyRoad, beatles, 0))
        mergeDao.insertAlbumArtist(AlbumArtistCrossRef(arrival, abba, 0))
        val songs = listOf(
            Triple(help, "Yesterday", beatles) to 3L,
            Triple(arrival, "Dancing Queen", abba) to 1L,
            Triple(abbeyRoad, "Something", beatles) to 2L,
        ).mapIndexed { index, (song, added) ->
            val (albumId, title, artistId) = song
            val songId = insertSong(song(albumId, title, track = 1).copy(dateAdded = added))
            mergeDao.insertSongSource(songSource(songId, LOCAL, "$index"))
            mergeDao.insertSongArtist(SongArtistCrossRef(songId, artistId, 0))
            songId
        }

        suspend fun albums(sort: String) = libraryDao.observeAlbumRowsSorted(sort).first().map { it.title }
        assertEquals(listOf("Abbey Road", "Arrival", "Help!"), albums("TITLE"))
        // "The Beatles" is under B, within that by year.
        assertEquals(listOf("Arrival", "Help!", "Abbey Road"), albums("ARTIST"))
        assertEquals(listOf("Arrival", "Abbey Road", "Help!"), albums("YEAR"))
        assertEquals(listOf("Help!", "Abbey Road", "Arrival"), albums("RECENTLY_ADDED"))

        db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = songs[1], playedAt = 100, listenedMs = 1))
        db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = songs[0], playedAt = 200, listenedMs = 1))
        assertEquals(listOf("Help!", "Arrival", "Abbey Road"), libraryDao.observeAlbumRowsByLastPlayed().first().map { it.title })

        assertEquals(listOf("ABBA", "The Beatles"), libraryDao.observeArtistRowsSorted("NAME").first().map { it.name })
        assertEquals(listOf("The Beatles", "ABBA"), libraryDao.observeArtistRowsSorted("ALBUM_COUNT").first().map { it.name })

        suspend fun songs(sort: String) = libraryDao.observeSongRowsSorted(sort).first().map { it.title }
        assertEquals(listOf("Dancing Queen", "Something", "Yesterday"), songs("TITLE"))
        assertEquals(listOf("Dancing Queen", "Something", "Yesterday"), songs("ARTIST"))
        assertEquals(listOf("Something", "Dancing Queen", "Yesterday"), songs("ALBUM"))
        assertEquals(listOf("Yesterday", "Something", "Dancing Queen"), songs("RECENTLY_ADDED"))
    }

    @Test
    fun `most played albums count plays in the period`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        val takk = mergeDao.insertAlbum(album("Takk...", "Sigur Rós"))
        val agaetis = mergeDao.insertAlbum(album("Ágætis byrjun", "Sigur Rós"))
        val glosoli = insertSong(song(takk, "Glósóli", track = 2))
        val hoppipolla = insertSong(song(takk, "Hoppípolla", track = 3))
        val svefn = insertSong(song(agaetis, "Svefn-g-englar", track = 1))
        listOf(glosoli, hoppipolla, svefn).forEachIndexed { index, songId -> mergeDao.insertSongSource(songSource(songId, LOCAL, "$index")) }
        val playback = db.playbackDao()
        // Takk: three plays in the period, one before; Ágætis: four, but only two in the period.
        listOf(glosoli to 1_000L, hoppipolla to 1_100L, glosoli to 1_200L, glosoli to 10L, svefn to 1_300L, svefn to 1_400L, svefn to 5L, svefn to 6L)
            .forEach { (songId, at) -> playback.insertPlayEventIfSongExists(PlayEventEntity(songId = songId, playedAt = at, listenedMs = 1)) }

        val rows = libraryDao.observeMostPlayedAlbumRows(since = 1_000, minPlays = 2, limit = 10).first()
        assertEquals(listOf("Takk...", "Ágætis byrjun"), rows.map { it.title })
        assertEquals(2, rows.first().songCount)
        assertEquals(listOf("Takk..."), libraryDao.observeMostPlayedAlbumRows(since = 1_000, minPlays = 3, limit = 10).first().map { it.title })
    }

    @Test
    fun `most played albums carry the seed color and the newest visible song`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        val takk = mergeDao.insertAlbum(album("Takk...", "Sigur Rós").copy(seedColor = 0x336699))
        val played = insertSong(song(takk, "Glósóli", track = 2).copy(dateAdded = 100))
        val unplayed = insertSong(song(takk, "Hoppípolla", track = 3).copy(dateAdded = 200))
        mergeDao.insertSongSource(songSource(played, LOCAL, "1"))
        mergeDao.insertSongSource(songSource(unplayed, LOCAL, "2"))
        db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = played, playedAt = 1_000, listenedMs = 1))

        val row = libraryDao.observeMostPlayedAlbumRows(since = 0, minPlays = 1, limit = 10).first().single()

        assertEquals(0x336699, row.seedColor)
        assertEquals(200L, row.addedAt)
        assertEquals(null, row.lastPlayedAt)
    }

    @Test
    fun `last plays since a time are the newest play of each song played since then`() = runTest {
        val takk = mergeDao.insertAlbum(album("Takk...", "Sigur Rós"))
        val glosoli = insertSong(song(takk, "Glósóli", track = 2))
        val hoppipolla = insertSong(song(takk, "Hoppípolla", track = 3))
        val playback = db.playbackDao()
        listOf(glosoli to 500L, glosoli to 1_500L, glosoli to 1_200L, hoppipolla to 900L)
            .forEach { (songId, at) -> playback.insertPlayEventIfSongExists(PlayEventEntity(songId = songId, playedAt = at, listenedMs = 1)) }

        assertEquals(listOf(SongLastPlayedRow(glosoli, 1_500)), playback.observeLastPlayedSince(1_000).first())
        assertEquals(2, playback.observeLastPlayedSince(0).first().size)
    }

    @Test
    fun `most played albums do not count songs of a switched off server`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        sourceDao.upsert(SourceEntity(sourceId = NAVIDROME, type = SourceType.SUBSONIC, name = "Navidrome", enabled = false))
        val takk = mergeDao.insertAlbum(album("Takk...", "Sigur Rós"))
        val glosoli = insertSong(song(takk, "Glósóli", track = 2))
        val hidden = insertSong(song(takk, "Hoppípolla", track = 3))
        mergeDao.insertSongSource(songSource(glosoli, LOCAL, "1"))
        mergeDao.insertSongSource(songSource(hidden, NAVIDROME, "a"))
        val playback = db.playbackDao()
        playback.insertPlayEventIfSongExists(PlayEventEntity(songId = glosoli, playedAt = 1_000, listenedMs = 1))

        val rows = libraryDao.observeMostPlayedAlbumRows(since = 0, minPlays = 1, limit = 10).first()

        assertEquals(1, rows.single().songCount)
        assertEquals(1, libraryDao.observeAlbumRows().first().single().songCount)
    }

    @Test
    fun `artist page lists all songs, most played and appearances`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        val jonsi = mergeDao.insertArtist(ArtistEntity(name = "Jónsi", sortName = "Jónsi", normName = "jonsi"))
        val sigur = mergeDao.insertArtist(ArtistEntity(name = "Sigur Rós", sortName = "Sigur Rós", normName = "sigurros"))
        val go = mergeDao.insertAlbum(album("Go", "Jónsi").copy(year = 2010))
        val takk = mergeDao.insertAlbum(album("Takk...", "Sigur Rós").copy(year = 2005))
        mergeDao.insertAlbumArtist(AlbumArtistCrossRef(go, jonsi, 0))
        mergeDao.insertAlbumArtist(AlbumArtistCrossRef(takk, sigur, 0))
        val boyLilikoi = insertSong(song(go, "Boy Lilikoi", track = 2))
        val goDo = insertSong(song(go, "Go Do", track = 1))
        val glosoli = insertSong(song(takk, "Glósóli", track = 2))
        val hoppipolla = insertSong(song(takk, "Hoppípolla", track = 3))
        listOf(boyLilikoi, goDo, glosoli, hoppipolla).forEachIndexed { index, songId ->
            mergeDao.insertSongSource(songSource(songId, LOCAL, "$index"))
        }
        mergeDao.insertSongArtist(SongArtistCrossRef(goDo, jonsi, 0))
        mergeDao.insertSongArtist(SongArtistCrossRef(boyLilikoi, jonsi, 0))
        mergeDao.insertSongArtist(SongArtistCrossRef(glosoli, sigur, 0))
        // Jónsi also sings on "Takk..." (only this one song).
        mergeDao.insertSongArtist(SongArtistCrossRef(hoppipolla, sigur, 0))
        mergeDao.insertSongArtist(SongArtistCrossRef(hoppipolla, jonsi, 1))

        // By year: first "Takk..." (2005) with only Hoppípolla, then "Go" in album order.
        assertEquals(listOf("Hoppípolla", "Go Do", "Boy Lilikoi"), libraryDao.getSongRowsOfArtist(jonsi).map { it.title })
        assertEquals(listOf("Takk..."), libraryDao.observeAppearsOnAlbumRows(jonsi).first().map { it.title })
        assertTrue(libraryDao.observeAppearsOnAlbumRows(sigur).first().isEmpty())

        assertTrue(libraryDao.observeTopSongRowsOfArtist(jonsi, 5).first().isEmpty())
        val playback = db.playbackDao()
        listOf(boyLilikoi to 1L, hoppipolla to 2L, hoppipolla to 3L, glosoli to 4L)
            .forEach { (songId, at) -> playback.insertPlayEventIfSongExists(PlayEventEntity(songId = songId, playedAt = at, listenedMs = 1)) }
        assertEquals(listOf("Hoppípolla", "Boy Lilikoi"), libraryDao.observeTopSongRowsOfArtist(jonsi, 5).first().map { it.title })
        assertEquals(listOf("Hoppípolla"), libraryDao.observeTopSongRowsOfArtist(jonsi, 1).first().map { it.title })
    }

    @Test
    fun `mix candidates match genre, artist or year and carry the play history`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        sourceDao.upsert(SourceEntity(sourceId = NAVIDROME, type = SourceType.SUBSONIC, name = "Navidrome", enabled = false))
        val jonsi = mergeDao.insertArtist(ArtistEntity(name = "Jónsi", sortName = "Jónsi", normName = "jonsi"))
        val sigur = mergeDao.insertArtist(ArtistEntity(name = "Sigur Rós", sortName = "Sigur Rós", normName = "sigurros"))
        val go = mergeDao.insertAlbum(album("Go", "Jónsi").copy(year = 2010))
        val takk = mergeDao.insertAlbum(album("Takk...", "Sigur Rós").copy(year = 2005))
        val old = mergeDao.insertAlbum(album("Old", "Someone").copy(year = 1970))
        mergeDao.insertAlbumArtist(AlbumArtistCrossRef(go, jonsi, 0))
        mergeDao.insertAlbumArtist(AlbumArtistCrossRef(takk, sigur, 0))
        val goDo = insertSong(song(go, "Go Do", track = 1).copy(genre = "Post-Rock"))
        val glosoli = insertSong(song(takk, "Glósóli", track = 2).copy(genre = "post-rock"))
        val hoppipolla = insertSong(song(takk, "Hoppípolla", track = 3).copy(genre = "Ambient"))
        val oldSong = insertSong(song(old, "Old Song", track = 1).copy(genre = "Jazz", year = 2008))
        val hidden = insertSong(song(old, "Hidden", track = 2).copy(genre = "Post-Rock"))
        listOf(goDo, glosoli, hoppipolla, oldSong).forEachIndexed { index, songId ->
            mergeDao.insertSongSource(songSource(songId, LOCAL, "$index"))
        }
        mergeDao.insertSongSource(songSource(hidden, NAVIDROME, "h"))
        mergeDao.insertSongArtist(SongArtistCrossRef(goDo, jonsi, 0))
        db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = goDo, playedAt = 5, listenedMs = 1))
        db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = goDo, playedAt = 9, listenedMs = 1))

        val seed = libraryDao.getMixRows(listOf(goDo, glosoli)).associateBy { it.songId }
        assertEquals(jonsi, seed.getValue(goDo).artistId)
        // Without a song artist the album artist counts, without a song year the album's.
        assertEquals(sigur, seed.getValue(glosoli).artistId)
        assertEquals(2005, seed.getValue(glosoli).year)
        assertEquals(2, seed.getValue(goDo).playCount)
        assertEquals(9L, seed.getValue(goDo).lastPlayedAt)

        suspend fun ids(genres: List<String>, artists: List<Long>, from: Int, to: Int) =
            libraryDao.getMixCandidates(genres, artists, from, to, limit = 10).map { it.songId }.toSet()
        // Genre as key (spellings merged); the song of the disabled server is missing.
        assertEquals(setOf(goDo, glosoli), ids(listOf(Genre.key("POST-ROCK")), emptyList(), 1, 0))
        assertEquals("Post-Rock", seed.getValue(goDo).genres)
        assertEquals(setOf(glosoli, hoppipolla), ids(emptyList(), listOf(sigur), 1, 0))
        // The song year takes precedence: "Old Song" (2008) matches although its album is from 1970.
        assertEquals(setOf(goDo, oldSong), ids(emptyList(), emptyList(), 2007, 2012))
        assertEquals(4, libraryDao.getRandomMixCandidates(10).size)

        assertEquals(listOf(goDo), libraryDao.getSongIdsByRemoteId(LOCAL, listOf("0", "x")).map { it.songId })
    }

    @Test
    fun `offline mix candidates are local files and finished downloads only`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        sourceDao.upsert(SourceEntity(sourceId = NAVIDROME, type = SourceType.SUBSONIC, name = "Navidrome"))
        val takk = mergeDao.insertAlbum(album("Takk...", "Sigur Rós"))
        val local = insertSong(song(takk, "Glósóli", track = 2))
        val downloaded = insertSong(song(takk, "Hoppípolla", track = 3))
        val queued = insertSong(song(takk, "Með blóðnasir", track = 4))
        val streamOnly = insertSong(song(takk, "Sæglopur", track = 5))
        mergeDao.insertSongSource(songSource(local, LOCAL, "1"))
        listOf(downloaded, queued, streamOnly).forEach { mergeDao.insertSongSource(songSource(it, NAVIDROME, "$it")) }
        db.downloadDao().insertIfAbsent(
            listOf(
                DownloadEntity("$NAVIDROME:$downloaded", downloaded, DownloadState.DONE, filePath = "/dl/a"),
                DownloadEntity("$NAVIDROME:$queued", queued, DownloadState.QUEUED),
            ),
        )

        assertEquals(setOf(local, downloaded), libraryDao.getOfflineMixCandidates(10).map { it.songId }.toSet())
    }

    @Test
    fun `music statistics rank songs, albums, artists and genres in the period`() = runTest {
        sourceDao.upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        sourceDao.upsert(SourceEntity(sourceId = NAVIDROME, type = SourceType.SUBSONIC, name = "Navidrome", enabled = false))
        val jonsi = mergeDao.insertArtist(ArtistEntity(name = "Jónsi", sortName = "Jónsi", normName = "jonsi"))
        val sigur = mergeDao.insertArtist(ArtistEntity(name = "Sigur Rós", sortName = "Sigur Rós", normName = "sigurros"))
        val go = mergeDao.insertAlbum(album("Go", "Jónsi"))
        val takk = mergeDao.insertAlbum(album("Takk...", "Sigur Rós"))
        mergeDao.insertAlbumArtist(AlbumArtistCrossRef(go, jonsi, 0))
        mergeDao.insertAlbumArtist(AlbumArtistCrossRef(takk, sigur, 0))
        val goDo = insertSong(song(go, "Go Do", track = 1).copy(genre = "Post-Rock"))
        val glosoli = insertSong(song(takk, "Glósóli", track = 2).copy(genre = "post-rock"))
        val hoppipolla = insertSong(song(takk, "Hoppípolla", track = 3))
        val hidden = insertSong(song(takk, "Hidden", track = 4).copy(genre = "Jazz"))
        listOf(goDo, glosoli, hoppipolla).forEachIndexed { index, songId -> mergeDao.insertSongSource(songSource(songId, LOCAL, "$index")) }
        mergeDao.insertSongSource(songSource(hidden, NAVIDROME, "h"))
        // Hoppípolla: song artist Jónsi instead of album artist.
        mergeDao.insertSongArtist(SongArtistCrossRef(hoppipolla, jonsi, 0))
        val playback = db.playbackDao()
        // In the period [100, 200): Glósóli 3×, Go Do 2×, Hoppípolla 1×; before that Hoppípolla 5×, Hidden is hidden.
        (listOf(glosoli to 100L, glosoli to 110L, glosoli to 120L, goDo to 130L, goDo to 140L, hoppipolla to 150L, hidden to 160L, hidden to 170L) +
            List(5) { hoppipolla to it.toLong() })
            .forEach { (songId, at) -> playback.insertPlayEventIfSongExists(PlayEventEntity(songId = songId, playedAt = at, listenedMs = 10)) }

        val songs = libraryDao.observeTopSongs(100, 200, 10).first()
        assertEquals(listOf("Glósóli" to 3, "Go Do" to 2, "Hoppípolla" to 1), songs.map { it.title to it.plays })
        assertEquals(30L, songs.first().listenedMs)
        assertEquals(takk, songs.first().albumId)
        assertEquals(listOf("Takk..." to 4, "Go" to 2), libraryDao.observeTopAlbums(100, 200, 10).first().map { it.title to it.plays })
        // Tie: most recently played first (Hoppípolla counts for Jónsi).
        assertEquals(listOf("Jónsi" to 3, "Sigur Rós" to 3), libraryDao.observeTopArtists(100, 200, 10).first().map { it.title to it.plays })
        // Spellings merged; songs without a genre are missing.
        assertEquals(listOf(5), libraryDao.observeTopGenres(100, 200, 10).first().map { it.plays })
        assertEquals(listOf("Hoppípolla"), libraryDao.observeTopSongs(0, 100, 1).first().map { it.title })
        // All plays of visible songs, without the disabled server.
        assertEquals(11, libraryDao.observeMusicPlays().first().size)
    }

    /** Creates the song and, like the sync, its genres (`|` separates several). */
    private suspend fun insertSong(song: SongEntity): Long {
        val songId = mergeDao.insertSong(song)
        val genres = song.genre?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        db.mergeDao().insertSongGenres(genres.mapIndexed { position, genre -> SongGenreEntity(songId, genre, Genre.key(genre), position) })
        return songId
    }

    private fun album(title: String, artist: String) = AlbumEntity(
        title = title,
        sortTitle = title,
        normTitle = title.lowercase(),
        albumArtistDisplay = artist,
        normAlbumArtist = artist.lowercase(),
    )

    private fun song(albumId: Long, title: String, track: Int) = SongEntity(
        albumId = albumId,
        title = title,
        normTitle = title.lowercase(),
        artistDisplay = "Sigur Rós",
        trackNumber = track,
        durationMs = 300_000,
        dateAdded = 0,
    )

    private fun songSource(songId: Long, sourceId: String, remoteId: String) = SongSourceEntity(
        uid = "$sourceId:$remoteId",
        songId = songId,
        sourceId = sourceId,
        remoteId = remoteId,
        seenInGeneration = 1,
    )

    private companion object {
        const val LOCAL = "local"
        const val NAVIDROME = "navidrome"
        const val PHONE = "phone"
        const val WEBDAV = "webdav"
    }
}
