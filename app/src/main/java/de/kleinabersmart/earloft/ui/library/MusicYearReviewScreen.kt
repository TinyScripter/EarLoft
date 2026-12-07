package de.kleinabersmart.earloft.ui.library

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import de.kleinabersmart.earloft.ui.components.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.DayPart
import de.kleinabersmart.earloft.core.model.MusicTopEntry
import de.kleinabersmart.earloft.core.model.MusicYearReview
import de.kleinabersmart.earloft.ui.LoadState
import de.kleinabersmart.earloft.ui.components.AlbumArt
import de.kleinabersmart.earloft.ui.components.ArtistAvatar
import de.kleinabersmart.earloft.ui.components.EmptyHint
import de.kleinabersmart.earloft.ui.components.GroupMargin
import de.kleinabersmart.earloft.ui.components.LoadFailedHint
import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import de.kleinabersmart.earloft.ui.components.SectionHeader
import de.kleinabersmart.earloft.ui.components.TwoColumnMinWidth
import de.kleinabersmart.earloft.ui.components.groupedItemsIndexed
import de.kleinabersmart.earloft.ui.components.readableWidth
import de.kleinabersmart.earloft.ui.formatPercent
import de.kleinabersmart.earloft.ui.spoken.BarChart
import de.kleinabersmart.earloft.ui.spoken.HOUR_MS
import de.kleinabersmart.earloft.ui.spoken.StatBar
import de.kleinabersmart.earloft.ui.spoken.StatCard
import de.kleinabersmart.earloft.ui.spoken.formatListened
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * The year review of the music statistics (concept 8 "Music statistics"): one year at a glance with the artist, song and album
 * of the year, genres, discoveries, a few moments and the months. Opened from the year view of the "Statistics" tab.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicYearReviewScreen(
    year: Int,
    onBack: () -> Unit,
    onAlbumClick: (Long) -> Unit,
    onArtistClick: (Long) -> Unit,
    onGenreClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MusicYearReviewViewModel = hiltViewModel<MusicYearReviewViewModel, MusicYearReviewViewModel.Factory>(key = "review-$year") {
        it.create(year)
    },
) {
    val state by viewModel.review.collectAsStateWithLifecycle()
    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.music_review_title, year), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { BackButton(onBack) },
        )
        when (val current = state) {
            LoadState.Loading -> LoadingIndicator()
            LoadState.Failed -> LoadFailedHint()
            LoadState.Missing -> EmptyHint(stringResource(R.string.stats_year_empty, year), Modifier.padding(16.dp))
            is LoadState.Ready -> ReviewList(
                review = current.value,
                onAlbumClick = onAlbumClick,
                onArtistClick = onArtistClick,
                onGenreClick = onGenreClick,
                onPlayTopSong = viewModel::playTopSongs,
                onPlaySong = viewModel::playSong,
            )
        }
    }
}

@Composable
private fun ReviewList(
    review: MusicYearReview,
    onAlbumClick: (Long) -> Unit,
    onArtistClick: (Long) -> Unit,
    onGenreClick: (String) -> Unit,
    onPlayTopSong: (Long) -> Unit,
    onPlaySong: (Long) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize().readableWidth(TwoColumnMinWidth)) {
        item(key = "hero") { Hero(review) }

        ranking(
            key = "artists",
            title = R.string.music_review_artist_of_year,
            entries = review.topArtists,
            image = { entry, size -> entry.id?.let { ArtistAvatar(it, Modifier.size(size), iconSize = size / 2) } },
            onClick = { entry -> entry.id?.let(onArtistClick) },
        )
        ranking(
            key = "songs",
            title = R.string.music_review_song_of_year,
            entries = review.topSongs,
            image = { entry, size -> AlbumArt(entry.albumId, Modifier.size(size)) },
            onClick = { entry -> entry.id?.let(onPlayTopSong) },
            action = review.topSongs.firstOrNull()?.id?.let { first ->
                { PlayTopSongsButton(onClick = { onPlayTopSong(first) }) }
            },
        )
        ranking(
            key = "albums",
            title = R.string.music_review_album_of_year,
            entries = review.topAlbums,
            image = { entry, size -> AlbumArt(entry.albumId, Modifier.size(size)) },
            onClick = { entry -> entry.id?.let(onAlbumClick) },
        )
        genres(review, onGenreClick)
        discoveries(review, onArtistClick)
        moments(review, onPlaySong)

        if (review.months.any { it.listenedMs > 0 }) {
            item(key = "months-header") { SectionHeader(stringResource(R.string.podcast_stats_history)) }
            item(key = "months") {
                val locale = LocalConfiguration.current.locales[0]
                StatCard {
                    BarChart(
                        review.months.map { StatBar(Month.of(it.month).getDisplayName(TextStyle.SHORT, locale), it.listenedMs) },
                        stringResource(R.string.podcast_stats_hours_per_month),
                        Modifier.padding(16.dp),
                    )
                }
            }
        }
        item(key = "end") { Box(Modifier.height(16.dp)) }
    }
}

