package de.kleinabersmart.earloft.core.model

/**
 * A dynamic playlist (smart playlist, `music_additions.md` 1): its songs follow from [spec] against the library and the
 * listening history at the moment it is read.
 */
data class SmartPlaylist(
    val id: Long,
    val name: String,
    val spec: SmartPlaylistSpec,
    val updatedAt: Long,
    /** Its songs are downloaded and kept up to date: new matches come, what no longer matches goes, at most once a day. */
    val keepDownloaded: Boolean = false,
)

/** Songs and total duration of a [SmartPlaylist] right now. */
data class SmartPlaylistSummary(val songCount: Int, val durationMs: Long)

/**
 * What a [SmartPlaylist] shows: the [songs] that can play right now, in its order, and the IDs of all songs matching its rules
 * ([matchingSongIds], also those that can't play at the moment; what a download fetches). [restricted]: some servers' songs are
 * left out right now (no network, a server not answering, mobile data without the setting).
 */
data class SmartPlaylistContents(val songs: List<Song>, val matchingSongIds: List<Long>, val restricted: Boolean = false)

/**
 * The rules of a smart playlist: a flat list combined by [matchMode] (no nested groups), the order of the songs and an optional
 * [limit]. The rules hold no local IDs, only keys that match again on another device (backup).
 */
data class SmartPlaylistSpec(
    val version: Int = VERSION,
    val matchMode: SmartMatchMode = SmartMatchMode.ALL,
    val rules: List<SmartPlaylistRule> = emptyList(),
    val sort: SmartPlaylistSort = SmartPlaylistSort.TITLE,
    /** At most this many songs; `null` = all. Playing is limited to the queue's maximum anyway. */
    val limit: Int? = null,
) {
    /** The rules this version understands; [SmartPlaylistRule.Unknown] ones are kept but don't filter. */
    val knownRules: List<SmartPlaylistRule> get() = rules.filterNot { it is SmartPlaylistRule.Unknown }

    /** Whether rules from a newer version are in it (the editor says so; they stay when saving). */
    val hasUnknownRules: Boolean get() = rules.any { it is SmartPlaylistRule.Unknown }

    /** Whether the songs depend on the listening history: only then does a change of `play_events` matter. */
    val usesHistory: Boolean get() = sort.usesHistory || knownRules.any { it.usesHistory }

    /** Saving needs at least one rule or a limit; otherwise it would be the whole library (decision E5). */
    val isComplete: Boolean get() = knownRules.isNotEmpty() || limit != null

    /** A random order changes the songs every time, so a download would never be complete (concept 1.6). */
    val canDownload: Boolean get() = sort != SmartPlaylistSort.RANDOM

    companion object {
        const val VERSION = 1
    }
}

/** How the rules combine. */
enum class SmartMatchMode {
    /** All rules apply. */
    ALL,

    /** At least one rule applies. */
    ANY,
}

enum class InclusionOperator { IS, IS_NOT }

/** Relative to now: within the last N days, or longer ago. */
enum class AgeMode { WITHIN_DAYS, OLDER_THAN_DAYS }

/** One condition of a [SmartPlaylistSpec]. Ranges are inclusive; a missing bound is open. */
sealed interface SmartPlaylistRule {
    val usesHistory: Boolean get() = false

    /** One of the song's genres is (or none is) one of [genreKeys] ([Genre.key]); [labels] are the names as shown when chosen. */
    data class Genre(val operator: InclusionOperator, val genreKeys: List<String>, val labels: List<String>) : SmartPlaylistRule

    /**
     * One of the song's or its album's artists is (or none is) one of [normNames] (`artists.normName`); [labels] are the names as
     * shown when chosen.
     */
    data class Artist(val operator: InclusionOperator, val normNames: List<String>, val labels: List<String>) : SmartPlaylistRule

    /** The song's year, otherwise its album's; songs without a year never match. */
    data class Year(val from: Int?, val to: Int?) : SmartPlaylistRule

    data class Favorite(val isFavorite: Boolean) : SmartPlaylistRule

    /** Played within the last [days] days, or not ([AgeMode.OLDER_THAN_DAYS] includes songs never played). */
    data class LastPlayed(val mode: AgeMode, val days: Int) : SmartPlaylistRule {
        override val usesHistory: Boolean get() = true
    }

    /** Number of plays; `max = 0` means never played. */
    data class PlayCount(val min: Int?, val max: Int?) : SmartPlaylistRule {
        override val usesHistory: Boolean get() = true
    }

    /**
     * Added to the library within the last [days] days, or earlier. Without a date from the server the time it was first seen
     * counts (`MergeResolver`), so after a reinstall everything is new.
     */
    data class DateAdded(val mode: AgeMode, val days: Int) : SmartPlaylistRule

    /** A rule of a newer version, kept as it was read ([type], [raw] JSON object) so saving doesn't lose it. */
    data class Unknown(val type: String, val raw: String) : SmartPlaylistRule
}

enum class SmartPlaylistSort(val usesHistory: Boolean = false) {
    TITLE,

    /** Artist, then album by album in album order. */
    ARTIST,
    YEAR_DESC,
    YEAR_ASC,
    ADDED_DESC,

    /** Longest not played first; never played before all others. */
    LAST_PLAYED_ASC(usesHistory = true),
    LAST_PLAYED_DESC(usesHistory = true),
    MOST_PLAYED(usesHistory = true),

    /** Shuffled anew each time the list is opened or played. */
    RANDOM,
}
