package de.kleinabersmart.earloft.core.data.stats

import de.kleinabersmart.earloft.core.data.stats.StatsRepository.Companion.millisOf
import de.kleinabersmart.earloft.core.data.stats.StatsRepository.Companion.monthsOf
import de.kleinabersmart.earloft.core.data.stats.StatsRepository.Companion.monthsOfYear
import de.kleinabersmart.earloft.core.data.stats.StatsRepository.Companion.yearsOf
import de.kleinabersmart.earloft.core.database.dao.DayListeningRow
import de.kleinabersmart.earloft.core.database.dao.LibraryDao
import de.kleinabersmart.earloft.core.database.model.MusicPlayRow
import de.kleinabersmart.earloft.core.database.model.TopPlayedRow
import de.kleinabersmart.earloft.core.model.DayPart
import de.kleinabersmart.earloft.core.model.DayPartListening
import de.kleinabersmart.earloft.core.model.MonthListening
import de.kleinabersmart.earloft.core.model.MusicStats
import de.kleinabersmart.earloft.core.model.MusicTopEntry
import de.kleinabersmart.earloft.core.model.MusicYearReview
import de.kleinabersmart.earloft.core.model.SpeedEntry
import de.kleinabersmart.earloft.core.model.WeekdayListening
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Music statistics (concept 8 "Music statistics"): purely from the listening history (`play_events`), i.e. only plays that
 * the app counted (half or 30 s), including those of the watch. Songs of disabled servers don't count.
 */
@Singleton
class MusicStatsRepository @Inject constructor(private val libraryDao: LibraryDao) {

