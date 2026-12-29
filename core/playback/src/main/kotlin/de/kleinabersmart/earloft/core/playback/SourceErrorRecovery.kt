package de.kleinabersmart.earloft.core.playback

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * If a source drops out mid-title, ExoPlayer reports an error after its own retries. A new `prepare()` reloads the title from the
 * current position, and [SongDataSource] can fall back to another source. Once per title, so that there is no endless loop when the
 * network is completely gone.
 *
 * A song whose cached stream isn't audio ([dropUnreadableStream]) would fail the same way forever: without the cached copy it loads
 * anew from the server.
 *
 * If that didn't help either, the failure is reported ([onFailure]) and music goes on with the next title, so that one broken or deleted
 * song doesn't end the whole queue (review12 R12-14). After [MAX_FAILURES] titles in a row, or without another title to try, it
 * stops at the one that failed first: "Try again" continues where the user was. Books and episodes stop at once, skipping a file would
 * leave out content. Without a network only titles on the device are tried ([isOnDevice]), and none if the user has to act first
 * ([needsUser], a missing permission): every other title would fail for the same reason.
 *
 * Main thread, like [player].
 */
internal class SourceErrorRecovery(
    private val player: Player,
    private val scope: CoroutineScope,
    /** Removes the unreadable cached stream of the song; whether there was one. */
    private val dropUnreadableStream: suspend (songId: Long) -> Boolean,
    /** Whether titles can be streamed at all: a network is there (not necessarily the internet, the server may be at home). */
    private val canStream: () -> Boolean,
    /** Whether the song plays without a network: a file on the device or a completely cached stream. */
    private val isOnDevice: suspend (songId: Long) -> Boolean,
    /** Whether only the user can fix the error of this title, e.g. by granting a permission. */
    private val needsUser: suspend (item: MediaItem, error: PlaybackException) -> Boolean,
    /** Something plays: failures before that are over. */
    private val onPlaying: () -> Unit = {},
    private val onFailure: (PlaybackFailure) -> Unit,
) : Player.Listener {

    /** The title that got its second try. */
    private var retriedItem: Int? = null

    /** The titles that failed one after the other, since something last played or the user chose a title. */
    private var failedInRow = 0
    private var firstFailed: FailedTitle? = null

    /** The title [skipFrom] or [stopAt] went to: its transition is not the user's. */
    private var ownTarget: Int? = null
    private var job: Job? = null

    override fun onPlayerError(error: PlaybackException) {
        job?.cancel()
        val index = player.currentMediaItemIndex
        val item = player.currentMediaItem ?: return
        if (retriedItem == index) return giveUp(index, item, error)
        when (error.errorCode) {
            in IO_ERROR_CODES -> {
                retriedItem = index
                Log.w(TAG, "Source failed, retrying", error)
                player.prepare()
            }
            in PARSING_ERROR_CODES -> {
                val songId = item.songId ?: return giveUp(index, item, error)
                job = scope.launch {
                    val dropped = dropUnreadableStream(songId)
                    if (!isStillAt(index, error)) return@launch
                    // Without a cached stream to drop nothing is retried.
                    if (!dropped) return@launch giveUp(index, item, error)
                    retriedItem = index
                    Log.w(TAG, "Song $songId: cached stream is not audio, removed, retrying", error)
                    player.prepare()
                }
            }
            else -> giveUp(index, item, error)
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (!isPlaying) return
        retriedItem = null
        forgetFailures()
        onPlaying()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val own = reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && player.currentMediaItemIndex == ownTarget
        ownTarget = null
        if (own) return
        // Another title or queue chosen meanwhile: it starts afresh.
        job?.cancel()
        retriedItem = null
        forgetFailures()
    }

    private fun forgetFailures() {
        failedInRow = 0
        firstFailed = null
    }

    /** [item] can't be played. The next error of the same title (the user tried again) gets its retry again. */
    private fun giveUp(index: Int, item: MediaItem, error: PlaybackException) {
        retriedItem = null
        Log.w(TAG, "Title $index could not be played", error)
        // Only loaded, e.g. added to a paused queue: nobody is waiting for it, and the error comes again with "Play".
        if (!player.playWhenReady) return forgetFailures()
        failedInRow++
        val failed = FailedTitle(index, item, player.currentPosition, error.isUnreachable())
        val first = firstFailed ?: failed.also { firstFailed = it }
        if (!maySkip(item, error)) return stopAt(first)
        job = scope.launch {
            val next = if (needsUser(item, error)) null else nextToTry(index)
            if (!isStillAt(index, error)) return@launch
            if (next == null || next == first.index) stopAt(first) else skipFrom(failed, next)
        }
    }

    private fun maySkip(item: MediaItem, error: PlaybackException): Boolean =
        item.songId != null && failedInRow < MAX_FAILURES && error.errorCode in TITLE_ERROR_CODES &&
            // "Repeat one": the user wants this song, not the next.
            player.repeatMode != Player.REPEAT_MODE_ONE

    /** The next title in playback order; without a network the next one on the device. `null`: none left. */
    private suspend fun nextToTry(from: Int): Int? {
        var index = from
        repeat(player.mediaItemCount) {
            val timeline = player.currentTimeline
            if (index !in 0 until timeline.windowCount) return null
            index = timeline.getNextWindowIndex(index, player.repeatMode, player.shuffleModeEnabled)
            if (index == C.INDEX_UNSET || index == from) return null
            if (canStream()) return index
            val songId = player.getMediaItemAt(index).songId
            if (songId != null && isOnDevice(songId)) return index
        }
        return null
    }

    private fun skipFrom(failed: FailedTitle, next: Int) {
        onFailure(failed.toFailure(stopped = false))
        ownTarget = next
        player.seekToDefaultPosition(next)
        player.prepare()
    }

    /** Ends at the title that failed first, if other ones were tried after it and it is still there. The player keeps its error. */
    private fun stopAt(first: FailedTitle) {
        forgetFailures()
        val current = player.currentMediaItemIndex
        if (first.index != current && first.index < player.mediaItemCount && player.getMediaItemAt(first.index).mediaId == first.item.mediaId) {
            ownTarget = first.index
            player.seekTo(first.index, first.positionMs)
        }
        onFailure(first.toFailure(stopped = true))
    }

    /** Whether the player still stands at [index] with [error]: nobody chose another title or tried again since. */
    private fun isStillAt(index: Int, error: PlaybackException): Boolean =
        player.currentMediaItemIndex == index && player.playerError === error

    private class FailedTitle(val index: Int, val item: MediaItem, val positionMs: Long, val unreachable: Boolean) {
        fun toFailure(stopped: Boolean) = PlaybackFailure(item.mediaMetadata.title?.toString().orEmpty(), unreachable, stopped)
    }

    internal companion object {
        private const val TAG = "SourceErrorRecovery"

        /** So many titles in a row may fail; more would only run through a queue whose server is gone. */
        const val MAX_FAILURES = 3

        private val IO_ERROR_CODES =
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
        private val PARSING_ERROR_CODES =
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED..PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED

        /** Reading, parsing and decoding: errors of this one title. Others (audio output, the player itself) would hit the next one too. */
        private val TITLE_ERROR_CODES =
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
    }
}

/** The server didn't answer, or there is no network. */
private fun PlaybackException.isUnreachable(): Boolean =
    errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
