package de.kleinabersmart.earloft.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueReserveTest {

    @Test
    fun `removeIf drops only the matching items on both sides`() {
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(1, 2, 3), after = listOf(7, 8, 9)) }

        reserve.removeIf(window = listOf(50)) { it % 2 == 0 }

        assertEquals(listOf(1, 3, 50, 7, 9) to 2, reserve.complete(listOf(50), 0))
    }

    @Test
    fun `take hands out the next items in order until the reserve is empty`() {
        val reserve = QueueReserve<Int>().apply { reset(after = listOf(1, 2, 3, 4, 5)) }

        assertEquals(listOf(1, 2), reserve.take(2))
        assertEquals(3, reserve.remaining)
        assertEquals(listOf(3, 4, 5), reserve.take(10))
        assertEquals(0, reserve.remaining)
        assertEquals(emptyList<Int>(), reserve.take(3))
    }

    @Test
    fun `peek does not remove anything`() {
        val reserve = QueueReserve<Int>().apply { reset(after = listOf(1, 2, 3)) }

        assertEquals(listOf(1, 2), reserve.peek(2))
        assertEquals(3, reserve.remaining)
    }

    @Test
    fun `handedOver removes the peeked items once they arrived`() {
        var changes = 0
        val reserve = QueueReserve<Int>(onChanged = { changes++ }).apply { reset(after = listOf(1, 2, 3, 4)) }
        val sent = reserve.peek(2)
        changes = 0

        reserve.handedOver(sent)

        assertEquals(listOf(3, 4), reserve.peek(10))
        assertEquals(1, changes)
    }

    @Test
    fun `handedOver stops where the front no longer matches`() {
        val reserve = QueueReserve<Int>().apply { reset(after = listOf(1, 2, 3, 4)) }
        val sent = reserve.peek(3)
        // Meanwhile 2 was dropped (a song that no longer exists).
        reserve.removeIf(window = emptyList()) { it == 2 }

        reserve.handedOver(sent)

        assertEquals(listOf(3, 4), reserve.peek(10))
    }

    @Test
    fun `handedOver leaves a reserve that was replaced meanwhile alone`() {
        var changes = 0
        val reserve = QueueReserve<Int>(onChanged = { changes++ }).apply { reset(after = listOf(1, 2)) }
        val sent = reserve.peek(2)
        reserve.reset(after = listOf(7, 8))
        changes = 0

        reserve.handedOver(sent)

        assertEquals(listOf(7, 8), reserve.peek(10))
        assertEquals(0, changes)
    }

    @Test
    fun `isEmpty also looks at what lay before the window`() {
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(0)) }

        assertEquals(0, reserve.remaining)
        assertTrue(!reserve.isEmpty())
    }

    @Test
    fun `append goes behind what is still pending`() {
        val reserve = QueueReserve<Int>().apply { reset(after = listOf(1, 2)) }

        reserve.append(listOf(3, 4))

        assertEquals(listOf(1, 2, 3, 4), reserve.take(10))
    }

    @Test
    fun `clearAfter drops what was still pending and keeps what lay before`() {
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(0), after = listOf(5, 6)) }

        reserve.clearAfter()
        reserve.append(listOf(7))

        assertEquals(listOf(0, 1, 7) to 1, reserve.complete(listOf(1), windowIndex = 0))
    }

    @Test
    fun `clearBefore drops what lay before the window, also for the next round`() {
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(0, 1), after = emptyList()) }

        reserve.clearBefore()

        assertEquals(listOf(2) to 0, reserve.complete(listOf(2), windowIndex = 0))
        assertEquals(false, reserve.nextRound())
    }

    @Test
    fun `complete puts the window between before and after and moves the index`() {
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(0, 1), after = listOf(5, 6)) }

        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6) to 3, reserve.complete(listOf(2, 3, 4), windowIndex = 1))
    }

    @Test
    fun `played items taken out of the window go behind what lay before it`() {
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(0), after = listOf(6, 7)) }

        reserve.keepBefore(listOf(1, 2))
        val next = reserve.take(2)

        assertEquals(listOf(6, 7), next)
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7) to 4, reserve.complete(listOf(3, 4, 5, 6, 7), windowIndex = 1))
    }

    @Test
    fun `complete keeps an unset index unset`() {
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(0), after = emptyList()) }

        assertEquals(listOf(0, 1) to -1, reserve.complete(listOf(1), windowIndex = -1))
    }

    @Test
    fun `nextRound hands out the beginning again and complete turns the list back`() {
        // Ten titles, the receiver holds 4..9; 0..3 lay before the window or were played and taken out.
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(0, 1), after = emptyList()) }
        reserve.keepBefore(listOf(2, 3))

        assertTrue(reserve.nextRound())
        assertEquals(listOf(0, 1), reserve.take(2))
        // 4..6 played and taken out, the receiver now holds 7, 8, 9, 0, 1 and plays 9.
        reserve.keepBefore(listOf(4, 5, 6))

        assertEquals((0..9).toList() to 9, reserve.complete(listOf(7, 8, 9, 0, 1), windowIndex = 2))
        assertEquals(listOf(2, 3), reserve.take(5))
    }

    @Test
    fun `complete turns the list back after nextRound even when the first title was removed`() {
        // review4 rest (A3): song 1 deleted on the server after a round with "repeat all"; the queue came back starting mid-list.
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(1, 2), after = emptyList()) }
        assertTrue(reserve.nextRound())

        reserve.removeIf(window = listOf(3, 4)) { it == 1 }

        assertEquals(listOf(2, 3, 4) to 1, reserve.complete(listOf(3, 4), windowIndex = 0))
    }

    @Test
    fun `complete turns the list back when the first title was removed after the next round was handed over`() {
        // List 0..5 with "repeat all": 0 and 1 start the second round and are on the receiver already, 2 and 3 were played since.
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(0, 1), after = emptyList()) }
        assertTrue(reserve.nextRound())
        assertEquals(listOf(0, 1), reserve.take(2))
        reserve.keepBefore(listOf(2, 3))

        // Song 0 is deleted on the server: it leaves the receiver's window, which the reserve never held.
        reserve.removeIf(window = listOf(4, 5, 0, 1)) { it == 0 }

        assertEquals(listOf(1, 2, 3, 4, 5) to 3, reserve.complete(listOf(4, 5, 1), windowIndex = 0))
    }

    @Test
    fun `complete finds the real list start when the first title occurs again later`() {
        // Title 0 is at positions 0 and 6 of the list 0..5, 0, 7.
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(0, 1, 2), after = emptyList()) }

        // The receiver holds 3, 4, 5, 0, 7; the next round starts with the first 0.
        assertTrue(reserve.nextRound())
        assertEquals(listOf(0, 1, 2), reserve.take(3))
        reserve.keepBefore(listOf(3, 4))

        assertEquals(listOf(0, 1, 2, 3, 4, 5, 0, 7) to 7, reserve.complete(listOf(5, 0, 7, 0, 1, 2), windowIndex = 2))
    }

    @Test
    fun `nextRound does nothing while titles are pending or nothing lay before`() {
        val pending = QueueReserve<Int>().apply { reset(before = listOf(0), after = listOf(5)) }
        val nothingBefore = QueueReserve<Int>().apply { reset(before = emptyList(), after = emptyList()) }

        assertFalse(pending.nextRound())
        assertFalse(nothingBefore.nextRound())
        assertEquals(listOf(0, 1, 5) to 1, pending.complete(listOf(1), windowIndex = 0))
    }

    @Test
    fun `endRounds before the list's end takes the next round's beginning off the player`() {
        // List 1..8, the receiver holds 6, 7, 8 and got 1, 2 of the next round behind them.
        val reserve = rotatedAfterHandingOver(take = 2)

        assertEquals(3..4, reserve.endRounds(listOf(6, 7, 8, 1, 2), windowIndex = 1))

        assertFalse(reserve.isRotated)
        assertEquals(0, reserve.remaining)
        assertEquals((1..8).toList() to 6, reserve.complete(listOf(6, 7, 8), windowIndex = 1))
        // Nothing goes round any more, unless "repeat all" comes back.
        assertTrue(reserve.nextRound())
        assertEquals(listOf(1, 2, 3, 4, 5), reserve.take(10))
    }

    @Test
    fun `endRounds in the next round moves the previous round's end behind what is pending`() {
        val reserve = rotatedAfterHandingOver(take = 2)

        assertEquals(0..2, reserve.endRounds(listOf(6, 7, 8, 1, 2), windowIndex = 3))

        assertEquals((1..8).toList() to 0, reserve.complete(listOf(1, 2), windowIndex = 0))
        assertEquals(listOf(3, 4, 5, 6, 7, 8), reserve.take(10))
    }

    @Test
    fun `endRounds with the previous round already off the player only reorders the reserve`() {
        val reserve = rotatedAfterHandingOver(take = 2)
        // The receiver made room: the played 6, 7, 8 went into the reserve before the window.
        reserve.keepBefore(listOf(6, 7, 8))

        assertEquals(IntRange.EMPTY, reserve.endRounds(listOf(1, 2), windowIndex = 0))

        assertEquals((1..8).toList() to 0, reserve.complete(listOf(1, 2), windowIndex = 0))
        // Before: the receiver would have stopped after 5, without 6, 7, 8.
        assertEquals(listOf(3, 4, 5, 6, 7, 8), reserve.take(10))
    }

    @Test
    fun `endRounds finds the real list start when the first title occurs again at the end`() {
        // List 1..8, 1 (review G41): the receiver holds 6, 7, 8, 1 and got 1, 2 of the next round.
        val reserve = QueueReserve<Int>().apply { reset(before = (1..5).toList(), after = emptyList()) }
        assertTrue(reserve.nextRound())
        assertEquals(listOf(1, 2), reserve.take(2))

        assertEquals(4..5, reserve.endRounds(listOf(6, 7, 8, 1, 1, 2), windowIndex = 2))

        assertEquals((1..8).toList() + 1 to 7, reserve.complete(listOf(6, 7, 8, 1), windowIndex = 2))
    }

    @Test
    fun `endRounds without a next round changes nothing`() {
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(1, 2), after = listOf(6)) }

        assertEquals(IntRange.EMPTY, reserve.endRounds(listOf(3, 4, 5), windowIndex = 0))

        assertEquals((1..6).toList() to 2, reserve.complete(listOf(3, 4, 5), windowIndex = 0))
    }

    /** List 1..8 with "repeat all": the receiver holds 6, 7, 8, the next round has begun, and [take] of it were handed over. */
    private fun rotatedAfterHandingOver(take: Int) = QueueReserve<Int>().apply {
        reset(before = (1..5).toList(), after = emptyList())
        assertTrue(nextRound())
        assertEquals((1..take).toList(), take(take))
    }

    @Test
    fun `a restored snapshot goes on as the reserve it was taken from`() {
        // Rejoining a cast session after a restart: list 1..8 with "repeat all", next round begun (as in rotatedAfterHandingOver).
        val original = rotatedAfterHandingOver(take = 2)
        val restored = QueueReserve<Int>().apply { restore(original.snapshot()) }

        assertEquals(original.complete(listOf(6, 7, 8, 1, 2), windowIndex = 1), restored.complete(listOf(6, 7, 8, 1, 2), windowIndex = 1))
        assertTrue(restored.isRotated)
        assertEquals(listOf(3, 4, 5), restored.take(10))
    }

    @Test
    fun `restored under the changes made while waiting, added titles follow the restored ones`() {
        val saved = QueueReserve.Snapshot(before = listOf(1, 2), after = listOf(8, 9))
        val reserve = QueueReserve<Int>().apply { reset() }
        reserve.append(listOf(20, 21))

        reserve.restoreUnder(saved)

        assertEquals(listOf(1, 2, 5, 6, 8, 9, 20, 21) to 3, reserve.complete(listOf(5, 6), windowIndex = 1))
    }

    @Test
    fun `a side cleared while waiting stays cleared when restored`() {
        val saved = QueueReserve.Snapshot(before = listOf(1, 2), after = listOf(8, 9), listStart = 1, rotated = true, rotatedBy = 2)
        // A mix replaced what follows the current title: its rest waits in the reserve.
        val mixed = QueueReserve<Int>().apply {
            reset()
            clearAfter()
            append(listOf(30, 31))
            restoreUnder(saved)
        }
        assertEquals(listOf(1, 2, 5, 30, 31) to 2, mixed.complete(listOf(5), windowIndex = 0))
        assertTrue("what lay before stays, and with it the rounds", mixed.isRotated)

        // The queue was cleared up to the current title: nothing comes back before it, and the rounds are over.
        val cleared = QueueReserve<Int>().apply {
            reset()
            clearBefore()
            restoreUnder(saved)
        }
        assertEquals(listOf(5, 8, 9) to 0, cleared.complete(listOf(5), windowIndex = 0))
        assertFalse(cleared.isRotated)
    }

    @Test
    fun `every change is reported`() {
        var changes = 0
        val reserve = QueueReserve<Int>(onChanged = { changes++ })

        reserve.reset(before = listOf(1), after = listOf(5, 6, 7))
        reserve.keepBefore(listOf(2))
        reserve.take(1)
        reserve.take(0)
        reserve.append(listOf(8))
        reserve.restore(reserve.snapshot())

        assertEquals(5, changes)
    }

    @Test
    fun `a snapshot maps its titles and leaves out the missing ones`() {
        val snapshot = QueueReserve.Snapshot(before = listOf(1, 2), after = listOf(3, 4), listStart = 1, rotated = true, rotatedBy = 2)

        val mapped = snapshot.mapNotNull { if (it == 3) null else "s$it" }

        assertEquals(QueueReserve.Snapshot(listOf("s1", "s2"), listOf("s4"), listStart = 1, rotated = true, rotatedBy = 2), mapped)
    }

    @Test
    fun `reset replaces everything`() {
        val reserve = QueueReserve<Int>().apply { reset(before = listOf(0), after = listOf(9)) }

        reserve.clear()

        assertTrue(reserve.isEmpty())
        assertEquals(listOf(1) to 0, reserve.complete(listOf(1), windowIndex = 0))
    }
}
