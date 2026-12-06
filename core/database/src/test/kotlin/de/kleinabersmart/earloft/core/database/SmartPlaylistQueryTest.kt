package de.kleinabersmart.earloft.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.dao.SmartPlaylistQueryBuilder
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
import de.kleinabersmart.earloft.core.model.AgeMode
import de.kleinabersmart.earloft.core.model.DownloadState
import de.kleinabersmart.earloft.core.model.Genre
import de.kleinabersmart.earloft.core.model.InclusionOperator
import de.kleinabersmart.earloft.core.model.SmartMatchMode
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import de.kleinabersmart.earloft.core.model.SourceType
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
class SmartPlaylistQueryTest {

    private lateinit var db: EarLoftDatabase
    private val songIds = HashMap<String, Long>()

    @Before
    fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries().build()
        db.sourceDao().upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        db.sourceDao().upsert(SourceEntity(sourceId = NAV, type = SourceType.SUBSONIC, name = "Navidrome"))
        db.sourceDao().upsert(SourceEntity(sourceId = OFF, type = SourceType.SUBSONIC, name = "Old", enabled = false))

        val mezzanine = album("Mezzanine", "Massive Attack", 1998)
        add("Angel", mezzanine, 1, NAV, listOf("Trip-Hop"), "Massive Attack", addedDaysAgo = 100, durationMs = 300_000)
        add("Teardrop", mezzanine, 3, NAV, listOf("Trip-Hop"), "Massive Attack", addedDaysAgo = 100)
        val dummy = album("Dummy", "Portishead", 1994)
        add("Mysterons", dummy, 1, LOCAL, listOf("Trip-Hop", "Electronic"), "Portishead", addedDaysAgo = 10)
        add("Sour Times", dummy, 2, LOCAL, listOf("trip-hop"), "Portishead", addedDaysAgo = 10, favorite = true)
        val okComputer = album("OK Computer", "Radiohead", 1997)
        add("Airbag", okComputer, 1, NAV, listOf("Rock"), "Radiohead", addedDaysAgo = 400)
        add("Paranoid Android", okComputer, 2, NAV, listOf("Rock"), "Radiohead", addedDaysAgo = 400)
        val mixtape = album("Mixtape", "Various Artists", null)
        add("Karmacoma", mixtape, 1, NAV, emptyList(), "Massive Attack", addedDaysAgo = 1, songYear = 2001)
        add("Untitled", album("Demos", "Unknown", null), 1, LOCAL, emptyList(), null, addedDaysAgo = 1)
        add("Ghost", album("Hidden", "Ghostband", 1999), 1, OFF, listOf("Rock"), "Ghostband", addedDaysAgo = 1, favorite = true)

        play("Angel", 1, 2, 40)
        play("Teardrop", 3)
        play("Airbag", 20)
        play("Sour Times", 200)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `all rules must match`() = runTest {
        val spec = spec(SmartPlaylistRule.Genre(InclusionOperator.IS, listOf("trip-hop"), listOf("Trip-Hop")), SmartPlaylistRule.Year(1995, 2005))
        assertEquals(listOf("Angel", "Teardrop"), titles(spec))
    }

    @Test
    fun `any rule may match and songs of a disabled server never show`() = runTest {
        val spec = spec(
            SmartPlaylistRule.Genre(InclusionOperator.IS, listOf("rock"), listOf("Rock")),
            SmartPlaylistRule.Favorite(true),
            matchMode = SmartMatchMode.ANY,
        )
        assertEquals(listOf("Airbag", "Paranoid Android", "Sour Times"), titles(spec))
    }

    @Test
    fun `no known rule lists every visible song, unknown rules are ignored`() = runTest {
        val all = listOf("Airbag", "Angel", "Karmacoma", "Mysterons", "Paranoid Android", "Sour Times", "Teardrop", "Untitled")
        assertEquals(all, titles(SmartPlaylistSpec(limit = 100)))
        assertEquals(all, titles(spec(SmartPlaylistRule.Unknown("mood", """{"type":"mood","value":"calm"}"""))))
    }

