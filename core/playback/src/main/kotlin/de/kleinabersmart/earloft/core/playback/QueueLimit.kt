package de.kleinabersmart.earloft.core.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * The most titles a music queue holds (user, 2026-12-04; more than a day of music). Without a limit, a tap in a song list of
 * 73 000 songs (Spike S3) put all of them into the queue: the app grew to 600 MB, its main thread stood for seconds, and the
 * system UI died with an `OutOfMemoryError`, because Media3 hands the whole queue to the platform session on every change; it
 * died again whenever the app restored the saved queue. Books and episodes are not limited (their files are one title).
 */
const val MAX_MUSIC_QUEUE = 500

/**
 * Room a new queue cut from a longer list leaves free, so "Play next" and "Add to queue" still fit right after a tap in a long song
 * list (review7 O3); played titles make more room as they go.
 */
const val MUSIC_QUEUE_RESERVE = 50

/** A queue of at most [MAX_MUSIC_QUEUE] titles; [startIndex] refers to [items]. */
data class LimitedQueue<T>(val items: List<T>, val startIndex: Int)

/**
 * At most [max] of [items] for a new queue, always with the start title ([startIndex], an invalid one counts as the first); a list
 * longer than [max] gives [max] minus [reserve] titles. In order the start title and the ones after it; near the end of the list
 * the ones before it fill up, so "previous" still leads somewhere. With [shuffle] the start title and others chosen at random, kept
 * in list order (the player shuffles them; with shuffle turned off later they play in list order). With smart shuffle [penalty]
 * pushes recently played titles back ([SmartShuffle.recencyPenalty]): the others are chosen first, but not always. A list that fits
 * stays untouched.
 *
 * Runs on the main thread (a tap, the session's callbacks), also for a whole library of 73 000 songs (Spike S3): the choice works on
 * primitive arrays and never sorts the whole list.
 */
fun <T> limitQueue(
    items: List<T>,
    startIndex: Int,
    shuffle: Boolean = false,
    max: Int = MAX_MUSIC_QUEUE,
    random: Random = Random,
    reserve: Int = MUSIC_QUEUE_RESERVE,
    penalty: ((T) -> Double)? = null,
): LimitedQueue<T> {
    if (items.size <= max) return LimitedQueue(items, startIndex)
    val size = (max - reserve).coerceAtLeast(1)
    val start = startIndex.coerceIn(items.indices)
    if (shuffle) {
        val picked = if (penalty == null) {
            randomOthers(items.size, start, size - 1, random)
        } else {
            bestOthers(items.size, start, size - 1) { SmartShuffle.score(penalty(items[it]), random) }
        }
        val chosen = (picked + start).apply { sort() }
        return LimitedQueue(chosen.map(items::get), chosen.binarySearch(start))
    }
    val end = minOf(start + size, items.size)
    val from = end - size
    return LimitedQueue(items.subList(from, end).toList(), start - from)
}

/** [count] distinct random indices of `0 until size` without [start]: the first steps of a Fisher-Yates shuffle. */
private fun randomOthers(size: Int, start: Int, count: Int, random: Random): IntArray {
    val pool = IntArray(size - 1) { if (it < start) it else it + 1 }
    val taken = count.coerceAtMost(pool.size)
    for (i in 0 until taken) {
        val j = random.nextInt(i, pool.size)
        val swap = pool[i]
        pool[i] = pool[j]
        pool[j] = swap
    }
    return pool.copyOf(taken)
}

/**
 * The [count] indices of `0 until size` without [start] with the highest [score] (asked once per index, in order), kept in a min-heap
 * of [count] entries.
 */
