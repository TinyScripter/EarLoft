package de.kleinabersmart.earloft.ui.recap

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.Pace
import de.kleinabersmart.earloft.core.model.QueueHabit
import de.kleinabersmart.earloft.core.model.QueueOrder
import de.kleinabersmart.earloft.core.model.QueueStyle
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.model.YearSpeed
import de.kleinabersmart.earloft.core.ui.components.SectionHeader
import de.kleinabersmart.earloft.ui.formatSpan
import de.kleinabersmart.earloft.ui.spoken.ReviewMoment
import de.kleinabersmart.earloft.ui.spoken.StatCard
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

// The habits of a year review: how soon something new is heard, and how the podcast queue is worked through. Used by the
// review pages and the story.

/** "Podcast junkie" and the like: what the [pace] in [area] says about the listener. */
@StringRes
internal fun paceTitle(area: SpokenMode, pace: Pace): Int = when (area) {
    SpokenMode.MUSIC -> when (pace) {
        Pace.INSTANT -> R.string.speed_music_instant
        Pace.QUICK -> R.string.speed_music_quick
        Pace.RELAXED -> R.string.speed_music_relaxed
        Pace.SLOW -> R.string.speed_music_slow
    }
    SpokenMode.PODCASTS -> when (pace) {
        Pace.INSTANT -> R.string.speed_podcast_instant
        Pace.QUICK -> R.string.speed_podcast_quick
        Pace.RELAXED -> R.string.speed_podcast_relaxed
        Pace.SLOW -> R.string.speed_podcast_slow
    }
    SpokenMode.BOOKS -> when (pace) {
        Pace.INSTANT -> R.string.speed_book_instant
        Pace.QUICK -> R.string.speed_book_quick
        Pace.RELAXED -> R.string.speed_book_relaxed
        Pace.SLOW -> R.string.speed_book_slow
    }
}

/** What the span in [area] measures. */
@StringRes
internal fun speedExplanation(area: SpokenMode): Int = when (area) {
    SpokenMode.MUSIC -> R.string.speed_music_explanation
    SpokenMode.PODCASTS -> R.string.speed_podcast_explanation
    SpokenMode.BOOKS -> R.string.speed_book_explanation
}

@StringRes
internal fun queueTitle(style: QueueStyle): Int = when (style) {
    QueueStyle.COMPLETIST -> R.string.queue_habit_completist
    QueueStyle.SELECTIVE -> R.string.queue_habit_selective
    QueueStyle.SKIPPER -> R.string.queue_habit_skipper
}

@StringRes
internal fun queueOrder(order: QueueOrder): Int = when (order) {
    QueueOrder.IN_ORDER -> R.string.queue_habit_in_order
    QueueOrder.NEWEST_FIRST -> R.string.queue_habit_newest_first
    QueueOrder.MIXED -> R.string.queue_habit_mixed
}

/** What became of the new episodes, without the kinds that didn't occur. */
internal fun queueCounts(queue: QueueHabit): List<QueueCount> = listOf(
    QueueCount(DesignR.drawable.ic_check, R.string.queue_habit_heard, queue.heard),
    QueueCount(DesignR.drawable.ic_done_all, R.string.queue_habit_ticked_off, queue.tickedOff),
    QueueCount(DesignR.drawable.ic_clear_all, R.string.queue_habit_removed, queue.removed),
    QueueCount(DesignR.drawable.ic_history, R.string.queue_habit_started, queue.started),
).filter { it.count > 0 }

internal class QueueCount(@param:DrawableRes val icon: Int, @param:StringRes val label: Int, val count: Int)

/** Heard and skipped episodes as one bar; the numbers are next to it, so it says nothing to TalkBack. */
@Composable
internal fun QueueBar(queue: QueueHabit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().height(12.dp).clip(CircleShape).clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        if (queue.heard > 0) Box(Modifier.weight(queue.heard.toFloat()).height(12.dp).background(MaterialTheme.colorScheme.primary))
        if (queue.skipped > 0) Box(Modifier.weight(queue.skipped.toFloat()).height(12.dp).background(MaterialTheme.colorScheme.outlineVariant))
    }
}

/** The speed on a review page; [onFastestClick] opens the album, episode or book heard the soonest. */
internal fun LazyListScope.reviewSpeed(area: SpokenMode, speed: YearSpeed?, onFastestClick: (Long) -> Unit) {
    if (speed == null) return
    item(key = "speed-header") { SectionHeader(stringResource(R.string.speed_title)) }
    item(key = "speed") {
        val locale = LocalConfiguration.current.locales[0]
        StatCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(paceTitle(area, speed.pace)), style = MaterialTheme.typography.titleLarge)
                Text(formatSpan(speed.medianMs, locale), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text(
                    stringResource(speedExplanation(area)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ReviewMoment(
                icon = DesignR.drawable.ic_speed,
                label = R.string.speed_fastest,
                value = listOfNotNull(speed.fastest.title, speed.fastest.subtitle?.takeIf { it.isNotBlank() }).joinToString(" · "),
                detail = formatSpan(speed.fastest.tookMs, locale),
                onClick = { onFastestClick(speed.fastest.id) },
            )
        }
    }
}

/** The podcast queue on the review page. */
internal fun LazyListScope.reviewQueue(queue: QueueHabit?) {
    if (queue == null) return
    item(key = "queue-header") { SectionHeader(stringResource(R.string.queue_habit_title)) }
    item(key = "queue") {
        StatCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(queueTitle(queue.style)), style = MaterialTheme.typography.titleLarge)
                queue.order?.let {
                    Text(stringResource(queueOrder(it)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                QueueBar(queue, Modifier.padding(top = 8.dp))
            }
            Column { queueCounts(queue).forEach { ReviewMoment(icon = it.icon, label = it.label, value = it.count.toString()) } }
        }
    }
}
