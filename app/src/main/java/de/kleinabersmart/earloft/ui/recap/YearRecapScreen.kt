package de.kleinabersmart.earloft.ui.recap

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.BookYearReview
import de.kleinabersmart.earloft.core.model.MonthListening
import de.kleinabersmart.earloft.core.model.MusicTopEntry
import de.kleinabersmart.earloft.core.model.MusicYearReview
import de.kleinabersmart.earloft.core.model.PodcastYearReview
import de.kleinabersmart.earloft.core.model.QueueHabit
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.model.YearSpeed
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.LoadFailedHint
import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import de.kleinabersmart.earloft.ui.components.artistLabel
import de.kleinabersmart.earloft.ui.components.rememberToday
import de.kleinabersmart.earloft.ui.formatPercent
import de.kleinabersmart.earloft.ui.formatSpan
import de.kleinabersmart.earloft.ui.library.MusicYearReviewViewModel
import de.kleinabersmart.earloft.ui.library.label
import de.kleinabersmart.earloft.ui.library.playsAndTime
import de.kleinabersmart.earloft.ui.spoken.AuthorArt
import de.kleinabersmart.earloft.ui.spoken.BookYearReviewViewModel
import de.kleinabersmart.earloft.ui.spoken.PodcastYearReviewViewModel
import de.kleinabersmart.earloft.ui.spoken.formatDayMonth
import de.kleinabersmart.earloft.ui.spoken.formatListened
import de.kleinabersmart.earloft.ui.spoken.personDetail
import de.kleinabersmart.earloft.ui.spoken.podcastDetail
import de.kleinabersmart.earloft.ui.spoken.reviewComparison
import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * The review of [year] in [area] as a story (concept 8 "Year review as a story"), from the same numbers as the review pages, which
 * [onDetails] opens. Watched once, Home only offers it in one line.
 */
@Composable
fun YearRecapScreen(
    area: SpokenMode,
    year: Int,
    onClose: () -> Unit,
    onDetails: () -> Unit,
    cardViewModel: RecapCardViewModel = hiltViewModel(),
) {
    val today = rememberToday()
    // Opened from the statistics during the year, it is still offered at the end of it.
    val onShown = { if (recapYear(today) == year) cardViewModel.markWatched(area, year) }
    when (area) {
        SpokenMode.MUSIC -> {
            val viewModel = hiltViewModel<MusicYearReviewViewModel, MusicYearReviewViewModel.Factory>(key = "review-$year") { it.create(year) }
            val state by viewModel.review.collectAsStateWithLifecycle()
            RecapStoryOf(area, year, state, onClose, onShown) {
                // Back on Home the mini player shows what plays.
                musicPages(
                    it,
                    onPlayTopSongs = { first ->
                        viewModel.playTopSongs(first)
                        onClose()
                    },
                    onDetails = onDetails,
                )
             }
        }
        SpokenMode.PODCASTS -> {
            val viewModel = hiltViewModel<PodcastYearReviewViewModel, PodcastYearReviewViewModel.Factory>(key = "podcast-review-$year") { it.create(year) }
            val state by viewModel.review.collectAsStateWithLifecycle()
            RecapStoryOf(area, year, state, onClose, onShown) { podcastPages(it, onDetails) }
        }
        SpokenMode.BOOKS -> {
            val viewModel = hiltViewModel<BookYearReviewViewModel, BookYearReviewViewModel.Factory>(key = "book-review-$year") { it.create(year) }
            val state by viewModel.review.collectAsStateWithLifecycle()
            RecapStoryOf(area, year, state, onClose, onShown) { bookPages(it, onDetails) }
        }
    }
}

@Composable
private fun <T> RecapStoryOf(
    area: SpokenMode,
    year: Int,
    state: LoadState<T>,
    onClose: () -> Unit,
    onShown: () -> Unit,
    pages: (T) -> List<StoryPage>,
) {
    val title = stringResource(recapTitle(area), year)
    if (state is LoadState.Ready) {
        LaunchedEffect(Unit) { onShown() }
        RecapStory(title, pages(state.value), onClose)
    } else {
        // The same frame with its close button, so the wait for a server can be left.
        val waiting = StoryPage("waiting") {
            when (state) {
                LoadState.Loading -> Box(Modifier.fillMaxWidth().size(96.dp)) { LoadingIndicator() }
                LoadState.Missing -> EmptyHint(stringResource(R.string.stats_year_empty, year))
                else -> LoadFailedHint()
            }
        }
        RecapStory(title, listOf(waiting), onClose)
    }
}

