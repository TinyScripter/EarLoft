package de.kleinabersmart.earloft.core.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.AdPlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class CastShuffleTest {

    private val list = (0 until 10).map { "s$it" }

    @Test
    fun `shuffle on mixes all other titles, in the smart order if there is one`() {
        val upcoming = list.subList(4, 10)
        val backwards: SmartShuffleOrder<String> = { items, start -> (listOf(start) + (items.indices - start).reversed()).toIntArray() }

        val smart = switchShuffle("s3", upcoming, on = true, listOrder = list, currentListIndex = 3, keyOf = { it }, order = backwards)
        assertEquals(listOf("s9", "s8", "s7", "s6", "s5", "s4"), smart.upcoming)
        assertEquals(emptyList<String>(), smart.before)

        // Smart shuffle off (null) or a broken answer: plain random over the same titles.
        val broken: SmartShuffleOrder<String> = { items, _ -> items.indices.reversed().toList().toIntArray() }
        listOf<SmartShuffleOrder<String>?>(null, { _, _ -> null }, broken).forEach { order ->
            val random = switchShuffle("s3", upcoming, on = true, list, 3, { it }, order, Random(7))
            assertEquals(upcoming.sorted(), random.upcoming.sorted())
            assertNotEquals(upcoming, random.upcoming)
        }
    }

    @Test
    fun `shuffle off continues in list order after the current title, the rest of the list goes before it`() {
        // Shuffled: s5 plays, the others in shuffled order around it.
        val others = listOf("s2", "s9", "s0", "s7", "s1", "s3", "s4", "s6", "s8")
        val switch = switchShuffle("s5", others, on = false, listOrder = list, currentListIndex = 5, keyOf = { it })

        assertEquals(listOf("s6", "s7", "s8", "s9"), switch.upcoming)
        assertEquals(listOf("s0", "s1", "s2", "s3", "s4"), switch.before)
    }

    @Test
    fun `shuffle off puts titles added while casting last and matches repeated titles in turn`() {
        val withRepeat = listOf("a", "b", "a", "c", "d")
        // The current title is the second "a" (index 2): the first "a" lies before it, "x" is unknown.
        val switch = switchShuffle("a", listOf("x", "d", "a", "b", "c"), on = false, listOrder = withRepeat, currentListIndex = 2, keyOf = { it })

        assertEquals(listOf("c", "d", "x"), switch.upcoming)
        assertEquals(listOf("a", "b"), switch.before)
    }

    @Test
    fun `nothing to come gives nothing`() {
        assertEquals(ShuffleSwitch<String>(emptyList()), switchShuffle("s9", emptyList(), on = true, list, 9, { it }))
        assertEquals(ShuffleSwitch<String>(emptyList()), switchShuffle("s9", emptyList(), on = false, list, 9, { it }))
    }

    @Test
    fun `the play order of a shuffled timeline follows its shuffle order`() {
        assertEquals(listOf(3, 0, 4, 1, 2), playOrderOf(OrderedTimeline(listOf(3, 0, 4, 1, 2))))
        assertEquals(emptyList<Int>(), playOrderOf(Timeline.EMPTY))
    }

    @Test
    fun `the receiver window starts at the current title in play order, what played before goes before it`() {
        val order = listOf(3, 0, 4, 1, 2, 6, 5)

        val window = playOrderWindow(order, current = 4, maxSize = 3)!!
        assertEquals(QueueWindow(listOf(4, 1, 2), 0, before = listOf(3, 0), after = listOf(6, 5)), window)

        // Only castable titles; the current one isn't, so the next castable one in play order starts.
        val castable = playOrderWindow(order, current = 4, maxSize = 10) { it != 4 && it != 0 }!!
        assertEquals(QueueWindow(listOf(1, 2, 6, 5), 0, before = listOf(3)), castable)

        // Nothing castable from the current one on: the first castable one starts.
        assertEquals(QueueWindow(listOf(3, 0), 0), playOrderWindow(order, current = 6, maxSize = 10) { it == 3 || it == 0 })
        assertEquals(QueueWindow(emptyList<Int>(), C.INDEX_UNSET), playOrderWindow(order, current = 6, maxSize = 10) { false })
        assertNull(playOrderWindow(order, current = 9, maxSize = 10))
    }

    /** A timeline of `order.size` titles whose shuffled order is [order]. */
    private class OrderedTimeline(private val order: List<Int>) : Timeline() {
        override fun getWindowCount() = order.size

        override fun getFirstWindowIndex(shuffleModeEnabled: Boolean): Int =
            if (shuffleModeEnabled) order.first() else super.getFirstWindowIndex(false)

        override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int {
            if (!shuffleModeEnabled || repeatMode != Player.REPEAT_MODE_OFF) return super.getNextWindowIndex(windowIndex, repeatMode, shuffleModeEnabled)
            return order.getOrNull(order.indexOf(windowIndex) + 1) ?: C.INDEX_UNSET
        }

        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window =
            window.set(
                windowIndex, MediaItem.EMPTY, null, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET,
                true, false, null, 0, C.TIME_UNSET, windowIndex, windowIndex, 0,
            )

        override fun getPeriodCount() = order.size

        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
            period.set(periodIndex, periodIndex, periodIndex, C.TIME_UNSET, 0, AdPlaybackState.NONE, false)

        override fun getIndexOfPeriod(uid: Any): Int = (uid as? Int)?.takeIf { it in order.indices } ?: C.INDEX_UNSET

        override fun getUidOfPeriod(periodIndex: Int): Any = periodIndex
    }
}
