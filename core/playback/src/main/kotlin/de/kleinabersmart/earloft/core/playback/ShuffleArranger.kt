package de.kleinabersmart.earloft.core.playback

import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.random.Random

/**
 * Keeps the shuffle order of the local music player: a [ForwardShuffleOrder] (review7 O1), and with smart shuffle ([smartOrder]) the
 * smart order for every new queue and whenever shuffle is turned on. Both happen on the application thread right after the change,
 * in the listener of the new timeline: before the player loads anything after the start title and before [StreamPreloader] looks
 * ahead (it waits for `onEvents`). Without smart shuffle a new queue keeps the random order of [ForwardShuffleOrder.cloneAndSet],
 * and "shuffle on" puts the current title first ([ForwardShuffleOrder.startingAt]).
 *
 * [smartOrder] answers synchronously ([SmartShuffler.order]); until its setting and listening history are loaded ([isReady]) it
 * may give no order or leave out the history. [onReady] then orders the queue once more, if nothing after the start title has
 * played yet.
 *
 * A restored queue gets the order it was saved with ([restoredOrder], [QueuePersistence.takeRestoredOrder]) instead of a new one:
 * the titles played before the restart stay behind the current one.
 */
@OptIn(UnstableApi::class)
internal class ShuffleArranger(
    private val player: ExoPlayer,
    private val smartOrder: (items: List<MediaItem>, startIndex: Int) -> IntArray?,
    private val isReady: () -> Boolean = { true },
    private val describe: ((items: List<MediaItem>, order: IntArray) -> String)? = null,
    random: Random = Random,
    private val restoredOrder: (items: List<MediaItem>, startIndex: Int) -> IntArray? = { _, _ -> null },
) : Player.Listener {

    private var newQueue = false
    private var arrangedBeforeReady = false

    /** Set while [appendingToEnd] runs; application thread only. */
    private var appending = false

    // The current index is only read on the application thread; the playback thread may rebuild the order too.
    private val shuffleOrder = ForwardShuffleOrder(
        currentIndex = { if (onApplicationThread()) player.currentMediaItemIndex else C.INDEX_UNSET },
        random = random,
        onNewQueue = { if (onApplicationThread()) newQueue = true },
        appendsToEnd = { onApplicationThread() && appending },
    )

    /**
     * Runs [add], which appends titles to the end of the list without an index ("add to queue" from the app, Android Auto or the
     * watch): they join the end of the playback order even when the current title is the last of the list (review8 I1). The
     * player rebuilds its shuffle order right away, on the application thread.
     */
    fun appendingToEnd(add: () -> Unit) {
        appending = true
        try {
            add()
        } finally {
            appending = false
        }
    }

    fun attach() {
        player.setShuffleOrder(shuffleOrder)
        player.addListener(this)
    }

    /**
     * With shuffle: title [index] takes the place of title [target] in the playback order ([movedInOrder]), the list stays as it is
     * (dragging in the queue shown in playback order). `false` without shuffle or if one of them isn't in the queue.
     */
    fun moveInPlayOrder(index: Int, target: Int): Boolean {
        if (!player.shuffleModeEnabled) return false
        val order = shuffledOrderOf(player.currentTimeline) ?: return false
        val moved = movedInOrder(order, index, target) ?: return false
        if (!moved.contentEquals(order)) player.setShuffleOrder(shuffleOrder.withOrder(moved))
        return true
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
        val fresh = newQueue
        newQueue = false
        if (fresh && player.shuffleModeEnabled) arrange(randomFallback = false, newQueue = true)
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        // Turned on in the middle of a queue: from the current title on everything else still plays (review7 O1).
        if (shuffleModeEnabled) arrange(randomFallback = true)
    }

    /** The history has arrived: a queue ordered without it gets its order again, unless titles after the start one played. */
    fun onReady() {
        if (!arrangedBeforeReady) return
        arrangedBeforeReady = false
        val untouched = player.currentTimeline.let { !it.isEmpty && it.getFirstWindowIndex(true) == player.currentMediaItemIndex }
        if (player.shuffleModeEnabled && untouched) arrange(randomFallback = false)
    }

    private fun arrange(randomFallback: Boolean, newQueue: Boolean = false) {
        val count = player.mediaItemCount
        if (count == 0) return
        val current = player.currentMediaItemIndex
        val items = List(count, player::getMediaItemAt)
        if (newQueue) {
            restoredOrder(items, current)?.takeIf { it.size == count }?.let { order ->
                player.setShuffleOrder(shuffleOrder.withOrder(order))
                arrangedBeforeReady = false
                Log.d(TAG, "Restored the saved order: $count titles, ${order.indexOf(current)} played before the current one")
                return
            }
        }
        // Asked before the order: the history may arrive on another thread in between, then the order still lacks it.
        val ready = isReady()
        val spoken = items.any { it.isSpoken }
        val smart = if (spoken) null else smartOrder(items, current)
        // Also without an answer: before the setting is loaded (a queue restored at a cold start) there is none yet.
        arrangedBeforeReady = !ready && !spoken
        when {
            smart != null -> {
                player.setShuffleOrder(shuffleOrder.withOrder(smart))
                describe?.let { Log.d(TAG, it(items, smart)) }
            }
            randomFallback -> player.setShuffleOrder(shuffleOrder.startingAt(count, current))
        }
    }

    private fun onApplicationThread() = Looper.myLooper() == player.applicationLooper

    private companion object {
        const val TAG = "SmartShuffle"
    }
}
