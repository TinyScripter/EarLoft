package de.kleinabersmart.earloft.wear.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.IconButtonColors
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.LocalContentColor
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import de.kleinabersmart.earloft.wear.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Sizes of the now playing view's buttons (Wear concept 11.2).
 *
 * @param play diameter of play/pause
 * @param skip the upright ovals next to it
 * @param gap between play/pause and the ovals
 * @param pill the flat ovals below: shuffle, repeat, sleep timer, bookmark, chapters
 * @param pillIcon their icons
 * @param textGap between the title lines and the controls
 */
internal data class PlayerButtonSizes(
    val play: Dp,
    val skip: DpSize,
    val gap: Dp,
    val pill: DpSize,
    val pillIcon: Dp,
    val textGap: Dp,
) {
    /** Horizontal distance of the ovals' centers from the center of play/pause. */
    val skipCenterX: Dp get() = play / 2 + gap + skip.width / 2
}

/** The sizes for a watch of [screen] diameter: a little smaller below [COMPACT_SCREEN], so that everything stays inside the ring. */
internal fun playerButtonSizes(screen: Dp): PlayerButtonSizes = if (screen < COMPACT_SCREEN) {
    PlayerButtonSizes(play = 56.dp, skip = DpSize(48.dp, 54.dp), gap = 6.dp, pill = DpSize(38.dp, 30.dp), pillIcon = 18.dp, textGap = 3.dp)
} else {
    PlayerButtonSizes(play = 60.dp, skip = DpSize(52.dp, 60.dp), gap = 8.dp, pill = DpSize(44.dp, 34.dp), pillIcon = 20.dp, textGap = 5.dp)
}

private val COMPACT_SCREEN = 200.dp

/**
 * A circle with [SCALLOP_COUNT] soft waves; [depth] is how far they reach inward as a fraction of the radius (0: a plain circle). The
 * crests always touch the bounds, so that the shape only loses area while it changes.
 */
internal class ScallopShape(private val depth: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val radius = min(size.width, size.height) / 2
        val path = Path()
        repeat(SCALLOP_POINTS) { index ->
            val angle = 2 * PI * index / SCALLOP_POINTS
            val distance = radius * (1 - depth.coerceAtLeast(0f) * (1 - cos(SCALLOP_COUNT * angle)) / 2)
            val x = (size.width / 2 + distance * sin(angle)).toFloat()
            val y = (size.height / 2 - distance * cos(angle)).toFloat()
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return Outline.Generic(path)
    }
}

private const val SCALLOP_COUNT = 10
private const val SCALLOP_POINTS = 240
private const val SCALLOP_DEPTH = 0.11f

/** Play/pause in the accent color: scalloped while playing, round while paused; it changes smoothly between the two. */
@Composable
internal fun PlayPauseButton(playing: Boolean, size: Dp, onClick: () -> Unit) {
    val depth by animateFloatAsState(
        if (playing) SCALLOP_DEPTH else 0f,
        MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "play button shape",
    )
    IconButton(
        onClick = onClick,
        // Read in the layer block only: the change of shape draws again but doesn't recompose.
        modifier = Modifier
            .size(size)
            .graphicsLayer {
                shape = ScallopShape(depth)
                clip = true
            },
        colors = IconButtonDefaults.filledIconButtonColors(),
    ) {
        Icon(
            painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
            contentDescription = stringResource(if (playing) R.string.player_pause else R.string.player_play),
            modifier = Modifier.size(PLAY_ICON_SIZE),
        )
    }
}

/** Previous or next title: an upright oval in the album's container color. */
@Composable
internal fun SkipButton(iconRes: Int, descriptionRes: Int, size: DpSize, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(size),
        shapes = IconButtonDefaults.animatedShapes(),
        colors = skipColors(),
    ) {
        Icon(painterResource(iconRes), contentDescription = stringResource(descriptionRes), modifier = Modifier.size(SKIP_ICON_SIZE))
    }
}

/**
 * Skip back or forward with the number of seconds in the arrow (like in the book player on the phone), shaped as [SkipButton]. The
 * number is part of the icon: it does not grow with the font size, otherwise it runs into the arrow (WO-V1).
 */
