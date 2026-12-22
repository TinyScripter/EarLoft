package de.kleinabersmart.earloft.core.playback

import de.kleinabersmart.earloft.core.model.AutoSleepTimer

/**
 * Starts the sleep timer by itself ([AutoSleepTimer]): each time playback of a book or episode starts (also after the timer
 * paused it, after the end of a book or episode, or switching from music to an episode) within the chosen window, unless a timer is
 * already running. A timer the user cancels stays off until the next start, and an episode that follows another one is no new start
 * ([followsOn]).
 *
 * Never in the car ([inCar]: Android Auto or Automotive is connected): nobody falls asleep there, and the car shows no timer to
 * cancel. A timer this class started before is cancelled when the car connects ([onCarConnected]); one the user set stays.
 *
 * Without a player, so it can be tested; all methods belong on the main thread like the [SleepTimer].
 */
internal class AutoSleepStart(
    private val settings: () -> AutoSleepTimer,
    private val minuteOfDay: () -> Int,
    private val timerRunning: () -> Boolean,
    private val start: (durationMs: Long) -> Unit,
    private val cancel: () -> Unit = {},
    private val inCar: () -> Boolean = { false },
) {
    private var playing = false

    /** The running timer was started here, not by the user. */
    private var ownTimer = false

    /** [spokenPlaying]: a book or episode is loaded and playback is wanted (also while buffering). */
    fun update(spokenPlaying: Boolean) {
        val started = spokenPlaying && !playing
        playing = spokenPlaying
        // Ran out or cancelled: a timer set afterwards is the user's.
        if (!timerRunning()) ownTimer = false
        if (!started) return
        val auto = settings()
        if (!auto.enabled || timerRunning() || inCar() || !auto.covers(minuteOfDay())) return
        start(auto.minutes * MS_PER_MINUTE)
        ownTimer = true
    }

    /** Android Auto or Automotive connected: the timer started here would pause the drive. */
    fun onCarConnected() {
        if (ownTimer && timerRunning()) cancel()
        ownTimer = false
    }

    /** The next episode follows on by itself after the end of one: its start continues the listening, it is no new start. */
    fun followsOn() {
        playing = true
    }

    private companion object {
        const val MS_PER_MINUTE = 60_000L
    }
}
