package de.kleinabersmart.earloft.core.playback

import de.kleinabersmart.earloft.core.model.AutoSleepTimer

/**
 * Starts the sleep timer by itself ([AutoSleepTimer]): each time playback of a book or episode starts (also after the timer
 * paused it, after the end of a book or episode, or switching from music to an episode) within the chosen window, unless a timer is
 * already running. A timer the user cancels stays off until the next start, and an episode that follows another one is no new start
 * ([followsOn]).
 *
 * Without a player, so it can be tested; all methods belong on the main thread like the [SleepTimer].
 */
internal class AutoSleepStart(
    private val settings: () -> AutoSleepTimer,
    private val minuteOfDay: () -> Int,
    private val timerRunning: () -> Boolean,
    private val start: (durationMs: Long) -> Unit,
) {
    private var playing = false

    /** [spokenPlaying]: a book or episode is loaded and playback is wanted (also while buffering). */
    fun update(spokenPlaying: Boolean) {
        val started = spokenPlaying && !playing
        playing = spokenPlaying
        if (!started) return
        val auto = settings()
        if (!auto.enabled || timerRunning() || !auto.covers(minuteOfDay())) return
        start(auto.minutes * MS_PER_MINUTE)
    }

    /** The next episode follows on by itself after the end of one: its start continues the listening, it is no new start. */
    fun followsOn() {
        playing = true
    }

    private companion object {
        const val MS_PER_MINUTE = 60_000L
    }
}
