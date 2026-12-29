package de.kleinabersmart.earloft.cast

import android.os.Handler
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.PlayerTransferState
import androidx.media3.common.util.UnstableApi
import de.kleinabersmart.earloft.core.playback.DelegatingListener
import kotlin.math.abs

/**
 * The cast receiver loads a new queue with `autoplay = playWhenReady`. The app, however, first calls
 * `setMediaItems` and then `play()` – if it was paused before, the LOAD goes out without autoplay and the `play()`
 * hits the receiver mid-load and fizzles out (seen on the device: new queue there, but paused).
 * That's why "play" is held back until the receiver is ready after loading. Locally nothing changes.
 *
 * Same when connecting: the handover loads the phone's queue on the receiver without going through this player.
 * A "play" during that load was rejected by the receiver ("Invalid Request", no media session yet), it then reported
 * no queue anymore, and after 20 s (the factory's load watch) everything came back to the phone (seen on the
 * device, 2026-11-13). Books from Audiobookshelf take 10–12 s there, hence the long deadline [LOAD_TIMEOUT_MS].
 *
 * Every new queue that goes out while casting is reported via [onRemoteQueue] (as the state for the phone in case the
 * receiver can't load it). If someone removes everything up to the end while casting (mix "play next"), that is reported via
 * [onClearedToEnd]: whatever is still in the factory's reserve then counts as removed too. Likewise, removing everything before the
 * current title ("clear queue") is reported via [onClearedBefore]: what lay before the window counts as removed (review4 T10).
 *
 * Seeks can be held back briefly ([holdSeeks]) while the factory removes played titles before the current one from the
 * receiver: `RemoteCastPlayer` works with a seek's index until it is confirmed, and if the receiver reports
 * the shorter queue during that time, Media3 (1.11.1) gets it wrong and the app crashes (seen on the device,
 * 2026-11-18). Likewise while it adds a chunk: a seek carries the queue's sequence number as last reported, and one sent before
 * the receiver reported the chunk was rejected ("Invalid Request", seen on the device, 2026-12-15). When the last seek happened is
 * stored in [lastSeekAtMs].
 *
 * The cast player knows no shuffle and always reports it off. While casting music the shuffle comes from [remoteShuffle] instead (the
 * phone's, switched by the factory, `music_improvements.md` B3), so the app, the watch and the notification show it; listeners get
 * that value too, and [reportShuffleChanged] tells them when it changes. Setting it still goes nowhere: the factory reorders the queue.
 */
