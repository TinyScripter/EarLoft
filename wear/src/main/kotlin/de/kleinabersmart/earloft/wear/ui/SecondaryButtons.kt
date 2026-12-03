package de.kleinabersmart.earloft.wear.ui

import androidx.compose.ui.geometry.Offset
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The fixed parts of the now playing view the small buttons below play/pause must respect, in pixels relative to the screen
 * center (y downward). The view is circular on every watch (round cover, ring), so the buttons always stay inside the cover circle,
 * whatever the configuration says about the screen: the emulator images report even round watches as `notround`.
 *
 * @param coverRadius radius of the cover; the progress ring lies outside it
 * @param badgeRadius the sleep timer's remaining time below the buttons must stay inside this radius (inside the ring)
 * @param playHalf half the size of play/pause, which sits in the center
 * @param skipCenterX horizontal distance of the skip buttons' centers from the center
 * @param skipHalf half the size of the skip buttons
 * @param rowGap a straight row starts this far below play/pause
 * @param spacing space between two neighbouring buttons
 * @param clearance at least this much air to play/pause and the skip buttons
 * @param maxSize size of the buttons where they fit; they only get smaller down to [minSize] in steps of [sizeStep]
 */
internal data class SecondaryGeometry(
    val coverRadius: Float,
    val badgeRadius: Float,
    val playHalf: Float,
    val skipCenterX: Float,
    val skipHalf: Float,
    val rowGap: Float,
    val spacing: Float,
    val clearance: Float,
    val maxSize: Float,
    val minSize: Float,
    val sizeStep: Float,
)

/**
 * Where the small buttons go: their [size] and [centers] relative to the screen center, from left to right. [badgeBelow]: the
 * remaining time of the sleep timer fits centered below them, starting at [badgeTop]; otherwise the sleep timer button shows it.
 */
internal data class SecondaryPlacement(val size: Float, val centers: List<Offset>, val badgeBelow: Boolean, val badgeTop: Float)

/**
 * A straight row below play/pause as long as every button lies inside the cover circle (large watches, fewer buttons). Otherwise
 * (small round watches, e.g. 192 dp with three buttons) the buttons stand on an arc around the screen center, touching the cover's edge
 * and symmetric to the vertical axis, so that none reaches into the ring; they only get smaller if the outer ones would otherwise touch
 * the skip buttons.
 *
 * @param badgeHeight height of the sleep timer's remaining time, 0 without a timer
 * @param badgeWidth its width
 */
internal fun placeSecondaryButtons(count: Int, geometry: SecondaryGeometry, badgeHeight: Float = 0f, badgeWidth: Float = 0f): SecondaryPlacement {
    val g = geometry
    val placement = straightRow(count, g.maxSize, g).takeIf { it.all { c -> inside(c, g.maxSize, g) } }
        ?.let { g.maxSize to it }
        ?: arcSizes(g).firstNotNullOfOrNull { size -> arc(count, size, g)?.takeIf { it.all { c -> clear(c, size, g) } }?.let { size to it } }
        // Nothing fits without touching: the smallest arc still stays inside the cover.
        ?: (g.minSize to (arc(count, g.minSize, g) ?: straightRow(count, g.minSize, g)))
    val (size, centers) = placement
    val badgeTop = centers.maxOfOrNull { it.y + size / 2 } ?: (g.playHalf + g.rowGap)
    val badgeBelow = hypot(badgeWidth / 2, badgeTop + badgeHeight) <= g.badgeRadius
    return SecondaryPlacement(size, centers, badgeBelow, badgeTop)
}

private fun straightRow(count: Int, size: Float, g: SecondaryGeometry): List<Offset> {
    val y = g.playHalf + g.rowGap + size / 2
    return List(count) { index -> Offset((index - (count - 1) / 2f) * (size + g.spacing), y) }
}

/** Centers on an arc whose buttons touch the cover's edge, [size] + spacing apart; `null` if the arc is too small for that. */
private fun arc(count: Int, size: Float, g: SecondaryGeometry): List<Offset>? {
    val radius = g.coverRadius - size / 2
    val chord = size + g.spacing
    if (radius <= 0f || chord > 2 * radius) return null
    val step = 2 * asin(chord / (2 * radius))
    return List(count) { index ->
        val angle = (index - (count - 1) / 2f) * step
        Offset(radius * sin(angle), radius * cos(angle))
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

private const val EPSILON = 0.5f
