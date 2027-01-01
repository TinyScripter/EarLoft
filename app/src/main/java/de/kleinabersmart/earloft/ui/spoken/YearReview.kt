package de.kleinabersmart.earloft.ui.spoken

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.MonthListening
import de.kleinabersmart.earloft.ui.formatPercent
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.GroupMargin
import de.kleinabersmart.earloft.core.ui.components.SectionHeader
import de.kleinabersmart.earloft.core.ui.components.groupedItemsIndexed

// Building blocks of the year reviews of music and podcasts (concept 8 "Music statistics", 12.2 "Statistics").

/** The way from a year's numbers on a statistics page to its review: "2026 in review" with a short [summary]. */
@Composable
internal fun YearReviewLink(year: Int, summary: String, onClick: () -> Unit) {
    StatCard {
        ListItem(
            headlineContent = { Text(stringResource(R.string.review_open, year)) },
            supportingContent = { Text(summary) },
            leadingContent = {
                Icon(painterResource(DesignR.drawable.ic_auto_awesome), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            },
            trailingContent = { Icon(painterResource(DesignR.drawable.ic_chevron_right), contentDescription = null) },
            modifier = Modifier.clickable(onClick = onClick),
        )
    }
}

/**
 * The year in big numbers: [year], the listening time [totalMs], [facts] in one line and [extra] below. While the year is still
 * running ([complete] `false`) with the date of the numbers and the previous year's total, otherwise compared with
 * [previousYearMs] in percent.
 */
@Composable
internal fun ReviewHero(
    year: Int,
    complete: Boolean,
    totalMs: Long,
    previousYearMs: Long?,
    facts: List<String>,
    extra: @Composable ColumnScope.() -> Unit = {},
) {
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
            year.toString(),
            style = MaterialTheme.typography.displayMedium,
            color = onHero,
            modifier = Modifier.semantics { heading() },
        )
        if (!complete) {
            Text(
                stringResource(R.string.review_so_far, formatDayMonth(LocalDate.now(), locale)),
                style = MaterialTheme.typography.labelLarge,
                color = onHero,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(formatListened(totalMs), style = MaterialTheme.typography.displaySmall, color = onHero)
        val days = (totalMs / (24 * HOUR_MS)).toInt()
        Text(
            if (days >= 2) pluralStringResource(R.plurals.podcast_stats_listened_days, days, days) else stringResource(R.string.podcast_stats_listened),
            style = MaterialTheme.typography.bodyMedium,
            color = onHero,
        )
        Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = onHero, modifier = Modifier.padding(top = 8.dp))
        reviewComparison(year, complete, totalMs, previousYearMs)?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = onHero)
        }
        extra()
    }
}

/** The listening time compared with the previous year's in percent; while the year is running, the previous year's total. */
@Composable
internal fun reviewComparison(year: Int, complete: Boolean, totalMs: Long, previousYearMs: Long?): String? {
    val previous = previousYearMs ?: return null
    val previousYear = year - 1
    val locale = LocalConfiguration.current.locales[0]
    return when {
        // A running year against a whole one says little in percent.
        !complete -> stringResource(R.string.review_previous_total, previousYear, formatListened(previous))
        totalMs >= previous -> stringResource(
            R.string.review_more_than,
            formatPercent((totalMs - previous).toDouble() / previous, locale, max = Double.MAX_VALUE),
            previousYear,
        )
        else -> stringResource(R.string.review_less_than, formatPercent((previous - totalMs).toDouble() / previous, locale), previousYear)
    }
}

/** The button that shows the review as a story, all year round. */
internal fun LazyListScope.reviewStoryButton(onClick: () -> Unit) {
    item(key = "story") {
        FilledTonalButton(onClick = onClick, modifier = Modifier.padding(horizontal = GroupMargin, vertical = 4.dp)) {
            Icon(painterResource(DesignR.drawable.ic_view_carousel), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.recap_story_open))
        }
    }
}

/**
 * A top list of the year: the first place big with [title] ("Artist of the year") and its [subtitle] and [detail], the others
 * below it as numbered rows; [action] under the first place. [onClick] gives what a tap on an entry does, `null` for nothing.
 */
