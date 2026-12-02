package de.kleinabersmart.earloft.core.data.spoken

import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The book or episode that is playing right now on this device, as far as the player says (playing or buffering with play
 * requested). The device sync leaves its state alone meanwhile (`sync_konzept.md` 2.5, review6 X27): the player writes it every 15 s,
 * so a foreign state would show up in lists for a moment and then be overwritten.
 */
@Singleton
class PlayingBook @Inject constructor() {
    private val current = AtomicLong(NONE)

    /** [bookId] is the one playing now, `null` if none is. */
    fun set(bookId: Long?) = current.set(bookId ?: NONE)

    fun isPlaying(bookId: Long): Boolean = current.get() == bookId

    private companion object {
        const val NONE = Long.MIN_VALUE
    }
}
