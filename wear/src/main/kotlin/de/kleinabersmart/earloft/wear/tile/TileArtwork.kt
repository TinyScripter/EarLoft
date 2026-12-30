package de.kleinabersmart.earloft.wear.tile

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.os.SystemClock
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.repository.AlbumColorRepository
import de.kleinabersmart.earloft.core.data.repository.ArtworkRepository
import de.kleinabersmart.earloft.core.data.repository.seedColorOf
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import de.kleinabersmart.earloft.wear.ui.COVER_SIZE_PX
import de.kleinabersmart.earloft.wear.ui.brightestBandLuminance
import de.kleinabersmart.earloft.wear.ui.coverDimFor
import de.kleinabersmart.earloft.wear.ui.scaledTo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min
import kotlin.math.roundToInt

/** The darkened [background] (JPEG, square, [sizePx]) and the accent color of an album or book; each `null` if there is none. */
internal class TileImage(val background: ByteArray?, val sizePx: Int, val seedColor: Int?)

/** Prepares the cover for the tile; the last one is kept, because every play or pause draws the tile anew. */
@Singleton
internal class TileArtwork @Inject constructor(
    private val artwork: ArtworkRepository,
    private val albumColors: AlbumColorRepository,
    private val bookCovers: BookCovers,
    @ApplicationScope scope: CoroutineScope,
) {
    private data class Key(val albumId: Long?, val bookId: Long?)

    private val images = PatientLoader(scope, SystemClock::elapsedRealtime, ::load)

    /** `null` without a cover, or if it isn't there in time; [onLate] is called if it still comes. */
    suspend fun of(playback: TilePlayback, onLate: () -> Unit): TileImage? =
        images.get(Key(playback.albumId.takeIf { playback.bookId == null }, playback.bookId), onLate)

    private suspend fun load(key: Key): TileImage? {
        val cover = when {
            key.bookId != null -> withContext(Dispatchers.Default) { bookCovers.cover(key.bookId)?.scaledTo(COVER_SIZE_PX) }
            key.albumId != null -> withContext(Dispatchers.IO) { artwork.albumCover(key.albumId, COVER_SIZE_PX) }
            else -> null
        } ?: return null
        return withContext(Dispatchers.Default) {
            val seed = if (key.bookId != null) seedColorOf(cover) else key.albumId?.let { albumColors.seedColorNow(it) }
            TileImage(darkened(cover), IMAGE_SIZE_PX, seed)
        }
    }

    /** The middle square of [cover], soft like in the now playing view and dark enough for white text on it. */
    private fun darkened(cover: Bitmap): ByteArray {
        val source = if (cover.config == Bitmap.Config.HARDWARE) cover.copy(Bitmap.Config.ARGB_8888, false) else cover
        val side = min(source.width, source.height)
        val square = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
        // The renderer can't blur. Small first: a narrow blur is enough then, and it hides the pixels when enlarged again.
        val soft = blurred(square.scale(SOFT_SIZE_PX, SOFT_SIZE_PX))
        val result = createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX)
        val dim = coverDimFor(brightestBandLuminance(soft), textLuminance = 1f)
        with(Canvas(result)) {
            drawBitmap(soft, null, Rect(0, 0, IMAGE_SIZE_PX, IMAGE_SIZE_PX), Paint(Paint.FILTER_BITMAP_FLAG))
            drawColor(Color.argb((dim * 255).roundToInt(), 0, 0, 0))
            // Soft to black toward the edge, as in the now playing view.
            val radius = IMAGE_SIZE_PX / 2f
            val fade = RadialGradient(
                radius, radius, radius, intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.BLACK), floatArrayOf(0f, FADE_START, 1f), Shader.TileMode.CLAMP,
            )
            drawPaint(Paint().apply { shader = fade })
        }
        return ByteArrayOutputStream().also { result.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
    }

    /** [image] with each pixel averaged with its neighbors, twice. */
    private fun blurred(image: Bitmap): Bitmap {
        val size = image.width
        var pixels = IntArray(size * size).also { image.getPixels(it, 0, size, 0, 0, size, size) }
        repeat(2) { pixels = averaged(pixels, size) }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    private companion object {
        const val IMAGE_SIZE_PX = 240
        const val SOFT_SIZE_PX = 80
        const val JPEG_QUALITY = 85

        /** From here on (share of the radius) the cover fades to black. */
        const val FADE_START = 0.7f
    }
}

/** The opaque [pixels] of a square image, each replaced by the average of the 3 × 3 pixels around it. */
internal fun averaged(pixels: IntArray, size: Int): IntArray = IntArray(pixels.size) { index ->
    var red = 0
    var green = 0
    var blue = 0
    for (dy in -1..1) {
        for (dx in -1..1) {
            val x = (index % size + dx).coerceIn(0, size - 1)
            val y = (index / size + dy).coerceIn(0, size - 1)
            val pixel = pixels[y * size + x]
            red += pixel shr 16 and 0xFF
            green += pixel shr 8 and 0xFF
            blue += pixel and 0xFF
        }
    }
    0xFF shl 24 or (red / 9 shl 16) or (green / 9 shl 8) or blue / 9
}
