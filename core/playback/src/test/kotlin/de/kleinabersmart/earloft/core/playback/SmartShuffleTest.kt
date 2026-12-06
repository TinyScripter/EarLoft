package de.kleinabersmart.earloft.core.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SmartShuffleTest {

    private val now = 1_000L * DAY

    private fun candidate(artist: String?, album: Long?, playedDaysAgo: Double? = null) =
        ShuffleCandidate(artist, album, playedDaysAgo?.let { now - (it * DAY).toLong() })

    private fun List<ShuffleCandidate>.repeats(order: IntArray, same: (ShuffleCandidate, ShuffleCandidate) -> Boolean) =
        order.toList().zipWithNext().count { (a, b) -> same(this[a], this[b]) }

    /** 100 titles: 5 artists with 4 albums of 5 titles each. */
    private val mixed = (0 until 100).map { candidate("artist ${it % 5}", (it % 20).toLong()) }

    @Test
    fun `the start title comes first and every title exactly once`() {
        val order = SmartShuffle.order(mixed, 42, now, Random(1))

        assertEquals(42, order.first())
        assertEquals((0 until 100).toList(), order.sorted())
    }

    @Test
    fun `without a valid start title all titles are shuffled`() {
        val order = SmartShuffle.order(mixed, -1, now, Random(1))

        assertEquals((0 until 100).toList(), order.sorted())
    }

    @Test
    fun `the same seed gives the same order, another seed another one`() {
        val first = SmartShuffle.order(mixed, 0, now, Random(7))

        assertArrayEquals(first, SmartShuffle.order(mixed, 0, now, Random(7)))
        assertFalse(first.contentEquals(SmartShuffle.order(mixed, 0, now, Random(8))))
    }

    @Test
    fun `in a mixed list no artist and no album follows itself, except now and then in the last few titles`() {
        var tailRepeats = 0
        repeat(200) { seed ->
            val order = SmartShuffle.order(mixed, seed % 100, now, Random(seed))
            val (body, tail) = order.take(95).toIntArray() to order.drop(94).toIntArray()

            assertEquals("seed $seed", 0, mixed.repeats(body, SmartShuffle::sameArtist))
            assertEquals("seed $seed", 0, mixed.repeats(body, SmartShuffle::sameAlbum))
            tailRepeats += mixed.repeats(tail, SmartShuffle::sameArtist)
        }
        // The greedy pass leaves the last titles to whatever remains (about 0.2 repeats per run; at random about 20).
        assertTrue("$tailRepeats", tailRepeats < 100)
    }

    @Test
    fun `plain shuffle of the same list repeats artists, which smart shuffle avoids`() {
        // Counter-check that the list is a real test: in list order shuffled at random about a fifth of the neighbours share an artist.
        val plain = (0 until 100).shuffled(Random(3)).toIntArray()

        assertTrue(mixed.repeats(plain, SmartShuffle::sameArtist) > 5)
    }

    @Test
    fun `a single album is only shuffled, still differently each time`() {
        val album = (0 until 12).map { candidate("artist", 1L) }

        val orders = (0 until 20).map { SmartShuffle.order(album, 0, now, Random(it)).toList() }

        orders.forEach { assertEquals((0 until 12).toList(), it.sorted()) }
        assertTrue(orders.toSet().size > 15)
    }

    @Test
    fun `unknown artists and albums never count as the same`() {
        val unknown = listOf(candidate(null, null), candidate(null, null), candidate("a", 1L), candidate("a", 1L))

        assertFalse(SmartShuffle.sameArtist(unknown[0], unknown[1]))
        assertFalse(SmartShuffle.sameAlbum(unknown[0], unknown[1]))
        // "a" and "a" can be kept apart by the unknown ones.
        repeat(50) { seed ->
            val order = SmartShuffle.order(unknown, 2, now, Random(seed))
            assertEquals(0, unknown.repeats(order, SmartShuffle::sameArtist))
        }
    }

    @Test
    fun `a dominant artist follows itself hardly more often than it must`() {
        // 70 of 100 titles by one artist: the 30 others leave 31 gaps, so at least 39 neighbours share the artist.
        val list = (0 until 100).map { if (it < 70) candidate("main", (it % 7).toLong()) else candidate("other ${it % 5}", 100L + it) }
        var smart = 0
        var plain = 0

        repeat(50) { seed ->
            val order = SmartShuffle.order(list, 0, now, Random(seed))
            assertEquals((0 until 100).toList(), order.sorted())
            smart += list.repeats(order, SmartShuffle::sameArtist)
            plain += list.repeats((listOf(0) + (1 until 100).shuffled(Random(seed))).toIntArray(), SmartShuffle::sameArtist)
        }

        assertTrue("smart ${smart / 50.0}", smart / 50.0 < 41)
        assertTrue("plain ${plain / 50.0}", plain / 50.0 > 45)
    }

    @Test
    fun `the penalty depends on how long ago the title played`() {
        assertEquals(0.0, SmartShuffle.recencyPenalty(null, now), 0.0)
        assertEquals(2.5, SmartShuffle.recencyPenalty(now - 1, now), 0.0)
        assertEquals(2.5, SmartShuffle.recencyPenalty(now + DAY, now), 0.0)
        assertEquals(1.5, SmartShuffle.recencyPenalty(now - DAY, now), 0.0)
        assertEquals(0.7, SmartShuffle.recencyPenalty(now - 7 * DAY, now), 0.0)
        assertEquals(0.0, SmartShuffle.recencyPenalty(now - 30 * DAY, now), 0.0)
    }

    @Test
    fun `a title played today rarely beats one not played for a month, one played this week often does`() {
        val random = Random(11)
        val runs = 100_000
        fun beats(penalty: Double) = (0 until runs).count { SmartShuffle.score(penalty, random) > SmartShuffle.score(0.0, random) }

        // Expected about 1.4 % (today) and 12.5 % (this week).
        assertEquals(0.014, beats(2.5).toDouble() / runs, 0.004)
        assertEquals(0.125, beats(1.5).toDouble() / runs, 0.01)
    }

    @Test
    fun `recently played titles move to the back, but not always to the very end`() {
        // 100 titles, each a different artist and album so that only the history counts; 10 played today, 10 this week.
        val list = (0 until 100).map {
            candidate("artist $it", it.toLong(), playedDaysAgo = if (it < 10) 0.5 else if (it < 20) 3.0 else null)
        }
        val today = mutableListOf<Int>()
        val week = mutableListOf<Int>()
        val fresh = mutableListOf<Int>()
        repeat(500) { seed ->
            val order = SmartShuffle.order(list, 99, now, Random(seed))
            order.forEachIndexed { position, index ->
                if (position == 0) return@forEachIndexed
                when {
                    index < 10 -> today += position
                    index < 20 -> week += position
                    else -> fresh += position
                }
            }
        }

        assertTrue("today ${today.average()}", today.average() > 85)
        assertTrue("week ${week.average()} vs fresh ${fresh.average()}", week.average() > fresh.average() + 20)
        assertTrue("fresh ${fresh.average()}", fresh.average() < 45)
        // Not a fixed rule: now and then a title played this week comes in the first 40, one played today before the last 20.
        assertTrue("week ${week.min()}", week.any { it <= 40 })
        assertTrue("today ${today.min()}", today.any { it < 80 })
    }

    @Test
    fun `the log line tells where the recently played titles went`() {
        val list = listOf(
            candidate("a", 1L, playedDaysAgo = 0.1),
            candidate("b", 2L),
            candidate("b", 3L, playedDaysAgo = 2.0),
            candidate("c", 4L, playedDaysAgo = 20.0),
        )

        // The start title doesn't count, a play 20 days ago isn't "the past week".
        assertEquals(
            "4 titles, 1 played in the past week, first of them at position 3, 1 artist repeats",
            SmartShuffle.describe(list, intArrayOf(0, 3, 1, 2), now),
        )
        assertEquals(
            "2 titles, 0 played in the past week, none of them, 0 artist repeats",
            SmartShuffle.describe(list.take(2), intArrayOf(0, 1), now),
        )
    }

    @Test
    fun `a title played today rarely starts a shuffle`() {
        // Title 0 never played, the other nine today.
        val penalty = { index: Int -> if (index == 0) 0.0 else SmartShuffle.recencyPenalty(now, now) }
        val random = Random(3)

        val starts = List(2_000) { SmartShuffle.pickStart(10, random, penalty) }

        val unplayed = starts.count { it == 0 }
        assertTrue("unplayed started $unplayed times", unplayed > 1_700)
        // Still random: the played ones start now and then, each of them.
        assertEquals((1 until 10).toSet(), starts.filter { it != 0 }.toSet())
    }

    @Test
    fun `without a history every title starts equally often`() {
        val random = Random(5)

        val counts = IntArray(4)
        repeat(8_000) { counts[SmartShuffle.pickStart(4, random) { 0.0 }]++ }

        counts.forEach { assertTrue("counts ${counts.toList()}", it in 1_800..2_200) }
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
