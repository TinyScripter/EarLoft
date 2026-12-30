package de.kleinabersmart.earloft.wear.ui

import android.graphics.Bitmap
import androidx.core.graphics.scale

/** Side length of the covers behind the now playing view and the playback tile. */
internal const val COVER_SIZE_PX = 400

/** Episode images come with up to 800 px; the watch shows them blurred in the background, as large as album covers. */
internal fun Bitmap.scaledTo(maxPx: Int): Bitmap {
    val longest = maxOf(width, height)
    if (longest <= maxPx) return this
    val factor = maxPx.toFloat() / longest
    return scale((width * factor).toInt().coerceAtLeast(1), (height * factor).toInt().coerceAtLeast(1))
}
