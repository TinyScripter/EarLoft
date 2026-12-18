package de.kleinabersmart.earloft.core.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * A controller starts a queue with `setMediaItems`, `prepare` and `play` in one batch (the app's [MediaPlaybackConnection.play], other
 * Media3 controllers). If [LibrarySessionCallback.onSetMediaItems] refuses the start (nothing playable, nothing castable), the
 * session keeps the queue it has, but Media3 still runs the rest of the batch: its `prepare` and `play` resumed that paused queue, on
 * the phone as on the cast receiver (seen on the emulator with a receiver, 2026-12-18).
 *
 * This wrapper drops them: after [refused] the `prepare` and `play` requests of that controller ([currentRequester], the session's
 * controller of the command being run) until its batch is finished ([finished]). Only for that controller, and at most [MAX_HOLD_MS]:
 * a refused request of a legacy controller (Bluetooth, older Android Auto) reports no end of its batch, and a later "play" of that
 * controller must not be lost. Pausing always goes through. All calls on the main thread.
 */
@OptIn(UnstableApi::class)
internal class RefusedStartPlayer(
    player: Player,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : ForwardingPlayer(player) {

    /** The controller whose command the session is running, `null` for the service's own calls; set once the session exists. */
    var currentRequester: () -> Any? = { null }

    private var refused: Any? = null
    private var refusedAtMs = 0L

    /** [requester]'s start was refused: the `prepare` and `play` of its batch are dropped. */
    fun refused(requester: Any) {
        refused = requester
        refusedAtMs = now()
    }

    /** [requester]'s batch is finished (`onPlayerInteractionFinished`), or it starts anew (`onSetMediaItems`). */
    fun finished(requester: Any) {
        if (requester == refused) refused = null
    }

    private fun drops(): Boolean {
        val requester = refused ?: return false
        if (now() - refusedAtMs > MAX_HOLD_MS) {
            refused = null
            return false
        }
        return currentRequester() == requester
    }

    override fun prepare() {
        if (!drops()) super.prepare()
    }

    override fun play() {
        if (!drops()) super.play()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (!playWhenReady || !drops()) super.setPlayWhenReady(playWhenReady)
    }

    companion object {
        /** The batch runs right after the refusal; this only ends a hold whose end is never reported. */
        const val MAX_HOLD_MS = 2_000L
    }
}
