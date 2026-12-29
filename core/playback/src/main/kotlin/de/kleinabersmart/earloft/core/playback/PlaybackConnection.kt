package de.kleinabersmart.earloft.core.playback

import androidx.media3.common.Player
import de.kleinabersmart.earloft.core.data.spoken.PreparedBook
import de.kleinabersmart.earloft.core.data.spoken.SeekSteps
import de.kleinabersmart.earloft.core.model.Song
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Outcome of [PlaybackConnection.playBook]. */
sealed interface BookStart {
    data class Started(val prepared: PreparedBook) : BookStart

    /** The book can't be loaded (no network and never downloaded). */
    data object NotLoadable : BookStart

    /**
     * Loaded, but the current player can't play it: a cast receiver can't load the file (book or episode from the device in a format
     * it doesn't know, or the phone has no address on the Wi-Fi). The cast part has already told the user; what was loaded stays.
     */
    data object NotCastable : BookStart
}

/** Cycle repeat: off → all → one → off (`Player.REPEAT_MODE_*`). */
fun nextRepeatMode(mode: Int): Int = when (mode) {
    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
    else -> Player.REPEAT_MODE_OFF
}

data class QueueEntry(
    val songId: Long,
    val title: String,
    val artist: String,
    val albumId: Long?,
    val albumTitle: String = "",
)

/**
 * The saved music queue while a book or episode is loaded: [entries] as loaded on resume
 * (songs that no longer exist are missing), [index] the title at which the music would continue. [order]: with shuffle the saved
 * playback order (indices into [entries], each once), `null` for list order.
 */
data class SavedMusicQueue(val entries: List<QueueEntry>, val index: Int, val order: List<Int>? = null) {
    /** [index] and the titles after it in playback order. */
    fun upcomingIndices(): List<Int> {
        if (index !in entries.indices) return emptyList()
        val inOrder = order?.takeIf { it.size == entries.size } ?: return (index until entries.size).toList()
        return inOrder.drop(inOrder.indexOf(index).coerceAtLeast(0))
    }
}

/** The current audiobook (concept 12); the UI computes the position in the book via the timeline. */
data class SpokenEntry(
    val bookId: Long,
    val trackIndex: Int,
    val title: String,
    val author: String,
    /** Skip distances of the seek buttons, from the area's settings (books or podcasts). */
    val seek: SeekSteps = SeekSteps.DEFAULT,
    /** A podcast episode instead of a book. */
    val isEpisode: Boolean = false,
)

data class PlayerState(
    val current: QueueEntry? = null,
    /** Instead of [current] while an audiobook is playing. */
    val spoken: SpokenEntry? = null,
    val speed: Float = 1f,
    val isPlaying: Boolean = false,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val queue: List<QueueEntry> = emptyList(),
    val currentIndex: Int = -1,
    /**
     * Indices into [queue] of the titles still to come after the current one, in the order the player will play them (the
     * shuffled order with [shuffle]; without the wrap of repeat). While casting only the window the cast player holds.
     */
    val laterIndices: List<Int> = emptyList(),
    /** Like [laterIndices] for the titles before the current one, the first one played first. */
    val earlierIndices: List<Int> = emptyList(),
    /** Playback paused because the output isn't suitable (watch without headphones, Wear concept 9). */
    val outputSuppressed: Boolean = false,
    /** Playback on another device (Chromecast). */
    val isRemote: Boolean = false,
    /** Volume of the cast device in steps from 0 to [maxDeviceVolume]; only meaningful if [isRemote]. */
    val deviceVolume: Int = 0,
    val maxDeviceVolume: Int = 0,
    /** The current title could not be played, playback stands still with an error ([PlaybackFailures] has the reason). */
    val playFailed: Boolean = false,
) {
    val hasMedia: Boolean get() = current != null || spoken != null

    /**
     * The queue is shown in the shuffled playback order: shuffle on the phone's own player. While casting the receiver holds the
     * titles in the order it plays them, so the list order is the playback order there.
     */
    val showsPlayOrder: Boolean get() = shuffle && !isRemote

    /**
     * Indices into [queue] in the order the queue shows them: with [showsPlayOrder] the playback order (played titles, the current
     * one, the ones to come), otherwise the list order. Falls back to the list order if the playback order doesn't cover the queue.
     */
    val displayOrder: List<Int>
        get() {
            if (!showsPlayOrder || currentIndex !in queue.indices) return queue.indices.toList()
            val order = earlierIndices + currentIndex + laterIndices
            return order.takeIf { it.size == queue.size && it.all { index -> index in queue.indices } } ?: queue.indices.toList()
        }
}

/** Outcome of a voice search ([PlaybackConnection.playFromSearch]). */
enum class VoicePlay {
    PLAYING,
    NOTHING_FOUND,

    /** Found, but it can't be started right now (not downloaded while offline, an expired login; review5 8.12). */
    NOT_PLAYABLE,
}

/** Outcome of "Start mix" from the current song ([PlaybackConnection.startMix]). */
sealed interface MixStart {
    /** [count] songs of the mix follow the current one. */
    data class Queued(val count: Int) : MixStart

    /** Nothing matching that can be played here. */
    data object Empty : MixStart

    data object Failed : MixStart

    /** No song playing, the song changed meanwhile or a newer mix replaced this one. */
    data object NotStarted : MixStart
}

/**
 * Connection of the app UI to playback. All methods must be called on the main thread (requirement of
 * `MediaController`). Implemented by [MediaPlaybackConnection]; an interface so that ViewModels are testable
 * with a fake (review A3).
 */
