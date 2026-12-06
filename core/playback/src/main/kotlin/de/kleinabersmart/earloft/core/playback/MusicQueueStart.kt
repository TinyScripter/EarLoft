package de.kleinabersmart.earloft.core.playback

import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/**
 * Sets a new music queue with [shuffle]. The cast receiver knows no shuffle and plays in list order: started at a random place, the
 * titles before it never came (review G42), and a resumed queue played in list order (review5 P14). Like at the handover (E11) the
 * list goes over already shuffled, with the start title first ([castShuffleOrder]); with smart shuffle in its order ([smartOrder]).
 */
internal fun Player.setQueue(
    items: List<MediaItem>,
    startIndex: Int,
    startPositionMs: Long,
    shuffle: Boolean,
    smartOrder: SmartShuffleOrder<MediaItem>? = null,
) {
    if (shuffle && deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) {
        setMediaItems(castShuffleOrder(items, startIndex, smartOrder = smartOrder), 0, startPositionMs)
    } else {
        shuffleModeEnabled = shuffle
        setMediaItems(items, startIndex, startPositionMs)
    }
}

/**
 * The saved music queue [restored] with its modes, at the saved title and position; [index] another title of it, which then starts
 * from the beginning. While casting with shuffle it goes over shuffled ([setQueue], review5 P14).
 */
internal fun Player.setSavedMusicQueue(restored: RestoredQueue, index: Int?, smartOrder: SmartShuffleOrder<MediaItem>? = null) {
    val start = index?.takeIf { it in restored.items.indices && it != restored.startIndex }
    repeatMode = restored.repeatMode
    setQueue(restored.items, start ?: restored.startIndex, if (start != null) 0 else restored.startPositionMs, restored.shuffle, smartOrder)
}
