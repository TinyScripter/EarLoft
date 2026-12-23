package de.kleinabersmart.earloft.core.playback.waveform

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import kotlin.math.abs

/** Decodes a whole song as fast as the device can and reduces it to a [Waveform]. */
internal class WaveformDecoder @Inject constructor() {
    /**
     * [open] gives the extractor the song. `null` without a readable audio track. Blocks the calling thread for the whole song, but stops soon after the coroutine is
     * cancelled. Throws what the platform decoder throws for broken files.
     */
    suspend fun decode(open: MediaExtractor.() -> Unit): Waveform? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.open()
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).mime?.startsWith("audio/") == true }
                ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(format.mime ?: return null)
            codec.configure(format, null, null, 0)
            codec.start()
            return read(extractor, codec)
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    private suspend fun read(extractor: MediaExtractor, codec: MediaCodec): Waveform? {
        val builder = WaveformBuilder()
        val info = MediaCodec.BufferInfo()
        var samples = PcmSamples(codec.outputFormat)
        var inputDone = false
        var waits = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!inputDone) inputDone = feed(extractor, codec)
            val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                samples = PcmSamples(codec.outputFormat)
            } else if (index >= 0) {
                waits = 0
                if (info.size > 0) codec.getOutputBuffer(index)?.let { samples.addTo(builder, it, info) }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return builder.build()
            } else if (++waits > MAX_WAITS) {
                throw IllegalStateException("The decoder doesn't answer")
            }
        }
    }

    /** Hands the codec as much as it takes right now; `true` once the file is at its end. */
    private fun feed(extractor: MediaExtractor, codec: MediaCodec): Boolean {
        while (true) {
            val index = codec.dequeueInputBuffer(0)
            if (index < 0) return false
            val size = codec.getInputBuffer(index)?.let { extractor.readSampleData(it, 0) } ?: -1
            if (size < 0) {
                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                return true
            }
            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
            extractor.advance()
        }
    }

    /** Reads the interleaved samples of the codec's output [format]. */
    private class PcmSamples(format: MediaFormat) {
        private val channels = format.intOr(MediaFormat.KEY_CHANNEL_COUNT, 2).coerceAtLeast(1)
        private val encoding = format.intOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        private var shorts = ShortArray(0)
        private var floats = FloatArray(0)

        fun addTo(builder: WaveformBuilder, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            buffer.position(info.offset).limit(info.offset + info.size)
            buffer.order(ByteOrder.nativeOrder())
            when (encoding) {
                AudioFormat.ENCODING_PCM_16BIT -> {
                    val count = info.size / Short.SIZE_BYTES
                    if (shorts.size < count) shorts = ShortArray(count)
                    buffer.asShortBuffer().get(shorts, 0, count)
                    addFrames(builder, count) { abs(shorts[it].toInt()) / 32_768f }
                }
                AudioFormat.ENCODING_PCM_FLOAT -> {
                    val count = info.size / Float.SIZE_BYTES
                    if (floats.size < count) floats = FloatArray(count)
                    buffer.asFloatBuffer().get(floats, 0, count)
                    addFrames(builder, count) { abs(floats[it]) }
                }
                else -> throw IllegalStateException("Unsupported PCM encoding $encoding")
            }
        }

        private inline fun addFrames(builder: WaveformBuilder, count: Int, amplitude: (Int) -> Float) {
            var index = 0
            while (index + channels <= count) {
                var loudest = 0f
                repeat(channels) { loudest = maxOf(loudest, amplitude(index++)) }
                builder.add(loudest)
            }
        }
    }

    private companion object {
        const val TIMEOUT_US = 5_000L

        /** In a row without output, together 10 s: a broken file must not keep the decoder busy while the player is open. */
        const val MAX_WAITS = 2_000

        val MediaFormat.mime: String? get() = getString(MediaFormat.KEY_MIME)

        fun MediaFormat.intOr(key: String, default: Int): Int = if (containsKey(key)) getInteger(key) else default
    }
}
