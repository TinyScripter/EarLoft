package de.kleinabersmart.earloft.ui.spoken

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Space an icon button takes in a row, including its touch area. */
internal val IconButtonRoom = 48.dp

/**
 * How many of [optional] further icon buttons still fit into a row of [width] next to [fixed] ones and something [other] wide. Without
 * this a row squeezes its last buttons until they can't be seen any more.
 */
internal fun optionalButtonsThatFit(width: Dp, fixed: Int, other: Dp, optional: Int): Int =
    ((width - other - IconButtonRoom * fixed) / IconButtonRoom).toInt().coerceIn(0, optional)

/**
 * Width of the download button next to play, which gets the rest of [room]: normally its [share] of the row, more if its label
 * needs that and play can spare it. `null`: both labels don't fit, the download button shows only its icon.
 */
internal fun downloadButtonWidth(room: Dp, playNeeds: Dp, downloadNeeds: Dp, share: Float): Dp? =
    if (playNeeds + downloadNeeds > room) null else maxOf(downloadNeeds, minOf(room * share, room - playNeeds))

/** Width of the widest of [labels] on one line, with the current font size. */
@Composable
internal fun rememberLabelWidth(labels: List<String>, style: TextStyle = MaterialTheme.typography.labelLarge): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(labels, style, measurer, density) {
        val widest = labels.maxOf { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width }
        // Rounding must not cost the last letter.
        with(density) { widest.toDp() } + 1.dp
    }
}
