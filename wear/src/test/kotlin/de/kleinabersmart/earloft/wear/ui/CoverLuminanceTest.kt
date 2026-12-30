package de.kleinabersmart.earloft.wear.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Bright parts count behind the title lines and behind the translucent small buttons, not elsewhere. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
// Really draws and scales the bitmaps.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverLuminanceTest {

    /** A black cover that is white between the fractions [from] and [to] of its height. */
    private fun cover(from: Float, to: Float): Bitmap {
        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLACK)
        canvas.drawRect(0f, 200 * from, 200f, 200 * to, Paint().apply { color = Color.WHITE })
        return bitmap
    }

    @Test
    fun `a cover that is bright behind the title lines counts as bright`() {
        assertTrue(brightestBandLuminance(cover(0f, 0.45f)) > 0.9f)
    }

    @Test
    fun `a cover that is bright only behind the small buttons counts as bright`() {
        assertTrue(brightestBandLuminance(cover(0.65f, 1f)) > 0.9f)
    }

    @Test
    fun `a bright stripe behind the main controls does not matter`() {
        assertTrue(brightestBandLuminance(cover(0.5f, 0.62f)) < 0.1f)
    }
}
