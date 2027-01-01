package de.kleinabersmart.earloft.ui.spoken

import de.kleinabersmart.earloft.ui.settings.SettingsTopic
import de.kleinabersmart.earloft.ui.components.LocalOpenSetting
import de.kleinabersmart.earloft.navigation.SettingsTopicRoute
import de.kleinabersmart.earloft.core.model.SpokenMode
import androidx.compose.ui.Alignment
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.verticalScroll
import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.DayListening
import de.kleinabersmart.earloft.core.model.PodcastListening
import de.kleinabersmart.earloft.core.model.PodcastStats
import de.kleinabersmart.earloft.ui.components.keepHorizontalScroll
import de.kleinabersmart.earloft.ui.formatPercent
import android.text.format.DateFormat
import androidx.compose.runtime.remember
import java.time.LocalDate
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.LoadFailedHint
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.components.TwoColumnMinWidth
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.core.ui.valueOrNull
import androidx.compose.runtime.getValue
import de.kleinabersmart.earloft.core.ui.components.ListGroup
import de.kleinabersmart.earloft.core.ui.components.GroupMargin
import de.kleinabersmart.earloft.core.ui.components.SectionHeader
import de.kleinabersmart.earloft.core.ui.components.groupedItems

/** Summary or chart of the statistics as its own surface (like a list group). */
@Composable
internal fun StatCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    ListGroup(modifier.padding(vertical = 4.dp)) { content() }
}

/**
 * [YearChips] as a sticky header of a statistics list: the selection stays at the top while scrolling, its own background lets
 * the entries below scroll underneath instead of showing through.
 */
internal fun LazyListScope.yearChipsHeader(
    years: List<Int>,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    recentDays: List<Int> = emptyList(),
    selectedDays: Int? = null,
    onSelectDays: (Int) -> Unit = {},
) {
    if (years.isEmpty()) return
    stickyHeader(key = "years") {
        YearChips(
            years,
            selected,
            onSelect,
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background),
            recentDays,
            selectedDays,
            onSelectDays,
        )
    }
}

/**
 * Selection "Total" and individual years (all three statistics pages); with [recentDays] also "last N days" between them (podcasts),
 * [selectedDays] being the selected one.
 */
@Composable
internal fun YearChips(
    years: List<Int>,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    recentDays: List<Int> = emptyList(),
    selectedDays: Int? = null,
    onSelectDays: (Int) -> Unit = {},
) {
    if (years.isEmpty()) return
    val chipScroll = rememberScrollState()
    Row(
        modifier.keepHorizontalScroll(chipScroll).horizontalScroll(chipScroll).padding(horizontal = GroupMargin + 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = selected == null && selectedDays == null,
            onClick = { onSelect(null) },
            label = { Text(stringResource(R.string.stats_year_all)) },
        )
        recentDays.forEach { days ->
            FilterChip(
                selected = days == selectedDays,
                onClick = { onSelectDays(days) },
                label = { Text(pluralStringResource(R.plurals.stats_recent_days, days, days)) },
            )
        }
        years.forEach { year ->
            FilterChip(selected = year == selected, onClick = { onSelect(year) }, label = { Text(year.toString()) })
        }
    }
}

/**
 * "Statistics" tab of the podcast library: listening time in total, per podcast and over the last months; under
 * "Total" below that the recently played episodes with the way to the full history ([onOpenHistory]). A year leads to its
 * review ([onYearReviewClick]).
 */
@Composable
fun PodcastStatsScreen(
    onFeedClick: (String) -> Unit,
    onEpisodeClick: (Long) -> Unit,
    onOpenHistory: () -> Unit,
    onYearReviewClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PodcastStatsViewModel = hiltViewModel(),
    historyViewModel: PodcastStarredHistoryViewModel = hiltViewModel(),
) {
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val history by historyViewModel.history.collectAsStateWithLifecycle()
    val mostPlayed by historyViewModel.mostPlayed.collectAsStateWithLifecycle()
    val current = stats.valueOrNull ?: run {
        if (stats == LoadState.Loading) LoadingIndicator(modifier) else LoadFailedHint(modifier)
        return
    }
    if (!current.isPeriod && current.totalMs == 0L && current.finishedEpisodes == 0) {
        val openSetting = LocalOpenSetting.current
        Column(modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            EmptyHint(stringResource(R.string.podcast_stats_empty))
            if (openSetting != null) {
                FilledTonalButton(onClick = { openSetting(SettingsTopicRoute(SpokenMode.PODCASTS, SettingsTopic.DATA), "db-import") }) {
                    Text(stringResource(R.string.settings_db_import))
                }
            }
        }
        return
    }
    LazyColumn(modifier.fillMaxSize().readableWidth(TwoColumnMinWidth)) {
        yearChipsHeader(
            current.years,
            current.year,
            viewModel::selectYear,
            PodcastStatsViewModel.RECENT_DAYS,
            current.recentDays,
            viewModel::selectRecentDays,
        )
        if (current.isPeriod && current.totalMs == 0L && current.finishedEpisodes == 0) {
            item(key = "period-empty") {
                val text = current.year?.let { stringResource(R.string.stats_year_empty, it) }
                    ?: current.recentDays?.let { pluralStringResource(R.plurals.stats_recent_empty, it, it) }.orEmpty()
                EmptyHint(text, Modifier.padding(16.dp))
            }
            return@LazyColumn
        }
        current.year?.takeIf { current.totalMs > 0 }?.let { year ->
            item(key = "review") {
                YearReviewLink(year, stringResource(R.string.podcast_review_open_summary), onClick = { onYearReviewClick(year) })
            }
        }
        item(key = "summary") { StatCard { Summary(current) } }
        if (current.isPeriod) {
            item(key = "year-note") {
                Text(
                    stringResource(R.string.stats_year_note),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = GroupMargin + 16.dp, vertical = 4.dp),
                )
            }
        }
        if (current.podcasts.isNotEmpty()) {
            item(key = "by-podcast") { SectionHeader(stringResource(R.string.podcast_stats_by_podcast)) }
            groupedItems(current.podcasts, key = { it.key }) { podcast ->
                PodcastRow(podcast, share = podcast.listenedMs.toFloat() / current.totalMs.coerceAtLeast(1), current.totalMs, onFeedClick)
            }
        }
        item(key = "history") { SectionHeader(stringResource(R.string.podcast_stats_history)) }
        item(key = "chart") {
            if (current.hasHistory) {
                val locale = LocalConfiguration.current.locales[0]
                StatCard {
                    if (current.recentDays != null) {
                        DayChart(current.days, locale)
                    } else {
                        BarChart(
                            current.months.map { StatBar(Month.of(it.month).getDisplayName(TextStyle.SHORT, locale), it.listenedMs) },
                            stringResource(R.string.podcast_stats_hours_per_month),
                            Modifier.padding(16.dp),
                        )
                    }
                }
            } else {
                EmptyHint(stringResource(R.string.podcast_stats_history_empty), Modifier.padding(horizontal = 16.dp))
            }
        }
        if (!current.isPeriod) {
            recentHistory(history.valueOrNull.orEmpty(), onEpisodeClick, onFeedClick, onOpenHistory)
            mostPlayedEpisodes(mostPlayed.valueOrNull.orEmpty(), onEpisodeClick, onFeedClick)
        }
        item(key = "end") { Box(Modifier.height(16.dp)) }
    }
}

