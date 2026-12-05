package de.kleinabersmart.earloft.core.playback

import androidx.annotation.OptIn
import androidx.media3.common.AdPlaybackState
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util

/**
 * Episode by episode (concept 12.4): the player holds only the current episode, the next one is loaded when it ends. Android Auto and
 * other controllers of the platform session (Bluetooth) show the session's queue, which Media3 builds from the timeline: only the current
 * episode stood there. This wrapper appends the episodes that follow it in the app's queue ([upcoming]) to the timeline it reports,
 * without loading them into the player. Choosing one of them plays it ([onPlayUpcoming]), as from the app's queue.
 *
 * Only the timeline changes. Item count, next and previous and the available commands stay those of the player: no "next" button
 * appears, and code asking the session's player for its items (resumption, voice, queue limits) never sees the appended ones. They
 * carry a [MediaIds.spoken] ID ([isQueuedOnly]) and are only appended while the player holds nothing but the current episode's files.
 */
@OptIn(UnstableApi::class)
internal class UpcomingEpisodesPlayer(
    player: Player,
    private val onPlayUpcoming: (bookId: Long) -> Unit,
) : ForwardingPlayer(player) {

    /** The app's episode queue as playable items ([MediaIds.spoken]), the current episode possibly among them; main thread. */
    var upcoming: List<MediaItem> = emptyList()
        set(value) {
            if (field == value) return
            val before = currentTimeline
            field = value
            val after = currentTimeline
            if (after != before) reportTimeline(after)
        }

    /** The listeners registered here and what was registered for them at the wrapped player; main thread. */
    private val listeners = LinkedHashMap<Player.Listener, Player.Listener>()

    private var cachedBase: Timeline? = null
    private var cachedUpcoming: List<MediaItem>? = null
    private var cached: Timeline = Timeline.EMPTY

    override fun getCurrentTimeline(): Timeline = extended(super.getCurrentTimeline())

    override fun addListener(listener: Player.Listener) {
        if (listener in listeners) return
        val extending = ExtendingListener(listener)
        listeners[listener] = extending
        super.addListener(extending)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)?.let { super.removeListener(it) }
    }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        if (!playAppended(mediaItemIndex)) super.seekToDefaultPosition(mediaItemIndex)
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (!playAppended(mediaItemIndex)) super.seekTo(mediaItemIndex, positionMs)
    }

    /** An appended entry was chosen (Auto's queue uses its index): its episode starts instead. */
    private fun playAppended(mediaItemIndex: Int): Boolean {
        val base = super.getCurrentTimeline()
        val item = appendedTo(base).getOrNull(mediaItemIndex - base.windowCount) ?: return false
        val bookId = MediaIds.spokenId(item.mediaId) ?: return false
        onPlayUpcoming(bookId)
        return true
    }

    private fun extended(base: Timeline): Timeline {
        if (base === cachedBase && upcoming === cachedUpcoming) return cached
        val appended = appendedTo(base)
        cached = if (appended.isEmpty()) base else AppendedTimeline(base, appended)
        cachedBase = base
        cachedUpcoming = upcoming
        return cached
    }

    /** What follows [base]: nothing unless it holds only the files of one episode, which is then left out of [upcoming]. */
    private fun appendedTo(base: Timeline): List<MediaItem> {
        if (base.isEmpty || upcoming.isEmpty()) return emptyList()
        val window = Timeline.Window()
        val first = base.getWindow(0, window).mediaItem
        val episodeId = first.bookId?.takeIf { first.isEpisode } ?: return emptyList()
        for (index in 1 until base.windowCount) {
            if (base.getWindow(index, window).mediaItem.bookId != episodeId) return emptyList()
        }
        return upcoming.filter { MediaIds.spokenId(it.mediaId) != episodeId }.take(MAX_APPENDED)
    }

    private fun reportTimeline(timeline: Timeline) {
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_TIMELINE_CHANGED).build())
        listeners.keys.toList().forEach { it.onTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) }
        listeners.keys.toList().forEach { it.onEvents(this, events) }
    }

    /**
     * Passes everything on, the timeline with the appended episodes. Every callback is listed: delegation with `by` would not pass on
     * Java default methods, and every callback of [Player.Listener] is one.
     */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private inner class ExtendingListener(private val listener: Player.Listener) : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = listener.onEvents(player, events)
        override fun onTimelineChanged(timeline: Timeline, reason: Int) = listener.onTimelineChanged(extended(timeline), reason)
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = listener.onMediaItemTransition(mediaItem, reason)
        override fun onTracksChanged(tracks: Tracks) = listener.onTracksChanged(tracks)
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = listener.onMediaMetadataChanged(mediaMetadata)
        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) = listener.onPlaylistMetadataChanged(mediaMetadata)
        override fun onIsLoadingChanged(isLoading: Boolean) = listener.onIsLoadingChanged(isLoading)
        override fun onLoadingChanged(isLoading: Boolean) = listener.onLoadingChanged(isLoading)
        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) = listener.onAvailableCommandsChanged(availableCommands)
        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) =
            listener.onTrackSelectionParametersChanged(parameters)
        override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) =
            listener.onPlayerStateChanged(playWhenReady, playbackState)
        override fun onPlaybackStateChanged(playbackState: Int) = listener.onPlaybackStateChanged(playbackState)
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = listener.onPlayWhenReadyChanged(playWhenReady, reason)
        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
            listener.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)
        override fun onIsPlayingChanged(isPlaying: Boolean) = listener.onIsPlayingChanged(isPlaying)
        override fun onRepeatModeChanged(repeatMode: Int) = listener.onRepeatModeChanged(repeatMode)
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = listener.onShuffleModeEnabledChanged(shuffleModeEnabled)
        override fun onPlayerError(error: PlaybackException) = listener.onPlayerError(error)
        override fun onPlayerErrorChanged(error: PlaybackException?) = listener.onPlayerErrorChanged(error)
        override fun onPositionDiscontinuity(reason: Int) = listener.onPositionDiscontinuity(reason)
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) =
            listener.onPositionDiscontinuity(oldPosition, newPosition, reason)
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
            listener.onPlaybackParametersChanged(playbackParameters)
        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) = listener.onSeekBackIncrementChanged(seekBackIncrementMs)
        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) =
            listener.onSeekForwardIncrementChanged(seekForwardIncrementMs)
        override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) =
            listener.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)
        override fun onVideoSizeChanged(videoSize: VideoSize) = listener.onVideoSizeChanged(videoSize)
        override fun onSurfaceSizeChanged(width: Int, height: Int) = listener.onSurfaceSizeChanged(width, height)
        override fun onRenderedFirstFrame() = listener.onRenderedFirstFrame()
        override fun onAudioSessionIdChanged(audioSessionId: Int) = listener.onAudioSessionIdChanged(audioSessionId)
        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) = listener.onAudioAttributesChanged(audioAttributes)
        override fun onVolumeChanged(volume: Float) = listener.onVolumeChanged(volume)
        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = listener.onSkipSilenceEnabledChanged(skipSilenceEnabled)
        override fun onCues(cues: MutableList<Cue>) = listener.onCues(cues)
        override fun onCues(cueGroup: CueGroup) = listener.onCues(cueGroup)
        override fun onMetadata(metadata: Metadata) = listener.onMetadata(metadata)
        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) = listener.onDeviceInfoChanged(deviceInfo)
        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) = listener.onDeviceVolumeChanged(volume, muted)
    }

    private companion object {
        /** Like the lists in the browse tree; the app's queue may be longer. */
        const val MAX_APPENDED = 100
    }
}