@OptIn(UnstableApi::class)
internal class DeferredRemotePlayPlayer(
    player: Player,
    private val onRemoteQueue: (PlayerTransferState) -> Unit = {},
    private val onClearedToEnd: () -> Unit = {},
    private val onClearedBefore: () -> Unit = {},
    /** The music's shuffle while casting music; `null` otherwise, then the player's own applies. Main thread. */
    private val remoteShuffle: () -> Boolean? = { null },
) : ForwardingPlayer(player) {

    private val handler = Handler(player.applicationLooper)
    private val giveUp = Runnable { finishLoad() }
    private var loading = false
    private var playAfterLoad = false
    private var playAfterSwitch = false

    /** `SystemClock.elapsedRealtime()` of the last seek. */
    var lastSeekAtMs = 0L
        private set
    private var seeksHeld = false
    private val heldSeeks = ArrayList<() -> Unit>()

    /** The listeners added to this player, each with its wrapper that reports [getShuffleModeEnabled]. */
    private val shuffleListeners = LinkedHashMap<Player.Listener, Player.Listener>()

    /** The shuffle last reported to the listeners. */
    private var reportedShuffle = player.shuffleModeEnabled

    init {
        player.addListener(object : Player.Listener {
            // A book after a song, or the switch to or from the receiver: the shuffle shown may change without the player's event.
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = reportShuffleChanged()

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED) finishLoad()
            }

            override fun onPlayerError(error: PlaybackException) {
                playAfterLoad = false
                finishLoad()
            }

            override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
                playAfterLoad = false
                finishLoad()
                val playOnReceiver = playAfterSwitch && deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
                playAfterSwitch = false
                // When connecting: if the receiver is already running (rejoin), it's ready; otherwise the handover is loading.
                if (playbackState != Player.STATE_READY) startLoad()
                if (playOnReceiver) play()
                reportShuffleChanged()
            }
        })
    }

    override fun getShuffleModeEnabled(): Boolean = remoteShuffle() ?: super.getShuffleModeEnabled()

    override fun addListener(listener: Player.Listener) {
        val wrapped = shuffleListeners.getOrPut(listener) { ShuffleListener(listener) }
        super.addListener(wrapped)
    }

    override fun removeListener(listener: Player.Listener) {
        shuffleListeners.remove(listener)?.let { super.removeListener(it) }
    }

    /** Main thread. Tells the listeners if [getShuffleModeEnabled] changed since it was last reported. */
    fun reportShuffleChanged() {
        val shuffle = shuffleModeEnabled
        if (shuffle == reportedShuffle) return
        reportedShuffle = shuffle
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED).build())
        shuffleListeners.keys.toList().forEach { listener ->
            listener.onShuffleModeEnabledChanged(shuffle)
            listener.onEvents(this, events)
        }
    }

    /** Reports the shuffle this player shows, not the cast player's. */
    private inner class ShuffleListener(private val listener: Player.Listener) : DelegatingListener(listener) {
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            reportedShuffle = this@DeferredRemotePlayPlayer.shuffleModeEnabled
            listener.onShuffleModeEnabledChanged(reportedShuffle)
        }
    }

    override fun setMediaItems(mediaItems: List<MediaItem>) {
        startLoad()
        reportRemoteQueue(mediaItems, 0, 0)
        super.setMediaItems(mediaItems)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
        startLoad()
        reportRemoteQueue(mediaItems, 0, 0)
        super.setMediaItems(mediaItems, resetPosition)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        if (startPositionMs != C.TIME_UNSET && playbackState != Player.STATE_IDLE && isRemoteQueue(mediaItems)) {
            seekWithin(startIndex, startPositionMs)
            return
        }
        startLoad()
        reportRemoteQueue(mediaItems, startIndex, startPositionMs)
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }

    private fun reportRemoteQueue(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        if (deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE || mediaItems.isEmpty()) return
        val state = PlayerTransferState.builderFromPlayer(this)
            .setMediaItems(mediaItems)
            .setCurrentMediaItemIndex(startIndex.coerceIn(0, mediaItems.lastIndex))
            .setCurrentPosition(if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs)
            .build()
        onRemoteQueue(state)
    }

    /**
     * Whether [mediaItems] is exactly the receiver's queue. Resuming playback (media button, review5 P15) hands the current titles
     * back to `setMediaItems`; loading them again would only reload the receiver, and a second "play" moments later loaded them
     * once more: in between the receiver reported its queue and then briefly none, the factory's load watch took that for a
     * discarded queue and ended the session (seen on the device, 2026-11-28).
     *
     * Only with a position, as resuming hands over, and with a receiver that has the queue loaded: without one the same list
     * should start anew (album tapped again, voice search for what is playing), and a receiver left idle after an error has
     * nothing to seek in (review5 8.16 C1).
     */
    private fun isRemoteQueue(mediaItems: List<MediaItem>): Boolean =
        deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE && mediaItems.isNotEmpty() && mediaItems.size == mediaItemCount &&
            mediaItems.indices.all { mediaItems[it].mediaId == getMediaItemAt(it).mediaId }

    /** Instead of reloading the same queue: only where it should start, unless it is already there. */
    private fun seekWithin(startIndex: Int, startPositionMs: Long) {
        val index = startIndex.coerceIn(0, mediaItemCount - 1)
        if (index != currentMediaItemIndex || abs(startPositionMs - currentPosition) > SAME_POSITION_MS) seekTo(index, startPositionMs)
    }

    /** Inside [withoutClearing]: removals tidy up and are no clearing by the user. */
    private var tidying = false

    /** Main thread. Removals in [block] report neither [onClearedToEnd] nor [onClearedBefore] (missing songs, review4 8.6 Y9). */
    fun withoutClearing(block: () -> Unit) {
        tidying = true
        try {
            block()
        } finally {
            tidying = false
        }
    }

    override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
        if (deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE && !tidying) {
            if (toIndex >= mediaItemCount) onClearedToEnd()
            if (fromIndex == 0 && toIndex > 0 && toIndex == currentMediaItemIndex) onClearedBefore()
        }
        super.removeMediaItems(fromIndex, toIndex)
    }

    /** Empty lists (everything went into the reserve) would be an empty cast message. */
    override fun addMediaItems(mediaItems: List<MediaItem>) {
        if (mediaItems.isNotEmpty()) super.addMediaItems(mediaItems)
    }

    override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
        if (mediaItems.isNotEmpty()) super.addMediaItems(index, mediaItems)
    }

    /** Main thread. Collect seeks from now on until [releaseSeeks]. */
    fun holdSeeks() {
        seeksHeld = true
    }

    /**
     * Main thread. Executes the collected seeks in order. They go out only now, so they count as the last seek from now: a removal
     * sent right after one of them (the factory trying again) was reported while the seek was unconfirmed, and Media3 crashed
     * (seen on the device, 2026-12-15).
     */
    fun releaseSeeks() {
        if (!seeksHeld) return
        seeksHeld = false
        val held = heldSeeks.toList()
        heldSeeks.clear()
        if (held.isNotEmpty()) lastSeekAtMs = SystemClock.elapsedRealtime()
        held.forEach { it() }
    }

    /** Main thread, while seeks are held: a seek in the current title that goes out before the collected ones. */
    fun seekBeforeHeld(positionMs: Long) {
        heldSeeks.add(0) { super.seekTo(positionMs) }
    }

    private fun seek(action: () -> Unit) {
        lastSeekAtMs = SystemClock.elapsedRealtime()
        if (seeksHeld) heldSeeks += action else action()
    }

    /**
     * A seek to an index: if it waits until titles before it are removed, it then targets the title that was there at the time of the call.
     * `null` if it no longer exists.
     */
    private fun indexAfterHold(mediaItemIndex: Int, mediaId: String?): Int? {
        if (mediaId == null || mediaItemIndex in 0 until mediaItemCount && getMediaItemAt(mediaItemIndex).mediaId == mediaId) {
            return mediaItemIndex
        }
        return (0 until mediaItemCount).firstOrNull { getMediaItemAt(it).mediaId == mediaId }
    }

    private fun mediaIdAt(mediaItemIndex: Int): String? =
        mediaItemIndex.takeIf { it in 0 until mediaItemCount }?.let { getMediaItemAt(it).mediaId }

    override fun seekToDefaultPosition() = seek { super.seekToDefaultPosition() }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        val mediaId = mediaIdAt(mediaItemIndex)
        seek { indexAfterHold(mediaItemIndex, mediaId)?.let { super.seekToDefaultPosition(it) } }
    }

    override fun seekTo(positionMs: Long) = seek { super.seekTo(positionMs) }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        val mediaId = mediaIdAt(mediaItemIndex)
        seek { indexAfterHold(mediaItemIndex, mediaId)?.let { super.seekTo(it, positionMs) } }
    }

    override fun seekBack() = seek { super.seekBack() }
    override fun seekForward() = seek { super.seekForward() }
    override fun seekToPrevious() = seek { super.seekToPrevious() }
    override fun seekToPreviousMediaItem() = seek { super.seekToPreviousMediaItem() }
    override fun seekToNext() = seek { super.seekToNext() }
    override fun seekToNextMediaItem() = seek { super.seekToNextMediaItem() }

    override fun play() {
        if (loading) playAfterLoad = true else super.play()
    }

    override fun pause() {
        playAfterLoad = false
        super.pause()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady && loading) {
            playAfterLoad = true
            return
        }
        if (!playWhenReady) playAfterLoad = false
        super.setPlayWhenReady(playWhenReady)
    }

    /**
     * Main thread, while switching to the receiver (the handover runs before the device change is reported): once switched, the
     * receiver should play as soon as it is ready. The app rejoins a running session with the receiver's own state, which may be
     * paused; a "play" that started the phone just before was lost with that (seen on the device, 2026-11-28).
     */
    fun playOnceSwitched() {
        playAfterSwitch = true
    }

    /**
     * Main thread. The rejoined session turned out not to be the previous one: a play from [playOnceSwitched] that hasn't gone
     * out yet is dropped, including one waiting for the receiver to get ready.
     */
    fun cancelPlayOnceSwitched() {
        playAfterSwitch = false
        playAfterLoad = false
    }

    /** Only needed when loading without autoplay: removed and paused. */
    private fun startLoad() {
        if (deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE || playWhenReady) return
        loading = true
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, LOAD_TIMEOUT_MS)
    }

    private fun finishLoad() {
        if (!loading) return
        loading = false
        handler.removeCallbacks(giveUp)
        if (playAfterLoad) {
            playAfterLoad = false
            super.play()
        }
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 20_000L

        /** A start position this close to the current one counts as the same (the receiver kept playing in between). */
        const val SAME_POSITION_MS = 2_000L
    }
}
