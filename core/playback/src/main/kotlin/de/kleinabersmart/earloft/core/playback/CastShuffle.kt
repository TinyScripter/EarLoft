package de.kleinabersmart.earloft.core.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import kotlin.random.Random

/**
 * Shuffle switched while casting (`music_improvements.md` B3). The receiver knows no shuffle and plays its titles in the order it
 * holds them, so instead the queue around the current title is put in a new order. [upcoming]: the titles after the current one in
 * their new order. [before]: the titles before it (shuffle off: those that lie before it in the list).
 */
data class ShuffleSwitch<T>(val upcoming: List<T>, val before: List<T> = emptyList())

/**
 * How the queue plays once shuffle is switched [on] while [current] plays, as on the phone: [others] are all its other titles.
 * - On: all others follow in a new shuffled order; [order] gives the smart order of a list with its start title first
 *   ([SmartShuffler.order]), `null` from it plain random. The current title stays where it is.
 * - Off: the queue continues in list order after the current title. [listOrder] is the queue in list order with the current title at
 *   [currentListIndex]: the titles of [others] that lie after it come in that order, those before it go [ShuffleSwitch.before]. A
 *   title [listOrder] doesn't know (added while casting) comes last. Titles are matched by [keyOf], one that occurs more than once in
 *   turn.
 */
fun <T> switchShuffle(
    current: T,
    others: List<T>,
    on: Boolean,
    listOrder: List<T>,
    currentListIndex: Int,
    keyOf: (T) -> Any?,
    order: SmartShuffleOrder<T>? = null,
    random: Random = Random,
): ShuffleSwitch<T> {
    if (others.isEmpty()) return ShuffleSwitch(emptyList())
    if (on) {
        val items = listOf(current) + others
        val smart = order?.invoke(items, 0)?.takeIf { it.size == items.size && it.first() == 0 && it.toSet().size == items.size }
        return ShuffleSwitch(smart?.drop(1)?.map(items::get) ?: others.shuffled(random))
    }
    val positions = HashMap<Any?, ArrayDeque<Int>>()
    listOrder.forEachIndexed { index, item -> positions.getOrPut(keyOf(item)) { ArrayDeque() }.addLast(index) }
    positions[keyOf(current)]?.remove(currentListIndex)
    val rank = others.map { positions[keyOf(it)]?.removeFirstOrNull() ?: Int.MAX_VALUE }
    val sorted = others.indices.sortedWith(compareBy({ rank[it] }, { it }))
    return ShuffleSwitch(
        upcoming = sorted.filter { rank[it] > currentListIndex }.map(others::get),
        before = sorted.filter { rank[it] < currentListIndex }.map(others::get),
    )
}

/** All windows of [timeline] in shuffled playback order (without repeat), as the local player plays them with shuffle on. */
fun playOrderOf(timeline: Timeline): List<Int> {
    if (timeline.isEmpty) return emptyList()
    val order = ArrayList<Int>(timeline.windowCount)
    var index = timeline.getFirstWindowIndex(true)
    while (index != C.INDEX_UNSET && order.size < timeline.windowCount) {
        order += index
        index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, true)
    }
    return order
}

/**
 * The window for a player that holds at most [maxSize] titles and only plays forward (the cast receiver), taken from a queue that
 * plays in [order] (indices into the queue, e.g. the local player's shuffled order, [playOrderOf]) with [current] playing: the titles
 * from the current one on in that order, those played before it in [QueueWindow.before]. Only titles [keep] accepts (castable); if
 * the current one isn't, the next one in [order] starts (or the first at all). `null` if [order] doesn't hold [current].
 */
fun playOrderWindow(order: List<Int>, current: Int, maxSize: Int, keep: (Int) -> Boolean = { true }): QueueWindow<Int>? {
    val position = order.indexOf(current)
    if (position < 0) return null
    val kept = order.withIndex().filter { keep(it.value) }
    if (kept.isEmpty()) return QueueWindow(emptyList(), C.INDEX_UNSET)
    val start = kept.indexOfFirst { it.index >= position }.takeIf { it >= 0 } ?: 0
    val end = minOf(start + maxSize, kept.size)
    val indices = kept.map { it.value }
    return QueueWindow(
        items = indices.subList(start, end),
        startIndex = 0,
        before = indices.subList(0, start),
        after = indices.subList(end, indices.size),
    )
}
