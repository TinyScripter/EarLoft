package de.kleinabersmart.earloft.ui.spoken

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.FinishedEpisode
import de.kleinabersmart.earloft.core.model.PodcastYearEntry
import de.kleinabersmart.earloft.core.model.PodcastYearReview
import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import de.kleinabersmart.earloft.ui.formatPercent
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
import de.kleinabersmart.earloft.core.ui.components.GroupMargin
import de.kleinabersmart.earloft.core.ui.components.SectionHeader
import de.kleinabersmart.earloft.ui.recap.reviewQueue
import de.kleinabersmart.earloft.ui.recap.reviewSpeed

/**
 * The year review of the podcast statistics (concept 12.2 "Statistics"): one year at a glance with the podcast of the year,
 * discoveries, finished episodes, a few moments and the months. Opened from a year in the "Statistics" tab. Counts what the daily
 * values know (this app and the other devices of the device sync), like a year on the statistics page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastYearReviewScreen(
    year: Int,
    onBack: () -> Unit,
    onOpenStory: () -> Unit,
    onFeedClick: (String) -> Unit,
    onEpisodeClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PodcastYearReviewViewModel = hiltViewModel<PodcastYearReviewViewModel, PodcastYearReviewViewModel.Factory>(
        key = "podcast-review-$year",
    ) { it.create(year) },
) {
    val state by viewModel.review.collectAsStateWithLifecycle()
    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.podcast_review_title, year), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { BackButton(onBack) },
        )
        when (val current = state) {
            LoadState.Loading -> LoadingIndicator()
            LoadState.Failed -> LoadFailedHint()
            LoadState.Missing -> EmptyHint(stringResource(R.string.stats_year_empty, year), Modifier.padding(16.dp))
            is LoadState.Ready -> ReviewList(current.value, onOpenStory, onFeedClick, onEpisodeClick)
        }
    }
}

@Composable
private fun ReviewList(
    review: PodcastYearReview,
    onOpenStory: () -> Unit,
    onFeedClick: (String) -> Unit,
    onEpisodeClick: (Long) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize().readableWidth(TwoColumnMinWidth)) {
        item(key = "hero") {
            ReviewHero(
                year = review.year,
                complete = review.complete,
                totalMs = review.totalMs,
                previousYearMs = review.previousYearMs,
                facts = listOf(
                    pluralStringResource(R.plurals.podcast_stats_finished, review.finishedEpisodes, review.finishedEpisodes),
                    pluralStringResource(R.plurals.podcast_review_podcasts, review.podcasts, review.podcasts),
                ),
            ) {
                // Below one second it would say "0 s".
                if (review.silenceSavedMs >= 1_000) {
                    Text(
                        stringResource(R.string.stats_silence_saved, formatListened(review.silenceSavedMs)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
        reviewStoryButton(onOpenStory)
        reviewRanking(
            key = "podcasts",
            title = R.string.podcast_review_podcast_of_year,
            entries = review.topPodcasts,
            entryKey = { it.key },
            headline = { it.title },
            subtitle = { null },
            detail = { podcastDetail(it, review.totalMs) },
            image = { entry, size -> PodcastArt(entry.imageUrl, Modifier.size(size)) },
            onClick = { entry -> entry.feedId?.let { feedId -> { onFeedClick(feedId) } } },
        )
        discoveries(review, onFeedClick)
        reviewSpeed(SpokenMode.PODCASTS, review.speed, onEpisodeClick)
        reviewQueue(review.queue)
        moments(review, onEpisodeClick)
        reviewMonths(review.months)
        item(key = "note") {
            Text(
                stringResource(R.string.stats_year_note),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = GroupMargin + 16.dp, vertical = 8.dp),
            )
        }
        item(key = "end") { Box(Modifier.height(16.dp)) }
    }
}

/** Listening time, number of days and share of the year's listening time of a podcast. */
@Composable
internal fun podcastDetail(entry: PodcastYearEntry, totalMs: Long): String = listOf(
    formatListened(entry.listenedMs),
    pluralStringResource(R.plurals.podcast_review_days, entry.days, entry.days),
    formatPercent(entry.listenedMs.toDouble() / totalMs.coerceAtLeast(1), LocalConfiguration.current.locales[0]),
).joinToString(" · ")

/** Podcasts heard for the first time; left out in the history's first year, where everything is new. */
private fun LazyListScope.discoveries(review: PodcastYearReview, onFeedClick: (String) -> Unit) {
    if (!review.historyBeforeYear || review.newPodcasts == 0) return
    item(key = "discoveries-header") { SectionHeader(stringResource(R.string.review_discoveries)) }
    item(key = "discoveries") {
        StatCard {
            Text(
                pluralStringResource(R.plurals.podcast_review_new_podcasts, review.newPodcasts, review.newPodcasts),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
            review.discovery?.let { podcast ->
                val feedId = podcast.feedId
                ListItem(
                    overlineContent = { Text(stringResource(R.string.review_discovery)) },
                    headlineContent = { Text(podcast.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(podcastDetail(podcast, review.totalMs), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { PodcastArt(podcast.imageUrl, Modifier.size(56.dp)) },
                    modifier = if (feedId != null) Modifier.clickable { onFeedClick(feedId) } else Modifier,
                )
            }
        }
    }
}

/** First and longest finished episode, busiest month and day, longest streak. */
private fun LazyListScope.moments(review: PodcastYearReview, onEpisodeClick: (Long) -> Unit) {
    val rows = buildList<@Composable () -> Unit> {
        review.firstFinished?.let { episode ->
            add {
                EpisodeMoment(
                    icon = DesignR.drawable.ic_check,
                    label = R.string.podcast_review_first_finished,
                    episode = episode,
                    detail = formatDayMonth(episode.finishedAt, LocalConfiguration.current.locales[0]),
                    onEpisodeClick = onEpisodeClick,
                )
            }
        }
        review.longestFinished?.let { episode ->
            add {
                EpisodeMoment(
                    icon = DesignR.drawable.ic_history,
                    label = R.string.podcast_review_longest_finished,
                    episode = episode,
                    detail = formatListened(episode.durationMs),
                    onEpisodeClick = onEpisodeClick,
                )
            }
        }
        addCalendarMoments(review.topMonth, review.topDay, review.topDayMs, review.longestStreak)
    }
    reviewMoments(rows)
}

/** A finished episode as a moment: title and podcast, a tap opens the episode. */
@Composable
private fun EpisodeMoment(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    episode: FinishedEpisode,
    detail: String,
    onEpisodeClick: (Long) -> Unit,
) {
    ReviewMoment(
        icon = icon,
        label = label,
        value = listOf(episode.title, episode.podcast).filter { it.isNotBlank() }.joinToString(" · "),
        detail = detail,
        onClick = { onEpisodeClick(episode.bookId) },
    )
}
