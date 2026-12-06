package de.kleinabersmart.earloft.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.random.Random

class SmartPlaylistSeedsTest {
    private val seeds = SmartPlaylistSeeds(Random(7))

    @Test
    fun `the pages after the first keep the order the folder was opened with`() {
        val opened = seeds.listing(1, firstPage = true)
        assertEquals(opened, seeds.listing(1, firstPage = false))
        assertEquals(opened, seeds.listing(1, firstPage = false))
        assertEquals(opened, seeds.playing(1, asListed = true))
    }

    @Test
    fun `opening the folder again mixes anew`() {
        val first = seeds.listing(1, firstPage = true)
        val second = seeds.listing(1, firstPage = true)
        assertNotEquals(first, second)
        assertEquals(second, seeds.playing(1, asListed = true))
    }

    @Test
    fun `a voice command gets a new order and leaves the listed one alone`() {
        val listed = seeds.listing(1, firstPage = true)
        assertNotEquals(listed, seeds.playing(1, asListed = false))
        assertEquals(listed, seeds.playing(1, asListed = true))
    }

    @Test
    fun `each playlist keeps its own order`() {
        val one = seeds.listing(1, firstPage = true)
        val two = seeds.listing(2, firstPage = true)
        assertEquals(one, seeds.listing(1, firstPage = false))
        assertEquals(two, seeds.listing(2, firstPage = false))
    }

    @Test
    fun `a later page without an opened folder still pages through one order`() {
        val page = seeds.listing(3, firstPage = false)
        assertEquals(page, seeds.listing(3, firstPage = false))
    }
}