interface PlaybackConnection {

    val state: StateFlow<PlayerState>

    /** Reports position jumps (seeking, title changes) that [state] doesn't reflect. */
    val positionJumps: Flow<Unit>

    /**
     * Playback starts: from paused to playing (not the end of buffering), or another title or queue chosen while playing (a
     * skip, a new album), but not the next title following on by itself. The mini player comes back then (review H28).
     */
    val playbackStarts: Flow<Unit>

    /** Current position (0 without a connection); poll periodically for the progress display while [state] is observed. */
    val currentPositionMs: Long

    /**
     * Whether the player is connected. Without a connection [state] keeps its last value and [currentPositionMs] is 0, e.g. after
     * the release in the background until the reconnect on return: a comparison with the position must wait for `true`.
     */
    val connected: StateFlow<Boolean>

    /** Remaining time of the sleep timer in milliseconds, updated every second; `null` while none is running. */
    val sleepTimerRemainingMs: Flow<Long?>

    /** The sleep timer runs until the end of the chapter or episode instead of a fixed duration. */
    val sleepTimerToEnd: Flow<Boolean>

    fun play(songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false)

    /**
     * Voice search ("Play … on EarLoft"): an item without a media ID with [query] as search term; the session picks the
     * songs (`LibrarySessionCallback.voiceSongs`, empty term = shuffled favorites), as with Android Auto. Unless it plays, nothing
     * is played and the queue stays as it is.
     */
    suspend fun playFromSearch(query: String): VoicePlay

    /**
     * Starts an audiobook at the saved position (or at [startPositionMs], e.g. a chapter) after the
     * progress has been synced with the server.
     */
    suspend fun playBook(bookId: Long, startPositionMs: Long? = null): BookStart

    /**
     * Resumes the saved music queue at its position, thereby replacing a loaded book or episode
     * (music-only widget, "Queue" row on the music home); without a saved queue nothing. With [index]
     * (position in [SavedMusicQueue.entries]) it starts at that title from the beginning, unless it is the saved one.
     */
    fun resumeMusic(index: Int? = null)

    /**
     * The saved music queue while no song is loaded (a book or episode or nothing at all, e.g. after
     * a book ended while casting); with a song (and without a saved queue) `null`.
     */
    val savedMusicQueue: Flow<SavedMusicQueue?>

    fun skipBack()

    fun skipForward()

    /** Seeks in file [trackIndex] to [positionMs] (position within the file). */
    fun seekToTrack(trackIndex: Int, positionMs: Long)

    /**
     * Plays [songs] after the current title. If the player holds a book or episode, they go behind the
     * saved title of the music queue instead (see [queuedForMusic]); the spoken content keeps playing unchanged.
     */
    fun playNext(songs: List<Song>)

    /** Appends [songs] to the queue; with a book or episode to the saved music queue (like [playNext]). */
    fun addToQueue(songs: List<Song>)

    /** Number of songs that [playNext] or [addToQueue] put into the saved music queue because spoken content was playing. */
    val queuedForMusic: Flow<Int>

    /** The current title keeps playing, everything after it gives way to [songs] (mix from now playing); without a queue like [play]. */
    fun replaceUpcoming(songs: List<Song>)

    /**
     * "Start mix" as the session's button does it (concept 8 "Mix"): the playing song stays, a mix from it replaces what comes after;
     * the session builds it (on the watch only from what is on it). Returns once the mix is in place.
     */
    suspend fun startMix(): MixStart

    fun togglePlayPause()

    /**
     * A missing permission was just granted (music and audio, home network): a start that failed for want of it (voice search, Android
     * Auto, a tap in the app) is loaded again and plays, without a second tap. Only if the player has an error and still wants to play
     * and holds titles; a paused queue stays paused.
     */
    fun retryFailedStart()

    /** "Try again" after a title could not be played ([PlaybackFailures]): loads it again and plays; nothing if there is no error anymore. */
    fun retry()

    fun pause()

    fun next()

    fun previous()

    fun seekTo(positionMs: Long)

    fun skipToQueueItem(index: Int)

    fun removeQueueItem(index: Int)

    fun moveQueueItem(from: Int, to: Int)

    /**
     * With shuffle ([PlayerState.showsPlayOrder]): title [index] takes the place of title [target] in the playback order (dragging in
     * the queue); the list order stays. Both are indices into [PlayerState.queue], which a move in the playback order doesn't change.
     */
    fun moveInPlayOrder(index: Int, target: Int)

    /** "Clear queue": everything except the current title leaves the queue; playback continues. */
    fun clearQueue()

    /**
     * Song IDs of the whole music queue in its order, for "Save queue as playlist". While casting, [state] only has the window
     * the receiver holds; this also has the titles before and after it (review2 J5).
     */
    suspend fun queueSongIds(): List<Long> = state.value.queue.map { it.songId }

    /**
     * Those of [songIds] the current player can play: while casting only the castable ones, which is all a queue started now would
     * hold ([SessionPlayerFactory.playableNow]). Shows no notice about the others.
     */
    suspend fun playableSongIds(songIds: Collection<Long>): Set<Long> = songIds.toSet()

    fun toggleShuffle()

    fun cycleRepeatMode()

    /** Changes the cast device's volume by one step; nothing without cast. */
    fun changeRemoteVolume(up: Boolean)

    fun startSleepTimer(minutes: Int)

    /** Sleep timer until the end of the chapter (books with chapters), the episode, the book or the song. */
    fun startSleepTimerToEnd()

    fun cancelSleepTimer()
}
