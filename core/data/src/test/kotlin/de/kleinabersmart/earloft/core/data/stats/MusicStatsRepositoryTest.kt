package de.kleinabersmart.earloft.core.data.stats

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.ArtistEntity
import de.kleinabersmart.earloft.core.database.entity.SongArtistCrossRef
import de.kleinabersmart.earloft.core.database.entity.PlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.model.DayPart
import de.kleinabersmart.earloft.core.model.Pace
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class MusicStatsRepositoryTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var stats: MusicStatsRepository
    private val zone = ZoneOffset.ofHours(1)
    private val today = LocalDate.of(2026, 11, 13)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        stats = MusicStatsRepository(db.libraryDao())
    }

    @After
    fun tearDown() = db.close()

    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `totals, months, weekdays and new albums follow the chosen year`() = runTest {
        db.sourceDao().upsert(SourceEntity(sourceId = "local", type = SourceType.LOCAL, name = "Device"))
        val library = db.mergeDao()
        val old = library.insertAlbum(album("Old"))
        val new = library.insertAlbum(album("New"))
        val a = library.insertSong(song(old, "A"))
        val b = library.insertSong(song(old, "B"))
        val c = library.insertSong(song(new, "C"))
        listOf(a, b, c).forEach { library.insertSongSource(SongSourceEntity(uid = "local:$it", songId = it, sourceId = "local", remoteId = "$it", seenInGeneration = 1)) }
        fun play(songId: Long, time: String, minutes: Long) =
            PlayEventEntity(songId = songId, playedAt = at(time), listenedMs = minutes * 60_000)
        listOf(
            play(a, "2025-12-31T23:30:00", 4), // still 2025 in zone +1
            play(a, "2026-01-05T10:00:00", 3), // Monday
            play(b, "2026-01-05T11:00:00", 5),
            play(c, "2026-11-01T00:30:00", 2), // Sunday
        ).forEach { db.playbackDao().insertPlayEventIfSongExists(it) }

        val all = stats.musicStats(zone = zone, today = { today }).first()
        assertEquals(4, all.plays)
        assertEquals(14 * 60_000L, all.totalMs)
        assertEquals(3, all.songs)
        assertEquals(2, all.albums)
        assertEquals(2, all.newAlbums)
        assertEquals(listOf(2026, 2025), all.years)
        // Last twelve months: December 2025 to November 2026.
        assertEquals(12, all.months.size)
        assertEquals(4 * 60_000L, all.months.first().listenedMs)
        assertEquals(2 * 60_000L, all.months.last().listenedMs)
        assertEquals("A", all.topSongs.first().title)

        val year = stats.musicStats(year = 2026, zone = zone, today = { today }).first()
        assertEquals(3, year.plays)
        assertEquals(10 * 60_000L, year.totalMs)
        assertEquals(3, year.songs)
        assertEquals(2, year.albums)
        // "Old" already played in 2025, only "New" is new.
        assertEquals(1, year.newAlbums)
        assertEquals(8 * 60_000L, year.weekdays.first().listenedMs)
        assertEquals(2 * 60_000L, year.weekdays.last().listenedMs)
        assertEquals(listOf(8 * 60_000L, 2 * 60_000L), year.months.filter { it.listenedMs > 0 }.map { it.listenedMs })
        assertEquals(listOf("A", "B", "C").sorted(), year.topSongs.map { it.title }.sorted())
        assertTrue(stats.musicStats(year = 2024, zone = zone, today = { today }).first().topSongs.isEmpty())
    }

    @Test
    fun `the year review finds the year's top, discoveries, first song, best day and streak`() = runTest {
        db.sourceDao().upsert(SourceEntity(sourceId = "local", type = SourceType.LOCAL, name = "Device"))
        val library = db.mergeDao()
        suspend fun artist(name: String) = library.insertArtist(ArtistEntity(name = name, sortName = name, normName = name.lowercase()))
        val old = artist("Old")
        val newcomer = artist("Newcomer")
        val other = artist("Other")
        suspend fun songBy(artistId: Long, title: String): Long {
            val albumId = library.insertAlbum(album("$title album"))
            val songId = library.insertSong(song(albumId, title))
            library.insertSongArtist(SongArtistCrossRef(songId, artistId, 0))
            library.insertSongSource(SongSourceEntity(uid = "local:$songId", songId = songId, sourceId = "local", remoteId = "$songId", seenInGeneration = 1))
            return songId
        }
        val a = songBy(old, "A")
        val c = songBy(newcomer, "C")
        val d = songBy(other, "D")
        fun play(songId: Long, time: String, minutes: Long) =
            PlayEventEntity(songId = songId, playedAt = at(time), listenedMs = minutes * 60_000)
        listOf(
            play(a, "2025-12-31T23:30:00", 4), // still 2025 in zone +1
            play(d, "2026-01-01T08:00:00", 1), // the year's first song, in the morning
            play(a, "2026-03-10T20:00:00", 3),
            play(c, "2026-03-11T20:00:00", 5),
            play(c, "2026-03-12T21:00:00", 5), // as long as the 11th: the earlier day wins
            play(c, "2026-06-01T23:30:00", 2), // at night
        ).forEach { db.playbackDao().insertPlayEventIfSongExists(it) }

        val review = stats.yearReview(2026, zone, today)!!
        assertFalse(review.complete)
        assertEquals(16 * 60_000L, review.totalMs)
        assertEquals(5, review.plays)
        assertEquals(3, review.songs)
        assertEquals(3, review.artists)
        assertEquals(3, review.albums)
        assertEquals(4 * 60_000L, review.previousYearMs)
        assertEquals(listOf("Newcomer", "Old", "Other"), review.topArtists.map { it.title })
        assertEquals("C", review.topSongs.first().title)
        assertTrue(review.historyBeforeYear)
        assertEquals(2, review.newArtists)
        assertEquals(2, review.newAlbums)
        assertEquals("Newcomer", review.discovery?.title)
        assertEquals("D", review.firstSong?.title)
        assertEquals(at("2026-01-01T08:00:00"), review.firstPlayedAt)
        assertEquals(3, review.topMonth.month)
        assertEquals(13 * 60_000L, review.topMonth.listenedMs)
        assertEquals(LocalDate.of(2026, 3, 11).toEpochDay(), review.topDay)
        assertEquals(3, review.longestStreak)
        assertEquals(listOf(1L, 0L, 13L, 2L).map { it * 60_000 }, review.dayParts.map { it.listenedMs })
        assertEquals(DayPart.EVENING, review.topDayPart)
        assertEquals(12, review.months.size)

        assertTrue(stats.yearReview(2026, zone, LocalDate.of(2027, 1, 2))!!.complete)
        // The history begins in 2025: everything there is new, the page leaves the discoveries out.
        val first = stats.yearReview(2025, zone, today)!!
        assertFalse(first.historyBeforeYear)
        assertNull(first.previousYearMs)
        assertNull(stats.yearReview(2024, zone, today))
    }

    @Test
    fun `the year review measures how soon albums added in the year were first played`() = runTest {
        db.sourceDao().upsert(SourceEntity(sourceId = "local", type = SourceType.LOCAL, name = "Device"))
        val library = db.mergeDao()
        suspend fun played(title: String, added: String, vararg times: String) {
            val albumId = library.insertAlbum(album(title))
            val songId = library.insertSong(song(albumId, title).copy(dateAdded = at(added)))
            library.insertSongSource(SongSourceEntity(uid = "local:$songId", songId = songId, sourceId = "local", remoteId = "$songId", seenInGeneration = 1))
            times.forEach { db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = songId, playedAt = at(it), listenedMs = 60_000)) }
        }
        // Added before the history began: nobody knows when it was first heard.
        played("Early", "2026-01-01T10:00:00", "2026-02-01T10:00:00")
        played("Fast", "2026-03-01T10:00:00", "2026-03-01T12:00:00", "2026-04-01T12:00:00")
        played("Middle", "2026-03-01T10:00:00", "2026-03-05T10:00:00")
        played("Never", "2026-03-01T10:00:00")
        assertNull(stats.yearReview(2026, zone, today)!!.speed)
        played("Late", "2026-03-01T10:00:00", "2026-06-01T10:00:00")

        val speed = stats.yearReview(2026, zone, today)!!.speed!!
        assertEquals(3, speed.items)
        assertEquals(4 * 86_400_000L, speed.medianMs)
        assertEquals(Pace.QUICK, speed.pace)
        assertEquals("Fast", speed.fastest.title)
        assertEquals(2 * 3_600_000L, speed.fastest.tookMs)
    }

    @Test
    fun `the longest streak counts consecutive days only`() {
        assertEquals(0, MusicStatsRepository.longestStreak(emptyList()))
        assertEquals(1, MusicStatsRepository.longestStreak(listOf(5L)))
        assertEquals(4, MusicStatsRepository.longestStreak(listOf(10L, 1L, 2L, 11L, 12L, 0L, 13L, 5L)))
    }

    private fun album(title: String) = AlbumEntity(
        title = title,
        sortTitle = title,
        normTitle = title.lowercase(),
        albumArtistDisplay = "Artist",
        normAlbumArtist = "artist",
    )

    private fun song(albumId: Long, title: String) = SongEntity(
        albumId = albumId,
        title = title,
        normTitle = title.lowercase(),
        artistDisplay = "Artist",
        trackNumber = 1,
        durationMs = 300_000,
        dateAdded = 0,
    )
}