// --- Pages per area; a page without data is left out ---

private fun musicPages(review: MusicYearReview, onPlayTopSongs: (Long) -> Unit, onDetails: () -> Unit): List<StoryPage> = buildList {
    val covers = review.covers
    add(introPage(R.string.music_review_title, review.year, review.complete, covers))
    add(
        timePage(review.year, review.complete, review.totalMs, review.previousYearMs) {
            StoryText(
                listOf(
                    pluralStringResource(R.plurals.music_stats_plays, review.plays, review.plays),
                    pluralStringResource(R.plurals.song_count, review.songs, review.songs),
                    pluralStringResource(R.plurals.artist_count, review.artists, review.artists),
                    pluralStringResource(R.plurals.album_count, review.albums, review.albums),
                ).joinToString(" · "),
                order = 3,
            )
        },
    )
    review.topArtists.firstOrNull()?.let { artist ->
        val picture = review.artistCover(artist)
        add(
            StoryPage("artist", picture) {
                StoryLabel(stringResource(R.string.music_review_artist_of_year))
                picture?.let { StoryPicture(it) }
                StoryHeadline(artistLabel(artist.title))
                StoryText(playsAndTime(artist))
            },
        )
    }
    if (review.topSongs.isNotEmpty()) {
        add(
            StoryPage("songs", review.topSongs.first().albumId?.let(RecapCover::Album)) {
                StoryLabel(stringResource(R.string.music_stats_top_songs))
                review.topSongs.take(LIST_ROWS).forEachIndexed { index, song ->
                    StoryRow(song.title, listOfNotNull(song.subtitle?.takeIf { it.isNotBlank() }?.let { artistLabel(it) }, playsAndTime(song)).joinToString(" · "), index + 1, place = index + 1) {
                        RecapArt(RecapCover.Album(song.albumId ?: 0), it)
                    }
                }
            },
        )
    }
    review.topAlbums.firstOrNull()?.let { album ->
        val picture = album.albumId?.let(RecapCover::Album)
        add(
            StoryPage("album", picture) {
                StoryLabel(stringResource(R.string.music_review_album_of_year))
                picture?.let { StoryPicture(it) }
                StoryHeadline(album.title)
                StoryText(listOfNotNull(album.subtitle?.takeIf { it.isNotBlank() }?.let { artistLabel(it) }, playsAndTime(album)).joinToString(" · "))
            },
        )
    }
    val discovered = review.historyBeforeYear && review.newArtists > 0
    if (review.topGenres.isNotEmpty() || discovered) {
        add(
            StoryPage("genres") {
                val locale = LocalConfiguration.current.locales[0]
                if (review.topGenres.isNotEmpty()) StoryLabel(stringResource(R.string.music_stats_top_genres))
                review.topGenres.forEachIndexed { index, genre ->
                    StoryRow(genre.title, formatPercent(genre.plays.toDouble() / review.plays.coerceAtLeast(1), locale), index + 1, place = index + 1)
                }
                if (discovered) {
                    StoryLabel(stringResource(R.string.review_discoveries), order = 4)
                    StoryText(pluralStringResource(R.plurals.music_review_new_artists, review.newArtists, review.newArtists), order = 5)
                    review.discovery?.let { artist ->
                        StoryRow(artistLabel(artist.title), stringResource(R.string.review_discovery), order = 6) { modifier ->
                            review.artistCover(artist)?.let { RecapArt(it, modifier) }
                        }
                    }
                }
            },
        )
    }
    review.speed?.let { add(speedPage(SpokenMode.MUSIC, it, RecapCover.Album(it.fastest.id))) }
    add(
        StoryPage("moments") {
            val locale = LocalConfiguration.current.locales[0]
            StoryLabel(stringResource(R.string.review_moments))
            val next = calendarMoments(review.topMonth, review.topDay, review.topDayMs, review.longestStreak)
            val part = review.dayParts.maxBy { it.listenedMs }
            StoryRow(
                stringResource(part.part.label),
                stringResource(R.string.music_review_day_part) + " · " + formatPercent(part.listenedMs.toDouble() / review.totalMs.coerceAtLeast(1), locale),
                next,
            )
            review.firstSong?.let { song ->
                StoryRow(song.title, stringResource(R.string.music_review_first_song) + " · " + formatDayMonth(review.firstPlayedAt, locale), next + 1)
            }
        },
    )
    add(
        endPage(review.year, covers, onDetails) {
            review.topSongs.firstOrNull()?.id?.let { first ->
                Button(onClick = { onPlayTopSongs(first) }) {
                    Icon(painterResource(DesignR.drawable.ic_play), contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                    Text(stringResource(R.string.music_review_play_top_songs))
                }
            }
        },
    )
}

/** The artist's picture, or the cover of their most played album or song of the year. */
private fun MusicYearReview.artistCover(artist: MusicTopEntry): RecapCover? =
    artist.id?.let { id -> RecapCover.Artist(id, (topAlbums + topSongs).firstOrNull { it.subtitle == artist.title }?.albumId) }

private fun podcastPages(review: PodcastYearReview, onDetails: () -> Unit): List<StoryPage> = buildList {
    val covers = review.covers
    add(introPage(R.string.podcast_review_title, review.year, review.complete, covers))
    add(
        timePage(review.year, review.complete, review.totalMs, review.previousYearMs) {
            StoryText(
                listOf(
                    pluralStringResource(R.plurals.podcast_stats_finished, review.finishedEpisodes, review.finishedEpisodes),
                    pluralStringResource(R.plurals.podcast_review_podcasts, review.podcasts, review.podcasts),
                ).joinToString(" · "),
                order = 3,
            )
            SilenceSaved(review.silenceSavedMs)
        },
    )
    review.topPodcasts.firstOrNull()?.let { podcast ->
        val picture = RecapCover.Podcast(podcast.imageUrl)
        add(
            StoryPage("podcast", picture) {
                StoryLabel(stringResource(R.string.podcast_review_podcast_of_year))
                StoryPicture(picture)
                StoryHeadline(podcast.title)
                StoryText(podcastDetail(podcast, review.totalMs))
            },
        )
    }
    val others = review.topPodcasts.drop(1)
    if (others.isNotEmpty()) {
        add(
            StoryPage("podcasts") {
                StoryLabel(stringResource(R.string.recap_runners_up))
                others.forEachIndexed { index, podcast ->
                    StoryRow(podcast.title, podcastDetail(podcast, review.totalMs), index + 1, place = index + 2) {
                        RecapArt(RecapCover.Podcast(podcast.imageUrl), it)
                    }
                }
            },
        )
    }
    if (review.historyBeforeYear && review.newPodcasts > 0) {
        add(
            StoryPage("discoveries", review.discovery?.let { RecapCover.Podcast(it.imageUrl) }) {
                StoryLabel(stringResource(R.string.review_discoveries))
                StoryHeadline(pluralStringResource(R.plurals.podcast_review_new_podcasts, review.newPodcasts, review.newPodcasts), order = 1)
                review.discovery?.let { podcast ->
                    StoryRow(podcast.title, stringResource(R.string.review_discovery), order = 3) {
                        RecapArt(RecapCover.Podcast(podcast.imageUrl), it)
                    }
                }
            },
        )
    }
    review.speed?.let { add(speedPage(SpokenMode.PODCASTS, it, RecapCover.Podcast(it.fastest.imageUrl))) }
    review.queue?.let { add(queuePage(it)) }
    add(
        StoryPage("moments") {
            StoryLabel(stringResource(R.string.review_moments))
            val next = calendarMoments(review.topMonth, review.topDay, review.topDayMs, review.longestStreak)
            (review.longestFinished ?: review.firstFinished)?.let { episode ->
                val label = if (review.longestFinished != null) R.string.podcast_review_longest_finished else R.string.podcast_review_first_finished
                StoryRow(episode.title, stringResource(label) + " · " + formatListened(episode.durationMs), next) {
                    RecapArt(RecapCover.Podcast(episode.imageUrl), it)
                }
            }
        },
    )
    add(endPage(review.year, covers, onDetails))
}

private fun bookPages(review: BookYearReview, onDetails: () -> Unit): List<StoryPage> = buildList {
    val covers = review.covers
    val finished = review.finishedBooks.size
    add(introPage(R.string.book_review_title, review.year, review.complete, covers))
    if (finished > 0) {
        add(
            StoryPage("finished", covers.lastOrNull()) {
                StoryLabel(stringResource(R.string.book_review_finished_title, review.year))
                StoryHeadline(pluralStringResource(R.plurals.book_stats_finished, finished, finished))
                // The most recent ones if they don't all fit.
                review.finishedBooks.takeLast(SHELF_COLUMNS * SHELF_ROWS).chunked(SHELF_COLUMNS).forEachIndexed { index, row ->
                    Row(Modifier.fillMaxWidth().storyEnter(index + 2), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { book ->
                            RecapArt(RecapCover.Book(book.bookId), Modifier.weight(1f).semantics { contentDescription = book.title })
                        }
                        repeat(SHELF_COLUMNS - row.size) { Box(Modifier.weight(1f)) }
                    }
                }
            },
        )
    }
    if (review.totalMs > 0) {
        add(
            timePage(review.year, review.complete, review.totalMs, review.previousYearMs) {
                if (review.authors > 0) StoryText(pluralStringResource(R.plurals.book_review_authors, review.authors, review.authors), order = 3)
                SilenceSaved(review.silenceSavedMs)
            },
        )
    }
    review.topAuthors.firstOrNull()?.let { author ->
        add(
            StoryPage("author", RecapCover.Book(author.bookId)) {
                StoryLabel(stringResource(R.string.book_review_author_of_year))
                Box(Modifier.storyEnter(1)) { AuthorArt(author, PICTURE_SIZE) }
                StoryHeadline(author.name)
                StoryText(personDetail(author))
            },
        )
    }
    review.topNarrators.firstOrNull()?.let { narrator ->
        add(
            StoryPage("narrator", RecapCover.Book(narrator.bookId)) {
                StoryLabel(stringResource(R.string.book_review_narrator_of_year))
                StoryPicture(RecapCover.Book(narrator.bookId))
                StoryHeadline(narrator.name)
                StoryText(personDetail(narrator))
            },
        )
    }
    review.speed?.let { add(speedPage(SpokenMode.BOOKS, it, RecapCover.Book(it.fastest.id))) }
    val topMonth = review.topMonth
    val topDay = review.topDay
    val longest = review.longestFinished
    if ((topMonth != null && topDay != null) || longest != null) {
        add(
            StoryPage("moments") {
                StoryLabel(stringResource(R.string.review_moments))
                val next = if (topMonth != null && topDay != null) calendarMoments(topMonth, topDay, review.topDayMs, review.longestStreak) else 1
                longest?.let { book ->
                    StoryRow(book.title, stringResource(R.string.book_review_longest_finished) + " · " + formatListened(book.durationMs), next) {
                        RecapArt(RecapCover.Book(book.bookId), it)
                    }
                }
            },
        )
    }
    add(endPage(review.year, covers, onDetails))
}

// --- Pages all areas share ---

private fun introPage(title: Int, year: Int, complete: Boolean, covers: List<RecapCover>) = StoryPage("intro", covers.firstOrNull()) {
    if (covers.isNotEmpty()) RecapCollage(covers, 120.dp, Modifier.padding(bottom = 16.dp).storyEnter(0))
    Text(stringResource(title, year), style = MaterialTheme.typography.displayMedium, modifier = Modifier.storyEnter(1).semantics { heading() })
    StoryText(
        if (complete) {
            stringResource(R.string.recap_intro)
        } else {
            stringResource(R.string.review_so_far, formatDayMonth(LocalDate.now(), LocalConfiguration.current.locales[0]))
        },
    )
}

private fun timePage(year: Int, complete: Boolean, totalMs: Long, previousYearMs: Long?, facts: @Composable () -> Unit) = StoryPage("time") {
    val total = formatListened(totalMs)
    Text(
        // Whole steps of the final number: it runs up to it and TalkBack only ever reads that.
        formatListened((totalMs * rememberStoryCount()).toLong()),
        style = MaterialTheme.typography.displayLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.storyEnter(1).clearAndSetSemantics { contentDescription = total },
    )
    val days = (totalMs / DAY_MS).toInt()
    StoryText(
        if (days >= 2) pluralStringResource(R.plurals.podcast_stats_listened_days, days, days) else stringResource(R.string.podcast_stats_listened),
        order = 2,
    )
    facts()
    reviewComparison(year, complete, totalMs, previousYearMs)?.let { StoryText(it, order = 5) }
}

private fun speedPage(area: SpokenMode, speed: YearSpeed, cover: RecapCover) = StoryPage("speed", cover) {
    val locale = LocalConfiguration.current.locales[0]
    StoryLabel(stringResource(R.string.speed_title))
    StoryHeadline(stringResource(paceTitle(area, speed.pace)), order = 1)
    Text(
        formatSpan(speed.medianMs, locale),
        style = MaterialTheme.typography.displaySmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.storyEnter(2),
    )
    StoryText(stringResource(speedExplanation(area)), order = 3)
    StoryRow(speed.fastest.title, stringResource(R.string.speed_fastest) + " · " + formatSpan(speed.fastest.tookMs, locale), order = 5) {
        RecapArt(cover, it)
    }
}

private fun queuePage(queue: QueueHabit) = StoryPage("queue") {
    StoryLabel(stringResource(R.string.queue_habit_title))
    StoryHeadline(stringResource(queueTitle(queue.style)), order = 1)
    queue.order?.let { StoryText(stringResource(queueOrder(it)), order = 2) }
    QueueBar(queue, Modifier.padding(vertical = 8.dp).storyEnter(3))
    queueCounts(queue).forEachIndexed { index, count -> StoryRow(count.count.toString(), stringResource(count.label), order = 4 + index) }
}

private fun endPage(year: Int, covers: List<RecapCover>, onDetails: () -> Unit, action: @Composable () -> Unit = {}) = StoryPage("end", covers.firstOrNull()) {
    if (covers.isNotEmpty()) RecapCollage(covers, 88.dp, Modifier.padding(bottom = 16.dp).storyEnter(0))
    StoryHeadline(stringResource(R.string.recap_end, year), order = 1)
    Column(Modifier.padding(top = 8.dp).storyEnter(2), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        action()
        OutlinedButton(onClick = onDetails) { Text(stringResource(R.string.recap_details)) }
    }
}

/** Busiest month and day, longest streak (from 2 days); returns the order for what follows. */
@Composable
private fun calendarMoments(topMonth: MonthListening, topDay: Long, topDayMs: Long, longestStreak: Int): Int {
    val locale = LocalConfiguration.current.locales[0]
    StoryRow(
        Month.of(topMonth.month).getDisplayName(TextStyle.FULL_STANDALONE, locale),
        stringResource(R.string.review_top_month) + " · " + formatListened(topMonth.listenedMs),
        order = 1,
    )
    StoryRow(
        formatDayMonth(LocalDate.ofEpochDay(topDay), locale),
        stringResource(R.string.review_top_day) + " · " + formatListened(topDayMs),
        order = 2,
    )
    if (longestStreak < 2) return 3
    StoryRow(pluralStringResource(R.plurals.review_streak_days, longestStreak, longestStreak), stringResource(R.string.review_streak), order = 3)
    return 4
}

// --- Building blocks ---

@Composable
private fun SilenceSaved(savedMs: Long) {
    // Below one second it would say "0 s".
    if (savedMs >= 1_000) StoryText(stringResource(R.string.stats_silence_saved, formatListened(savedMs)), order = 4)
}

@Composable
private fun StoryLabel(text: String, order: Int = 0) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.storyEnter(order).semantics { heading() },
    )
}