/** The year in big numbers; while it is still running with the date of the numbers, otherwise compared with the year before. */
@Composable
private fun Hero(review: MusicYearReview) {
    val locale = LocalConfiguration.current.locales[0]
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = GroupMargin, vertical = 8.dp)
            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(24.dp))
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val onHero = MaterialTheme.colorScheme.onPrimaryContainer
        Text(
            review.year.toString(),
            style = MaterialTheme.typography.displayMedium,
            color = onHero,
            modifier = Modifier.semantics { heading() },
        )
        if (!review.complete) {
            Text(
                stringResource(R.string.music_review_so_far, formatDayMonth(LocalDate.now(), locale)),
                style = MaterialTheme.typography.labelLarge,
                color = onHero,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(formatListened(review.totalMs), style = MaterialTheme.typography.displaySmall, color = onHero)
        val days = (review.totalMs / (24 * HOUR_MS)).toInt()
        Text(
            if (days >= 2) pluralStringResource(R.plurals.podcast_stats_listened_days, days, days) else stringResource(R.string.podcast_stats_listened),
            style = MaterialTheme.typography.bodyMedium,
            color = onHero,
        )
        Text(
            listOf(
                pluralStringResource(R.plurals.music_stats_plays, review.plays, review.plays),
                pluralStringResource(R.plurals.song_count, review.songs, review.songs),
                pluralStringResource(R.plurals.artist_count, review.artists, review.artists),
                pluralStringResource(R.plurals.album_count, review.albums, review.albums),
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = onHero,
            modifier = Modifier.padding(top = 8.dp),
        )
        review.previousYearMs?.let { previous ->
            val previousYear = review.year - 1
            val text = when {
                // A running year against a whole one says little in percent: the previous year's total instead.
                !review.complete -> stringResource(R.string.music_review_previous_total, previousYear, formatListened(previous))
                review.totalMs >= previous -> stringResource(
                    R.string.music_review_more_than,
                    formatPercent((review.totalMs - previous).toDouble() / previous, locale, max = Double.MAX_VALUE),
                    previousYear,
                )
                else -> stringResource(R.string.music_review_less_than, formatPercent((previous - review.totalMs).toDouble() / previous, locale), previousYear)
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, color = onHero)
        }
    }
}

/**
 * A top list of the year: the first place big with [title] ("Artist of the year"), the others below it as rows; [action] under
 * the first place.
 */
private fun LazyListScope.ranking(
    key: String,
    @StringRes title: Int,
    entries: List<MusicTopEntry>,
    image: @Composable (MusicTopEntry, androidx.compose.ui.unit.Dp) -> Unit,
    onClick: (MusicTopEntry) -> Unit,
    action: (@Composable () -> Unit)? = null,
) {
    val winner = entries.firstOrNull() ?: return
    item(key = "$key-header") { SectionHeader(stringResource(title)) }
    item(key = "$key-winner") {
        StatCard {
            Row(
                Modifier.fillMaxWidth().clickable { onClick(winner) }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                image(winner, 96.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(winner.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    winner.subtitle?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(
                        playsAndTime(winner),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            action?.let { Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) { it() } }
        }
    }
    val rest = entries.drop(1)
    if (rest.isEmpty()) return
    item(key = "$key-gap") { Spacer(Modifier.height(8.dp)) }
    groupedItemsIndexed(rest, key = { _, entry -> "$key-${entry.id ?: entry.title}" }) { index, entry ->
        ListItem(
            headlineContent = { Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Text(
                    listOfNotNull(entry.subtitle?.takeIf { it.isNotBlank() }, playsAndTime(entry)).joinToString(" · "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        (index + 2).toString(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 24.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    image(entry, 40.dp)
                }
            },
            modifier = Modifier.clickable { onClick(entry) },
        )
    }
}

@Composable
private fun PlayTopSongsButton(onClick: () -> Unit) {
    Button(onClick = onClick) {
        Icon(painterResource(DesignR.drawable.ic_play), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.music_review_play_top_songs))
    }
}

/** The year's genres with their share of the plays (a song with two genres counts for both). */
private fun LazyListScope.genres(review: MusicYearReview, onGenreClick: (String) -> Unit) {
    if (review.topGenres.isEmpty()) return
    item(key = "genres-header") { SectionHeader(stringResource(R.string.music_stats_top_genres)) }
    groupedItemsIndexed(review.topGenres, key = { _, entry -> "genre-${entry.title}" }) { index, entry ->
        val locale = LocalConfiguration.current.locales[0]
        ListItem(
            headlineContent = { Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(playsAndTime(entry), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = {
                Text(
                    (index + 1).toString(),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(min = 24.dp),
                )
            },
            trailingContent = {
                Text(
                    formatPercent(entry.plays.toDouble() / review.plays.coerceAtLeast(1), locale),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            modifier = Modifier.clickable { onGenreClick(entry.title) },
        )
    }
}

/** Artists and albums heard for the first time; left out in the history's first year, where everything is new. */
private fun LazyListScope.discoveries(review: MusicYearReview, onArtistClick: (Long) -> Unit) {
    if (!review.historyBeforeYear || (review.newArtists == 0 && review.newAlbums == 0)) return
    item(key = "discoveries-header") { SectionHeader(stringResource(R.string.music_review_discoveries)) }
    item(key = "discoveries") {
        StatCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (review.newArtists > 0) {
                    Text(
                        pluralStringResource(R.plurals.music_review_new_artists, review.newArtists, review.newArtists),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                if (review.newAlbums > 0) {
                    Text(
                        pluralStringResource(R.plurals.music_stats_new_albums, review.newAlbums, review.newAlbums),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            review.discovery?.let { artist ->
                ListItem(
                    overlineContent = { Text(stringResource(R.string.music_review_discovery)) },
                    headlineContent = { Text(artist.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(playsAndTime(artist), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { artist.id?.let { ArtistAvatar(it, Modifier.size(56.dp), iconSize = 28.dp) } },
                    modifier = Modifier.clickable { artist.id?.let(onArtistClick) },
                )
            }
        }
    }
}

/** First song, busiest month and day, longest streak and the usual time of day. */
private fun LazyListScope.moments(review: MusicYearReview, onPlaySong: (Long) -> Unit) {
    item(key = "moments-header") { SectionHeader(stringResource(R.string.music_review_moments)) }
    val zone = ZoneId.systemDefault()
    val rows = buildList<@Composable () -> Unit> {
        review.firstSong?.let { song ->
            add {
                val locale = LocalConfiguration.current.locales[0]
                val date = formatDayMonth(java.time.Instant.ofEpochMilli(review.firstPlayedAt).atZone(zone).toLocalDate(), locale)
                Moment(
                    icon = DesignR.drawable.ic_play,
                    label = R.string.music_review_first_song,
                    value = listOfNotNull(song.title, song.subtitle?.takeIf { it.isNotBlank() }).joinToString(" · "),
                    detail = date,
                    onClick = song.id?.let { id -> { onPlaySong(id) } },
                )
            }
        }
        add {
            val locale = LocalConfiguration.current.locales[0]
            Moment(
                icon = DesignR.drawable.ic_equalizer,
                label = R.string.music_review_top_month,
                value = Month.of(review.topMonth.month).getDisplayName(TextStyle.FULL_STANDALONE, locale),
                detail = formatListened(review.topMonth.listenedMs),
            )
        }
        add {
            val locale = LocalConfiguration.current.locales[0]
            Moment(
                icon = DesignR.drawable.ic_star,
                label = R.string.music_review_top_day,
                value = formatDayMonth(LocalDate.ofEpochDay(review.topDay), locale),
                detail = formatListened(review.topDayMs),
            )
        }
        if (review.longestStreak >= 2) {
            add {
                Moment(
                    icon = DesignR.drawable.ic_repeat,
                    label = R.string.music_review_streak,
                    value = pluralStringResource(R.plurals.music_review_streak_days, review.longestStreak, review.longestStreak),
                )
            }
        }
        add {
            val locale = LocalConfiguration.current.locales[0]
            val top = review.dayParts.maxBy { it.listenedMs }
            Moment(
                icon = if (top.part == DayPart.NIGHT) DesignR.drawable.ic_bedtime else DesignR.drawable.ic_history,
                label = R.string.music_review_day_part,
                value = stringResource(top.part.label),
                detail = formatPercent(top.listenedMs.toDouble() / review.totalMs.coerceAtLeast(1), locale),
            )
        }
    }
    groupedItemsIndexed(rows, key = { index, _ -> "moment-$index" }) { _, row -> row() }
}

@Composable
private fun Moment(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    value: String,
    detail: String? = null,
    onClick: (() -> Unit)? = null,
) {
    ListItem(
        overlineContent = { Text(stringResource(label)) },
        headlineContent = { Text(value, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        leadingContent = { Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = detail?.let { { Text(it, style = MaterialTheme.typography.titleSmall) } },
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    )
}

@Composable
private fun playsAndTime(entry: MusicTopEntry): String =
    pluralStringResource(R.plurals.music_stats_plays, entry.plays, entry.plays) + " · " + formatListened(entry.listenedMs)

private val DayPart.label: Int
    get() = when (this) {
        DayPart.MORNING -> R.string.music_review_morning
        DayPart.AFTERNOON -> R.string.music_review_afternoon
        DayPart.EVENING -> R.string.music_review_evening
        DayPart.NIGHT -> R.string.music_review_night
    }

/** Day and month in the order and spelling of [locale] ("March 11", "11. März"). */
private fun formatDayMonth(date: LocalDate, locale: Locale): String {
    val ms = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    return android.icu.text.DateFormat.getInstanceForSkeleton("MMMMd", locale).format(Date(ms))
}
