package de.kleinabersmart.earloft.wear.ui

import android.graphics.Bitmap
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.get
import androidx.core.graphics.scale
import kotlin.math.pow

/**
 * Text needs this contrast against the cover behind it (WCAG AA for small text, Core app quality `Visual_Contrast`, W1).
 */
internal const val MIN_TEXT_CONTRAST = 4.5f

/** The cover is always darkened at least this much, so that it reads as a background. */
internal const val MIN_COVER_DIM = 0.3f

/** Even a white cover stays recognizable as an image. */
internal const val MAX_COVER_DIM = 0.85f

/**
 * How much to darken the cover (0 = not at all, 1 = black) so that text of relative luminance [textLuminance] keeps
 * [MIN_TEXT_CONTRAST] against the brightest part of the cover behind it ([coverLuminance]). Darkening scales the sRGB
 * channels: the factor is the ratio of the two luminances converted back to sRGB values (exact for grays).
 */
internal fun coverDimFor(coverLuminance: Float, textLuminance: Float): Float {
    val maxBackground = (textLuminance + 0.05f) / MIN_TEXT_CONTRAST - 0.05f
    if (maxBackground <= 0f) return MAX_COVER_DIM
    if (coverLuminance <= 0f) return MIN_COVER_DIM
    val factor = (srgbValue(maxBackground) / srgbValue(coverLuminance)).coerceAtMost(1f)
    return (1f - factor).coerceIn(MIN_COVER_DIM, MAX_COVER_DIM)
}

/** The sRGB value (0..1) of a gray with relative luminance [luminance]: the inverse of the sRGB transfer function. */
private fun srgbValue(luminance: Float): Float =
    if (luminance <= 0.0031308f) luminance * 12.92f else 1.055f * luminance.pow(1f / 2.4f) - 0.055f

/**
 * The relative luminance of the bright parts of the cover where the title lines lie (the band above the controls) or the translucent
 * small buttons (the band below them), whichever is brighter. The radial fade to black has not started there yet or is weak. The
 * scaled-down image stands in for the blur; a high percentile instead of the maximum, so that a single bright pixel does not darken
 * the whole cover.
 */
internal fun brightestBandLuminance(cover: Bitmap): Float {
    val source = if (cover.config == Bitmap.Config.HARDWARE) cover.copy(Bitmap.Config.ARGB_8888, false) else cover
    val small = source.scale(SAMPLE_SIZE, SAMPLE_SIZE)
    val luminance = maxOf(
        bandLuminance(small, TEXT_BAND_TOP, TEXT_BAND_BOTTOM),
        bandLuminance(small, BUTTON_BAND_TOP, BUTTON_BAND_BOTTOM),
    )
    if (small !== source) small.recycle()
    if (source !== cover) source.recycle()
    return luminance
}

private fun bandLuminance(small: Bitmap, topFraction: Float, bottomFraction: Float): Float {
    val left = (SAMPLE_SIZE * BAND_SIDE).toInt()
    val luminances = buildList {
        for (y in (SAMPLE_SIZE * topFraction).toInt() until (SAMPLE_SIZE * bottomFraction).toInt()) {
            for (x in left until SAMPLE_SIZE - left) add(ColorUtils.calculateLuminance(small[x, y]).toFloat())
        }
    }.sorted()
    return luminances[((luminances.size - 1) * BRIGHT_PERCENTILE).toInt()]
}

private const val SAMPLE_SIZE = 40

/** The title lines between the clock and play/pause, as fractions of the cover (it fills the circle inside the ring). */
private const val TEXT_BAND_TOP = 0.12f
private const val TEXT_BAND_BOTTOM = 0.45f

/** The small buttons below the controls. */
private const val BUTTON_BAND_TOP = 0.68f
private const val BUTTON_BAND_BOTTOM = 0.9f
private const val BAND_SIDE = 0.15f
private const val BRIGHT_PERCENTILE = 0.95f
