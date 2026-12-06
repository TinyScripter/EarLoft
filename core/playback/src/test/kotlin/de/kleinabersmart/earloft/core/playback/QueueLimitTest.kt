package de.kleinabersmart.earloft.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QueueLimitTest {

    private val list = (0 until 2_000).toList()

    @Test
    fun `a list that fits stays as it is`() {
        val short = (0 until 500).toList()

        val queue = limitQueue(short, 123)

        assertSame(short, queue.items)
        assertEquals(123, queue.startIndex)
    }

    @Test
    fun `a long list keeps the start title and the ones after it, leaving room for more`() {
        val queue = limitQueue(list, 300)

        // 50 places stay free for "Play next" and "Add to queue" (review7 O3).
        assertEquals((300 until 750).toList(), queue.items)
        assertEquals(0, queue.startIndex)
    }

    @Test
    fun `near the end the titles before the start fill up`() {
        val queue = limitQueue(list, 1_990)

        assertEquals((1_550 until 2_000).toList(), queue.items)
        assertEquals(440, queue.startIndex)
        assertEquals(1_990, queue.items[queue.startIndex])
    }

    @Test
    fun `an unknown start counts as the first title`() {
        val queue = limitQueue(list, -1)

        assertEquals((0 until 450).toList(), queue.items)
        assertEquals(0, queue.startIndex)
    }

    @Test
    fun `with shuffle the start title and random others, in list order`() {
        val queue = limitQueue(list, 1_234, shuffle = true, random = Random(7))

        assertEquals(450, queue.items.size)
        assertEquals(1_234, queue.items[queue.startIndex])
        assertEquals(queue.items.sorted(), queue.items)
        assertEquals(450, queue.items.toSet().size)
        // Drawn from the whole list, not just around the start.
        assertTrue(queue.items.first() < 100 && queue.items.last() > 1_900)
    }

    @Test
    fun `with smart shuffle titles played recently are mostly left out`() {
        // Every even title played today, every one divisible by 3 (and odd) this week.
        val penalty = { title: Int -> if (title % 2 == 0) 2.5 else if (title % 3 == 0) 1.5 else 0.0 }

        val queue = limitQueue(list, 1_000, shuffle = true, random = Random(7), penalty = penalty)
        val others = queue.items - 1_000

        assertEquals(450, queue.items.size)
        assertEquals(1_000, queue.items[queue.startIndex])
        assertEquals(queue.items.sorted(), queue.items)
        assertEquals(0, others.count { it % 2 == 0 })
        // Played this week: fewer than their share of the unplayed ones (a third), but some.
        assertTrue(others.count { it % 3 == 0 } in 1 until 449 / 4)
    }

    @Test
    fun `added titles fit behind the current one up to the limit`() {
        assertEquals(400, roomForAdded(upcoming = 100, count = 1_000))
        assertEquals(0, roomForAdded(upcoming = 550, count = 3))
        assertEquals(500, roomForAdded(upcoming = 0, count = 2_000))
        assertEquals(3, roomForAdded(upcoming = 10, count = 3))
    }

    @Test
    fun `a grown queue drops its oldest played titles, never the current one`() {
        val inOrder = { index: Int -> index - 1 }

        assertEquals((0 until 20).toList(), playedToDrop(queueSize = 520, current = 100, previous = inOrder))
        // Fewer played than it is over: only those.
        assertEquals((0 until 5).toList(), playedToDrop(queueSize = 520, current = 5, previous = inOrder))
        assertEquals(emptyList<Int>(), playedToDrop(queueSize = 500, current = 300, previous = inOrder))
    }
}
