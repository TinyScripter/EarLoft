package de.kleinabersmart.earloft.core.playback

import kotlin.random.Random

/**
 * One title for [SmartShuffle.order]. [artist] and [album] are only compared for equality; `null` means unknown and never counts
 * as the same. [lastPlayedAt] is the last play (epoch ms), `null` if never or not known.
 */
data class ShuffleCandidate(val artist: String?, val album: Long?, val lastPlayedAt: Long?)

/**
 * "Smart shuffle" (Music → Playback): a random order in which recently played titles tend to come later and, as far as the list
 * allows, no two titles of the same artist or album follow each other. A pure function; the player only gets the result.
 *
 * Each title gets a random score in `[0, NOISE)` minus a penalty for its last play ([recencyPenalty]); the scores sort the list.
 * The penalty stays below [NOISE], so a title played today can still come early now and then (against one not played for a month
 * with a chance of about 1.4 %), and an album played completely yesterday is shuffled normally among itself. Then a greedy pass
 * takes from the next [LOOKAHEAD] titles the first with a different artist and album, else a different artist, else a different
 * album, else the first. The last few titles get whatever remains, so a balanced list now and then repeats an artist there; an
 * artist with most of the list follows itself about as often as it must.
 */
object SmartShuffle {
    const val NOISE = 3.0
    const val LOOKAHEAD = 20

    /** Plays older than this don't count: the history only needs to reach back this far. */
    const val RECENT_WINDOW_MS = 30L * DAY_MS

    private const val PENALTY_DAY = 2.5
    private const val PENALTY_WEEK = 1.5
    private const val PENALTY_MONTH = 0.7

    /** How much a play at [lastPlayedAt] pushes a title back; a play "in the future" (clock of another device) counts as today. */
    fun recencyPenalty(lastPlayedAt: Long?, nowMs: Long): Double {
        if (lastPlayedAt == null) return 0.0
        val age = nowMs - lastPlayedAt
        return when {
            age < DAY_MS -> PENALTY_DAY
            age < 7 * DAY_MS -> PENALTY_WEEK
            age < RECENT_WINDOW_MS -> PENALTY_MONTH
            else -> 0.0
        }
    }

    /** A random score for a title with [penalty]; higher comes first. */
    fun score(penalty: Double, random: Random): Double = random.nextDouble() * NOISE - penalty

    /**
     * The start title of "Shuffle" over [count] titles with the [penalty] of each index: the best score, as if it were the first of
     * the order after it, so a title played recently rarely starts (goal 1, `music_additions.md` 2.1).
     */
    fun pickStart(count: Int, random: Random = Random, penalty: (Int) -> Double): Int {
        require(count > 0) { "No title to start with" }
        var best = 0
        var bestScore = Double.NEGATIVE_INFINITY
        for (index in 0 until count) {
            val value = score(penalty(index), random)
            if (value > bestScore) {
                best = index
                bestScore = value
            }
        }
        return best
    }

    /**
     * The playback order of [candidates] as indices: [startIndex] first (if valid), then all others. The start title also counts as
     * the artist and album the next one should differ from.
     */
    fun order(candidates: List<ShuffleCandidate>, startIndex: Int, nowMs: Long, random: Random = Random): IntArray {
        val hasStart = startIndex in candidates.indices
        val others = candidates.indices.filter { it != startIndex }
        val scores = DoubleArray(candidates.size)
        others.forEach { scores[it] = score(recencyPenalty(candidates[it].lastPlayedAt, nowMs), random) }
        val pending = others.sortedByDescending { scores[it] }.toMutableList()
        val result = IntArray(candidates.size)
        var size = 0
        var previous: ShuffleCandidate? = null
        if (hasStart) {
            result[size++] = startIndex
            previous = candidates[startIndex]
        }
        while (pending.isNotEmpty()) {
            val pick = previous?.let { pickAfter(it, candidates, pending) } ?: 0
            val index = pending.removeAt(pick)
            result[size++] = index
            previous = candidates[index]
        }
        return result
    }

    private fun pickAfter(previous: ShuffleCandidate, candidates: List<ShuffleCandidate>, pending: List<Int>): Int {
        val window = minOf(LOOKAHEAD, pending.size)
        var otherArtist = -1
        var otherAlbum = -1
        for (position in 0 until window) {
            val candidate = candidates[pending[position]]
            val differentArtist = !sameArtist(previous, candidate)
            val differentAlbum = !sameAlbum(previous, candidate)
            if (differentArtist && differentAlbum) return position
            if (differentArtist && otherArtist < 0) otherArtist = position
            if (differentAlbum && otherAlbum < 0) otherAlbum = position
        }
        return when {
            otherArtist >= 0 -> otherArtist
            otherAlbum >= 0 -> otherAlbum
            else -> 0
        }
    }

    /**
     * A line for the log, since the queue shows the list order even with shuffle: how many titles, how many after the start title
     * played in the past week, where the first of those came in [order], and how often an artist followed itself.
     */
    fun describe(candidates: List<ShuffleCandidate>, order: IntArray, nowMs: Long): String {
        val recent = order.withIndex().filter { (position, index) ->
            position > 0 && recencyPenalty(candidates[index].lastPlayedAt, nowMs) >= PENALTY_WEEK
        }
        val firstRecent = recent.firstOrNull()?.index?.let { "first of them at position $it" } ?: "none of them"
        val repeats = order.toList().zipWithNext().count { (a, b) -> sameArtist(candidates[a], candidates[b]) }
        return "${order.size} titles, ${recent.size} played in the past week, $firstRecent, $repeats artist repeats"
    }

    internal fun sameArtist(a: ShuffleCandidate, b: ShuffleCandidate) = a.artist != null && a.artist == b.artist

    internal fun sameAlbum(a: ShuffleCandidate, b: ShuffleCandidate) = a.album != null && a.album == b.album
}

private const val DAY_MS = 24L * 60 * 60 * 1000