    /**
     * With [year] only the plays of that year, otherwise all; [MusicStats.months] as with [StatsRepository.podcastStats]. Computed
     * off the main thread and only when the listening history has actually changed: a sync writes the song tables
     * in many steps (review D26).
     */
    fun musicStats(
        year: Int? = null,
        zone: ZoneId = ZoneId.systemDefault(),
        today: () -> LocalDate = LocalDate::now,
    ): Flow<MusicStats> {
        val (fromMs, toMs) = millisOf(year, zone)
        return combine(
            libraryDao.observeMusicPlays().distinctUntilChanged(),
            libraryDao.observeTopArtists(fromMs, toMs, TOP),
            libraryDao.observeTopAlbums(fromMs, toMs, TOP),
            libraryDao.observeTopSongs(fromMs, toMs, TOP),
            libraryDao.observeTopGenres(fromMs, toMs, TOP),
        ) { plays, artists, albums, songs, genres ->
            val inRange = plays.filter { it.playedAt in fromMs until toMs }
            val days = plays.byDay(zone)
            val firstPlayOfAlbum = plays.groupBy { it.albumId }.mapValues { (_, rows) -> rows.minOf { it.playedAt } }
            MusicStats(
                totalMs = inRange.sumOf { it.listenedMs },
                plays = inRange.size,
                songs = inRange.distinctBy { it.songId }.size,
                albums = inRange.distinctBy { it.albumId }.size,
                newAlbums = firstPlayOfAlbum.values.count { it in fromMs until toMs },
                topArtists = artists.map { it.toEntry() },
                topAlbums = albums.map { it.toEntry() },
                topSongs = songs.map { it.toEntry() },
                topGenres = genres.map { it.toEntry() },
                months = if (year == null) monthsOf(days, today()) else monthsOfYear(days, year),
                weekdays = weekdaysOf(inRange, zone),
                years = yearsOf(days, year),
                year = year,
            )
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    /**
     * The review of [year] (concept 8 "Music statistics", year review), from the same plays as [musicStats]; `null` if
     * nothing was played in that year. Read once: the page shows a finished picture, not a live count. Off the main thread as a
     * whole: the filters go over every play of the history.
     */
    suspend fun yearReview(
        year: Int,
        zone: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = LocalDate.now(zone),
    ): MusicYearReview? = withContext(Dispatchers.Default) {
        val (fromMs, toMs) = millisOf(year, zone)
        val plays = libraryDao.observeMusicPlays().first()
        val inYear = plays.filter { it.playedAt in fromMs until toMs }
        if (inYear.isEmpty()) return@withContext null
        val artists = libraryDao.observeTopArtists(fromMs, toMs, ALL).first()
        val songs = libraryDao.observeTopSongs(fromMs, toMs, ALL).first()
        val albums = libraryDao.observeTopAlbums(fromMs, toMs, REVIEW_TOP).first()
        val genres = libraryDao.observeTopGenres(fromMs, toMs, REVIEW_GENRES).first()
        val newArtistIds = libraryDao.getArtistFirstPlays(Long.MIN_VALUE, Long.MAX_VALUE)
            .filter { it.firstPlayedAt in fromMs until toMs }
            .mapTo(HashSet()) { it.artistId }
        run {
            val (previousFromMs, previousToMs) = millisOf(year - 1, zone)
            val firstPlayOfAlbum = plays.groupBy { it.albumId }.mapValues { (_, rows) -> rows.minOf { it.playedAt } }
            val first = inYear.minBy { it.playedAt }
            // Only albums added since the history began: how soon the earlier ones were heard is unknown.
            val historyStartMs = plays.minOf { it.playedAt }
            val heardAfter = libraryDao.getAlbumsAdded(maxOf(fromMs, historyStartMs), toMs).mapNotNull { album ->
                firstPlayOfAlbum[album.albumId]?.takeIf { it in album.addedAt until toMs }
                    ?.let { SpeedEntry(album.albumId, album.title, album.artist, imageUrl = null, tookMs = it - album.addedAt) }
            }
            val days = inYear.byDay(zone)
            // On a tie the earlier day or month: the one reached first.
            val topDay = days.maxWith(compareBy<DayListeningRow> { it.listenedMs }.thenByDescending { it.day })
            val months = monthsOfYear(days, year)
            MusicYearReview(
                year = year,
                complete = today.year > year,
                totalMs = inYear.sumOf { it.listenedMs },
                plays = inYear.size,
                songs = inYear.distinctBy { it.songId }.size,
                artists = artists.size,
                albums = inYear.distinctBy { it.albumId }.size,
                previousYearMs = plays.filter { it.playedAt in previousFromMs until previousToMs }.sumOf { it.listenedMs }
                    .takeIf { it > 0 },
                topArtists = artists.take(REVIEW_TOP).map { it.toEntry() },
                topAlbums = albums.map { it.toEntry() },
                topSongs = songs.take(TOP).map { it.toEntry() },
                topGenres = genres.map { it.toEntry() },
                historyBeforeYear = plays.any { it.playedAt < fromMs },
                newArtists = newArtistIds.size,
                newAlbums = firstPlayOfAlbum.values.count { it in fromMs until toMs },
                discovery = artists.firstOrNull { it.id in newArtistIds }?.toEntry(),
                firstSong = songs.firstOrNull { it.id == first.songId }?.toEntry(),
                firstPlayedAt = first.playedAt,
                topMonth = months.maxWith(compareBy<MonthListening> { it.listenedMs }.thenByDescending { it.month }),
                topDay = topDay.day,
                topDayMs = topDay.listenedMs,
                longestStreak = longestStreak(days.map { it.day }),
                dayParts = dayPartsOf(inYear, zone),
                months = months,
                speed = YearHabits.speed(heardAfter, YearHabits.MUSIC_LIMITS),
            )
        }
    }

    internal companion object {
        const val TOP = 10

        /** Top artists and albums on the year review. */
        const val REVIEW_TOP = 5
        const val REVIEW_GENRES = 3

        /** SQLite's "no limit". */
        private const val ALL = -1

        /** The most consecutive days among [days] (epoch days). */
        fun longestStreak(days: Collection<Long>): Int {
            val sorted = days.toSortedSet()
            var longest = 0
            var run = 0
            var previous: Long? = null
            for (day in sorted) {
                run = if (previous != null && day == previous + 1) run + 1 else 1
                longest = maxOf(longest, run)
                previous = day
            }
            return longest
        }

        /** Listening time per [DayPart] by the start of each play in [zone], in the order of [DayPart]. */
        fun dayPartsOf(plays: List<MusicPlayRow>, zone: ZoneId): List<DayPartListening> {
            val sums = plays.groupBy { DayPart.ofHour(Instant.ofEpochMilli(it.playedAt).atZone(zone).hour) }
                .mapValues { (_, rows) -> rows.sumOf { it.listenedMs } }
            return DayPart.entries.map { DayPartListening(it, sums[it] ?: 0) }
        }

        /** Listening time per calendar day in [zone]. */
        fun List<MusicPlayRow>.byDay(zone: ZoneId): List<DayListeningRow> =
            groupBy { Instant.ofEpochMilli(it.playedAt).atZone(zone).toLocalDate().toEpochDay() }
                .map { (day, rows) -> DayListeningRow(day, rows.sumOf { it.listenedMs }) }

        /** Listening time per weekday, Monday first, without gaps. */
        fun weekdaysOf(plays: List<MusicPlayRow>, zone: ZoneId): List<WeekdayListening> {
            val sums = plays.groupBy { Instant.ofEpochMilli(it.playedAt).atZone(zone).dayOfWeek }
                .mapValues { (_, rows) -> rows.sumOf { it.listenedMs } }
            return DayOfWeek.entries.map { WeekdayListening(it.value, sums[it] ?: 0) }
        }

        private fun TopPlayedRow.toEntry() = MusicTopEntry(id, title, subtitle, albumId, plays, listenedMs)
    }
}
