package de.kleinabersmart.earloft.core.playback.waveform

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WaveformBuilderTest {

    @Test
    fun `each section holds its highest sample and its average loudness`() {
        val builder = WaveformBuilder(blockFrames = 2)
        listOf(0.6f, 0.8f, 0f, 0f, 1f, 0f, 0.5f, 0.5f).forEach(builder::add)

        val waveform = builder.build(sections = 2)!!

        assertArrayEquals(floatArrayOf(0.8f, 1f), waveform.peaks, 1e-4f)
        // sqrt((0.36 + 0.64) / 4) and sqrt((1 + 0.25 + 0.25) / 4)
        assertArrayEquals(floatArrayOf(0.5f, 0.6124f), waveform.rms, 1e-4f)
    }

    @Test
    fun `a song shorter than the sections still fills all of them`() {
        val builder = WaveformBuilder(blockFrames = 1)
        builder.add(0.25f)
        builder.add(1f)

        assertArrayEquals(floatArrayOf(0.25f, 0.25f, 1f, 1f), builder.build(sections = 4)!!.peaks, 1e-4f)
    }

    @Test
    fun `the last incomplete block counts`() {
        val builder = WaveformBuilder(blockFrames = 4)
        repeat(4) { builder.add(0f) }
        builder.add(0.5f)

        val waveform = builder.build(sections = 2)!!

        assertEquals(0.5f, waveform.peaks[1], 1e-4f)
        assertEquals(0.5f, waveform.rms[1], 1e-4f)
    }

    @Test
    fun `without samples there is no waveform`() {
        assertNull(WaveformBuilder().build())
    }
}
