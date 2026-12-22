package de.kleinabersmart.earloft.core.playback

import de.kleinabersmart.earloft.core.model.AutoSleepTimer
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoSleepStartTest {

    private var settings = AutoSleepTimer(enabled = true, fromMinute = 22 * 60, untilMinute = 6 * 60, minutes = 45)
    private var minuteOfDay = 23 * 60
    private var running = false
    private val started = mutableListOf<Long>()
    private var inCar = false

    private val autoStart = AutoSleepStart(
        settings = { settings },
        minuteOfDay = { minuteOfDay },
        timerRunning = { running },
        start = {
            started += it
            running = true
        },
        cancel = { running = false },
        inCar = { inCar },
    )

    @Test
    fun `nothing starts while a car is connected`() {
        inCar = true

        autoStart.update(spokenPlaying = true)

        assertEquals(emptyList<Long>(), started)
    }

    @Test
    fun `a car that connects cancels the timer started here`() {
        autoStart.update(spokenPlaying = true)

        autoStart.onCarConnected()

        assertEquals(false, running)
    }

    @Test
    fun `a car that connects keeps a timer the user set`() {
        running = true // set by the user before playback
        autoStart.update(spokenPlaying = true)
        autoStart.onCarConnected()
        assertEquals(true, running)

        // Also one set after the automatic timer was cancelled.
        running = false
        autoStart.update(spokenPlaying = false)
        autoStart.update(spokenPlaying = true) // starts the automatic timer
        running = false // cancelled by the user
        autoStart.update(spokenPlaying = true) // any player event
        running = true // the user's own timer
        autoStart.onCarConnected()
        assertEquals(true, running)
    }

    @Test
    fun `starting playback within the window starts the timer with the chosen duration`() {
        autoStart.update(spokenPlaying = true)

        assertEquals(listOf(45 * 60_000L), started)
    }

    @Test
    fun `playing on does not start it again after the user cancelled it`() {
        autoStart.update(spokenPlaying = true)
        running = false // cancelled by the user

        // Further events while playing, e.g. the next episode following.
        autoStart.update(spokenPlaying = true)
        autoStart.update(spokenPlaying = true)

        assertEquals(1, started.size)
    }

    @Test
    fun `a new start after the timer paused playback starts it again`() {
        autoStart.update(spokenPlaying = true)
        running = false
        autoStart.update(spokenPlaying = false) // the timer paused

        autoStart.update(spokenPlaying = true)

        assertEquals(2, started.size)
    }

    @Test
    fun `a new book after the previous one played to its end starts it again`() {
        autoStart.update(spokenPlaying = true)
        running = false // cancelled by the user
        autoStart.update(spokenPlaying = false) // the book ended (playWhenReady stays on, the caller reports the end)

        autoStart.update(spokenPlaying = true)

        assertEquals(2, started.size)
    }

    @Test
    fun `the episode that follows on after the end of one is no new start`() {
        autoStart.update(spokenPlaying = true)
        running = false // cancelled by the user
        autoStart.update(spokenPlaying = false) // the episode ended

        autoStart.followsOn()
        autoStart.update(spokenPlaying = true)

        assertEquals(1, started.size)
    }

    @Test
    fun `a running timer is kept`() {
        running = true

        autoStart.update(spokenPlaying = true)

        assertEquals(emptyList<Long>(), started)
    }

    @Test
    fun `nothing starts outside the window, while off or for music`() {
        minuteOfDay = 12 * 60
        autoStart.update(spokenPlaying = true)
        autoStart.update(spokenPlaying = false)

        minuteOfDay = 23 * 60
        settings = settings.copy(enabled = false)
        autoStart.update(spokenPlaying = true)
        autoStart.update(spokenPlaying = false)

        // Music: the caller reports no spoken playback.
        settings = settings.copy(enabled = true)
        autoStart.update(spokenPlaying = false)

        assertEquals(emptyList<Long>(), started)
    }
}
