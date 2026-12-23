package de.kleinabersmart.earloft.wear.ui

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The fixed parts of the now playing view the small buttons below play/pause must respect, in pixels relative to the screen
 * center (y downward). The view is circular on every watch (round cover, ring), so the buttons always stay inside the cover circle,
 * whatever the configuration says about the screen: the emulator images report even round watches as `notround`.
 *
 * @param coverRadius radius of the cover; the progress ring lies outside it
 * @param badgeRadius the sleep timer's remaining time below the buttons must stay inside this radius (inside the ring)
 * @param badgeBottom and it must end at most this far below the center (above the page indicator, if there is one)
 * @param playHalf half the size of play/pause, which sits in the center
 * @param skipCenterX horizontal distance of the skip buttons' centers from the center
 * @param skipHalf half the size of the skip buttons
 * @param rowGap a straight row starts this far below play/pause
 * @param spacing space between two neighbouring buttons
 * @param clearance at least this much air to play/pause and the skip buttons
 * @param maxSize size of the buttons where they fit; they only get smaller down to [minSize] in steps of [sizeStep]
 * @param touchSize side of the square a button reacts to (48 dp, WO-V2); these squares must not overlap each other, play/pause or
 *   the skip buttons
 */
internal data class SecondaryGeometry(
    val coverRadius: Float,
    val badgeRadius: Float,
    val badgeBottom: Float,
    val playHalf: Float,
    val skipCenterX: Float,
    val skipHalf: Float,
    val rowGap: Float,
    val spacing: Float,
    val clearance: Float,
    val maxSize: Float,
    val minSize: Float,
    val sizeStep: Float,
    val touchSize: Float,
)

/**
 * Where the small buttons go: their [size] and [centers] relative to the screen center, from left to right; there may be fewer centers
 * than buttons ([shownButtons]). [badgeBelow]: the remaining time of the sleep timer fits centered below them, starting at [badgeTop];
 * otherwise the sleep timer button shows it.
 */
internal data class SecondaryPlacement(val size: Float, val centers: List<Offset>, val badgeBelow: Boolean, val badgeTop: Float)

/**
 * A straight row below play/pause as long as every button lies inside the cover circle (large watches, fewer buttons). Otherwise
 * the buttons stand on an arc around the screen center, touching the cover's edge and symmetric to the vertical axis, so that none
 * reaches into the ring; they only get smaller if the outer ones would otherwise touch the skip buttons. Their touch squares
 * ([SecondaryGeometry.touchSize]) stay apart from each other and from the main controls; where that is not possible for all of them
 * (small round watches, e.g. 192 dp with three buttons), fewer get a place (W6). The rest are on the player's second page.
 *
 * @param badgeHeight height of the sleep timer's remaining time, 0 without a timer
 * @param badgeWidth its width
 */
internal fun placeSecondaryButtons(count: Int, geometry: SecondaryGeometry, badgeHeight: Float = 0f, badgeWidth: Float = 0f): SecondaryPlacement {
    val g = geometry
    val placement = (count downTo 1).firstNotNullOfOrNull { shown -> fitting(shown, g) }
        // Nothing fits without touching: the smallest arc still stays inside the cover.
        ?: (g.minSize to (arc(count, g.minSize, g) ?: straightRow(count, g.minSize, g)))
    val (size, centers) = placement
    val badgeTop = centers.maxOfOrNull { it.y + size / 2 } ?: (g.playHalf + g.rowGap)
    val badgeEnd = badgeTop + badgeHeight
    val badgeBelow = badgeEnd <= g.badgeBottom && hypot(badgeWidth / 2, badgeEnd) <= g.badgeRadius
    return SecondaryPlacement(size, centers, badgeBelow, badgeTop)
}

/**
 * Which of [buttons] get one of the [room] places: the sleep timer always (it shows the remaining minutes), then the others in their
 * order. The order among the shown ones stays.
 */
