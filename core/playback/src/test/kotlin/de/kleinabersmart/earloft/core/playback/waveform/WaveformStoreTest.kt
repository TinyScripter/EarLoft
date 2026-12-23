package de.kleinabersmart.earloft.core.playback.waveform

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Robolectric only for the log. */
@RunWith(RobolectricTestRunner::class)
class WaveformStoreTest {

    @get:Rule val temporary = TemporaryFolder()

    private val folder by lazy { File(temporary.root, "waveforms") }

    @Test
    fun `a stored waveform comes back, also a quiet one`() {
        val waveform = Waveform(
            peaks = FloatArray(Waveform.SECTIONS) { it / (Waveform.SECTIONS - 1f) },
            rms = FloatArray(Waveform.SECTIONS) { it / 100_000f },
        )
        WaveformStore({ folder }).write("song", waveform)

        val read = WaveformStore({ folder }).read("song")!!
        assertArrayEquals(waveform.peaks, read.peaks, 0.00002f)
        assertArrayEquals(waveform.rms, read.rms, 0.00002f)
        assertNull(WaveformStore({ folder }).read("another song"))
    }

    @Test
    fun `a damaged file counts as missing`() {
        val store = WaveformStore({ folder })
        store.write("song", flat())
        folder.listFiles()!!.single().writeBytes(byteArrayOf(1, 2, 3))

        assertNull(store.read("song"))
    }

    @Test
    fun `the oldest are deleted once there are too many`() {
        val store = WaveformStore({ folder }, maxFiles = 4)
        for (number in 1..5) {
            // The files of one test run have the same time otherwise.
            folder.listFiles()?.forEach { it.setLastModified(it.lastModified() - 10_000) }
            store.write("song $number", flat())
        }

        assertEquals(3, folder.listFiles()!!.size)
        assertNull(store.read("song 1"))
        assertNull(store.read("song 2"))
        assertNotNull(store.read("song 5"))
    }

    private fun flat() = Waveform(FloatArray(Waveform.SECTIONS) { 0.5f }, FloatArray(Waveform.SECTIONS) { 0.25f })
}
