package de.kleinabersmart.earloft.core.playback

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QueueWindowTest {

    private val items = (0 until 100).toList()

    @Test
    fun `short queues stay untouched in order`() {
        assertEquals(QueueWindow(items, 42), queueWindow(items, 42, maxSize = 100, shuffle = false))
        assertEquals(QueueWindow(emptyList<Int>(), 0), queueWindow(emptyList<Int>(), 0, maxSize = 50, shuffle = true))
    }

    @Test
    fun `a queue resumed with shuffle while casting goes over shuffled with the saved title first`() {
        // review5 P14: the receiver knows no shuffle; a resumed queue of up to 50 titles used to play in list order.
        val queue = (0 until 20).toList()
        val order = castShuffleOrder(queue, 7, Random(3))

        assertEquals(7, order.first())
        assertEquals(queue, order.sorted())
        assertNotEquals(queue - 7, order.drop(1))
        assertEquals(emptyList<Int>(), castShuffleOrder(emptyList<Int>(), 0))
    }

    @Test
    fun `with smart shuffle the cast receiver gets its order, a wrong answer falls back to random`() {
        val queue = (0 until 20).toList()
        val backwards: SmartShuffleOrder<Int> = { list, start -> (listOf(start) + (list.indices - start).reversed()).toIntArray() }

        assertEquals(listOf(7) + (19 downTo 8) + (6 downTo 0), castShuffleOrder(queue, 7, smartOrder = backwards))
        val window = sessionWindow(queue, 7, maxSize = 5, shuffle = true, forwardOnly = true, smartOrder = backwards)!!
        assertEquals(listOf(7, 19, 18, 17, 16), window.items)
        assertEquals((15 downTo 8) + (6 downTo 0), window.after)

        // Off (null) or not starting with the start title: plain random, still with the start title first.
        val wrongStart: SmartShuffleOrder<Int> = { list, _ -> list.indices.toList().toIntArray() }
        listOf<SmartShuffleOrder<Int>>({ _, _ -> null }, wrongStart).forEach { smart ->
            val order = castShuffleOrder(queue, 7, Random(3), smart)
            assertEquals(7, order.first())
            assertEquals(queue, order.sorted())
        }
    }

    @Test
    fun `a short queue resumed from outside while casting with shuffle goes over shuffled, locally unchanged`() {
        // review5 C3: headphones, car and voice resume went through the session with up to 50 titles in list order.
        val queue = (0 until 20).toList()
        val cast = sessionWindow(queue, 7, maxSize = 50, shuffle = true, forwardOnly = true, random = Random(3))!!

        assertEquals(0, cast.startIndex)
        assertEquals(7, cast.items.first())
        assertEquals(queue, cast.items.sorted())
        assertNotEquals(queue - 7, cast.items.drop(1))
        assertEquals(null, sessionWindow(queue, 7, maxSize = Int.MAX_VALUE, shuffle = true, forwardOnly = false))
        assertEquals(null, sessionWindow(queue, 7, maxSize = 50, shuffle = false, forwardOnly = true))
        assertEquals(null, sessionWindow(emptyList<Int>(), 0, maxSize = 50, shuffle = true, forwardOnly = true))
        assertEquals(
            QueueWindow((5 until 15).toList(), 0, before = (0 until 5).toList(), after = (15 until 20).toList()),
            sessionWindow(queue, 5, maxSize = 10, shuffle = false, forwardOnly = true),
        )
        assertEquals(0, sessionWindow(queue, C.INDEX_UNSET, maxSize = 10, shuffle = false, forwardOnly = true)!!.items.first())
    }

    @Test
    fun `shuffled a short queue starts with the start item and keeps nothing before it`() {
        val window = queueWindow(items, 42, maxSize = 100, shuffle = true, random = Random(1))

        assertEquals(0, window.startIndex)
        assertEquals(42, window.items.first())
        assertEquals(items, window.items.sorted())
        assertNotEquals(items, window.items)
        assertTrue(window.before.isEmpty() && window.after.isEmpty())
    }

    @Test
    fun `in order the window starts at the start item and keeps the rest around it`() {
        assertEquals(
            QueueWindow((90 until 100).toList(), 0, before = (0 until 90).toList()),
            queueWindow(items, 90, maxSize = 50, shuffle = false),
        )
        assertEquals(
            QueueWindow((10 until 15).toList(), 0, before = (0 until 10).toList(), after = (15 until 100).toList()),
            queueWindow(items, 10, maxSize = 5, shuffle = false),
        )
    }

    @Test
    fun `shuffled the start item comes first and the rest is sampled from the whole list in random order`() {
        val window = queueWindow(items, 70, maxSize = 50, shuffle = true, random = Random(1))

        assertEquals(50, window.items.size)
        assertEquals(0, window.startIndex)
        assertEquals(70, window.items.first())
        assertNotEquals(window.items.sorted(), window.items)
        assertEquals(50, window.items.toSet().size)
        assertTrue(window.items.any { it < 20 } && window.items.any { it > 90 })
    }

    @Test
    fun `shuffled everything not chosen lands behind the window`() {
        val window = queueWindow(items, 70, maxSize = 50, shuffle = true, random = Random(1))

        assertTrue(window.before.isEmpty())
        assertEquals(50, window.after.size)
        assertNotEquals(window.after.sorted(), window.after)
        assertEquals(items, (window.items + window.after).sorted())
    }

    @Test
    fun `restoreOrder puts a shuffled queue back into list order and follows the current item`() {
        val window = queueWindow(items, 70, maxSize = 50, shuffle = true, random = Random(1))
        val shuffled = window.items + window.after
        val current = shuffled.indexOf(12)

        assertEquals(items to 12, restoreOrder(shuffled, current, items) { it })
    }

    @Test
    fun `restoreOrder appends unknown items and matches duplicates in turn`() {
        val original = listOf("a", "b", "a", "c")

        assertEquals(listOf("a", "b", "a", "c", "x") to 4, restoreOrder(listOf("c", "a", "x", "a", "b"), 2, original) { it })
        // Removed while casting: simply missing.
        assertEquals(listOf("a", "c") to 0, restoreOrder(listOf("c", "a"), 1, original) { it })
        assertEquals(listOf("b") to -1, restoreOrder(listOf("b"), -1, original) { it })
    }

    @Test
    fun `oldestPlayed takes the items played longest ago`() {
        // In order: the items before the current one, the first ones go first.
        assertEquals(listOf(0, 1, 2), oldestPlayed(current = 40, count = 3) { it - 1 })
        // Not more than were played.
        assertEquals(listOf(0, 1), oldestPlayed(current = 2, count = 25) { it - 1 })
        assertEquals(emptyList<Int>(), oldestPlayed(current = 0, count = 5) { it - 1 })
    }

    @Test
    fun `oldestPlayed follows the shuffled order`() {
        // Shuffled order 3, 0, 4, 1 (current), 2.
        val order = listOf(3, 0, 4, 1, 2)
        val previous = { index: Int -> order.indexOf(index).let { if (it <= 0) -1 else order[it - 1] } }

        assertEquals(listOf(0, 3), oldestPlayed(current = 1, count = 2, previous = previous))
        assertEquals(listOf(0, 3, 4), oldestPlayed(current = 1, count = 5, previous = previous))
    }
}
