package de.kleinabersmart.earloft.core.database.dao

import androidx.sqlite.db.SimpleSQLiteQuery
import de.kleinabersmart.earloft.core.model.AgeMode
import de.kleinabersmart.earloft.core.model.InclusionOperator
import de.kleinabersmart.earloft.core.model.SmartMatchMode
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec

/**
 * Builds the queries of a smart playlist (`music_additions.md` 1.4) for [SmartPlaylistDao]. Values only ever go in as bind
 * arguments, never into the SQL text. Only visible songs (enabled sources); the listening history is joined only if the rules or
 * the order use it ([SmartPlaylistSpec.usesHistory]).
 *
 * [reachableSources] restricts the songs to those that can play right now (decision E4): on the device (local file or finished
 * download) or on one of these servers. `null` = no restriction.
 */
object SmartPlaylistQueryBuilder {

    /**
     * The songs (`SongRow`) in their order and with the limit, in one query: on the emulator against 73 600 songs faster than IDs
     * first and then the rows in blocks (by title 0.7 s against 1.3 s). For [SmartPlaylistSort.RANDOM] use [candidates] instead.
     */
    fun songs(spec: SmartPlaylistSpec, nowMs: Long, reachableSources: Set<String>? = null): SimpleSQLiteQuery {
        require(spec.sort != SmartPlaylistSort.RANDOM) { "A random order is shuffled by the caller, see candidates()" }
        return select(SONG_COLUMNS, spec, nowMs, reachableSources)
    }

    /**
     * The matching songs as [SmartPlaylistCandidateRow] in their order and with the limit (the songs to download). For
     * [SmartPlaylistSort.RANDOM] all of them by `songId`, without the limit: the caller shuffles them with a seed and then takes
     * the limit (SQLite's `RANDOM()` takes no seed, and limiting first would not pick at random).
     */
    fun candidates(spec: SmartPlaylistSpec, nowMs: Long, reachableSources: Set<String>? = null): SimpleSQLiteQuery =
        select("s.songId, s.durationMs", spec, nowMs, reachableSources)

    private fun select(columns: String, spec: SmartPlaylistSpec, nowMs: Long, reachableSources: Set<String>?): SimpleSQLiteQuery {
        val from = from(spec, nowMs, reachableSources)
        val sql = StringBuilder("SELECT $columns ").append(from.sql).append(" ORDER BY ").append(orderBy(spec.sort))
        val args = from.args.toMutableList()
        val limit = spec.limit
        if (limit != null && spec.sort != SmartPlaylistSort.RANDOM) {
            sql.append(" LIMIT ?")
            args.add(limit)
        }
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }

    /** Number and total duration of the songs ([SmartPlaylistSummaryRow]), with the limit; not for a random order with a limit. */
    fun summary(spec: SmartPlaylistSpec, nowMs: Long, reachableSources: Set<String>? = null): SimpleSQLiteQuery {
        val from = from(spec, nowMs, reachableSources)
        val args = from.args.toMutableList()
        val limit = spec.limit
        val inner = if (limit == null) {
            "SELECT s.durationMs ${from.sql}"
        } else {
            require(spec.sort != SmartPlaylistSort.RANDOM) { "A random selection is summed up by the caller" }
            args.add(limit)
            "SELECT s.durationMs ${from.sql} ORDER BY ${orderBy(spec.sort)} LIMIT ?"
        }
        return SimpleSQLiteQuery(
            "SELECT COUNT(*) AS songCount, COALESCE(SUM(durationMs), 0) AS durationMs FROM ($inner)",
            args.toTypedArray(),
        )
    }

    private class Part(val sql: String, val args: List<Any>)

    private fun from(spec: SmartPlaylistSpec, nowMs: Long, reachableSources: Set<String>?): Part {
        val args = mutableListOf<Any>()
        val sql = StringBuilder("FROM songs s JOIN albums a ON a.albumId = s.albumId AND $SONG_VISIBLE")
        if (spec.usesHistory) sql.append(' ').append(HISTORY_JOIN)
        val conditions = spec.knownRules.map { rule -> condition(rule, nowMs, args) }
        val filters = buildList {
            if (conditions.isNotEmpty()) {
                val joiner = if (spec.matchMode == SmartMatchMode.ALL) " AND " else " OR "
                add(conditions.joinToString(joiner, prefix = "(", postfix = ")") { "($it)" })
            }
            reachableSources?.let { add(available(it, args)) }
        }
        if (filters.isNotEmpty()) sql.append(" WHERE ").append(filters.joinToString(" AND "))
        return Part(sql.toString(), args)
    }

