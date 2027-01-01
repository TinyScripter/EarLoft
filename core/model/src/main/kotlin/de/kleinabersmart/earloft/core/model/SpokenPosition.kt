package de.kleinabersmart.earloft.core.model

/** While playing, a focused seek bar is read out again at most this often. */
private const val SPOKEN_STEP_MS = 30_000L

/** More than playback covers between two updates, even at triple speed: a seek or another title. */
private const val JUMP_MS = 5_000L

/**
 * The position a seek bar (phone) or ring (watch) tells the screen reader. It reads every change of the focused element, with the position of the display that
 * would be every second over the music. So while playing the spoken one only follows in steps of [SPOKEN_STEP_MS]; after a jump, while
 * dragging and when paused it is exact. A seek shorter than that jump looks like playback, so the seek bar tells it ([seekTo]).
 */
class SpokenPosition {
    private var spoken: Long? = null
    private var previous = 0L

    /** Target of a seek the player has not reported yet. */
    private var target: Long? = null

    /** The seek bar was moved to [positionMs], also by a step of the screen reader: that is spoken at once. */
    fun seekTo(positionMs: Long) {
        target = positionMs
    }

    fun next(positionMs: Long, playing: Boolean, dragging: Boolean): Long {
        target?.let { target ->
            // Until the player follows a short seek forward, it still reports the position from before.
            val waiting = playing && !dragging && positionMs in target - JUMP_MS until target
            val arrived = positionMs in target..target + JUMP_MS
            if (!waiting) this.target = null
            if (waiting || (playing && !dragging && arrived)) {
                spoken = target
                previous = positionMs
                return target
            }
        }
        val last = spoken
        val ticking = playing && !dragging && positionMs - previous in 0..JUMP_MS
        previous = positionMs
        if (last != null && ticking && positionMs - last in 0 until SPOKEN_STEP_MS) return last
        spoken = positionMs
        return positionMs
    }
}