internal fun <T> shownButtons(buttons: List<T>, room: Int, isSleepTimer: (T) -> Boolean): List<T> {
    if (buttons.size <= room) return buttons
    val chosen = buttons.indices.sortedBy { if (isSleepTimer(buttons[it])) 0 else 1 }.take(room).toSet()
    return buttons.filterIndexed { index, _ -> index in chosen }
}

/** Size and centers for [count] buttons: a straight row at full size, otherwise the largest arc that keeps everything apart. */
private fun fitting(count: Int, g: SecondaryGeometry): Pair<Float, List<Offset>>? {
    straightRow(count, g.maxSize, g)
        .takeIf { row -> row.all { inside(it, g.maxSize, g) } && touchApart(row, g.maxSize, g) }
        ?.let { return g.maxSize to it }
    return arcSizes(g).firstNotNullOfOrNull { size ->
        arc(count, size, g)?.takeIf { centers -> centers.all { clear(it, size, g) } && touchApart(centers, size, g) }?.let { size to it }
    }
}

/** Neighbours are [size] + spacing apart and at least one touch square side horizontally, so their squares don't overlap. */
private fun pitch(size: Float, g: SecondaryGeometry) = max(size + g.spacing, g.touchSize)

private fun straightRow(count: Int, size: Float, g: SecondaryGeometry): List<Offset> {
    val y = g.playHalf + g.rowGap + size / 2
    return List(count) { index -> Offset((index - (count - 1) / 2f) * pitch(size, g), y) }
}

/**
 * Centers on an arc whose buttons touch the cover's edge, [pitch] apart horizontally (along the arc a little more); `null` if the
 * arc is too small for that.
 */
private fun arc(count: Int, size: Float, g: SecondaryGeometry): List<Offset>? {
    val radius = g.coverRadius - size / 2
    val outerX = (count - 1) / 2f * pitch(size, g)
    if (radius <= 0f || outerX > radius) return null
    return List(count) { index ->
        val x = (index - (count - 1) / 2f) * pitch(size, g)
        Offset(x, sqrt(radius * radius - x * x))
    }
}

private fun arcSizes(g: SecondaryGeometry): Sequence<Float> =
    generateSequence(g.maxSize) { (it - g.sizeStep).takeIf { next -> next >= g.minSize - EPSILON } }

private fun inside(center: Offset, size: Float, g: SecondaryGeometry): Boolean = center.getDistance() + size / 2 <= g.coverRadius + EPSILON

/** Keeps [SecondaryGeometry.clearance] to play/pause and both skip buttons. */
private fun clear(center: Offset, size: Float, g: SecondaryGeometry): Boolean {
    val half = size / 2
    return center.getDistance() >= g.playHalf + half + g.clearance &&
        (center - Offset(-g.skipCenterX, 0f)).getDistance() >= g.skipHalf + half + g.clearance &&
        (center - Offset(g.skipCenterX, 0f)).getDistance() >= g.skipHalf + half + g.clearance
}

/**
 * The touch squares ([SecondaryGeometry.touchSize], at least the button itself) overlap neither each other nor the bounds of
 * play/pause and the skip buttons, which are larger than 48 dp themselves (W6). Touches are matched to layout bounds, i.e. squares.
 */
private fun touchApart(centers: List<Offset>, size: Float, g: SecondaryGeometry): Boolean {
    val half = max(size, g.touchSize) / 2
    fun apart(a: Offset, aHalf: Float, b: Offset, bHalf: Float) =
        abs(a.x - b.x) >= aHalf + bHalf - EPSILON || abs(a.y - b.y) >= aHalf + bHalf - EPSILON
    val controls = listOf(Offset.Zero to g.playHalf, Offset(-g.skipCenterX, 0f) to g.skipHalf, Offset(g.skipCenterX, 0f) to g.skipHalf)
    return centers.all { c -> controls.all { (control, controlHalf) -> apart(c, half, control, controlHalf) } } &&
        centers.zipWithNext().all { (a, b) -> apart(a, half, b, half) }
}

private const val EPSILON = 0.5f
