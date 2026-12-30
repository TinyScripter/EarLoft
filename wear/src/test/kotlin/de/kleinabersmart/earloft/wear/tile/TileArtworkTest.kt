package de.kleinabersmart.earloft.wear.tile

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** The blur of the tile's cover. */
class TileArtworkTest {

    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()

    @Test
    fun `a plain image stays as it is, up to the edges`() {
        val image = IntArray(16) { 0xFF336699.toInt() }
        assertArrayEquals(image, averaged(image, size = 4))
    }

    @Test
    fun `a single pixel spreads to its neighbors`() {
        val image = IntArray(25) { black }.also { it[12] = white }
        val result = averaged(image, size = 5)
        val gray = 0xFF1C1C1C.toInt()
        assertEquals(gray, result[12])
        assertEquals(gray, result[6])
        assertEquals(black, result[0])
    }
}
