package de.kleinabersmart.earloft.cast

import de.kleinabersmart.earloft.core.playback.QueueReserve
import org.junit.Assert.assertEquals
import org.junit.Test

/** The whole queue the service saves while casting: what the phone would get back when switching to it. */
class QueueAsOnPhoneTest {

    @Test
    fun `the held-back titles around the receiver's window belong to the queue`() {
        val reserve = QueueReserve<String>()
        reserve.reset(before = listOf("a", "b"), after = listOf("f", "g"))
        // Added while casting behind the reserve ("Add to queue" goes there as long as titles are held back).
        reserve.append(listOf("h"))

        val (queue, index) = queueAsOnPhone(listOf("c", "d", "e"), windowIndex = 1, reserve = reserve, shuffledFrom = null) { it }

        assertEquals(listOf("a", "b", "c", "d", "e", "f", "g", "h"), queue)
        assertEquals("d", queue[index])
    }

    @Test
    fun `a queue handed over with shuffle is saved in its list order, with titles added since at the end`() {
        // The receiver got the phone's list shuffled, the current title first; "x" was added while casting.
        val handedOver = listOf("a", "b", "c", "d")
        val receiver = listOf("c", "a", "d", "b", "x")

        val (queue, index) = queueAsOnPhone(receiver, windowIndex = 0, reserve = QueueReserve(), shuffledFrom = handedOver) { it }

        assertEquals(listOf("a", "b", "c", "d", "x"), queue)
        assertEquals("c", queue[index])
    }

    @Test
    fun `a title removed while casting is gone, a moved one keeps its new place`() {
        val reserve = QueueReserve<String>()
        reserve.reset(before = listOf("a"), after = listOf("e"))

        // "c" was removed from the window, "d" moved before "b".
        val (queue, index) = queueAsOnPhone(listOf("d", "b"), windowIndex = 1, reserve = reserve, shuffledFrom = null) { it }

        assertEquals(listOf("a", "d", "b", "e"), queue)
        assertEquals("b", queue[index])
    }
}
