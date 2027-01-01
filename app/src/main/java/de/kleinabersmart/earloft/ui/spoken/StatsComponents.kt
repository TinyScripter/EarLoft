package de.kleinabersmart.earloft.ui.spoken

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.ui.R as UiR

// Building blocks of the statistics pages (podcasts, books).

const val HOUR_MS = 60 * 60 * 1000L
private const val MINUTE_MS = 60 * 1000L
private const val CHART_HEIGHT_DP = 100

/**
 * One bar: [label] below it (may be empty), [valueMs] determines the height and the hours above it. [spokenLabel] names the bar
 * for screen readers.
 */
data class StatBar(val label: String, val valueMs: Long, val spokenLabel: String = label)

/**
 * Bar chart; the hours (with [minutes] the minutes) are above the bars, bars without a value stay empty. Without [values] there
 * are no numbers above the bars (too many bars for them). With [wideLabels] a label may reach beyond its bar, for charts that
 * label only every few bars.
 */
@Composable
fun BarChart(
    bars: List<StatBar>,
    caption: String,
    modifier: Modifier = Modifier,
    minutes: Boolean = false,
    values: Boolean = true,
    wideLabels: Boolean = false,
) {
    val unitMs = if (minutes) MINUTE_MS else HOUR_MS
    val max = bars.maxOfOrNull { it.valueMs }?.coerceAtLeast(1) ?: 1
    Column(modifier.fillMaxWidth()) {
        Text(
            caption,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Row(Modifier.fillMaxWidth()) {
            bars.forEach { bar ->
                // One announcement per bar ("Mon: 2 h") instead of loose hour numbers and labels (review2 J97).
                val spoken = stringResource(UiR.string.action_for_item, bar.spokenLabel, formatListened(bar.valueMs))
                Column(
                    Modifier.weight(1f).clearAndSetSemantics { contentDescription = spoken },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.height(CHART_HEIGHT_DP.dp + 16.dp).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                            if (bar.valueMs > 0) {
                                if (values) {
                                    Text(
                                        if (bar.valueMs < unitMs) "<1" else (bar.valueMs / unitMs).toString(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val height = (CHART_HEIGHT_DP * bar.valueMs.toFloat() / max).coerceAtLeast(2f)
                                Box(
                                    Modifier
                                        .fillMaxWidth(0.6f)
                                        .height(height.dp)
                                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)),
                                )
                            }
                        }
                    }
                    Text(
                        bar.label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        softWrap = false,
                        modifier = if (wideLabels) Modifier.wrapContentWidth(unbounded = true) else Modifier,
                    )
                }
            }
        }
    }
}

/** "913 h" from ten hours, "1 h 29 min" from one hour, "45 min" from one minute, otherwise "20 s". */
@Composable
fun formatListened(ms: Long): String =
    when {
        // Below ten hours the minutes matter: a total of "1 h" above podcasts adding up to 75 min looks wrong.
        ms in HOUR_MS..<10 * HOUR_MS && ms % HOUR_MS >= 60_000 ->
            stringResource(R.string.duration_hours_minutes, ms / HOUR_MS, ms % HOUR_MS / 60_000)
        ms >= HOUR_MS -> stringResource(R.string.podcast_stats_hours, ms / HOUR_MS)
        ms >= 60_000 -> stringResource(R.string.podcast_stats_minutes, ms / 60_000)
        else -> stringResource(R.string.podcast_stats_seconds, ms / 1000)
    }
