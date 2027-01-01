package de.kleinabersmart.earloft.core.playback

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
 * If it stopped because the server couldn't be reached (a dead zone longer than the buffer), it plays on by itself once the connection is
 * back ([playOnWhenConnected], review13 R13-2), unless the user paused or chose something else, or another app plays by then.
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
    /** Emits when the device has a connection again, see [de.kleinabersmart.earloft.core.playback.connectionReturns]. */
    private val connectionReturns: () -> Flow<Unit>,
    /** Whether nobody else plays: the player gave up the audio focus with its error and isn't told. */
    private val isAudioFree: () -> Boolean,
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

    /** Set while playback stands still because the server can't be reached, and during the tries to play on. */
    private var outage: Outage? = null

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
        endOutage()
        onPlaying()
    }

    /** Paused meanwhile, also by the sleep timer or because the headphones are gone: nothing may start by itself later. */
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) endOutage()
    }

    /** "Try again" by the user, or the player was stopped (casting). */
    override fun onPlayerErrorChanged(error: PlaybackException?) {
        if (error == null && outage?.retrying == false) endOutage()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val own = reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && player.currentMediaItemIndex == ownTarget
        ownTarget = null
        if (own) return
        // Another title or queue chosen meanwhile: it starts afresh.
        job?.cancel()
        retriedItem = null
        forgetFailures()
        endOutage()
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
        // Still no connection: that was already reported, and the other titles were tried before.
        if (outage != null && error.isUnreachable()) return playOnWhenConnected()
        endOutage()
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
        if (first.unreachable) playOnWhenConnected()
    }

    /**
     * Loads the current title again once the connection is back, for at most [MAX_OUTAGE_MS]. With a network but a silent server (poor
     * reception, the server restarts) it also tries in growing intervals. Nothing is reported if that fails again.
     */
    private fun playOnWhenConnected() {
        val error = player.playerError ?: return
        val item = player.currentMediaItem ?: return
        val index = player.currentMediaItemIndex
        val outage = outage ?: Outage(SystemClock.elapsedRealtime()).also { outage = it }
        outage.retrying = false
        outage.job = scope.launch {
            if (needsUser(item, error)) return@launch
            val interval = FIRST_INTERVAL_MS shl outage.tries.coerceAtMost(MAX_DOUBLINGS)
            val connected = withTimeoutOrNull(outage.remainingMs()) {
                // A new network needs a moment until it carries traffic.
                merge(connectionReturns().map { delay(SETTLE_MS) }, every(interval)).first { canStream() }
            }
            // The clock of the delays stands still while the device sleeps, so the time is checked again.
            if (connected == null || outage.remainingMs() <= 0 || !isStillAt(index, error) || !player.playWhenReady || !isAudioFree()) {
                Log.i(TAG, "Title $index: no longer waiting for the connection")
                this@SourceErrorRecovery.outage = null
                return@launch
            }
            Log.i(TAG, "Title $index: trying to play on")
            outage.tries++
            outage.retrying = true
            player.prepare()
        }
    }

    private fun endOutage() {
        outage?.job?.cancel()
        outage = null
    }

    private fun every(intervalMs: Long): Flow<Unit> = flow {
        while (true) {
            delay(intervalMs)
            emit(Unit)
        }
    }

    /** Whether the player still stands at [index] with [error]: nobody chose another title or tried again since. */
    private fun isStillAt(index: Int, error: PlaybackException): Boolean =
        player.currentMediaItemIndex == index && player.playerError === error

    private class FailedTitle(val index: Int, val item: MediaItem, val positionMs: Long, val unreachable: Boolean) {
        fun toFailure(stopped: Boolean) = PlaybackFailure(item.mediaMetadata.title?.toString().orEmpty(), unreachable, stopped)
    }

    private class Outage(private val sinceMs: Long) {
        /** How often it was tried to play on. */
        var tries = 0

        /** The player loads the title again on behalf of [playOnWhenConnected]. */
        var retrying = false
        var job: Job? = null

        fun remainingMs(): Long = sinceMs + MAX_OUTAGE_MS - SystemClock.elapsedRealtime()
    }

    internal companion object {
        private const val TAG = "SourceErrorRecovery"

        /** So many titles in a row may fail; more would only run through a queue whose server is gone. */
        const val MAX_FAILURES = 3

        /**
         * So long it waits for the connection. Shorter than the ten minutes Media3 keeps the service in the foreground after an error:
         * afterwards playback couldn't start from the background.
         */
        const val MAX_OUTAGE_MS = 9 * 60_000L

        /** Until a try after the network came back. */
        const val SETTLE_MS = 3_000L

        /** Tries while there is a network: after 15 s, doubled up to 2 minutes. */
        const val FIRST_INTERVAL_MS = 15_000L
        private const val MAX_DOUBLINGS = 3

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