private fun bestOthers(size: Int, start: Int, count: Int, score: (Int) -> Double): IntArray {
    val heap = IntArray(count)
    val scores = DoubleArray(count)
    var filled = 0
    fun swap(a: Int, b: Int) {
        heap[a] = heap[b].also { heap[b] = heap[a] }
        scores[a] = scores[b].also { scores[b] = scores[a] }
    }
    for (index in 0 until size) {
        if (index == start) continue
        val value = score(index)
        if (filled < count) {
            heap[filled] = index
            scores[filled] = value
            var child = filled++
            while (child > 0) {
                val parent = (child - 1) / 2
                if (scores[parent] <= scores[child]) break
                swap(parent, child)
                child = parent
            }
        } else if (count > 0 && value > scores[0]) {
            heap[0] = index
            scores[0] = value
            var parent = 0
            while (true) {
                val left = 2 * parent + 1
                if (left >= filled) break
                val right = left + 1
                val smaller = if (right < filled && scores[right] < scores[left]) right else left
                if (scores[parent] <= scores[smaller]) break
                swap(parent, smaller)
                parent = smaller
            }
        }
    }
    return heap.copyOf(filled)
}

/**
 * How many of [count] new titles still fit into a music queue in which [upcoming] titles are still to play, the current one
 * included ([upcomingMusic]). Played titles don't count; they make room by themselves ([playedToDrop]).
 */
fun roomForAdded(upcoming: Int, count: Int, max: Int = MAX_MUSIC_QUEUE): Int = count.coerceAtMost((max - upcoming).coerceAtLeast(0))

/**
 * The titles of the queue still to play, the current one included: in playback order (with shuffle the shuffled one, review7 O3).
 * With "repeat all" every title plays again, none counts as played (review7 O4).
 */
fun Player.upcomingMusic(): Int {
    val count = mediaItemCount
    val current = currentMediaItemIndex
    if (count == 0 || current !in 0 until count) return 0
    if (repeatMode == Player.REPEAT_MODE_ALL) return count
    val timeline = currentTimeline
    if (timeline.windowCount != count) return count - current
    var upcoming = 1
    var index = current
    while (true) {
        index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffleModeEnabled)
        if (index == C.INDEX_UNSET) return upcoming
        upcoming++
    }
}

/**
 * The last [count] titles still to play in playback order, never the current one: what "Play next" pushes out of a full queue
 * (review7 O3). Sorted descending, so they can be removed one after the other.
 */
fun Player.lastUpcoming(count: Int): List<Int> {
    val current = currentMediaItemIndex
    if (count <= 0 || current !in 0 until mediaItemCount) return emptyList()
    val timeline = currentTimeline
    val later = generateSequence(timeline.getNextWindowIndex(current, Player.REPEAT_MODE_OFF, shuffleModeEnabled).takeIf { it != C.INDEX_UNSET }) {
        timeline.getNextWindowIndex(it, Player.REPEAT_MODE_OFF, shuffleModeEnabled).takeIf { next -> next != C.INDEX_UNSET }
    }.toList()
    return later.takeLast(count).sortedDescending()
}

/**
 * Which already played titles leave a queue of [queueSize] titles that grew beyond [max] (adding, endless mix): as many as it is
 * over, the oldest first, never the current one or those after it ([oldestPlayed]; with shuffle in playback order). Sorted
 * ascending.
 */
fun playedToDrop(queueSize: Int, current: Int, max: Int = MAX_MUSIC_QUEUE, previous: (Int) -> Int): List<Int> =
    oldestPlayed(current, queueSize - max, previous)

/**
 * "Play next" or "Add to queue" met the limit of the music queue: of [requested] songs [added] went in, and [displaced] songs left
 * the end of the queue to make room for "Play next".
 */
data class QueueLimitNotice(val added: Int, val requested: Int, val displaced: Int = 0)

/** Notices about the limit of the music queue from the session and the playback connection to the screens (one process). */
@Singleton
class QueueLimitNotices @Inject constructor() {
    private val _notices = MutableSharedFlow<QueueLimitNotice>(extraBufferCapacity = 4)

    val notices: Flow<QueueLimitNotice> = _notices.asSharedFlow()

    fun post(notice: QueueLimitNotice) {
        _notices.tryEmit(notice)
    }
}
