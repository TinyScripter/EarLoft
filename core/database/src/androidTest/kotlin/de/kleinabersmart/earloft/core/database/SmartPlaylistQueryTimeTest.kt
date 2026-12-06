package de.kleinabersmart.earloft.core.database

import android.util.Log
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.kleinabersmart.earloft.core.database.dao.SmartPlaylistQueryBuilder
import de.kleinabersmart.earloft.core.model.AgeMode
import de.kleinabersmart.earloft.core.model.InclusionOperator
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random
import kotlin.system.measureNanoTime

/**
 * How long the queries of smart playlists take on the device against a library of Spike S3's size (73 600 songs, 100 000 plays;
 * `music_additions.md` Etappe 3, target below 200 ms). In memory, so the app's data stays untouched. Prints the median of five runs
 * per query (tag `SmartPlaylistTime`); fails only far above the target, as emulator times vary.
 */
@RunWith(AndroidJUnit4::class)
class SmartPlaylistQueryTimeTest {

    private lateinit var db: EarLoftDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, EarLoftDatabase::class.java).build()
        fill()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun queriesOfALargeLibrary() = runBlocking {
        val dao = db.smartPlaylistDao()
        val years = SmartPlaylistRule.Year(1960, 2030)
        val cases = listOf(
            "genre rock, by title" to SmartPlaylistSpec(rules = listOf(genre(0))),
            "all years, by title" to SmartPlaylistSpec(rules = listOf(years)),
            "all years, last played first, no limit" to SmartPlaylistSpec(rules = listOf(years), sort = SmartPlaylistSort.LAST_PLAYED_ASC),
            "not played for 90 days, limit 100" to SmartPlaylistSpec(
                rules = listOf(SmartPlaylistRule.LastPlayed(AgeMode.OLDER_THAN_DAYS, 90)), sort = SmartPlaylistSort.LAST_PLAYED_ASC, limit = 100,
            ),
            "played 3 times, most played, limit 50" to SmartPlaylistSpec(
                rules = listOf(SmartPlaylistRule.PlayCount(3, null)), sort = SmartPlaylistSort.MOST_PLAYED, limit = 50,
            ),
            "artist or genre (any), by artist" to SmartPlaylistSpec(
                matchMode = de.kleinabersmart.earloft.core.model.SmartMatchMode.ANY,
                rules = listOf(SmartPlaylistRule.Artist(InclusionOperator.IS, listOf("artist 7", "artist 42"), emptyList()), genre(3)),
                sort = SmartPlaylistSort.ARTIST,
            ),
        )
        val results = cases.map { (name, spec) ->
            val rows = songs(spec).size
            val songs = median { songs(spec) }
            val summary = median { dao.summary(SmartPlaylistQueryBuilder.summary(spec, NOW)) }
            val restricted = median { songs(spec, emptySet()) }
            Log.i(TAG, "$name: $rows songs, rows $songs ms, summary $summary ms, only on the device $restricted ms")
            Triple(name, songs, summary)
        }
        val random = SmartPlaylistSpec(rules = listOf(years), sort = SmartPlaylistSort.RANDOM, limit = 100)
        val candidates = median { dao.candidates(SmartPlaylistQueryBuilder.candidates(random, NOW)) }
        Log.i(TAG, "random, all years: candidates $candidates ms")
        assertTrue(results.joinToString { "${it.first}: ${it.second}/${it.third}" }, results.all { it.second < 3_000 && it.third < 1_000 })
    }

    private suspend fun songs(spec: SmartPlaylistSpec, reachable: Set<String>? = null) =
        db.smartPlaylistDao().songs(SmartPlaylistQueryBuilder.songs(spec, NOW, reachable))

    private fun genre(index: Int) = SmartPlaylistRule.Genre(InclusionOperator.IS, listOf(GENRES[index]), emptyList())

    private inline fun median(block: () -> Unit): Long =
        List(RUNS) { measureNanoTime(block) / 1_000_000 }.sorted()[RUNS / 2]

    /** Synthetic library like `tools/load-library`: albums of 12 songs, 10 % on the device, several genres, plays of a seventh. */
    private fun fill() {
        val random = Random(1)
        val sql = db.openHelper.writableDatabase
        sql.beginTransaction()
        try {
            sql.execSQL("INSERT INTO sources (sourceId, type, name, priority, syncGeneration, lastFullSyncAt, enabled) VALUES ('nav', 'SUBSONIC', 'Navidrome', 0, 1, 0, 1)")
            sql.execSQL("INSERT INTO sources (sourceId, type, name, priority, syncGeneration, lastFullSyncAt, enabled) VALUES ('local', 'LOCAL', 'Device', 0, 1, 0, 1)")
            val artist = sql.compileStatement("INSERT INTO artists (artistId, name, sortName, normName, isFavorite, favoriteChangedAt) VALUES (?, ?, ?, ?, 0, 0)")
            for (a in 1..ARTISTS) {
                artist.bindLong(1, a.toLong()); artist.bindString(2, "Artist $a"); artist.bindString(3, "Artist $a"); artist.bindString(4, "artist $a")
                artist.executeInsert()
            }
            val album = sql.compileStatement(
                "INSERT INTO albums (albumId, title, sortTitle, normTitle, albumArtistDisplay, normAlbumArtist, year, isCompilation, isFavorite, favoriteChangedAt) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, 0, 0, 0)",
            )
            val albumArtist = sql.compileStatement("INSERT INTO album_artists (albumId, artistId, position) VALUES (?, ?, 0)")
            val song = sql.compileStatement(
                "INSERT INTO songs (songId, albumId, title, normTitle, artistDisplay, discNumber, trackNumber, durationMs, isFavorite, favoriteChangedAt, dateAdded) " +
                    "VALUES (?, ?, ?, ?, ?, 1, ?, ?, ?, 0, ?)",
            )
            val songArtist = sql.compileStatement("INSERT INTO song_artists (songId, artistId, position) VALUES (?, ?, 0)")
            val genre = sql.compileStatement("INSERT OR IGNORE INTO song_genres (songId, genre, genreKey, position) VALUES (?, ?, ?, ?)")
            val source = sql.compileStatement("INSERT INTO song_sources (uid, songId, sourceId, remoteId, seenInGeneration) VALUES (?, ?, ?, ?, 1)")
            var songId = 0L
            for (albumId in 1L..(SONGS / TRACKS).toLong()) {
                val artistId = random.nextInt(1, ARTISTS + 1).toLong()
                album.bindLong(1, albumId); album.bindString(2, "Album $albumId"); album.bindString(3, "Album $albumId")
                album.bindString(4, "album $albumId"); album.bindString(5, "Artist $artistId"); album.bindString(6, "artist $artistId")
                album.bindLong(7, random.nextLong(1960, 2027)); album.executeInsert()
                albumArtist.bindLong(1, albumId); albumArtist.bindLong(2, artistId); albumArtist.executeInsert()
                val albumGenre = random.nextInt(GENRES.size)
                val onDevice = random.nextInt(10) == 0
                for (track in 1..TRACKS) {
                    songId++
                    val title = "Song $songId"
                    song.bindLong(1, songId); song.bindLong(2, albumId); song.bindString(3, title); song.bindString(4, title.lowercase())
                    song.bindString(5, "Artist $artistId"); song.bindLong(6, track.toLong()); song.bindLong(7, random.nextLong(60_000, 420_000))
                    song.bindLong(8, if (random.nextInt(20) == 0) 1 else 0); song.bindLong(9, NOW - random.nextLong(0, 1_500) * DAY)
                    song.executeInsert()
                    songArtist.bindLong(1, songId); songArtist.bindLong(2, artistId); songArtist.executeInsert()
                    listOf(albumGenre, random.nextInt(GENRES.size)).distinct().forEachIndexed { position, g ->
                        genre.bindLong(1, songId); genre.bindString(2, GENRES[g]); genre.bindString(3, GENRES[g]); genre.bindLong(4, position.toLong())
                        genre.executeInsert()
                    }
                    val sourceId = if (onDevice) "local" else "nav"
                    source.bindString(1, "$sourceId:$songId"); source.bindLong(2, songId); source.bindString(3, sourceId); source.bindString(4, "$songId")
                    source.executeInsert()
                }
            }
            val play = sql.compileStatement("INSERT INTO play_events (songId, playedAt, listenedMs) VALUES (?, ?, 1000)")
            val played = List(SONGS / 7) { random.nextLong(1, songId + 1) }
            repeat(PLAYS) {
                play.bindLong(1, played[random.nextInt(played.size)]); play.bindLong(2, NOW - random.nextLong(0, 720) * DAY)
                play.executeInsert()
            }
            sql.setTransactionSuccessful()
        } finally {
            sql.endTransaction()
        }
    }

    private companion object {
        const val TAG = "SmartPlaylistTime"
        const val SONGS = 73_600
        const val TRACKS = 12
        const val ARTISTS = 3_000
        const val PLAYS = 100_000
        const val RUNS = 5
        const val NOW = 1_800_000_000_000L
        const val DAY = 24 * 60 * 60 * 1000L
        val GENRES = listOf("rock", "pop", "jazz", "electronic", "hip-hop", "classical", "folk", "metal", "soul", "indie")
    }
}
