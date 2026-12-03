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
) {
    /**
     * A new queue for [player]: if it is longer than the player allows (cast: 50 titles, one message to the receiver), a window
     * containing the start title ([queueWindow]); the factory hands over the rest later ([SessionPlayerFactory.onQueueReplaced]).
     * Every new queue goes through here: a book with 120 files or a restored music queue in one message would be discarded by
     * the receiver (review4 T11). With [shuffle] the cast receiver gets the queue already shuffled, also a short one: it knows no
     * shuffle and played a resumed queue (headphones, car, voice) in list order (review5 C3).
     */
    @OptIn(UnstableApi::class)
    fun windowed(
        player: Player,
        items: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
        shuffle: Boolean,
    ): MediaItemsWithStartPosition {
        val forwardOnly = player.isCasting
        if (forwardOnly) saveNew(items, startIndex, startPositionMs)
        val maxSize = playerFactory?.maxQueueSize(player) ?: Int.MAX_VALUE
        val window = sessionWindow(items, startIndex, maxSize, shuffle, forwardOnly)
        if (window == null) {
            playerFactory?.onQueueReplaced(emptyList(), emptyList())
            return MediaItemsWithStartPosition(items, startIndex, startPositionMs)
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
        fun changed() {
            handler.removeCallbacks(save)
            handler.postDelayed(save, SAVE_DELAY_MS)
        }
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) changed()
            }
        })
        playerFactory?.setHeldBackListener { changed() }
    }

    /** A music queue set while casting, saved in list order right away. */
    private fun saveNew(items: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        val songIds = items.map { it.songId ?: return }
        if (songIds.isEmpty()) return
        val position = if (startPositionMs == C.TIME_UNSET) 0L else startPositionMs
        queuePersistence.saveRemoteQueue(songIds, startIndex.coerceIn(0, songIds.lastIndex), position, scope)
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
