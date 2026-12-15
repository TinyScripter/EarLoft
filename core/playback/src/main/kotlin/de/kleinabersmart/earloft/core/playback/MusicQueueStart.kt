package de.kleinabersmart.earloft.core.playback

import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/**
 * Sets a new music queue with [shuffle]. The cast player knows no shuffle and drops the command: while casting [setRemoteShuffle] gets
 * it instead ([SessionPlayerFactory.setRemoteShuffle]), and the session hands the queue over shuffled, the start title first
 * ([SessionQueues.windowed]; started at a random place, the titles before it never came, review G42). The list goes over in list
 * order: until 2026-12-15 it went over already shuffled, and back on the phone it stayed shuffled with shuffle off (C3).
 */
internal fun Player.setQueue(
    items: List<MediaItem>,
    startIndex: Int,
    startPositionMs: Long,
    shuffle: Boolean,
    setRemoteShuffle: (Boolean) -> Unit,
) {
    if (deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) setRemoteShuffle(shuffle) else shuffleModeEnabled = shuffle
    setMediaItems(items, startIndex, startPositionMs)
}

/**
 * The saved music queue [restored] with its modes, at the saved title and position; [index] another title of it, which then starts
 * from the beginning. While casting its shuffle goes to [setRemoteShuffle] ([setQueue], review5 P14).
 */
internal fun Player.setSavedMusicQueue(restored: RestoredQueue, index: Int?, setRemoteShuffle: (Boolean) -> Unit) {
    val start = index?.takeIf { it in restored.items.indices && it != restored.startIndex }
    repeatMode = restored.repeatMode
    setQueue(restored.items, start ?: restored.startIndex, if (start != null) 0 else restored.startPositionMs, restored.shuffle, setRemoteShuffle)
}
