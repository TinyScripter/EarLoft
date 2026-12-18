package de.kleinabersmart.earloft.core.playback

/**
 * The part of a queue that is currently not in the player (cast: the receiver only holds about 50 titles).
 * [after] is handed over piece by piece ([take]) as the player approaches the end; in return played titles move from the
 * player to [before] ([keepBefore]). [before] (what lay before the window) and the rest are added back when switching back
 * to the phone ([complete]). With "repeat all" the reserve is a ring ([nextRound]). Main thread only.
 * [keyOf] identifies a title across the player (the receiver reports its own copies of the items). [onChanged] follows every change
 * (the cast player keeps a [snapshot] for rejoining a session after a restart).
 */
class QueueReserve<T>(
    private val keyOf: (T) -> Any? = { it },
    private val onChanged: () -> Unit = {},
) {

    private var before: List<T> = emptyList()
    private val after = ArrayDeque<T>()

    /** Key of the list's first title once [nextRound] has rotated the list; [complete] turns it back. */
    private var listStart: Any? = null
    private var rotated = false

    /** By how many titles [nextRound] has rotated the list in total; tells apart several titles with the key [listStart]. */
    private var rotatedBy = 0

    /** Whether [clearBefore] or [clearAfter] ran since the last [reset] or [restore]; [restoreUnder] then leaves that side cleared. */
    private var beforeCleared = false
    private var afterCleared = false

    /** How many titles can still be handed over. */
    val remaining: Int get() = after.size

    /** Neither anything before nor anything after. */
    fun isEmpty(): Boolean = before.isEmpty() && after.isEmpty()

    /** Whether something lay before the window or was played and taken out of the player. */
    val hasBefore: Boolean get() = before.isNotEmpty()

    /** Whether [nextRound] has rotated the list ([endRounds] turns it back). */
    val isRotated: Boolean get() = rotated

    fun reset(before: List<T> = emptyList(), after: List<T> = emptyList()) {
        this.before = before
        this.after.clear()
        this.after.addAll(after)
        listStart = null
        rotated = false
        rotatedBy = 0
        beforeCleared = false
        afterCleared = false
        onChanged()
    }

    /** Everything [restore] needs to bring the reserve back. */
    data class Snapshot<T>(
        val before: List<T>,
        val after: List<T>,
        val listStart: Any? = null,
        val rotated: Boolean = false,
        val rotatedBy: Int = 0,
    ) {
        /** The same reserve with other items ([transform]); those it returns `null` for are left out. */
        fun <R : Any> mapNotNull(transform: (T) -> R?): Snapshot<R> =
            Snapshot(before.mapNotNull(transform), after.mapNotNull(transform), listStart, rotated, rotatedBy)
    }

    fun snapshot(): Snapshot<T> = Snapshot(before, after.toList(), listStart, rotated, rotatedBy)

    /** Back to [snapshot] (rejoining a cast session after a restart). */
    fun restore(snapshot: Snapshot<T>) {
        before = snapshot.before
        after.clear()
        after.addAll(snapshot.after)
        listStart = snapshot.listStart
        rotated = snapshot.rotated
        rotatedBy = snapshot.rotatedBy
        beforeCleared = false
        afterCleared = false
        onChanged()
    }

    /**
     * Back to [snapshot] like [restore], keeping what changed since the last [reset] (rejoining a cast session waits for the receiver to
     * report its window; meanwhile titles can be added, a mix can start or the queue can be cleared): titles appended since follow the
     * restored ones, and a side cleared since ([clearBefore], [clearAfter]) stays cleared. Until 2026-12-18 the snapshot replaced
     * everything: added titles were lost, and the queue cleared or replaced by a mix came back.
     */
    fun restoreUnder(snapshot: Snapshot<T>) {
        val restoredBefore = if (beforeCleared) emptyList() else snapshot.before
        val restoredAfter = if (afterCleared) emptyList() else snapshot.after
        before = restoredBefore + before
        val added = after.toList()
        after.clear()
        after.addAll(restoredAfter)
        after.addAll(added)
        // Clearing what lay before the window ends the rounds as well ([clearBefore]).
        if (beforeCleared) {
            listStart = null
            rotated = false
            rotatedBy = 0
        } else {
            listStart = snapshot.listStart
            rotated = snapshot.rotated
            rotatedBy = snapshot.rotatedBy
        }
        beforeCleared = false
        afterCleared = false
        onChanged()
    }

    /**
     * "Repeat all" and nothing left to hand over: what lay before the window (and what was played and taken out) becomes the next
     * round, so after the last title the receiver continues with the list's first instead of the oldest one it still holds.
     * @return whether there is something to hand over now.
     */
    fun nextRound(): Boolean {
        if (after.isNotEmpty() || before.isEmpty()) return false
        if (!rotated) {
            listStart = keyOf(before.first())
            rotated = true
        }
        rotatedBy += before.size
        after.addAll(before)
        before = emptyList()
        onChanged()
        return true
    }

    fun clear() = reset()

    /** Whatever still was to be handed over is dropped; what lay before the window stays. */
    fun clearAfter() {
        after.clear()
        afterCleared = true
        onChanged()
    }

    /**
     * "Repeat all" was switched off after [nextRound]: the list no longer goes round, so the reserve goes back to list order, as
     * [complete] returns it. If the player's [window] spans the list's end (the next round was already handed over), the part on the
     * other side of the end from [windowIndex] has to leave the player: before the end, the next round's beginning (otherwise the
     * player plays it beyond the end); after it, the played end of the previous round (it belongs behind everything still pending,
     * otherwise playback stops before the list's end). Returns those window indices, empty if nothing has to leave (G41 part 2).
     * Once they are gone, the reserve and the rest of the window are in list order.
     */
    fun endRounds(window: List<T>, windowIndex: Int): IntRange {
        if (!rotated) return IntRange.EMPTY
        val all = before + window + after
        val start = if (all.isEmpty()) 0 else startOf(all)
        listStart = null
        rotated = false
        rotatedBy = 0
        if (all.isEmpty()) {
            onChanged()
            return IntRange.EMPTY
        }
        val list = all.subList(start, all.size) + all.subList(0, start)
        // Where the list's beginning lies in the window; at 0 or outside, the window is in one piece in list order.
        val split = start - before.size
        val leaving: IntRange
        if (split <= 0 || split >= window.size) {
            val first = Math.floorMod(before.size - start, all.size)
            setAround(list, first, first + window.size)
            leaving = IntRange.EMPTY
        } else if (windowIndex in 0 until split) {
            // window[0, split) ends the list: it stays, the next round's beginning behind it leaves.
            setAround(list, list.size - split, list.size)
            leaving = split until window.size
        } else {
            // window[split, size) begins the list: it stays, the played end of the previous round in front of it leaves.
            setAround(list, 0, window.size - split)
            leaving = 0 until split
        }
        onChanged()
        return leaving
    }

    /** [list] around a window that holds its titles from [windowStart] (inclusive) to [windowEnd] (exclusive). */
    private fun setAround(list: List<T>, windowStart: Int, windowEnd: Int) {
        before = list.subList(0, windowStart).toList()
        after.clear()
        after.addAll(list.subList(windowEnd, list.size))
    }

    /**
     * Everything before the current title was removed ("clear queue" while casting): what lay before the window and what was played
     * and taken out of the player is dropped too, otherwise [complete] and [nextRound] would bring it back (review4 T10).
     */
    fun clearBefore() {
        before = emptyList()
        listStart = null
        rotated = false
        rotatedBy = 0
        beforeCleared = true
        onChanged()
    }

    /**
     * Drops the titles [matches] selects (e.g. songs that no longer exist) from both sides; the rest keeps its order. [window] is
     * what the player held before it dropped them: titles that [nextRound] moved behind the others (the end of the whole list, by
     * then mostly handed over to the player) no longer count for the rotation (review4 rest, A3).
     */
    fun removeIf(window: List<T>, matches: (T) -> Boolean) {
        if (rotated) {
            val all = before + window + after
            if (all.isNotEmpty()) {
                val moved = all.takeLast(rotatedBy % all.size)
                rotatedBy = rotatedBy % all.size - moved.count(matches)
            }
        }
        before = before.filterNot(matches)
        after.removeAll(matches)
        onChanged()
    }

    /** Played titles removed from the player to make room: they belong after the existing [before]. */
    fun keepBefore(items: List<T>) {
        before = before + items
        onChanged()
    }

    /** Appends [items] after everything still pending. */
    fun append(items: List<T>) {
        after.addAll(items)
        onChanged()
    }

    /** The next at most [count] titles, without taking them. */
    fun peek(count: Int): List<T> = after.take(count)

    /** Takes the next at most [count] titles. */
    fun take(count: Int): List<T> {
        val taken = ArrayList<T>(minOf(count, after.size))
        while (taken.size < count && after.isNotEmpty()) taken.add(after.removeFirst())
        if (taken.isNotEmpty()) onChanged()
        return taken
    }

    /**
     * [items], sent to the player from the front ([peek]), have arrived there: they leave the reserve. Only as far as the front still
     * matches them (by [keyOf]); something removed in between (e.g. a song that no longer exists) ends the match.
     */
    fun handedOver(items: List<T>) {
        var count = 0
        while (count < items.size && count < after.size && keyOf(after[count]) == keyOf(items[count])) count++
        if (count == 0) return
        repeat(count) { after.removeFirst() }
        onChanged()
    }

    /** The complete list around [window] and the index of [windowIndex] in it. */
    fun complete(window: List<T>, windowIndex: Int): Pair<List<T>, Int> {
        val index = if (windowIndex < 0) windowIndex else windowIndex + before.size
        val all = before + window + after
        // After [nextRound] the list is rotated; it goes back to the phone in its original order.
        // If the first title occurs more than once, the one where the rotation puts the start (review G41); titles added since
        // shift it only a little, so the nearest occurrence counts.
        if (!rotated || all.isEmpty()) return all to index
        val start = startOf(all)
        if (start == 0) return all to index
        val unrotated = all.subList(start, all.size) + all.subList(0, start)
        return unrotated to if (index < 0) index else (index - start + all.size) % all.size
    }

    /** Where the list begins in [all] (`before + window + after`, not empty) after [nextRound] rotated it. */
    private fun startOf(all: List<T>): Int {
        val matches = all.indices.filter { keyOf(all[it]) == listStart }
        val expected = (all.size - rotatedBy % all.size) % all.size
        // The first title itself was removed (review4 rest, A3): the rotation still says where the list began.
        return if (matches.isEmpty()) {
            expected
        } else {
            matches.minBy { minOf(Math.floorMod(it - expected, all.size), Math.floorMod(expected - it, all.size)) }
        }
    }
}