internal fun <T> LazyListScope.reviewRanking(
    key: String,
    @StringRes title: Int,
    entries: List<T>,
    entryKey: (T) -> Any,
    headline: @Composable (T) -> String,
    subtitle: @Composable (T) -> String?,
    detail: @Composable (T) -> String,
    image: @Composable (T, Dp) -> Unit,
    onClick: (T) -> (() -> Unit)?,
    action: (@Composable () -> Unit)? = null,
) {
    val winner = entries.firstOrNull() ?: return
    item(key = "$key-header") { SectionHeader(stringResource(title)) }
    item(key = "$key-winner") {
        StatCard {
            val click = onClick(winner)
            Row(
                Modifier.fillMaxWidth().then(if (click != null) Modifier.clickable(onClick = click) else Modifier).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                image(winner, 96.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(headline(winner), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    subtitle(winner)?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(detail(winner), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            action?.let { Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) { it() } }
        }
    }
    val rest = entries.drop(1)
    if (rest.isEmpty()) return
    item(key = "$key-gap") { Spacer(Modifier.height(8.dp)) }
    groupedItemsIndexed(rest, key = { _, entry -> "$key-${entryKey(entry)}" }) { index, entry ->
        val click = onClick(entry)
        ListItem(
            headlineContent = { Text(headline(entry), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Text(
                    listOfNotNull(subtitle(entry)?.takeIf { it.isNotBlank() }, detail(entry)).joinToString(" · "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ReviewPlace(index + 2)
                    Spacer(Modifier.width(8.dp))
                    image(entry, 40.dp)
                }
            },
            modifier = if (click != null) Modifier.clickable(onClick = click) else Modifier,
        )
    }
}

/** The place of an entry in a top list. */
@Composable
internal fun ReviewPlace(place: Int) {
    Text(
        place.toString(),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.widthIn(min = 24.dp),
    )
}

/** A moment of the year: [label] above its [value], [detail] at the end. */
@Composable
internal fun ReviewMoment(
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

/** The moments busiest month, busiest day and longest streak (from 2 days), in this order. */
internal fun MutableList<@Composable () -> Unit>.addCalendarMoments(topMonth: MonthListening, topDay: Long, topDayMs: Long, longestStreak: Int) {
    add {
        val locale = LocalConfiguration.current.locales[0]
        ReviewMoment(
            icon = DesignR.drawable.ic_equalizer,
            label = R.string.review_top_month,
            value = Month.of(topMonth.month).getDisplayName(TextStyle.FULL_STANDALONE, locale),
            detail = formatListened(topMonth.listenedMs),
        )
    }
    add {
        val locale = LocalConfiguration.current.locales[0]
        ReviewMoment(
            icon = DesignR.drawable.ic_star,
            label = R.string.review_top_day,
            value = formatDayMonth(LocalDate.ofEpochDay(topDay), locale),
            detail = formatListened(topDayMs),
        )
    }
    if (longestStreak >= 2) {
        add {
            ReviewMoment(
                icon = DesignR.drawable.ic_repeat,
                label = R.string.review_streak,
                value = pluralStringResource(R.plurals.review_streak_days, longestStreak, longestStreak),
            )
        }
    }
}

/** "Moments" with its [rows] as one group. */
internal fun LazyListScope.reviewMoments(rows: List<@Composable () -> Unit>) {
    if (rows.isEmpty()) return
    item(key = "moments-header") { SectionHeader(stringResource(R.string.review_moments)) }
    groupedItemsIndexed(rows, key = { index, _ -> "moment-$index" }) { _, row -> row() }
}

/** The months of the year as bars; nothing without listening. */
internal fun LazyListScope.reviewMonths(months: List<MonthListening>) {
    if (months.none { it.listenedMs > 0 }) return
    item(key = "months-header") { SectionHeader(stringResource(R.string.podcast_stats_history)) }
    item(key = "months") {
        val locale = LocalConfiguration.current.locales[0]
        StatCard {
            BarChart(
                months.map { StatBar(Month.of(it.month).getDisplayName(TextStyle.SHORT, locale), it.listenedMs) },
                stringResource(R.string.podcast_stats_hours_per_month),
                Modifier.padding(16.dp),
            )
        }
    }
}

/** Day and month in the order and spelling of [locale] ("March 11", "11. März"). */
internal fun formatDayMonth(date: LocalDate, locale: Locale): String {
    val ms = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    return android.icu.text.DateFormat.getInstanceForSkeleton("MMMMd", locale).format(Date(ms))
}

/** [formatDayMonth] of the day of [epochMs] in the device's time zone. */
internal fun formatDayMonth(epochMs: Long, locale: Locale): String =
    formatDayMonth(java.time.Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalDate(), locale)
