package de.kleinabersmart.earloft.wear.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.media3.common.Player
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import androidx.wear.compose.ui.tooling.preview.WearPreviewDevices
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.QueueEntry
import de.kleinabersmart.earloft.core.playback.SpokenEntry
import de.kleinabersmart.earloft.wear.R
import de.kleinabersmart.earloft.core.playback.R as PlaybackR

/**
 * The player's second page, a swipe to the left (Wear concept 11): everything the player offers, named, also what has no room as a
 * small button below play/pause on a small watch. Music: "Start mix", shuffle, repeat, sleep timer; books and episodes: bookmark,
 * chapters, sleep timer. The small buttons on the first page stay as they are. A book or episode without chapters has no second page.
 */
@Composable
internal fun PlayerExtrasPage(
    state: PlayerState,
    mixAvailable: Boolean,
    onMix: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    sleepTimerAvailable: Boolean,
    sleepTimerMinutes: Int?,
    onSleepTimer: () -> Unit,
    bookmarksAvailable: Boolean,
    onBookmark: () -> Unit,
    chaptersAvailable: Boolean,
    onChapters: () -> Unit,
) {
    val columnState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val spoken = state.spoken != null
    ScreenScaffold(scrollState = columnState) { contentPadding ->
        TransformingLazyColumn(
            state = columnState,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = contentPadding,
        ) {
            line(transformationSpec, header = true) { stringResource(R.string.player_more) }
            if (!state.hasMedia) {
                line(transformationSpec) { stringResource(R.string.player_nothing) }
                return@TransformingLazyColumn
            }
            if (!spoken) {
                if (mixAvailable) extra(transformationSpec, R.drawable.ic_auto_awesome, PlaybackR.string.action_start_mix, onMix)
                item {
                    // A short label: the switch shows the state, and the long one is cut off next to it on a small watch.
                    SwitchButton(
                        checked = state.shuffle,
                        onCheckedChange = { onShuffle() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(painterResource(R.drawable.ic_shuffle), contentDescription = null) },
                        label = { Text(stringResource(R.string.player_more_shuffle), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    )
                }
                extra(
                    transformationSpec,
                    if (state.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat,
                    repeatLabel(state.repeatMode),
                    onRepeat,
                )
            } else {
                if (bookmarksAvailable) extra(transformationSpec, R.drawable.ic_bookmark_add, R.string.player_bookmark, onBookmark)
                if (chaptersAvailable) extra(transformationSpec, R.drawable.ic_list, R.string.player_chapters, onChapters)
            }
            if (sleepTimerAvailable) {
                // As the small button: a tap ends a running timer, otherwise it opens the selection.
                extra(
                    transformationSpec,
                    R.drawable.ic_bedtime,
                    R.string.sleep_timer_title,
                    onSleepTimer,
                    secondary = sleepTimerMinutes?.let { R.string.sleep_timer_badge to it },
                )
            }
        }
    }
}

/** The state of repeat as its name says it (off → all → track). */
internal fun repeatLabel(repeatMode: Int): Int = when (repeatMode) {
    Player.REPEAT_MODE_ONE -> R.string.player_repeat_one
    Player.REPEAT_MODE_ALL -> R.string.player_repeat_all
    else -> R.string.player_repeat_off
}

private fun TransformingLazyColumnScope.extra(
    transformationSpec: TransformationSpec,
    iconRes: Int,
    labelRes: Int,
    onClick: () -> Unit,
    secondary: Pair<Int, Int>? = null,
) = item {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
            .transformedHeight(this, transformationSpec),
        transformation = SurfaceTransformation(transformationSpec),
        colors = ButtonDefaults.filledTonalButtonColors(),
        icon = { Icon(painterResource(iconRes), contentDescription = null) },
        label = { Text(stringResource(labelRes), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = secondary?.let { (res, value) ->
            { Text(stringResource(res, value), maxLines = 1, style = MaterialTheme.typography.labelSmall) }
        },
    )
}

@WearPreviewDevices
@Composable
private fun PlayerExtrasMusicPreview() {
    MaterialTheme {
        PlayerExtrasPage(
            state = PlayerState(current = QueueEntry(1, "Moonlight", "Night Moth", 1), shuffle = true, repeatMode = Player.REPEAT_MODE_ALL),
            mixAvailable = true,
            onMix = {},
            onShuffle = {},
            onRepeat = {},
            sleepTimerAvailable = true,
            sleepTimerMinutes = 13,
            onSleepTimer = {},
            bookmarksAvailable = false,
            onBookmark = {},
            chaptersAvailable = false,
            onChapters = {},
        )
    }
}

@WearPreviewDevices
@Composable
private fun PlayerExtrasBookPreview() {
    MaterialTheme {
        PlayerExtrasPage(
            state = PlayerState(spoken = SpokenEntry(1, 0, "Test book", "Test author")),
            mixAvailable = false,
            onMix = {},
            onShuffle = {},
            onRepeat = {},
            sleepTimerAvailable = true,
            sleepTimerMinutes = null,
            onSleepTimer = {},
            bookmarksAvailable = true,
            onBookmark = {},
            chaptersAvailable = true,
            onChapters = {},
        )
    }
}
