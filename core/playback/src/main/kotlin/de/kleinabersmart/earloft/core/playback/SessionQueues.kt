package de.kleinabersmart.earloft.core.playback

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import kotlinx.coroutines.CoroutineScope

/**
 * New queues for the session player and the music queue while casting. Media3's `RemoteCastPlayer` only holds the receiver's window
 * and knows no shuffle, so the player's own queue isn't saved then; this saves the whole queue as the phone would get it back
 * ([QueuePersistence.saveRemoteQueue]), so it comes back after the process ended without a rejoin. Books and episodes keep their
 * progress elsewhere. Main thread.
 */
internal class SessionQueues(
    private val queuePersistence: QueuePersistence,
    private val playerFactory: SessionPlayerFactory?,
    private val scope: CoroutineScope,
    /** Smart shuffle for choosing from long lists and for the order the cast receiver gets; `null`: plain random. */
    private val smartShuffler: SmartShuffler? = null,
) {
    /** [limitQueue] for a new music queue, with smart shuffle's choice ([SmartShuffler.limitedQueue]). */
    fun <T> limit(items: List<T>, startIndex: Int, shuffle: Boolean, songId: (T) -> Long?): LimitedQueue<T> =
        smartShuffler?.limitedQueue(items, startIndex, shuffle, songId) ?: limitQueue(items, startIndex, shuffle)

    /**
     * A new queue for [player]: if it is longer than the player allows (cast: 50 titles, one message to the receiver), a window
     * containing the start title ([queueWindow]); the factory hands over the rest later ([SessionPlayerFactory.onQueueReplaced]).
     * Every new queue goes through here: a book with 120 files or a restored music queue in one message would be discarded by
     * the receiver (review4 T11). With [shuffle] the cast receiver gets the queue already shuffled, also a short one: it knows no
     * shuffle and played a resumed queue (headphones, car, voice) in list order (review5 C3); with smart shuffle in its order. A
     * music queue started while casting goes to the factory in list order with its [shuffle] ([SessionPlayerFactory.onRemoteMusicQueue]):
     * until 2026-12-15 the app shuffled it itself, and back on the phone the shuffled list stayed with shuffle off (C3). A
     * music queue holds at most [MAX_MUSIC_QUEUE] titles ([limit]); the callers limit long lists before, this catches the rest.
     */
    @OptIn(UnstableApi::class)
    fun windowed(
        player: Player,
        items: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
        shuffle: Boolean,
    ): MediaItemsWithStartPosition {
        val limited = if (items.size > MAX_MUSIC_QUEUE && items.none { it.isSpoken }) limit(items, startIndex, shuffle) { it.songId } else null
        val queue = limited?.items ?: items
        val start = limited?.startIndex ?: startIndex
        val forwardOnly = player.isCasting
        if (forwardOnly && queue.isNotEmpty() && queue.all { it.songId != null }) {
            saveNew(queue, start, startPositionMs, shuffle)
            playerFactory?.onRemoteMusicQueue(queue, shuffle)
        }
        val maxSize = playerFactory?.maxQueueSize(player) ?: Int.MAX_VALUE
        val smartOrder = smartShuffler?.takeIf { queue.none { it.isSpoken } }?.let { it::order }
        val window = sessionWindow(queue, start, maxSize, shuffle, forwardOnly, smartOrder = smartOrder)
        if (window == null) {
            playerFactory?.onQueueReplaced(emptyList(), emptyList())
            return MediaItemsWithStartPosition(queue, start, startPositionMs)
        }
        playerFactory?.onQueueReplaced(window.before, window.after)
        return MediaItemsWithStartPosition(window.items, window.startIndex, startPositionMs)
    }

    /**
     * Saves the music queue of [player] while casting whenever it changes: titles added, moved or removed on the receiver, or only
     * among the held-back ones, which the player's timeline doesn't report ([SessionPlayerFactory.setHeldBackListener]). A burst
     * of changes (dragging, several titles added) is saved once, [SAVE_DELAY_MS] after the last; the queue, current title and
     * position are read then, not at the change: a title that started meanwhile was otherwise saved back to the one before, near its
     * end, over what [QueuePersistence.saveRemotePosition] had just written.
     */
    fun attach(player: Player) {
        val handler = Handler(player.applicationLooper)
        val save = Runnable { saveChanged(player) }
        val trim = Runnable { dropPlayedBeyondLimit(player) }
        fun changed() {
            handler.removeCallbacks(save)
            handler.postDelayed(save, SAVE_DELAY_MS)
        }
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
                changed()
                // Not from within the listener: the removal changes the timeline again.
                handler.removeCallbacks(trim)
                handler.post(trim)
            }
        })
        playerFactory?.setHeldBackListener { changed() }
    }

    /**
     * A music queue that grew beyond [MAX_MUSIC_QUEUE] (titles added, endless mix) loses its oldest played titles ([playedToDrop]),
     * in runs of neighbors from the back, since every removal saves the queue. Not while casting (the receiver has its own window
     * and the factory a reserve), not with a book or episode, and not with "repeat all": the titles before the current one play again
     * in the next round (review7 O4); adding then only fills the room left ([upcomingMusic]).
     */
    private fun dropPlayedBeyondLimit(player: Player) {
        if (player.isCasting || player.currentMediaItem?.songId == null || player.repeatMode == Player.REPEAT_MODE_ALL) return
        val timeline = player.currentTimeline
        val drop = playedToDrop(player.mediaItemCount, player.currentMediaItemIndex) { index ->
            timeline.getPreviousWindowIndex(index, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
        }
        drop.runs().asReversed().forEach { run -> player.removeMediaItems(run.first, run.last + 1) }
    }

    /** Ascending indices as runs of neighbors. */
    private fun List<Int>.runs(): List<IntRange> {
        val runs = mutableListOf<IntRange>()
        for (index in this) {
            val last = runs.lastOrNull()
            if (last != null && last.last + 1 == index) runs[runs.lastIndex] = last.first..index else runs += index..index
        }
        return runs
    }

    /**
     * A music queue set while casting, saved in list order right away, with its [shuffle]: on the phone starting one sets it too,
     * and after a restart (rejoined or not) it applies again (C3).
     */
    private fun saveNew(items: List<MediaItem>, startIndex: Int, startPositionMs: Long, shuffle: Boolean) {
        val songIds = items.map { it.songId ?: return }
        if (songIds.isEmpty()) return
        val position = if (startPositionMs == C.TIME_UNSET) 0L else startPositionMs
        queuePersistence.saveRemoteQueue(songIds, startIndex.coerceIn(0, songIds.lastIndex), position, scope, shuffle)
    }

    /**
     * While casting music: the whole queue as the phone would get it back ([SessionPlayerFactory.remoteQueue]). Not while a book
     * plays or the receiver hasn't reported the handed-over queue yet; an empty receiver (another app took it over, loading failed)
     * saves nothing.
     */
    private fun saveChanged(player: Player) {
        if (!player.isCasting || player.currentMediaItem?.isSpoken == true || player.awaitsRemoteQueue) return
        val (items, index) = playerFactory?.remoteQueue() ?: return
        val songIds = items.map { it.songId ?: return }
        if (songIds.isEmpty()) return
        queuePersistence.saveRemoteQueue(songIds, index.coerceIn(0, songIds.lastIndex), player.currentPosition, scope)
    }

    private val Player.isCasting: Boolean get() = deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE

    private companion object {
        const val SAVE_DELAY_MS = 1_000L
    }
}
