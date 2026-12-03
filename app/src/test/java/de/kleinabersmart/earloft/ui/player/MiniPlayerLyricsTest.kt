package de.kleinabersmart.earloft.ui.player

import de.kleinabersmart.earloft.core.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MiniPlayerLyricsTest {

    private val lines = listOf(
        LyricLine(2_000, "First line"),
        LyricLine(5_000, "  Second line  "),
        LyricLine(9_000, ""),
        LyricLine(12_000, "After the solo"),
    )

    @Test
    fun `before the first line there is none, so the artist shows`() {
        assertNull(currentLyricLine(lines, 0))
        assertNull(currentLyricLine(lines, 1_999))
    }

    @Test
    fun `the line whose start has passed is shown, trimmed`() {
        assertEquals("First line", currentLyricLine(lines, 2_000))
        assertEquals("Second line", currentLyricLine(lines, 8_999))
        assertEquals("After the solo", currentLyricLine(lines, 60_000))
    }

    @Test
    fun `an empty line marks an instrumental part without text`() {
        assertNull(currentLyricLine(lines, 10_000))
        assertNull(currentLyricLine(emptyList(), 10_000))
    }
}