@Composable
private fun StoryHeadline(text: String, order: Int = 2) {
    Text(text, style = MaterialTheme.typography.displaySmall, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.storyEnter(order))
}

@Composable
private fun StoryText(text: String, order: Int = 3) {
    Text(text.keepNumbers(), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.storyEnter(order))
}

@Composable
private fun StoryPicture(cover: RecapCover) {
    RecapArt(cover, Modifier.storyEnter(1).size(PICTURE_SIZE))
}

/** A line of a list: [title] above [detail], with its [place] and an [image] in front. */
@Composable
private fun StoryRow(title: String, detail: String, order: Int, place: Int? = null, image: (@Composable (Modifier) -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().storyEnter(order).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        place?.let {
            Text(it.toString(), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.widthIn(min = 24.dp))
        }
        image?.invoke(Modifier.size(56.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail.keepNumbers(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** No line break between a number and its unit or month ("38 min", "2. May"). */
private fun String.keepNumbers(): String = replace(NUMBER_SPACE, "$1\u00A0")

private val NUMBER_SPACE = Regex("(\\d\\.?) ")

private val PICTURE_SIZE: Dp = 220.dp
private const val LIST_ROWS = 5
private const val SHELF_COLUMNS = 4
private const val SHELF_ROWS = 3
private const val DAY_MS = 24 * 3_600_000L
