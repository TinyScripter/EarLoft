package de.kleinabersmart.earloft.ui.playlists

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.AgeMode
import de.kleinabersmart.earloft.core.model.InclusionOperator
import de.kleinabersmart.earloft.core.model.SmartMatchMode
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import de.kleinabersmart.earloft.core.model.SmartPlaylistSummary
import de.kleinabersmart.earloft.ui.components.formatDuration
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/** The kinds of rules, in the order "Add rule" offers them. */
internal enum class SmartRuleType(val label: Int) {
    GENRE(R.string.smart_rule_type_genre),
    ARTIST(R.string.smart_rule_type_artist),
    YEAR(R.string.smart_rule_type_year),
    FAVORITE(R.string.smart_rule_type_favorite),
    LAST_PLAYED(R.string.smart_rule_type_last_played),
    PLAY_COUNT(R.string.smart_rule_type_play_count),
    DATE_ADDED(R.string.smart_rule_type_date_added),
}

/** The kind of a known rule; `null` for one of a newer version. */
internal val SmartPlaylistRule.type: SmartRuleType?
    get() = when (this) {
        is SmartPlaylistRule.Genre -> SmartRuleType.GENRE
        is SmartPlaylistRule.Artist -> SmartRuleType.ARTIST
        is SmartPlaylistRule.Year -> SmartRuleType.YEAR
        is SmartPlaylistRule.Favorite -> SmartRuleType.FAVORITE
        is SmartPlaylistRule.LastPlayed -> SmartRuleType.LAST_PLAYED
        is SmartPlaylistRule.PlayCount -> SmartRuleType.PLAY_COUNT
        is SmartPlaylistRule.DateAdded -> SmartRuleType.DATE_ADDED
        is SmartPlaylistRule.Unknown -> null
    }

internal val SmartPlaylistSort.label: Int
    get() = when (this) {
        SmartPlaylistSort.TITLE -> R.string.smart_sort_title
        SmartPlaylistSort.ARTIST -> R.string.smart_sort_artist
        SmartPlaylistSort.YEAR_DESC -> R.string.smart_sort_year_desc
        SmartPlaylistSort.YEAR_ASC -> R.string.smart_sort_year_asc
        SmartPlaylistSort.ADDED_DESC -> R.string.smart_sort_added
        SmartPlaylistSort.LAST_PLAYED_ASC -> R.string.smart_sort_last_played_asc
        SmartPlaylistSort.LAST_PLAYED_DESC -> R.string.smart_sort_last_played_desc
        SmartPlaylistSort.MOST_PLAYED -> R.string.smart_sort_most_played
        SmartPlaylistSort.RANDOM -> R.string.smart_sort_random
    }

internal val SmartMatchMode.label: Int
    get() = when (this) {
        SmartMatchMode.ALL -> R.string.smart_match_all
        SmartMatchMode.ANY -> R.string.smart_match_any
    }

/** A rule as one short line ("Genre: Rock, Indie", "Not played for over 30 days"). */
@Composable
internal fun ruleText(rule: SmartPlaylistRule): String = when (rule) {
    is SmartPlaylistRule.Genre -> stringResource(
        if (rule.operator == InclusionOperator.IS) R.string.smart_rule_genre else R.string.smart_rule_genre_not,
        rule.labels.joinToString(", "),
    )
    is SmartPlaylistRule.Artist -> stringResource(
        if (rule.operator == InclusionOperator.IS) R.string.smart_rule_artist else R.string.smart_rule_artist_not,
        rule.labels.joinToString(", "),
    )
    is SmartPlaylistRule.Year -> when {
        rule.from != null && rule.to != null && rule.from == rule.to -> stringResource(R.string.smart_rule_year, rule.from!!)
        rule.from != null && rule.to != null -> stringResource(R.string.smart_rule_year_range, rule.from!!, rule.to!!)
        rule.from != null -> stringResource(R.string.smart_rule_year_from, rule.from!!)
        else -> stringResource(R.string.smart_rule_year_to, rule.to ?: 0)
    }
    is SmartPlaylistRule.Favorite ->
        stringResource(if (rule.isFavorite) R.string.smart_rule_favorite else R.string.smart_rule_not_favorite)
    is SmartPlaylistRule.LastPlayed -> when (rule.mode) {
        AgeMode.WITHIN_DAYS -> pluralStringResource(R.plurals.smart_rule_played_within, rule.days, rule.days)
        AgeMode.OLDER_THAN_DAYS -> pluralStringResource(R.plurals.smart_rule_not_played_for, rule.days, rule.days)
    }
    is SmartPlaylistRule.PlayCount -> {
        val min = rule.min
        val max = rule.max
        when {
            max == 0 -> stringResource(R.string.smart_rule_never_played)
            min != null && min == max -> pluralStringResource(R.plurals.smart_rule_play_count_exact, min, min)
            min != null && max != null -> stringResource(R.string.smart_rule_play_count_range, min, max)
            min != null -> pluralStringResource(R.plurals.smart_rule_play_count_min, min, min)
            else -> pluralStringResource(R.plurals.smart_rule_play_count_max, max ?: 0, max ?: 0)
        }
    }
    is SmartPlaylistRule.DateAdded -> when (rule.mode) {
        AgeMode.WITHIN_DAYS -> pluralStringResource(R.plurals.smart_rule_added_within, rule.days, rule.days)
        AgeMode.OLDER_THAN_DAYS -> pluralStringResource(R.plurals.smart_rule_added_before, rule.days, rule.days)
    }
    is SmartPlaylistRule.Unknown -> stringResource(R.string.smart_rule_unknown)
}

@Composable
internal fun limitText(limit: Int?): String =
    if (limit == null) stringResource(R.string.smart_limit_none) else pluralStringResource(R.plurals.smart_limit, limit, limit)

/** "Dynamic · 42 songs · 2 h 48 min"; only "Dynamic" while not counted yet. */
@Composable
internal fun smartPlaylistSubtitle(summary: SmartPlaylistSummary?, withDuration: Boolean = false): String = listOfNotNull(
    stringResource(R.string.smart_playlist_dynamic),
    summary?.let { pluralStringResource(R.plurals.song_count, it.songCount, it.songCount) },
    summary?.takeIf { withDuration && it.songCount > 0 }?.let { formatDuration(it.durationMs) },
).joinToString(" · ")

/** Everything the rules say, for the chips of the playlist page: the combination (with more than one rule), rules, order, limit. */
@Composable
internal fun specChips(spec: SmartPlaylistSpec): List<String> = buildList {
    if (spec.rules.size > 1) add(stringResource(spec.matchMode.label))
    spec.rules.forEach { add(ruleText(it)) }
    add(stringResource(spec.sort.label))
    spec.limit?.let { add(limitText(it)) }
}

/** Icon for dynamic playlists in lists, next to [PlaylistIcon]. */
@Composable
fun SmartPlaylistIcon(modifier: Modifier = Modifier) {
    Box(modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Icon(
            painterResource(DesignR.drawable.ic_auto_awesome),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