/** Up to this many days, every bar gets its weekday and its minutes; beyond that only every [DAY_LABEL_STEP]th bar a date. */
private const val LABEL_EVERY_DAY = 7
private const val DAY_LABEL_STEP = 7

/**
 * The days of "last N days", today on the right: for a week minutes per day with the weekday below, for longer periods without
 * numbers above the bars (too narrow) and a date below every [DAY_LABEL_STEP]th bar counted back from today; the caption names the
 * highest day instead.
 */
@Composable
private fun DayChart(days: List<DayListening>, locale: Locale) {
    val everyDay = days.size <= LABEL_EVERY_DAY
    val shortDate = remember(locale) { DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "dM"), locale) }
    val spokenDate = remember(locale) { DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale) }
    val bars = days.mapIndexed { index, day ->
        val date = LocalDate.ofEpochDay(day.epochDay)
        val label = when {
            everyDay -> date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
            (days.size - 1 - index) % DAY_LABEL_STEP == 0 -> date.format(shortDate)
            else -> ""
        }
        StatBar(label, day.listenedMs, spokenLabel = date.format(spokenDate))
    }
    val caption = if (everyDay) {
        stringResource(R.string.podcast_stats_minutes_per_day)
    } else {
        stringResource(R.string.podcast_stats_per_day_max, formatListened(days.maxOf { it.listenedMs }))
    }
    BarChart(bars, caption, Modifier.padding(16.dp), minutes = true, values = everyDay, wideLabels = !everyDay)
}

@Composable
private fun Summary(stats: PodcastStats) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(formatListened(stats.totalMs), style = MaterialTheme.typography.displaySmall)
        val days = (stats.totalMs / (24 * HOUR_MS)).toInt()
        Text(
            if (days >= 2) pluralStringResource(R.plurals.podcast_stats_listened_days, days, days) else stringResource(R.string.podcast_stats_listened),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            pluralStringResource(R.plurals.podcast_stats_finished, stats.finishedEpisodes, stats.finishedEpisodes) + " · " +
                pluralStringResource(R.plurals.podcast_stats_subscriptions, stats.subscriptions, stats.subscriptions),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp),
        )
        SilenceSavedLine(stats.silenceSavedMs)
    }
}

/** "Saved by trimming silence: …" (podcasts and books); nothing without saved time. */
@Composable
internal fun SilenceSavedLine(savedMs: Long) {
    // Below one second it would say "0 s".
    if (savedMs < 1_000) return
    Text(
        stringResource(R.string.stats_silence_saved, formatListened(savedMs)),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PodcastRow(podcast: PodcastListening, share: Float, totalMs: Long, onFeedClick: (String) -> Unit) {
    val percent = formatPercent(podcast.listenedMs.toDouble() / totalMs.coerceAtLeast(1), LocalConfiguration.current.locales[0])
    val feedId = podcast.feedId
    ListItem(
        headlineContent = { Text(podcast.title) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val episodes = if (podcast.episodes > 0) pluralStringResource(R.plurals.podcast_stats_episodes, podcast.episodes, podcast.episodes) + " · " else ""
                val note = when {
                    podcast.archived -> " · " + stringResource(R.string.podcast_stats_archived)
                    feedId == null -> " · " + stringResource(R.string.podcast_stats_unsubscribed)
                    else -> ""
                }
                Text("$episodes$percent$note")
                LinearProgressIndicator(progress = { share.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().clearAndSetSemantics {})
            }
        },
        trailingContent = { Text(formatListened(podcast.listenedMs), style = MaterialTheme.typography.titleSmall) },
        modifier = if (feedId != null) Modifier.clickable { onFeedClick(feedId) } else Modifier,
    )
}
