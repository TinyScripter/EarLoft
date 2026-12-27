package de.kleinabersmart.earloft.core.model

/**
 * Listening time of a podcast. [feedId] is `null` if it is not (or no longer) subscribed; [archived] if its subscription
 * is archived (then also without [feedId]). [episodes] is 0 if the number is unknown (year view).
 */
data class PodcastListening(
    val key: String,
    val title: String,
    val listenedMs: Long,
    val episodes: Int,
    val feedId: String?,
    val archived: Boolean = false,
)

/** Listening time in a calendar month (only what the app counted itself). */
data class MonthListening(val year: Int, val month: Int, val listenedMs: Long)

/** Listening time on a calendar day ([epochDay], only what the app counted itself). */
data class DayListening(val epochDay: Long, val listenedMs: Long)

/**
 * Podcast statistics. [year] is `null` for "Total" (then [months] are the last twelve months, the current one
 * last), otherwise the selected year (then [months] are January to December and only self-counted time is included).
 * With [recentDays] the last that many days up to today instead (then [days] holds them, oldest first, and [months] is
 * empty; only self-counted time as in a year). [years] are the selectable years, newest first.
 */
data class PodcastStats(
    val totalMs: Long,
    val finishedEpisodes: Int,
    val subscriptions: Int,
    val podcasts: List<PodcastListening>,
    val months: List<MonthListening>,
    val years: List<Int> = emptyList(),
    val year: Int? = null,
    /** Time saved by "Trim silence" (wall clock), in the selected year or in total; only self-counted. */
    val silenceSavedMs: Long = 0,
    val recentDays: Int? = null,
    val days: List<DayListening> = emptyList(),
) {
    /** Whether the history has any numbers at all (otherwise the UI shows no chart). */
    val hasHistory: Boolean get() = months.any { it.listenedMs > 0 } || days.any { it.listenedMs > 0 }

    /** Whether a period is selected (a year or the last days) rather than "Total". */
    val isPeriod: Boolean get() = year != null || recentDays != null
}

/** How soon something new is heard, from the median of a [YearSpeed]; the limits differ per area. */
enum class Pace { INSTANT, QUICK, RELAXED, SLOW }

/**
 * Something new in a year and how long it took to be heard ([tookMs]). [id] is the album, episode or book, [subtitle] its artist,
 * podcast or author; [imageUrl] only for episodes.
 */
data class SpeedEntry(val id: Long, val title: String, val subtitle: String?, val imageUrl: String?, val tookMs: Long)

/**
 * How soon new things were heard in a year review, over [items] of them: albums from being added to their first play, episodes from
 * publication to their end, books from being added to their end. The median, as one forgotten album would distort an average.
 */
data class YearSpeed(val items: Int, val medianMs: Long, val pace: Pace, val fastest: SpeedEntry)

/** How much of the podcast queue is heard: everything, a selection, or less than what is skipped. */
enum class QueueStyle { COMPLETIST, SELECTIVE, SKIPPER }

/** The order in which episodes are heard compared with their publication. */
enum class QueueOrder { IN_ORDER, NEWEST_FIRST, MIXED }

/**
 * What became of a year's new episodes: [heard] to the end, [tickedOff] (marked as played without listening to them), [removed]
 * from the queue by hand, and [started] ones that are still open. [order] is `null` with too few heard episodes.
 */
data class QueueHabit(
    val heard: Int,
    val tickedOff: Int,
    val removed: Int,
    val started: Int,
    val style: QueueStyle,
    val order: QueueOrder?,
) {
    val skipped: Int get() = tickedOff + removed
}

/**
 * A podcast in a year review: its listening time in the year on [days] different days. [feedId] and [imageUrl] are `null` if it is
 * no longer subscribed (archived ones keep both).
 */
data class PodcastYearEntry(
    val key: String,
    val title: String,
    val listenedMs: Long,
    val days: Int,
    val feedId: String?,
    val imageUrl: String?,
)

/** An episode listened to the end at [finishedAt] (Unix ms); [durationMs] 0 if unknown, [podcast] empty if its subscription is gone. */
data class FinishedEpisode(
    val bookId: Long,
    val title: String,
    val podcast: String,
    val imageUrl: String?,
    val durationMs: Long,
    val finishedAt: Long,
)

