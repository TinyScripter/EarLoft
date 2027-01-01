package de.kleinabersmart.earloft.wear.ui

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The fixed parts of the now playing view the small buttons (flat ovals) below play/pause must respect, in pixels relative to the
 * screen center (y downward). The view is circular on every watch (round cover, ring), so the buttons always stay inside the ring,
 * whatever the configuration says about the screen: the emulator images report even round watches as `notround`.
 *
 * @param ringRadius the buttons stay inside this radius (inside the progress ring)
 * @param bottom and end at most this far below the center (above the page indicator, if there is one)
 * @param playHalf half the size of play/pause, which sits in the center
 * @param skipCenterX horizontal distance of the skip buttons' centers from the center
 * @param skipHalfWidth half the width of the skip buttons
 * @param skipHalfHeight half their height
 * @param width width of a small button
 * @param height its height; the ends are half circles
 * @param touchSize side of the square a button reacts to (48 dp, WO-V2); these squares must not overlap each other, play/pause or
 *   the skip buttons (W6)
 * @param arcDrop how much lower than the outer buttons the middle one stands, where there is room
 */
internal data class SecondaryGeometry(
    val ringRadius: Float,
    val bottom: Float,
    val playHalf: Float,
    val skipCenterX: Float,
    val skipHalfWidth: Float,
    val skipHalfHeight: Float,
    val width: Float,
    val height: Float,
    val touchSize: Float,
    val arcDrop: Float,
)

/**
 * The centers of the small buttons relative to the screen center, from left to right. They stand on a flat arc along the lower edge,
 * symmetric to the vertical axis, the outer ones halfway between the main controls and the ring. Where their touch squares would
 * not stay apart from the main controls (watches below 192 dp), fewer than [count] get a place ([shownButtons]); the rest are on the
 * player's second page.
 */
internal fun placeSecondaryButtons(count: Int, geometry: SecondaryGeometry): List<Offset> {
    if (count <= 0) return emptyList()
    return (count downTo 1).firstNotNullOfOrNull { shown -> arc(shown, geometry) }
        // Not even one fits without touching: as low as possible.
        ?: listOf(Offset(0f, lowest(0f, geometry)))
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

/**
 * Whether the player has a second page: only for what the first one doesn't offer (U8), the mix ([canStartMix]) or buttons without
 * [room] there.
 */
internal fun hasSecondPage(buttons: Int, room: Int, canStartMix: Boolean): Boolean = canStartMix || room < buttons

/** [count] buttons side by side; `null` if one of them has no room between the main controls and the ring. */
private fun arc(count: Int, g: SecondaryGeometry): List<Offset>? {
    // At least one touch square apart, so that the squares don't overlap.
    val pitch = max(g.width, g.touchSize)
    val xs = List(count) { index -> (index - (count - 1) / 2f) * pitch }
    if (xs.any { highest(it, g) > lowest(it, g) + EPSILON }) return null
    val outerX = abs(xs.first())
    val outerY = (highest(outerX, g) + lowest(outerX, g)) / 2
    return xs.map { x ->
        val drop = if (outerX > 0f) g.arcDrop * (1 - abs(x) / outerX) else 0f
        // Not coerceIn: within EPSILON the limits may be the wrong way round.
        Offset(x, max(min(outerY + drop, lowest(x, g)), highest(x, g)))
    }
}

/** The highest center at [x]: the touch square ends below every main control it lies under. */
private fun highest(x: Float, g: SecondaryGeometry): Float {
    val touchHalf = g.touchSize / 2
    fun below(controlX: Float, halfWidth: Float, halfHeight: Float) =
        if (abs(x - controlX) < touchHalf + halfWidth) halfHeight + touchHalf else 0f
    return maxOf(
        below(0f, g.playHalf, g.playHalf),
        below(-g.skipCenterX, g.skipHalfWidth, g.skipHalfHeight),
        below(g.skipCenterX, g.skipHalfWidth, g.skipHalfHeight),
    )
}

/** The lowest center at [x]: the button's outer half circle touches the ring's inner edge, or its lower edge [SecondaryGeometry.bottom]. */
private fun lowest(x: Float, g: SecondaryGeometry): Float {
    val capRadius = g.height / 2
    val capX = abs(x) + g.width / 2 - capRadius
    val reach = g.ringRadius - capRadius
    val insideRing = sqrt((reach * reach - capX * capX).coerceAtLeast(0f))
    return min(insideRing, g.bottom - capRadius)
}

private const val EPSILON = 0.5f
