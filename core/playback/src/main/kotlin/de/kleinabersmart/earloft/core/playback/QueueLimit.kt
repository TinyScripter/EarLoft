package de.kleinabersmart.earloft.core.playback

import kotlin.random.Random

/**
 * The most titles a music queue holds (user, 2026-12-04; more than a day of music). Without a limit, a tap in a song list of
 * 73 000 songs (Spike S3) put all of them into the queue: the app grew to 600 MB, its main thread stood for seconds, and the
 * system UI died with an `OutOfMemoryError`, because Media3 hands the whole queue to the platform session on every change; it
 * died again whenever the app restored the saved queue. Books and episodes are not limited (their files are one title).
 */
const val MAX_MUSIC_QUEUE = 500

/** A queue of at most [MAX_MUSIC_QUEUE] titles; [startIndex] refers to [items]. */
data class LimitedQueue<T>(val items: List<T>, val startIndex: Int)

/**
 * At most [max] of [items] for a new queue, always with the start title ([startIndex], an invalid one counts as the first).
 * In order the start title and the ones after it; near the end of the list the ones before it fill up, so "previous" still
 * leads somewhere. With [shuffle] the start title and others chosen at random, kept in list order (the player shuffles them;
 * with shuffle turned off later they play in list order). A list that fits stays untouched.
 */
fun <T> limitQueue(
    items: List<T>,
    startIndex: Int,
    shuffle: Boolean = false,
    max: Int = MAX_MUSIC_QUEUE,
    random: Random = Random,
): LimitedQueue<T> {
    if (items.size <= max) return LimitedQueue(items, startIndex)
    val start = startIndex.coerceIn(items.indices)
    if (shuffle) {
        val chosen = ((items.indices - start).shuffled(random).take(max - 1) + start).sorted()
        return LimitedQueue(chosen.map(items::get), chosen.binarySearch(start))
    }
    val end = minOf(start + max, items.size)
    val from = end - max
    return LimitedQueue(items.subList(from, end).toList(), start - from)
}

/**
 * How many of [count] new titles still fit behind the current one ([currentIndex], -1 for an empty queue) of a queue of
 * [queueSize] titles: the current title and those after it stay within [max]. Played titles before it don't count; they make
 * room by themselves ([playedToDrop]).
 */
fun roomForAdded(queueSize: Int, currentIndex: Int, count: Int, max: Int = MAX_MUSIC_QUEUE): Int {
    val upcoming = queueSize - currentIndex.coerceAtLeast(0)
    return count.coerceAtMost((max - upcoming).coerceAtLeast(0))
}

/**
 * Which already played titles leave a queue of [queueSize] titles that grew beyond [max] (adding, endless mix): as many as it is
 * over, the oldest first, never the current one or those after it ([oldestPlayed]; with shuffle in playback order). Sorted
 * ascending.
 */
fun playedToDrop(queueSize: Int, current: Int, max: Int = MAX_MUSIC_QUEUE, previous: (Int) -> Int): List<Int> =
    oldestPlayed(current, queueSize - max, previous)