@Composable
internal fun SeekButton(iconRes: Int, seconds: Int, description: String, size: DpSize, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(size),
        shapes = IconButtonDefaults.animatedShapes(),
        colors = skipColors(),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painterResource(iconRes),
                contentDescription = description,
                // Larger than the other icons: the number has to fit into the arrow's circle.
                modifier = Modifier.size(SEEK_ICON_SIZE),
            )
            val numberSize = with(LocalDensity.current) { SEEK_NUMBER_SIZE.toSp() }
            Text(
                seconds.toString(),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = numberSize, lineHeight = numberSize),
                // The number is already in the icon's description; TalkBack should not read it out again.
                modifier = Modifier.offset(y = SEEK_NUMBER_OFFSET).clearAndSetSemantics {},
            )
        }
    }
}

@Composable
private fun skipColors(): IconButtonColors = IconButtonDefaults.iconButtonColors(
    containerColor = MaterialTheme.colorScheme.primaryContainer,
    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
)

/**
 * One of the flat ovals below play/pause: translucent on the cover, in the accent color while [SmallButton.active]. A running sleep
 * timer shows its remaining time in place of the moon: [minutesLabel] ("12 min") where it fits, otherwise only the number [minutes].
 */
@Composable
internal fun PillButton(button: SmallButton, sizes: PlayerButtonSizes, minutes: Int? = null, minutesLabel: String? = null) {
    val description = stringResource(button.descriptionRes)
    val textStyle = MaterialTheme.typography.labelMedium.copy(textAlign = TextAlign.Center)
    val measurer = rememberTextMeasurer()
    val room = with(LocalDensity.current) { (sizes.pill.width - PILL_TEXT_PADDING * 2).roundToPx() }
    val shownTime = listOfNotNull(minutesLabel, minutes?.toString()).firstOrNull {
        measurer.measure(it, textStyle.copy(fontSize = PILL_MIN_FONT), maxLines = 1).size.width <= room
    }
    IconButton(
        onClick = button.onClick,
        // Otherwise the active state is only recognizable by color; screen readers get it as "selected".
        modifier = Modifier.size(sizes.pill)
            .then(if (button.toggle) Modifier.semantics { selected = button.active } else Modifier)
            .then(if (minutesLabel != null) Modifier.semantics { stateDescription = minutesLabel } else Modifier),
        shapes = IconButtonDefaults.animatedShapes(),
        colors = if (button.active) {
            IconButtonDefaults.filledIconButtonColors()
        } else {
            IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.onBackground.copy(alpha = PILL_ALPHA),
                contentColor = MaterialTheme.colorScheme.onBackground,
            )
        },
    ) {
        if (shownTime != null) {
            BasicText(
                shownTime,
                // Read as the button's name; the minutes come with the state description.
                modifier = Modifier.padding(horizontal = PILL_TEXT_PADDING).clearAndSetSemantics { contentDescription = description },
                style = textStyle.copy(color = LocalContentColor.current),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = PILL_MIN_FONT, maxFontSize = textStyle.fontSize),
            )
        } else {
            Icon(painterResource(button.iconRes), contentDescription = description, modifier = Modifier.size(sizes.pillIcon))
        }
    }
}

private val PLAY_ICON_SIZE = 28.dp
private val SKIP_ICON_SIZE = 24.dp
private val SEEK_ICON_SIZE = 38.dp

/** The seconds inside the arrow of [SEEK_ICON_SIZE]: below its tip and clear of the circle. */
private val SEEK_NUMBER_SIZE = 11.dp
private val SEEK_NUMBER_OFFSET = 3.25.dp

/** How much of the text color lies over the cover in an inactive [PillButton]. */
internal const val PILL_ALPHA = 0.18f

/**
 * The remaining time in a [PillButton]: a little room to the round ends, never smaller than this (WO-V14: important text at least
 * 10 sp). If not even the number fits, the button keeps its icon; the minutes stay in its state description (W2).
 */
private val PILL_TEXT_PADDING = 4.dp
private val PILL_MIN_FONT = 10.sp