/**
 * A year of podcasts in review (concept 12.2 "Statistics", year review), from the daily values like a year of [PodcastStats]: what
 * this app and the other devices of the device sync counted, never imported time (it has no date). [complete] is `false` while
 * the year is still running; [previousYearMs] the listening time of the year before, `null` without any. [podcasts] is the
 * number of podcasts heard, [topPodcasts] the most heard of them. [newPodcasts] were heard for the very first time in [year],
 * [discovery] is the most heard of those; both only mean something if the history began before [year] ([historyBeforeYear]).
 * [finishedEpisodes] counts the episodes finished in the year, [firstFinished] and [longestFinished] are two of them ([longestFinished]
 * `null` if it is the first, or no length is known). [topDay] is
 * the epoch day with the most listening, [longestStreak] the most consecutive days with podcasts. [speed] and [queue] are `null`
 * with too few new episodes.
 */
data class PodcastYearReview(
    val year: Int,
    val complete: Boolean,
    val totalMs: Long,
    val silenceSavedMs: Long,
    val previousYearMs: Long?,
    val podcasts: Int,
    val topPodcasts: List<PodcastYearEntry>,
    val historyBeforeYear: Boolean,
    val newPodcasts: Int,
    val discovery: PodcastYearEntry?,
    val finishedEpisodes: Int,
    val firstFinished: FinishedEpisode?,
    val longestFinished: FinishedEpisode?,
    val topMonth: MonthListening,
    val topDay: Long,
    val topDayMs: Long,
    val longestStreak: Int,
    val months: List<MonthListening>,
    val speed: YearSpeed? = null,
    val queue: QueueHabit? = null,
)

/** A book listened to the end at [finishedAt] (Unix ms), in a book year review; [durationMs] 0 if unknown. */
data class FinishedBook(
    val bookId: Long,
    val title: String,
    val authors: List<String>,
    val narrators: List<String>,
    val durationMs: Long,
    val finishedAt: Long,
)

/**
 * An author or narrator in a book year review: [books] of theirs finished in the year with [durationMs] of content together;
 * [bookId] is the most recently finished of them (for its cover).
 */
data class BookPersonEntry(val name: String, val books: Int, val durationMs: Long, val bookId: Long)

/**
 * A year of audiobooks in review (concept 12.2 "Statistics", year review). The heart are the books finished in [year]
 * ([finishedBooks], in the order they were finished), from the state of every book, whichever device finished it. [totalMs] is the
 * listening time of the year: from Audiobookshelf for its books (the sessions of all devices, as far as the server's statistics
 * were fetched once), counted by this app for the rest (books from the device, WebDAV and ARD Sounds); [silenceSavedMs] only
 * what this app saved. [complete] is `false` while the year is still running; [previousYearMs] the listening time of the year
 * before in the same way, `null` without any. [topAuthors] and [topNarrators] by finished books, then their length.
 * [newAuthors] finished a book for the very first time in [year], [discovery] is the first of them in [topAuthors]; both only
 * mean something if a book was finished before [year] ([historyBeforeYear]). [longestFinished] is `null` if it is the first
 * finished book, or no length is known. [topMonth], [topDay] and [longestStreak] come from the listening time and are `null` or 0
 * without any. [speed] covers the books added and finished in the year, `null` with too few.
 */
data class BookYearReview(
    val year: Int,
    val complete: Boolean,
    val totalMs: Long,
    val silenceSavedMs: Long,
    val previousYearMs: Long?,
    val finishedBooks: List<FinishedBook>,
    val authors: Int,
    val topAuthors: List<BookPersonEntry>,
    val topNarrators: List<BookPersonEntry>,
    val historyBeforeYear: Boolean,
    val newAuthors: Int,
    val discovery: BookPersonEntry?,
    val longestFinished: FinishedBook?,
    val topMonth: MonthListening?,
    val topDay: Long?,
    val topDayMs: Long,
    val longestStreak: Int,
    val months: List<MonthListening>,
    val speed: YearSpeed? = null,
)

/** Listening time of a book. [bookId] is `null` if the book no longer exists in the app. */
data class BookListening(val key: String, val title: String, val listenedMs: Long, val bookId: Long?)

/** Listening time on a weekday; [dayOfWeek] counts from 1 (Monday) to 7 (Sunday). */
data class WeekdayListening(val dayOfWeek: Int, val listenedMs: Long)

/** What the app itself counted for audiobooks. [months], [years] and [year] as in [PodcastStats]; within a year [books] is empty. */
data class DeviceBookStats(
    val totalMs: Long,
    val finishedBooks: Int,
    val books: List<BookListening>,
    val months: List<MonthListening>,
    val years: List<Int> = emptyList(),
    val year: Int? = null,
    /** As in [PodcastStats]. */
    val silenceSavedMs: Long = 0,
) {
    val hasHistory: Boolean get() = months.any { it.listenedMs > 0 }
}

