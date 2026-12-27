package de.kleinabersmart.earloft.core.data.stats

import de.kleinabersmart.earloft.core.database.dao.YearEpisodeRow
import de.kleinabersmart.earloft.core.model.Pace
import de.kleinabersmart.earloft.core.model.QueueHabit
import de.kleinabersmart.earloft.core.model.QueueOrder
import de.kleinabersmart.earloft.core.model.QueueStyle
import de.kleinabersmart.earloft.core.model.SpeedEntry
import de.kleinabersmart.earloft.core.model.YearSpeed

/**
 * The habits in a year review (concept 8 "Music statistics", 12.2 "Statistics"): how soon something new is heard, and how the
 * podcast queue is worked through. Pure calculations; the reviews collect the rows.
 */
internal object YearHabits {
    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 24 * HOUR_MS

    /** Longest median for [Pace.INSTANT], [Pace.QUICK] and [Pace.RELAXED]; anything above is [Pace.SLOW]. */
    val MUSIC_LIMITS = listOf(1 * DAY_MS, 7 * DAY_MS, 30 * DAY_MS)
    val PODCAST_LIMITS = listOf(1 * DAY_MS, 3 * DAY_MS, 14 * DAY_MS)
    val BOOK_LIMITS = listOf(7 * DAY_MS, 30 * DAY_MS, 90 * DAY_MS)

    /** Below this many items a median says nothing. Books are few in a year, two of them already show something. */
    const val MIN_ITEMS = 3
    const val MIN_BOOKS = 2

    /** Episodes heard or skipped from which on the queue is judged. */
    const val MIN_EPISODES = 5

    /** Pairs of episodes finished one after the other from which on their order is judged. */
    private const val MIN_PAIRS = 5

    /** Share of episodes heard from which on someone listens to everything, or picks and chooses. */
    private const val COMPLETIST = 0.9
    private const val SELECTIVE = 0.5

    /** Share of pairs in the order of publication from which on the order counts as such; mirrored for newest first. */
    private const val IN_ORDER = 0.7

    /** The speed over [entries]; `null` with fewer than [minItems]. [limits] as in [MUSIC_LIMITS]. */
    fun speed(entries: List<SpeedEntry>, limits: List<Long>, minItems: Int = MIN_ITEMS): YearSpeed? {
        if (entries.isEmpty() || entries.size < minItems) return null
        val sorted = entries.sortedBy { it.tookMs }
        val middle = sorted.size / 2
        val median = if (sorted.size % 2 == 1) sorted[middle].tookMs else (sorted[middle - 1].tookMs + sorted[middle].tookMs) / 2
        val pace = when {
            median <= limits[0] -> Pace.INSTANT
            median <= limits[1] -> Pace.QUICK
            median <= limits[2] -> Pace.RELAXED
            else -> Pace.SLOW
        }
        return YearSpeed(items = sorted.size, medianMs = median, pace = pace, fastest = sorted.first())
    }

    /**
     * Whether the episode was heard and not just marked as played: at least half of it was listened to, on any device of the
     * device sync. Without a known length any listening counts.
     */
    private fun YearEpisodeRow.isHeard(toMs: Long): Boolean =
        finished && finishedAt < toMs && listenedMs > 0 && listenedMs * 2 >= durationMs

    /**
     * Only episodes published while the podcast was already being listened to ([firstHeardMs]: the first day with listening time
     * by feed address): the back catalog of a new subscription is neither fast nor skipped.
     */
    private fun List<YearEpisodeRow>.current(firstHeardMs: Map<String, Long>): List<YearEpisodeRow> =
        filter { row -> firstHeardMs[row.feedUrl]?.let { row.publishedAt >= it } == true }

    /** From publication to the end of the episode, for the episodes really heard before [toMs]. */
    fun podcastSpeed(episodes: List<YearEpisodeRow>, firstHeardMs: Map<String, Long>, toMs: Long): YearSpeed? = speed(
        episodes.current(firstHeardMs).filter { it.isHeard(toMs) && it.finishedAt >= it.publishedAt }.map {
            SpeedEntry(it.bookId, it.title, it.podcast, it.imageUrl, it.finishedAt - it.publishedAt)
        },
        PODCAST_LIMITS,
    )

    /**
     * What became of the year's new episodes: heard, marked as played without listening, or removed from the queue by hand
     * ([removed], by episode); the started ones only as a number. Episodes that are still waiting say nothing yet and don't
     * count. `null` with fewer than [MIN_EPISODES] heard or skipped ones.
     */
    fun queue(episodes: List<YearEpisodeRow>, firstHeardMs: Map<String, Long>, removed: Set<Long>, toMs: Long): QueueHabit? {
        val current = episodes.current(firstHeardMs)
        val heard = current.filter { it.isHeard(toMs) }
        val heardIds = heard.mapTo(HashSet()) { it.bookId }
        val rest = current.filter { it.bookId !in heardIds }
        val tickedOff = rest.count { it.finished && it.finishedAt < toMs }
        val open = rest.filter { !it.finished }
        val removedCount = open.count { it.bookId in removed }
        val started = open.count { it.bookId !in removed && it.positionMs > 0 }
        val handled = heard.size + tickedOff + removedCount
        if (handled < MIN_EPISODES) return null
        val share = heard.size.toDouble() / handled
        return QueueHabit(
            heard = heard.size,
            tickedOff = tickedOff,
            removed = removedCount,
            started = started,
            style = when {
                share >= COMPLETIST -> QueueStyle.COMPLETIST
                share >= SELECTIVE -> QueueStyle.SELECTIVE
                else -> QueueStyle.SKIPPER
            },
            order = orderOf(heard),
        )
    }

    /** New episodes join the end of the queue as they are published, so hearing them by date means working through it. */
    private fun orderOf(heard: List<YearEpisodeRow>): QueueOrder? {
        val pairs = heard.sortedWith(compareBy<YearEpisodeRow> { it.finishedAt }.thenBy { it.publishedAt }).zipWithNext()
        if (pairs.size < MIN_PAIRS) return null
        val share = pairs.count { (first, second) -> second.publishedAt >= first.publishedAt }.toDouble() / pairs.size
        return when {
            share >= IN_ORDER -> QueueOrder.IN_ORDER
            share <= 1 - IN_ORDER -> QueueOrder.NEWEST_FIRST
            else -> QueueOrder.MIXED
        }
    }
}
