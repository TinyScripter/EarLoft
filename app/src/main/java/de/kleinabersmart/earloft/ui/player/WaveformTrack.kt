package de.kleinabersmart.earloft.ui.player

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.playback.waveform.SeekBarStyle
import de.kleinabersmart.earloft.core.playback.waveform.Waveform
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** As high as the handle of the plain slider, so nothing moves when the style or the song changes. */
private val TrackHeight = 44.dp

private val BarWidth = 3.dp
private val BarGap = 2.dp
private val LineStep = 1.dp

/** The bars stand on this part of the height, their reflection hangs below. */
private const val BARS_SHARE = 0.72f
private const val FAINT_ALPHA = 0.4f

/**
 * Track of the seek bar that shows the song's loudness, as [SeekBarStyle.BARS] or [SeekBarStyle.WAVEFORM]. Without [waveform]
 * (still being computed) a flat line from which it grows.
 *
 * [progress] (0..1) is only read while drawing.
 */
@Composable
internal fun WaveformTrack(waveform: Waveform?, style: SeekBarStyle, progress: () -> Float, modifier: Modifier = Modifier) {
    val growth by animateFloatAsState(
        targetValue = if (waveform == null) 0f else 1f,
        animationSpec = tween(durationMillis = 450, easing = FastOutSlowInEasing),
        label = "waveformGrowth",
    )
    val played = MaterialTheme.colorScheme.primary
    val rest = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    Spacer(
        modifier
            .fillMaxWidth()
            .height(TrackHeight)
            .drawWithCache {
                val shape = when (style) {
                    SeekBarStyle.WAVEFORM -> outline(size, waveform, growth, LineStep.toPx())
                    else -> bars(size, waveform, growth, BarWidth.toPx(), BarGap.toPx())
                }
                onDrawBehind {
                    val x = size.width * progress().coerceIn(0f, 1f)
                    clipRect(right = x) { drawShape(shape, played) }
                    clipRect(left = x) { drawShape(shape, rest) }
                }
            },
    )
}

/** [faint] is drawn see-through: the reflection of the bars or the peaks around the average loudness. */
private class TrackShape(val solid: Path, val faint: Path)

private fun DrawScope.drawShape(shape: TrackShape, color: Color) {
    // The alpha of the color still applies on top.
    drawPath(shape.faint, color, alpha = FAINT_ALPHA)
    drawPath(shape.solid, color)
}

private fun bars(size: Size, waveform: Waveform?, growth: Float, width: Float, gap: Float): TrackShape {
    val count = ((size.width + gap) / (width + gap)).toInt().coerceAtLeast(1)
    val levels = levels(waveform?.rms, count)
    // The leftover goes into the gaps, so the last bar ends at the edge.
    val step = if (count > 1) (size.width - width) / (count - 1) else 0f
    val base = size.height * BARS_SHARE
    val radius = CornerRadius(width / 2)
    val solid = Path()
    val faint = Path()
    for (index in 0 until count) {
        val x = index * step
        val height = maxOf(base * levels[index] * growth, width)
        solid.addRoundRect(RoundRect(Rect(x, base - height, x + width, base), radius))
        val reflection = maxOf((size.height - base) * levels[index] * growth, width / 2)
        val top = base + gap / 2
        faint.addRoundRect(RoundRect(Rect(x, top, x + width, minOf(top + reflection, size.height)), radius))
    }
    return TrackShape(solid, faint)
}

private fun outline(size: Size, waveform: Waveform?, growth: Float, step: Float): TrackShape {
    val count = (size.width / step).toInt().coerceAtLeast(2)
    val middle = size.height / 2
    fun mirrored(values: FloatArray): Path = Path().apply {
        fun half(index: Int) = maxOf(middle * values[index] * growth, step / 2)
        fun x(index: Int) = size.width * index / (count - 1)
        moveTo(0f, middle - half(0))
        for (index in 1 until count) lineTo(x(index), middle - half(index))
        for (index in count - 1 downTo 0) lineTo(x(index), middle + half(index))
        close()
    }
    val average = levels(waveform?.rms, count, scale = AVERAGE_SHARE)
    val peaks = levels(waveform?.peaks, count)
    return TrackShape(solid = mirrored(average), faint = mirrored(peaks))
}

/** The average loudness fills at most this part of the outline, the peaks reach further. */
private const val AVERAGE_SHARE = 0.7f

/** Spreads the levels: most songs are loud nearly throughout and would look like a block. */
private const val CONTRAST = 1.6f

/** [values] reduced to [count] levels relative to the loudest level, at most [scale]; all 0 without values. */
private fun levels(values: FloatArray?, count: Int, scale: Float = 1f): FloatArray {
    if (values == null) return FloatArray(count)
    val levels = FloatArray(count) { index ->
        val from = index * values.size / count
        val to = ((index + 1) * values.size / count).coerceIn(from + 1, values.size)
        var squares = 0f
        for (position in from until to) squares += values[position] * values[position]
        sqrt(squares / (to - from))
    }
    val loudest = levels.max()
    if (loudest > 0f) for (index in levels.indices) levels[index] = (levels[index] / loudest).pow(CONTRAST) * scale
    return levels
}

@Preview(showBackground = true, widthDp = 400)
@Composable
private fun WaveformTrackPreview() {
    val rms = FloatArray(Waveform.SECTIONS) { abs(sin(it * PI / 90)).toFloat() * 0.5f + (it * 37 % 11) / 30f }
    val waveform = Waveform(peaks = FloatArray(rms.size) { (rms[it] * 1.3f).coerceAtMost(1f) }, rms = rms)
    EarLoftTheme {
        Surface {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                WaveformTrack(waveform, SeekBarStyle.BARS, progress = { 0.4f })
                WaveformTrack(waveform, SeekBarStyle.WAVEFORM, progress = { 0.4f })
            }
        }
    }
}
