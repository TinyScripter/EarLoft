package de.kleinabersmart.earloft.wear.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min

/**
 * The progress ring with a gap of [gapDegrees] at the top for the clock (Compose: 0° = three o'clock, clockwise). Drawing and seeking
 * use the same one, otherwise the finger would land somewhere else than the indicator.
 */
internal enum class RingArc(gapDegrees: Float) {
    WATCH(50f),

    /** The phone symbol next to the clock ([PhoneTimeText]) needs more room, above all at 192 dp with a large font (WO-V16). */
    PHONE(70f),
    ;

    val startAngle = 270f + gapDegrees / 2
    val sweep = 360f - gapDegrees
}

/**
 * Position on the ring [arc] (0..1) for a touch point with the angle [angleDegrees] (as with `drawArc`).
 * Depending on [previous], the gap at the top belongs to the start or to the end: whoever is dragging at 90 % and gets into the gap
 * stays at the end instead of jumping to the start (and vice versa).
 */
internal fun ringProgress(angleDegrees: Float, previous: Float? = null, arc: RingArc = RingArc.WATCH): Float {
    val raw = (((angleDegrees - arc.startAngle) % 360f) + 360f) % 360f / arc.sweep
    val gapEnd = 360f / arc.sweep
    if (previous != null) {
        // A jump over half the ring length is crossing the gap, not a real movement.
        if (raw > 1f || abs(raw - previous) > 0.5f) return if (previous >= 0.5f) 1f else 0f
        return raw
    }
    return when {
        raw <= 1f -> raw
        raw < (1f + gapEnd) / 2f -> 1f
        else -> 0f
    }
}

/** "1:05" or "1:02:05". */
internal fun formatPosition(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = totalSeconds % 3600 / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

/**
 * Seeking at the edge of the now playing view: dragging along the ring reports the position continuously via [onPreview]
 * (`null` at the end) and seeks on release ([onSeek]). A tap does not seek: the band covers much of a small watch, and a tap
 * on the end of a long title line would otherwise jump, in an episode without chapters by hours (review4 T61).
 *
 * The gesture ignores touches in the inner area (buttons). Likewise movements across the ring, and a mostly horizontal
 * movement to the right that starts in the upper half: that is the "back" swipe gesture, which should not be blocked by it.
 * In the lower half a movement to the right runs along the ring backwards, so there it rewinds (review4 8.6 Y31). Only a
 * movement along the ring belongs to the gesture.
 */
@Composable
internal fun Modifier.ringSeek(
    enabled: Boolean,
    arc: RingArc,
    bandWidth: Dp,
    onPreview: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
): Modifier {
    val preview by rememberUpdatedState(onPreview)
    val seek by rememberUpdatedState(onSeek)
    // Only the band takes touches. The ring lies under the buttons and fills the screen: without this it would be hit directly right beside
    // a small button, and Compose then no longer extends that button's touch area to 48 dp.
    val bandShape = remember(bandWidth) { RingBandShape(bandWidth) }
    return graphicsLayer {
        shape = bandShape
        clip = true
    }.pointerInput(enabled, arc) {
        if (!enabled) return@pointerInput
        val slop = viewConfiguration.touchSlop
        val band = bandWidth.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            val center = Offset(size.width / 2f, size.height / 2f)
            val offset = down.position - center
            val distance = offset.getDistance()
            if (distance < size.width / 2f - band) return@awaitEachGesture
            val radial = offset / distance
            val tangent = Offset(-radial.y, radial.x)
            var progress = ringProgress(angleOf(offset), arc = arc)
            var dragging = false
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    if (change.isConsumed) return@awaitEachGesture
                    if (change.changedToUp()) {
                        if (dragging) seek(progress)
                        return@awaitEachGesture
                    }
                    if (!dragging) {
                        val moved = change.position - down.position
                        if (moved.getDistance() <= slop) continue
                        if (isBackSwipe(moved, offset)) return@awaitEachGesture
                        val along = abs(moved.x * tangent.x + moved.y * tangent.y)
                        val across = abs(moved.x * radial.x + moved.y * radial.y)
                        if (along <= across) return@awaitEachGesture
                        dragging = true
                    }
                    progress = ringProgress(angleOf(change.position - center), progress, arc)
                    preview(progress)
                    change.consume()
                }
            } finally {
                if (dragging) preview(null)
            }
        }
    }
}

/**
 * A movement mostly to the right (within 45°) starting at [from] (relative to the center): the system's "back" swipe, never
 * seeking. Not in the lower half of the ring: there it is rewinding along the ring (review4 8.6 Y31).
 */
internal fun isBackSwipe(moved: Offset, from: Offset): Boolean = from.y <= 0f && moved.x > 0f && moved.x > abs(moved.y)

/** Everything outside the circle that ends [width] before the edge. */
private class RingBandShape(private val width: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val radius = min(size.width, size.height) / 2 - with(density) { width.toPx() }
        val path = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(size.toRect())
            addOval(Rect(size.center, radius))
        }
        return Outline.Generic(path)
    }
}

private fun angleOf(fromCenter: Offset): Float {
    val degrees = Math.toDegrees(atan2(fromCenter.y, fromCenter.x).toDouble()).toFloat()
    return if (degrees < 0f) degrees + 360f else degrees
}

/**
 * Where a step of the screen reader on the ring leads. It adds or subtracts a twentieth from the position it was told ([spokenMs]), which
 * is up to half a minute old while playing ([de.kleinabersmart.earloft.core.model.SpokenPosition]): in a song, a step forward could go
 * back. So the step counts from the real position ([positionMs]); anything farther away is a position of its own.
 */
internal fun spokenStepTarget(targetMs: Long, spokenMs: Long, positionMs: Long, durationMs: Long): Long {
    val step = targetMs - spokenMs
    if (abs(step) > durationMs / 20 + STEP_ROUNDING_MS) return targetMs
    return (positionMs + step).coerceIn(0, durationMs)
}

private const val STEP_ROUNDING_MS = 1_000L
