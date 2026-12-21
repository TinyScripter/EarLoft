package de.kleinabersmart.earloft.core.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ShuffleOrder
import kotlin.random.Random

/**
 * Shuffle order of the music player in which everything still to come lies ahead of the current title, so shuffle with
 * "repeat off" plays every title exactly once (review7 O1).
 *
 * Media3's default order ignores the start title of a new queue: it stood anywhere in the shuffled order, playback went from
 * there to the end of that order, and on average only half of the list played. It also put added titles anywhere, half of
 * them before the current title, where they never played.
 * - A new queue ([cloneAndSet]) starts with its start title, the others follow in random order.
 * - Titles added right after the current one ("play next") follow it directly, in their order; titles added elsewhere ("add to
 *   queue") join the end of the playback order, shuffled among themselves, so they never get ahead of a "play next". Titles
 *   appended to the list ([appendsToEnd]) always join the end: when the current title is the last of the list, the end of the
 *   list is right after it too (review8 I1).
 * - Removing and moving keep the order of the others.
 *
 * - Smart shuffle replaces the order of a new queue right after it is set ([withOrder]); [onNewQueue] tells when that is.
 *
 * [currentIndex] is the player's current index before a change, [C.INDEX_UNSET] if unknown; it is only asked while titles are
 * added to a non-empty order, which happens on the application thread. [appendsToEnd] says whether the titles being added were
 * appended without an index ("add to queue", [ShuffleArranger.appendingToEnd]). [onNewQueue] runs whenever the player sets a new list
 * ([cloneAndSet], also on the application thread), before its timeline changes.
 */
@OptIn(UnstableApi::class)
class ForwardShuffleOrder private constructor(
    private val shuffled: IntArray,
    private val random: Random,
    private val currentIndex: () -> Int,
    private val onNewQueue: () -> Unit,
    private val appendsToEnd: () -> Boolean,
) : ShuffleOrder {

    private val positionOf = IntArray(shuffled.size).also { positions -> shuffled.forEachIndexed { position, index -> positions[index] = position } }

    constructor(
        currentIndex: () -> Int,
        random: Random = Random,
        onNewQueue: () -> Unit = {},
        appendsToEnd: () -> Boolean = { false },
    ) : this(IntArray(0), random, currentIndex, onNewQueue, appendsToEnd)

    /** The order as indices in playback order; for tests. */
    internal val order: List<Int> get() = shuffled.toList()

    override fun getLength(): Int = shuffled.size

    override fun getNextIndex(index: Int): Int = positionOf[index].let { if (it + 1 < shuffled.size) shuffled[it + 1] else C.INDEX_UNSET }

    override fun getPreviousIndex(index: Int): Int = positionOf[index].let { if (it > 0) shuffled[it - 1] else C.INDEX_UNSET }

    override fun getLastIndex(): Int = if (shuffled.isEmpty()) C.INDEX_UNSET else shuffled.last()

    override fun getFirstIndex(): Int = if (shuffled.isEmpty()) C.INDEX_UNSET else shuffled.first()

    override fun cloneAndSet(insertionCount: Int, startIndex: Int): ShuffleOrder {
        onNewQueue()
        return startingAt(insertionCount, startIndex)
    }

    /** "Shuffle on" in the middle of a queue: the current title first, then all others at random. */
    fun startingAt(length: Int, startIndex: Int): ForwardShuffleOrder {
        val others = (0 until length).filter { it != startIndex }.shuffled(random)
        return copy(if (startIndex in 0 until length) listOf(startIndex) + others else others)
    }

    /** This order with the playback order [order] (indices, each of `0 until order.size` once; smart shuffle). */
    fun withOrder(order: IntArray): ForwardShuffleOrder {
        val seen = BooleanArray(order.size)
        order.forEach { index ->
            require(index in order.indices && !seen[index]) { "Not a permutation of 0 until ${order.size}: index $index" }
            seen[index] = true
        }
        return ForwardShuffleOrder(order.copyOf(), random, currentIndex, onNewQueue, appendsToEnd)
    }

    override fun cloneAndInsert(insertionIndex: Int, insertionCount: Int): ShuffleOrder {
        if (insertionCount == 0) return this
        val shift: (Int) -> Int = { if (it >= insertionIndex) it + insertionCount else it }
        val added = (insertionIndex until insertionIndex + insertionCount).toList()
        if (shuffled.isEmpty()) return copy(added.shuffled(random))
        val order = shuffled.mapTo(ArrayList(shuffled.size + insertionCount), shift)
        val current = currentIndex().takeIf { it in shuffled.indices }
        if (current != null && insertionIndex == current + 1 && !appendsToEnd()) {
            order.addAll(positionOf[current] + 1, added)
        } else {
            order.addAll(added.shuffled(random))
        }
        return copy(order)
    }

    override fun cloneAndRemove(indexFrom: Int, indexToExclusive: Int): ShuffleOrder {
        val removed = indexToExclusive - indexFrom
        if (removed == 0) return this
        return copy(shuffled.filter { it !in indexFrom until indexToExclusive }.map { if (it >= indexToExclusive) it - removed else it })
    }

    override fun cloneAndMove(indexFrom: Int, indexToExclusive: Int, newIndexFrom: Int): ShuffleOrder {
        if (indexFrom == newIndexFrom || indexFrom == indexToExclusive) return this
        // The list after the move, as old indices; each title keeps its place in the shuffled order.
        val list = (0 until shuffled.size).toMutableList()
        val moved = list.subList(indexFrom, indexToExclusive).toList()
        list.subList(indexFrom, indexToExclusive).clear()
        list.addAll(newIndexFrom, moved)
        val newIndexOf = IntArray(shuffled.size).also { map -> list.forEachIndexed { newIndex, oldIndex -> map[oldIndex] = newIndex } }
        return copy(shuffled.map { newIndexOf[it] })
    }

    override fun cloneAndClear(): ShuffleOrder = copy(emptyList())

    private fun copy(order: List<Int>) = ForwardShuffleOrder(order.toIntArray(), random, currentIndex, onNewQueue, appendsToEnd)
}

/**
 * The playback [order] (indices, each once) with title [index] moved to the place of title [target], as a list moves an entry: the
 * others between them shift by one towards the old place. `null` if one of them isn't in the order.
 */
internal fun movedInOrder(order: IntArray, index: Int, target: Int): IntArray? {
    val from = order.indexOf(index)
    val to = order.indexOf(target)
    if (from < 0 || to < 0) return null
    if (from == to) return order.copyOf()
    val list = order.toMutableList()
    list.add(to, list.removeAt(from))
    return list.toIntArray()
}
