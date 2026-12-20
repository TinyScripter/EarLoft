package de.kleinabersmart.earloft.core.data.stats

import android.util.Log
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.data.stats.StatsRepository.Companion.inYear
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.DayListeningRow
import de.kleinabersmart.earloft.core.database.dao.StatsDao
import de.kleinabersmart.earloft.core.database.entity.ServerStatsCacheEntity
import de.kleinabersmart.earloft.core.model.BookListening
import de.kleinabersmart.earloft.core.model.ServerBookStats
import de.kleinabersmart.earloft.core.model.WeekdayListening
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsApi
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsListeningStats
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsStats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong

/**
 * The listening statistics of the Audiobookshelf accounts (concept 12.2, statistics): fetch from the server, cache unchanged
 * (the page shows the last state offline) and prepare for the UI. Separate from the app's numbers
 * (`listening_stats`): these are the server's.
 */
@Singleton
class ServerStatsRepository @Inject constructor(
    private val statsDao: StatsDao,
    private val bookDao: BookDao,
    private val servers: AudiobookshelfServers,
    private val api: AbsApi,
) {
    /** Last state from the server; `null` as long as it has never been fetched. */
    fun stats(serverId: String, year: Int? = null, today: () -> LocalDate = LocalDate::now): Flow<ServerBookStats?> =
        statsDao.observeServerStats(serverId, KIND).map { cache ->
            cache?.let {
                try {
                    toStats(serverId, AbsStats.parse(it.json), it.fetchedAt, today(), year)
                } catch (e: IOException) {
                    Log.w(TAG, "Cached statistics of $serverId unreadable", e)
                    null
                }
            }
        }

    /** Fetches the server's statistics if the state is older than [maxAgeMs] (own sessions should become visible soon). `true` if the state is current. */
    suspend fun refresh(serverId: String, maxAgeMs: Long = STALE_MS, now: Long = System.currentTimeMillis()): Boolean {
        val cached = statsDao.serverStats(serverId, KIND)
        if (cached != null && now - cached.fetchedAt < maxAgeMs) return true
        val server = servers.server(serverId) ?: return false
        return try {
            statsDao.putServerStats(ServerStatsCacheEntity(serverId, KIND, api.listeningStats(server), now))
            true
        } catch (e: IOException) {
            Log.w(TAG, "Statistics of ${server.baseUrl.host} not available", e)
            false
        }
    }

    /**
     * "Sync now" (A3): fetches the statistics of [serverId], or of every server without it, however fresh the cache is. A server
     * that can't be reached keeps its last state.
     */
    suspend fun refreshNow(serverId: String? = null, now: Long = System.currentTimeMillis()) {
        val ids = serverId?.let(::listOf) ?: servers.all().map { it.serverId }
        ids.forEach { refresh(it, maxAgeMs = 0, now = now) }
    }

    /** The listening time per day of the last fetched state of [serverId]; `null` if it was never fetched or can't be read. */
    suspend fun cachedDays(serverId: String): List<DayListeningRow>? {
        val cache = statsDao.serverStats(serverId, KIND) ?: return null
        return try {
            daysOf(AbsStats.parse(cache.json))
        } catch (e: IOException) {
            Log.w(TAG, "Cached statistics of $serverId unreadable", e)
            null
        }
    }

    private fun daysOf(stats: AbsListeningStats): List<DayListeningRow> = stats.days.mapNotNull { (key, seconds) ->
        try {
            DayListeningRow(LocalDate.parse(key).toEpochDay(), (seconds * 1000).roundToLong())
        } catch (e: DateTimeParseException) {
            null
        }
    }

    private suspend fun toStats(serverId: String, stats: AbsListeningStats, fetchedAt: Long, today: LocalDate, year: Int?): ServerBookStats {
        val days = daysOf(stats)
        val yearDays = if (year == null) days else days.inYear(year)
        val weekdays = if (year == null) {
            stats.dayOfWeek.mapNotNull { (name, seconds) ->
                runCatching { DayOfWeek.valueOf(name.trim().uppercase()) }.getOrNull()?.let { it to (seconds * 1000).roundToLong() }
            }.toMap()
        } else {
            yearDays.groupBy { LocalDate.ofEpochDay(it.day).dayOfWeek }.mapValues { (_, rows) -> rows.sumOf { it.listenedMs } }
        }
        val books = if (year != null) emptyList() else stats.items.entries
            .map { (id, item) -> Triple(item.id.ifEmpty { id }, item, (item.timeListening * 1000).roundToLong()) }
            .filter { it.third > 0 }
            .sortedByDescending { it.third }
            .take(StatsRepository.TOP_BOOKS)
            .map { (id, item, ms) ->
                BookListening(id, item.mediaMetadata?.title.orEmpty(), ms, bookDao.bookByRemote(serverId, id)?.bookId)
            }
        return ServerBookStats(
            totalMs = if (year == null) (stats.totalTime * 1000).roundToLong() else yearDays.sumOf { it.listenedMs },
            todayMs = (stats.today * 1000).roundToLong(),
            streakDays = streak(days.filter { it.listenedMs > 0 }.mapTo(HashSet()) { it.day }, today),
            books = books,
            months = if (year == null) StatsRepository.monthsOf(days, today) else StatsRepository.monthsOfYear(days, year),
            weekdays = DayOfWeek.entries.map { WeekdayListening(it.value, weekdays[it] ?: 0) },
            fetchedAt = fetchedAt,
            years = StatsRepository.yearsOf(days, year),
            year = year,
        )
    }

    internal companion object {
        const val KIND = "listening"
        const val STALE_MS = 5 * 60_000L
        private const val TAG = "ServerStatsRepository"

        /** Consecutive days up to today; if nothing has been counted today yet, counting starts yesterday. */
        fun streak(listenedDays: Set<Long>, today: LocalDate): Int {
            var day = today.toEpochDay()
            if (day !in listenedDays) day--
            var count = 0
            while (day in listenedDays) {
                count++
                day--
            }
            return count
        }
    }
}
