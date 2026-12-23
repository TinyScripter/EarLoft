package de.kleinabersmart.earloft.core.playback.waveform

import kotlin.math.sqrt

/**
 * Loudness of a song over its length: equally long sections, each with its highest sample ([peaks]) and its average
 * loudness ([rms]), both 0..1 of full scale. Not to be modified.
 */
class Waveform(val peaks: FloatArray, val rms: FloatArray) {
    init {
        require(peaks.size == rms.size) { "${peaks.size} peaks, ${rms.size} averages" }
    }

    val size: Int get() = peaks.size

    companion object {
        /** Fine enough for the full width of a phone; the seek bar combines sections where it has less room. */
        const val SECTIONS = 400
    }
}

/** What the seek bar knows about the current song. */
sealed interface WaveformState {
    /** Being computed. */
    data object Loading : WaveformState

    /** Not on the device or not decodable. */
    data object Unavailable : WaveformState

    data class Ready(val waveform: Waveform) : WaveformState
}

/**
 * Collects the samples of a song in short blocks and only divides them into sections at the end: the length a file states is
 * often wrong (MP3 with variable bitrate).
 */
internal class WaveformBuilder(private val blockFrames: Int = BLOCK_FRAMES) {
    private var blockPeaks = FloatArray(INITIAL_BLOCKS)
    private var blockSquares = FloatArray(INITIAL_BLOCKS)
    private var blocks = 0

    private var frames = 0
    private var peak = 0f
    private var squares = 0.0

    /** One frame: the loudest of its channels, 0..1. */
    fun add(amplitude: Float) {
        if (amplitude > peak) peak = amplitude
        squares += amplitude * amplitude
        if (++frames == blockFrames) closeBlock()
    }

    /** `null` if there were no samples. */
    fun build(sections: Int = Waveform.SECTIONS): Waveform? {
        if (frames > 0) closeBlock()
        if (blocks == 0) return null
        val peaks = FloatArray(sections)
        val rms = FloatArray(sections)
        for (section in 0 until sections) {
            val from = (section.toLong() * blocks / sections).toInt()
            // Songs shorter than one block per section repeat blocks.
            val to = ((section + 1L) * blocks / sections).toInt().coerceAtLeast(from + 1)
            var sum = 0f
            for (block in from until to) {
                peaks[section] = maxOf(peaks[section], blockPeaks[block])
                sum += blockSquares[block]
            }
            rms[section] = sqrt(sum / (to - from))
        }
        return Waveform(peaks, rms)
    }

    private fun closeBlock() {
        if (blocks == blockPeaks.size) {
            blockPeaks = blockPeaks.copyOf(blocks * 2)
            blockSquares = blockSquares.copyOf(blocks * 2)
        }
        blockPeaks[blocks] = peak.coerceAtMost(1f)
        blockSquares[blocks] = (squares / frames).toFloat().coerceAtMost(1f)
        blocks++
        frames = 0
        peak = 0f
        squares = 0.0
    }

    private companion object {
        /** About 23 ms at 44.1 kHz. */
        const val BLOCK_FRAMES = 1024
        const val INITIAL_BLOCKS = 16_384
    }
}