    @Test
    fun `a genre matches any of the song's genres, case-insensitively by its key`() = runTest {
        assertEquals(
            listOf("Angel", "Mysterons", "Sour Times", "Teardrop"),
            titles(spec(SmartPlaylistRule.Genre(InclusionOperator.IS, listOf(Genre.key("TRIP-HOP")), listOf("TRIP-HOP")))),
        )
        assertEquals(listOf("Mysterons"), titles(spec(SmartPlaylistRule.Genre(InclusionOperator.IS, listOf("electronic"), emptyList()))))
        assertEquals(
            listOf("Airbag", "Karmacoma", "Paranoid Android", "Untitled"),
            titles(spec(SmartPlaylistRule.Genre(InclusionOperator.IS_NOT, listOf("trip-hop"), emptyList()))),
        )
        assertEquals(emptyList<String>(), titles(spec(SmartPlaylistRule.Genre(InclusionOperator.IS, emptyList(), emptyList()))))
    }

    @Test
    fun `an artist matches the song's artists and the album's`() = runTest {
        assertEquals(
            listOf("Angel", "Karmacoma", "Teardrop"),
            titles(spec(SmartPlaylistRule.Artist(InclusionOperator.IS, listOf("massive attack"), listOf("Massive Attack")))),
        )
        assertEquals(
            listOf("Karmacoma"),
            titles(spec(SmartPlaylistRule.Artist(InclusionOperator.IS, listOf("various artists"), listOf("Various Artists")))),
        )
        assertEquals(
            listOf("Airbag", "Mysterons", "Paranoid Android", "Sour Times", "Untitled"),
            titles(spec(SmartPlaylistRule.Artist(InclusionOperator.IS_NOT, listOf("massive attack"), emptyList()))),
        )
    }

    @Test
    fun `the year is the song's or else the album's, songs without one never match`() = runTest {
        assertEquals(listOf("Karmacoma"), titles(spec(SmartPlaylistRule.Year(2000, null))))
        assertEquals(listOf("Mysterons", "Sour Times"), titles(spec(SmartPlaylistRule.Year(null, 1995))))
        assertFalse("Untitled" in titles(spec(SmartPlaylistRule.Year(null, null))))
    }

    @Test
    fun `last played and play count read the listening history, older includes never played`() = runTest {
        assertEquals(listOf("Angel", "Teardrop"), titles(spec(SmartPlaylistRule.LastPlayed(AgeMode.WITHIN_DAYS, 7))))
        assertEquals(
            listOf("Airbag", "Karmacoma", "Mysterons", "Paranoid Android", "Sour Times", "Untitled"),
            titles(spec(SmartPlaylistRule.LastPlayed(AgeMode.OLDER_THAN_DAYS, 7))),
        )
        assertEquals(listOf("Angel"), titles(spec(SmartPlaylistRule.PlayCount(2, null))))
        assertEquals(
            listOf("Karmacoma", "Mysterons", "Paranoid Android", "Untitled"),
            titles(spec(SmartPlaylistRule.PlayCount(null, 0))),
        )
    }

    @Test
    fun `date added counts back from now`() = runTest {
        assertEquals(
            listOf("Karmacoma", "Mysterons", "Sour Times", "Untitled"),
            titles(spec(SmartPlaylistRule.DateAdded(AgeMode.WITHIN_DAYS, 30))),
        )
        assertEquals(
            listOf("Airbag", "Angel", "Paranoid Android", "Teardrop"),
            titles(spec(SmartPlaylistRule.DateAdded(AgeMode.OLDER_THAN_DAYS, 30))),
        )
    }

    @Test
    fun `the history is only joined when the rules or the order use it`() {
        val plain = SmartPlaylistQueryBuilder.candidates(spec(SmartPlaylistRule.Favorite(true)), NOW)
        assertFalse(plain.sql.contains("play_events"))
        val sorted = SmartPlaylistQueryBuilder.candidates(spec(SmartPlaylistRule.Favorite(true), sort = SmartPlaylistSort.MOST_PLAYED), NOW)
        assertTrue(sorted.sql.contains("play_events"))
    }