/** An entry [UpcomingEpisodesPlayer] appended to the timeline: not in the player, only shown in the queue. */
val MediaItem.isQueuedOnly: Boolean get() = MediaIds.spokenId(mediaId) != null

/**
 * [base] followed by one window per item of [appended]. They are not seekable and have one period each; the order is the list order,
 * as for the episode's own files (played without shuffle).
 */
@OptIn(UnstableApi::class)
private class AppendedTimeline(private val base: Timeline, private val appended: List<MediaItem>) : Timeline() {
    private val baseWindows = base.windowCount
    private val basePeriods = base.periodCount

    override fun getWindowCount(): Int = baseWindows + appended.size

    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
        if (windowIndex < baseWindows) return base.getWindow(windowIndex, window, defaultPositionProjectionUs)
        val index = windowIndex - baseWindows
        val item = appended[index]
        return window.set(
            /* uid = */ AppendedUid(index, item.mediaId, isWindow = true),
            /* mediaItem = */ item,
            /* manifest = */ null,
            /* presentationStartTimeMs = */ C.TIME_UNSET,
            /* windowStartTimeMs = */ C.TIME_UNSET,
            /* elapsedRealtimeEpochOffsetMs = */ C.TIME_UNSET,
            /* isSeekable = */ false,
            /* isDynamic = */ false,
            /* liveConfiguration = */ null,
            /* defaultPositionUs = */ 0,
            /* durationUs = */ durationUs(item),
            /* firstPeriodIndex = */ basePeriods + index,
            /* lastPeriodIndex = */ basePeriods + index,
            /* positionInFirstPeriodUs = */ 0,
        )
    }

    override fun getPeriodCount(): Int = basePeriods + appended.size

    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
        if (periodIndex < basePeriods) return base.getPeriod(periodIndex, period, setIds)
        val index = periodIndex - basePeriods
        val uid = AppendedUid(index, appended[index].mediaId, isWindow = false)
        return period.set(
            /* id = */ if (setIds) uid else null,
            /* uid = */ if (setIds) uid else null,
            /* windowIndex = */ baseWindows + index,
            /* durationUs = */ durationUs(appended[index]),
            /* positionInWindowUs = */ 0,
            /* adPlaybackState = */ AdPlaybackState.NONE,
            /* isPlaceholder = */ false,
        )
    }

    override fun getIndexOfPeriod(uid: Any): Int {
        if (uid !is AppendedUid) return base.getIndexOfPeriod(uid)
        val matches = !uid.isWindow && appended.getOrNull(uid.index)?.mediaId == uid.mediaId
        return if (matches) basePeriods + uid.index else C.INDEX_UNSET
    }

    override fun getUidOfPeriod(periodIndex: Int): Any =
        if (periodIndex < basePeriods) {
            base.getUidOfPeriod(periodIndex)
        } else {
            val index = periodIndex - basePeriods
            AppendedUid(index, appended[index].mediaId, isWindow = false)
        }

    private fun durationUs(item: MediaItem): Long = item.mediaMetadata.durationMs?.let(Util::msToUs) ?: C.TIME_UNSET

    private data class AppendedUid(val index: Int, val mediaId: String, val isWindow: Boolean)
}