    private fun condition(rule: SmartPlaylistRule, nowMs: Long, args: MutableList<Any>): String = when (rule) {
        is SmartPlaylistRule.Genre -> rule.genreKeys.distinct().let { keys ->
            if (keys.isEmpty()) return@let if (rule.operator == InclusionOperator.IS) FALSE else TRUE
            args.addAll(keys)
            val exists = "EXISTS (SELECT 1 FROM song_genres g WHERE g.songId = s.songId AND g.genreKey IN (${placeholders(keys.size)}))"
            if (rule.operator == InclusionOperator.IS) exists else "NOT $exists"
        }
        is SmartPlaylistRule.Artist -> rule.normNames.distinct().let { names ->
            if (names.isEmpty()) return@let if (rule.operator == InclusionOperator.IS) FALSE else TRUE
            args.addAll(names)
            args.addAll(names)
            val inNames = placeholders(names.size)
            val matches = "(EXISTS (SELECT 1 FROM song_artists sa JOIN artists ar ON ar.artistId = sa.artistId " +
                "WHERE sa.songId = s.songId AND ar.normName IN ($inNames)) OR EXISTS (SELECT 1 FROM album_artists aa " +
                "JOIN artists ar ON ar.artistId = aa.artistId WHERE aa.albumId = s.albumId AND ar.normName IN ($inNames)))"
            if (rule.operator == InclusionOperator.IS) matches else "NOT $matches"
        }
        is SmartPlaylistRule.Year -> buildList {
            add("$YEAR IS NOT NULL")
            rule.from?.let { add("$YEAR >= ?"); args += it }
            rule.to?.let { add("$YEAR <= ?"); args += it }
        }.joinToString(" AND ")
        is SmartPlaylistRule.Favorite -> {
            args += if (rule.isFavorite) 1 else 0
            "s.isFavorite = ?"
        }
        is SmartPlaylistRule.LastPlayed -> {
            args += nowMs - rule.days.coerceAtLeast(0) * DAY_MS
            when (rule.mode) {
                AgeMode.WITHIN_DAYS -> "h.lastPlayedAt >= ?"
                AgeMode.OLDER_THAN_DAYS -> "(h.lastPlayedAt IS NULL OR h.lastPlayedAt < ?)"
            }
        }
        is SmartPlaylistRule.PlayCount -> buildList {
            rule.min?.let { add("$PLAY_COUNT >= ?"); args += it }
            rule.max?.let { add("$PLAY_COUNT <= ?"); args += it }
        }.ifEmpty { listOf(TRUE) }.joinToString(" AND ")
        is SmartPlaylistRule.DateAdded -> {
            args += nowMs - rule.days.coerceAtLeast(0) * DAY_MS
            when (rule.mode) {
                AgeMode.WITHIN_DAYS -> "s.dateAdded >= ?"
                AgeMode.OLDER_THAN_DAYS -> "s.dateAdded < ?"
            }
        }
        is SmartPlaylistRule.Unknown -> error("Unknown rules are left out by knownRules")
    }

    /** On the device (enabled local source or finished download) or on one of the [sources]. */
    private fun available(sources: Set<String>, args: MutableList<Any>): String {
        val onServer = if (sources.isEmpty()) {
            ""
        } else {
            args.addAll(sources.sorted())
            " OR EXISTS (SELECT 1 FROM song_sources rss WHERE rss.songId = s.songId AND rss.sourceId IN (${placeholders(sources.size)}))"
        }
        return "($SONG_LOCAL OR EXISTS (SELECT 1 FROM downloads d WHERE d.songId = s.songId AND d.state = 'DONE')$onServer)"
    }

    private fun orderBy(sort: SmartPlaylistSort): String = when (sort) {
        SmartPlaylistSort.TITLE -> TITLE_ORDER
        SmartPlaylistSort.ARTIST -> "$FIRST_ARTIST COLLATE NOCASE, $ALBUM_ORDER, $TITLE_ORDER"
        SmartPlaylistSort.YEAR_DESC -> "$YEAR IS NULL, $YEAR DESC, $ALBUM_ORDER, $TITLE_ORDER"
        SmartPlaylistSort.YEAR_ASC -> "$YEAR IS NULL, $YEAR, $ALBUM_ORDER, $TITLE_ORDER"
        SmartPlaylistSort.ADDED_DESC -> "s.dateAdded DESC, $ALBUM_ORDER, $TITLE_ORDER"
        // NULL (never played) sorts first; among those the longest in the library first.
        SmartPlaylistSort.LAST_PLAYED_ASC -> "h.lastPlayedAt, s.dateAdded, $ALBUM_ORDER, $TITLE_ORDER"
        SmartPlaylistSort.LAST_PLAYED_DESC -> "h.lastPlayedAt IS NULL, h.lastPlayedAt DESC, $ALBUM_ORDER, $TITLE_ORDER"
        SmartPlaylistSort.MOST_PLAYED -> "$PLAY_COUNT DESC, h.lastPlayedAt DESC, $ALBUM_ORDER, $TITLE_ORDER"
        SmartPlaylistSort.RANDOM -> "s.songId"
    }

    private fun placeholders(count: Int) = List(count) { "?" }.joinToString(", ")

    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private const val TRUE = "1"
    private const val FALSE = "0"
    private const val SONG_COLUMNS = "s.songId, s.title, s.artistDisplay, s.albumId, a.title AS albumTitle, " +
        "s.durationMs, s.discNumber, s.trackNumber, s.isFavorite"
    private const val YEAR = "COALESCE(s.year, a.year)"
    private const val PLAY_COUNT = "COALESCE(h.playCount, 0)"

    /** One pass over `play_events` (ordered by its `songId` index) instead of two subqueries per song. */
    private const val HISTORY_JOIN = "LEFT JOIN (SELECT songId, MAX(playedAt) AS lastPlayedAt, COUNT(*) AS playCount " +
        "FROM play_events GROUP BY songId) h ON h.songId = s.songId"
    private const val FIRST_ARTIST = "COALESCE((SELECT ar.sortName FROM song_artists sa JOIN artists ar ON ar.artistId = sa.artistId " +
        "WHERE sa.songId = s.songId ORDER BY sa.position LIMIT 1), s.artistDisplay)"
    private const val ALBUM_ORDER = "a.sortTitle COLLATE NOCASE, a.albumId, s.discNumber, s.trackNumber"
    private const val TITLE_ORDER = "s.normTitle, s.title COLLATE NOCASE, s.songId"
}
