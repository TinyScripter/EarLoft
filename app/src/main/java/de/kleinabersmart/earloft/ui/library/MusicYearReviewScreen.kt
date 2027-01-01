package de.kleinabersmart.earloft.ui.library

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.DayPart
import de.kleinabersmart.earloft.core.model.MusicTopEntry
import de.kleinabersmart.earloft.core.model.MusicYearReview
import de.kleinabersmart.earloft.ui.components.AlbumArt
import de.kleinabersmart.earloft.ui.components.ArtistAvatar
import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import de.kleinabersmart.earloft.ui.components.artistLabel
import de.kleinabersmart.earloft.ui.formatPercent
import de.kleinabersmart.earloft.ui.spoken.ReviewHero
import de.kleinabersmart.earloft.ui.spoken.ReviewMoment
import de.kleinabersmart.earloft.ui.spoken.ReviewPlace
import de.kleinabersmart.earloft.ui.spoken.StatCard
import de.kleinabersmart.earloft.ui.spoken.addCalendarMoments
import de.kleinabersmart.earloft.ui.spoken.formatDayMonth
import de.kleinabersmart.earloft.ui.spoken.formatListened
import de.kleinabersmart.earloft.ui.spoken.reviewMoments
import de.kleinabersmart.earloft.ui.spoken.reviewMonths
import de.kleinabersmart.earloft.ui.spoken.reviewRanking
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.LoadFailedHint
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.components.TwoColumnMinWidth
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import androidx.compose.runtime.getValue
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.components.SectionHeader
import de.kleinabersmart.earloft.core.ui.components.groupedItemsIndexed
import de.kleinabersmart.earloft.ui.recap.reviewSpeed
import de.kleinabersmart.earloft.ui.spoken.reviewStoryButton

/**
 * The year review of the music statistics (concept 8 "Music statistics"): one year at a glance with the artist, song and album
 * of the year, genres, discoveries, a few moments and the months. Opened from the year view of the "Statistics" tab.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicYearReviewScreen(
    year: Int,
    onBack: () -> Unit,
    onOpenStory: () -> Unit,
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
                onOpenStory = onOpenStory,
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
    onOpenStory: () -> Unit,
    onAlbumClick: (Long) -> Unit,
    onArtistClick: (Long) -> Unit,
    onGenreClick: (String) -> Unit,
    onPlayTopSong: (Long) -> Unit,
    onPlaySong: (Long) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize().readableWidth(TwoColumnMinWidth)) {
        item(key = "hero") {
            ReviewHero(
                year = review.year,
                complete = review.complete,
                totalMs = review.totalMs,
                previousYearMs = review.previousYearMs,
                facts = listOf(
                    pluralStringResource(R.plurals.music_stats_plays, review.plays, review.plays),
                    pluralStringResource(R.plurals.song_count, review.songs, review.songs),
                    pluralStringResource(R.plurals.artist_count, review.artists, review.artists),
                    pluralStringResource(R.plurals.album_count, review.albums, review.albums),
                ),
            )
        }
        reviewStoryButton(onOpenStory)

        musicRanking(
            key = "artists",
            title = R.string.music_review_artist_of_year,
            entries = review.topArtists,
            headline = { artistLabel(it.title) },
            image = { entry, size -> entry.id?.let { ArtistAvatar(it, Modifier.size(size), iconSize = size / 2) } },
            onClick = { entry -> entry.id?.let(onArtistClick) },
        )
        musicRanking(
            key = "songs",
            title = R.string.music_review_song_of_year,
            entries = review.topSongs,
            image = { entry, size -> AlbumArt(entry.albumId, Modifier.size(size)) },
            onClick = { entry -> entry.id?.let(onPlayTopSong) },
            action = review.topSongs.firstOrNull()?.id?.let { first ->
                { PlayTopSongsButton(onClick = { onPlayTopSong(first) }) }
            },
        )
        musicRanking(
            key = "albums",
            title = R.string.music_review_album_of_year,
            entries = review.topAlbums,
            image = { entry, size -> AlbumArt(entry.albumId, Modifier.size(size)) },
            onClick = { entry -> entry.id?.let(onAlbumClick) },
        )
        genres(review, onGenreClick)
        discoveries(review, onArtistClick)
        reviewSpeed(SpokenMode.MUSIC, review.speed, onAlbumClick)
        moments(review, onPlaySong)
        reviewMonths(review.months)
        item(key = "end") { Box(Modifier.height(16.dp)) }
    }
}

/** A top list of the year with plays and listening time per entry. */
private fun LazyListScope.musicRanking(
    key: String,
    @StringRes title: Int,
    entries: List<MusicTopEntry>,
    image: @Composable (MusicTopEntry, androidx.compose.ui.unit.Dp) -> Unit,
    onClick: (MusicTopEntry) -> Unit,
    headline: @Composable (MusicTopEntry) -> String = { it.title },
    action: (@Composable () -> Unit)? = null,
) = reviewRanking(
    key = key,
    title = title,
    entries = entries,
    entryKey = { it.id ?: it.title },
    headline = headline,
    subtitle = { entry -> entry.subtitle?.let { artistLabel(it) } },
    detail = { playsAndTime(it) },
    image = image,
    onClick = { entry -> { onClick(entry) } },
    action = action,
)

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
            leadingContent = { ReviewPlace(index + 1) },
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
    item(key = "discoveries-header") { SectionHeader(stringResource(R.string.review_discoveries)) }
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
                    overlineContent = { Text(stringResource(R.string.review_discovery)) },
                    headlineContent = { Text(artistLabel(artist.title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
    val rows = buildList<@Composable () -> Unit> {
        review.firstSong?.let { song ->
            add {
                val locale = LocalConfiguration.current.locales[0]
                ReviewMoment(
                    icon = DesignR.drawable.ic_play,
                    label = R.string.music_review_first_song,
                    value = listOfNotNull(song.title, song.subtitle?.takeIf { it.isNotBlank() }?.let { artistLabel(it) }).joinToString(" · "),
                    detail = formatDayMonth(review.firstPlayedAt, locale),
                    onClick = song.id?.let { id -> { onPlaySong(id) } },
                )
            }
        }
        addCalendarMoments(review.topMonth, review.topDay, review.topDayMs, review.longestStreak)
        add {
            val locale = LocalConfiguration.current.locales[0]
            val top = review.dayParts.maxBy { it.listenedMs }
            ReviewMoment(
                icon = if (top.part == DayPart.NIGHT) DesignR.drawable.ic_bedtime else DesignR.drawable.ic_history,
                label = R.string.music_review_day_part,
                value = stringResource(top.part.label),
                detail = formatPercent(top.listenedMs.toDouble() / review.totalMs.coerceAtLeast(1), locale),
            )
        }
    }
    reviewMoments(rows)
}

@Composable
internal fun playsAndTime(entry: MusicTopEntry): String =
    pluralStringResource(R.plurals.music_stats_plays, entry.plays, entry.plays) + " · " + formatListened(entry.listenedMs)

internal val DayPart.label: Int
    get() = when (this) {
        DayPart.MORNING -> R.string.music_review_morning
        DayPart.AFTERNOON -> R.string.music_review_afternoon
        DayPart.EVENING -> R.string.music_review_evening
        DayPart.NIGHT -> R.string.music_review_night
    }
