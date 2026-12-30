package de.kleinabersmart.earloft.wear.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** Bright covers are darkened until the title lines keep 4.5:1 (W1). */
class CoverDimTest {

    /** WCAG relative luminance of an sRGB gray of [value] (0..1). */
    private fun grayLuminance(value: Float): Float =
        if (value <= 0.03928f) value / 12.92f else ((value + 0.055f) / 1.055f).pow(2.4f)

    private fun contrast(text: Float, background: Float) = (text + 0.05f) / (background + 0.05f)

    @Test
    fun `a dark cover keeps the usual darkening`() {
        assertEquals(MIN_COVER_DIM, coverDimFor(coverLuminance = 0.05f, textLuminance = 1f), 0f)
    }

    @Test
    fun `white text keeps 4_5 to 1 on a white cover`() {
        val dim = coverDimFor(coverLuminance = 1f, textLuminance = 1f)
        assertTrue("dim $dim", dim > MIN_COVER_DIM)
        val background = grayLuminance(1f - dim)
        assertTrue("contrast ${contrast(1f, background)}", contrast(1f, background) >= MIN_TEXT_CONTRAST)
    }

    @Test
    fun `accent colored text on a light gray cover keeps 4_5 to 1`() {
        // Primary of a dark scheme (tone 80) has a luminance of about 0.55; the cover a light gray.
        val cover = grayLuminance(0.8f)
        val dim = coverDimFor(coverLuminance = cover, textLuminance = 0.55f)
        val background = grayLuminance(0.8f * (1f - dim))
        assertTrue("contrast ${contrast(0.55f, background)}", contrast(0.55f, background) >= MIN_TEXT_CONTRAST)
    }

    @Test
    fun `white icons on a translucent small button keep 3 to 1 on a white cover`() {
        // Accent colors darken further, white text is the brightest case.
        val cover = 1f - coverDimFor(coverLuminance = 1f, textLuminance = 1f)
        val button = grayLuminance(cover * (1f - PILL_ALPHA) + PILL_ALPHA)
        assertTrue("contrast ${contrast(1f, button)}", contrast(1f, button) >= 3f)
    }

    @Test
    fun `the darkening never hides the cover completely`() {
        assertEquals(MAX_COVER_DIM, coverDimFor(coverLuminance = 1f, textLuminance = 0.01f), 0f)
    }
}