/**
 * The account's listening time as Audiobookshelf counts it from the sessions of all devices. [fetchedAt] is the time of the
 * fetch (Unix ms); [streakDays] are the consecutive days up to today (or yesterday) with listening. [months], [years]
 * and [year] as in [PodcastStats]; within a year [books] is empty and [weekdays] comes from that year's days.
 */
data class ServerBookStats(
    val totalMs: Long,
    val todayMs: Long,
    val streakDays: Int,
    val books: List<BookListening>,
    val months: List<MonthListening>,
    val weekdays: List<WeekdayListening>,
    val fetchedAt: Long,
    val years: List<Int> = emptyList(),
    val year: Int? = null,
) {
    val hasHistory: Boolean get() = months.any { it.listenedMs > 0 }
}

/**
 * An entry of the music statistics' top lists. [id] is the song, album or artist (`null` for genres), [albumId] the
 * album for the cover (`null` for artists and genres); [subtitle] the artist of a song or album.
 */
data class MusicTopEntry(
    val id: Long?,
    val title: String,
    val subtitle: String?,
    val albumId: Long?,
    val plays: Int,
    val listenedMs: Long,
)

/**
 * Music statistics from the listening history (counted plays, concept 8 "music statistics"). [songs] and [albums] count distinct
 * songs or albums; [newAlbums] the albums first played in the selected year (in "Total" equal to
 * [albums]). [months], [years] and [year] as in [PodcastStats]; [weekdays] from the selected period.
 */
data class MusicStats(
    val totalMs: Long,
    val plays: Int,
    val songs: Int,
    val albums: Int,
    val newAlbums: Int,
    val topArtists: List<MusicTopEntry>,
    val topAlbums: List<MusicTopEntry>,
    val topSongs: List<MusicTopEntry>,
    val topGenres: List<MusicTopEntry>,
    val months: List<MonthListening>,
    val weekdays: List<WeekdayListening>,
    val years: List<Int> = emptyList(),
    val year: Int? = null,
) {
    val hasHistory: Boolean get() = months.any { it.listenedMs > 0 }
}

/** Part of the day a play started in, local time: morning 5–12, afternoon 12–17, evening 17–22, night 22–5. */
enum class DayPart {
    MORNING, AFTERNOON, EVENING, NIGHT;

    companion object {
        fun ofHour(hour: Int): DayPart = when (hour) {
            in 5 until 12 -> MORNING
            in 12 until 17 -> AFTERNOON
            in 17 until 22 -> EVENING
            else -> NIGHT
        }
    }
}

/** Listening time in a [DayPart]. */
data class DayPartListening(val part: DayPart, val listenedMs: Long)

/**
 * A year of music in review (concept 8 "Music statistics", year review), from the counted plays of [year] like [MusicStats].
 * [complete] is `false` while the year is still running. [previousYearMs] is the listening time of the year before, `null`
 * without plays then. [newArtists] and [newAlbums] were heard for the very first time in [year], [discovery] is the most
 * played of those artists; all three only mean something if the history began before [year] ([historyBeforeYear]).
 * [firstSong] is the song of the year's first play at [firstPlayedAt]. [topDay] is the epoch day with the most listening,
 * [longestStreak] the most consecutive days with music. [speed] covers the albums added in the year, `null` with too few.
 */
data class MusicYearReview(
    val year: Int,
    val complete: Boolean,
    val totalMs: Long,
    val plays: Int,
    val songs: Int,
    val artists: Int,
    val albums: Int,
    val previousYearMs: Long?,
    val topArtists: List<MusicTopEntry>,
    val topAlbums: List<MusicTopEntry>,
    val topSongs: List<MusicTopEntry>,
    val topGenres: List<MusicTopEntry>,
    val historyBeforeYear: Boolean,
    val newArtists: Int,
    val newAlbums: Int,
    val discovery: MusicTopEntry?,
    val firstSong: MusicTopEntry?,
    val firstPlayedAt: Long,
    val topMonth: MonthListening,
    val topDay: Long,
    val topDayMs: Long,
    val longestStreak: Int,
    val dayParts: List<DayPartListening>,
    val months: List<MonthListening>,
    val speed: YearSpeed? = null,
) {
    /** The part of the day with the most listening. */
    val topDayPart: DayPart get() = dayParts.maxBy { it.listenedMs }.part
}