    @Test
    fun `values are bound, never part of the SQL`() = runTest {
        val evil = "rock') OR 1=1 --"
        val query = SmartPlaylistQueryBuilder.candidates(spec(SmartPlaylistRule.Genre(InclusionOperator.IS, listOf(evil), listOf(evil))), NOW)
        assertFalse(query.sql.contains(evil))
        assertEquals(emptyList<String>(), titles(spec(SmartPlaylistRule.Genre(InclusionOperator.IS, listOf(evil), listOf(evil)))))
    }

    @Test
    fun `orders by year, added, artist and title`() = runTest {
        val all = SmartPlaylistSpec(limit = 100)
        assertEquals(
            listOf("Karmacoma", "Angel", "Teardrop", "Airbag", "Paranoid Android", "Mysterons", "Sour Times", "Untitled"),
            titles(all.copy(sort = SmartPlaylistSort.YEAR_DESC)),
        )
        assertEquals(
            listOf("Mysterons", "Sour Times", "Airbag", "Paranoid Android", "Angel", "Teardrop", "Karmacoma", "Untitled"),
            titles(all.copy(sort = SmartPlaylistSort.YEAR_ASC)),
        )
        assertEquals(
            listOf("Untitled", "Karmacoma", "Mysterons", "Sour Times", "Angel", "Teardrop", "Airbag", "Paranoid Android"),
            titles(all.copy(sort = SmartPlaylistSort.ADDED_DESC)),
        )
        assertEquals(
            listOf("Angel", "Teardrop", "Karmacoma", "Mysterons", "Sour Times", "Airbag", "Paranoid Android", "Untitled"),
            titles(all.copy(sort = SmartPlaylistSort.ARTIST)),
        )
    }

    @Test
    fun `orders by the listening history`() = runTest {
        val all = SmartPlaylistSpec(limit = 100)
        // Never played first, the longest in the library first among them.
        assertEquals(
            listOf("Paranoid Android", "Mysterons", "Untitled", "Karmacoma", "Sour Times", "Airbag", "Teardrop", "Angel"),
            titles(all.copy(sort = SmartPlaylistSort.LAST_PLAYED_ASC)),
        )
        assertEquals(listOf("Angel", "Teardrop", "Airbag"), titles(all.copy(sort = SmartPlaylistSort.LAST_PLAYED_DESC, limit = 3)))
        assertEquals(listOf("Angel", "Teardrop", "Airbag", "Sour Times"), titles(all.copy(sort = SmartPlaylistSort.MOST_PLAYED, limit = 4)))
    }

    @Test
    fun `the limit applies after the order, also to the summary`() = runTest {
        assertEquals(listOf("Airbag", "Angel", "Karmacoma"), titles(SmartPlaylistSpec(limit = 3)))
        val massiveAttack = spec(SmartPlaylistRule.Artist(InclusionOperator.IS, listOf("massive attack"), emptyList()))
        val all = db.smartPlaylistDao().summary(SmartPlaylistQueryBuilder.summary(massiveAttack, NOW))
        assertEquals(3, all.songCount)
        assertEquals(700_000L, all.durationMs)
        val firstTwo = db.smartPlaylistDao().summary(SmartPlaylistQueryBuilder.summary(massiveAttack.copy(limit = 2), NOW))
        assertEquals(2, firstTwo.songCount)
        assertEquals(500_000L, firstTwo.durationMs)
    }

    @Test
    fun `a random order gets all candidates by id without the limit`() = runTest {
        val spec = spec(SmartPlaylistRule.Genre(InclusionOperator.IS, listOf("trip-hop"), emptyList()), sort = SmartPlaylistSort.RANDOM).copy(limit = 1)
        val candidates = db.smartPlaylistDao().candidates(SmartPlaylistQueryBuilder.candidates(spec, NOW))
        assertEquals(listOf("Angel", "Teardrop", "Mysterons", "Sour Times").map { songIds.getValue(it) }.sorted(), candidates.map { it.songId })
        assertEquals(300_000L, candidates.first { it.songId == songIds.getValue("Angel") }.durationMs)
    }

