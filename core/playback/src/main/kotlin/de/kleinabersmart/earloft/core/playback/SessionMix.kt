package de.kleinabersmart.earloft.core.playback

import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import de.kleinabersmart.earloft.core.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * "Start mix" from the playback screen of Android Auto and the system's media controls ([ACTION_START_MIX], concept 8 "Mix"):
 * like "Start mix" in the app's now playing menu, the current song keeps playing and the mix replaces whatever comes after it.
 * Shuffle ends (the mix has its own order, Media3 would shuffle it again).
 *
 * Also while casting: removing everything after the current title drops the factory's reserve as well
 * ([SessionPlayerFactory.hasPendingItems]); whatever doesn't fit into the receiver goes back into it.
 *
 * A new tap cancels a mix still being built. If the song changed in the meantime, the result no longer belongs to it and is
 * dropped. [onFailure] reports an empty or failed mix (Android Auto shows it as a message); [start] also hands the outcome to
 * the controller that asked (the watch's player shows it).
 */
internal class SessionMix(
    private val player: Player,
    private val mix: suspend (songId: Long) -> List<Song>,
    private val factory: SessionPlayerFactory?,
    private val scope: CoroutineScope,
    private val onFailure: (Failure) -> Unit,
) {
    enum class Failure { EMPTY, FAILED }

    private var job: Job? = null

    /**
     * Main thread. `null` if no song is playing (books, episodes, empty queue); otherwise the outcome once the mix is in place,
     * [MixStart.NotStarted] if the song changed or a newer tap replaced this mix.
     */
    fun start(): Deferred<MixStart>? {
        val seed = player.currentMediaItem?.songId ?: return null
        job?.cancel()
        val outcome = CompletableDeferred<MixStart>()
        job = scope.launch { outcome.complete(build(seed)) }
            .apply { invokeOnCompletion { outcome.complete(MixStart.NotStarted) } }
        return outcome
    }

    private suspend fun build(seed: Long): MixStart {
        val found = try {
            mix(seed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Mix from song $seed failed", e)
            onFailure(Failure.FAILED)
            return MixStart.Failed
        }
        // The starting song is playing already; it is the mix's first title.
        val upcoming = found.filter { it.id != seed }
        val playable = factory?.playableSongIds(player, upcoming.map { it.id }) ?: upcoming.mapTo(HashSet()) { it.id }
        val items = upcoming.filter { it.id in playable }.map { it.toMediaItem() }
        if (player.currentMediaItem?.songId != seed) return MixStart.NotStarted
        if (items.isEmpty()) {
            onFailure(Failure.EMPTY)
            return MixStart.Empty
        }
        replaceUpcoming(items)
        Log.d(TAG, "Mix after song $seed: ${items.size} tracks")
        return MixStart.Queued(items.size)
    }

    private fun replaceUpcoming(items: List<MediaItem>) {
        player.shuffleModeEnabled = false
        // The cast player drops the command above; without this the mix came back on the phone shuffled.
        factory?.endRemoteShuffle()
        player.clearAfterCurrent()
        val room = factory.roomIn(player)
        player.addMediaItems(items.take(room))
        if (items.size > room) factory?.appendPending(items.drop(room))
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    private companion object {
        const val TAG = "SessionMix"
    }
}
