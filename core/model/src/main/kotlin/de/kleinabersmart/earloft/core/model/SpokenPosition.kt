package de.kleinabersmart.earloft.core.model

/** While playing, a focused seek bar is read out again at most this often. */
private const val SPOKEN_STEP_MS = 30_000L

/** More than playback covers between two updates, even at triple speed: a seek or another title. */
private const val JUMP_MS = 5_000L

/**
 * The position a seek bar (phone) or ring (watch) tells the screen reader. It reads every change of the focused element, with the position of the display that
 * would be every second over the music. So while playing the spoken one only follows in steps of [SPOKEN_STEP_MS]; after a jump, while
 * dragging and when paused it is exact.
 */
class SpokenPosition {
    private var spoken: Long? = null
    private var previous = 0L

    fun next(positionMs: Long, playing: Boolean, dragging: Boolean): Long {
        val last = spoken
        val ticking = playing && !dragging && positionMs - previous in 0..JUMP_MS
        previous = positionMs
        if (last != null && ticking && positionMs - last in 0 until SPOKEN_STEP_MS) return last
        spoken = positionMs
        return positionMs
    }
}
