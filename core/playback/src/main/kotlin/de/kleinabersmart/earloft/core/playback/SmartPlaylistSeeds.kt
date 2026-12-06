package de.kleinabersmart.earloft.core.playback

import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * The random order a dynamic playlist was last listed in for Android Auto (concept 7.1): a tap on one of its songs plays the list
 * as shown, starting there. Opening the folder (its first page) mixes anew; the pages after it keep the order, so a song neither
 * shows twice nor goes missing between pages. A voice command doesn't play a listing and always gets a new order.
 */
internal class SmartPlaylistSeeds(private val random: Random = Random) {
    private val seeds = ConcurrentHashMap<Long, Long>()

    /** The seed to list [id] with; [firstPage]: the folder is being opened (again), not paged through. */
    fun listing(id: Long, firstPage: Boolean): Long =
        if (firstPage) random.nextLong().also { seeds[id] = it } else seeds.getOrPut(id) { random.nextLong() }

    /** The seed to play [id] with: as last listed ([asListed]), otherwise a new one. */
    fun playing(id: Long, asListed: Boolean): Long = (if (asListed) seeds[id] else null) ?: random.nextLong()
}