    @Test
    fun `restricted to what can play, songs on the device and finished downloads stay`() = runTest {
        db.downloadDao().insertIfAbsent(
            listOf(
                DownloadEntity(sourceUid = "$NAV:Teardrop", songId = songIds.getValue("Teardrop"), state = DownloadState.DONE),
                DownloadEntity(sourceUid = "$NAV:Angel", songId = songIds.getValue("Angel"), state = DownloadState.QUEUED),
            ),
        )
        val all = SmartPlaylistSpec(limit = 100)
        assertEquals(listOf("Mysterons", "Sour Times", "Teardrop", "Untitled"), titles(all, reachable = emptySet()))
        assertEquals(8, titles(all, reachable = setOf(NAV)).size)
        val summary = db.smartPlaylistDao().summary(SmartPlaylistQueryBuilder.summary(all, NOW, emptySet()))
        assertEquals(4, summary.songCount)
    }

    private suspend fun titles(spec: SmartPlaylistSpec, reachable: Set<String>? = null): List<String> {
        val titles = db.smartPlaylistDao().songs(SmartPlaylistQueryBuilder.songs(spec, NOW, reachable)).map { it.title }
        // The download takes the same songs in the same order.
        val ids = db.smartPlaylistDao().candidates(SmartPlaylistQueryBuilder.candidates(spec, NOW, reachable)).map { it.songId }
        assertEquals(titles.map { songIds.getValue(it) }, ids)
        return titles
    }

    private fun spec(
        vararg rules: SmartPlaylistRule,
        matchMode: SmartMatchMode = SmartMatchMode.ALL,
        sort: SmartPlaylistSort = SmartPlaylistSort.TITLE,
    ) = SmartPlaylistSpec(matchMode = matchMode, rules = rules.toList(), sort = sort)

    private suspend fun album(title: String, artist: String, year: Int?): Long {
        val albumId = db.mergeDao().insertAlbum(
            AlbumEntity(
                title = title, sortTitle = title, normTitle = title.lowercase(), albumArtistDisplay = artist,
                normAlbumArtist = artist.lowercase(), year = year,
            ),
        )
        db.mergeDao().insertAlbumArtist(AlbumArtistCrossRef(albumId, artist(artist), 0))
        return albumId
    }

    private suspend fun artist(name: String): Long =
        db.mergeDao().findArtistByNormName(name.lowercase())?.artistId
            ?: db.mergeDao().insertArtist(ArtistEntity(name = name, sortName = name, normName = name.lowercase()))

    private suspend fun add(
        title: String,
        albumId: Long,
        track: Int,
        sourceId: String,
        genres: List<String>,
        artist: String?,
        addedDaysAgo: Int,
        durationMs: Long = 200_000,
        favorite: Boolean = false,
        songYear: Int? = null,
    ) {
        val songId = db.mergeDao().insertSong(
            SongEntity(
                albumId = albumId, title = title, normTitle = title.lowercase(), artistDisplay = artist ?: "Unknown",
                trackNumber = track, durationMs = durationMs, year = songYear, genre = genres.firstOrNull(), isFavorite = favorite,
                dateAdded = NOW - addedDaysAgo * DAY,
            ),
        )
        db.mergeDao().insertSongGenres(genres.mapIndexed { position, genre -> SongGenreEntity(songId, genre, Genre.key(genre), position) })
        artist?.let { db.mergeDao().insertSongArtist(SongArtistCrossRef(songId, artist(it), 0)) }
        db.mergeDao().insertSongSource(
            SongSourceEntity(uid = "$sourceId:$title", songId = songId, sourceId = sourceId, remoteId = title, seenInGeneration = 1),
        )
        songIds[title] = songId
    }

    private suspend fun play(title: String, vararg daysAgo: Int) {
        daysAgo.forEach {
            db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = songIds.getValue(title), playedAt = NOW - it * DAY, listenedMs = 1_000))
        }
    }

    private companion object {
        const val LOCAL = "local"
        const val NAV = "nav"
        const val OFF = "off"
        const val NOW = 1_800_000_000_000L
        const val DAY = 24 * 60 * 60 * 1000L
    }
}
