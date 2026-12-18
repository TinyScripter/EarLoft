package de.kleinabersmart.earloft.core.data.devicesync

import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkInfo.State
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSync.Companion.PULL_FRESH_MS
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSync.Companion.isFresh
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSync.Companion.policyFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** What a nudge does to a sync run that is waiting, in backoff, or already running (review6 X7). */
class DeviceSyncSchedulingTest {

    private fun job(state: State, attempts: Int = 0) = WorkInfo(UUID.randomUUID(), state, emptySet(), runAttemptCount = attempts)

    @Test
    fun `without earlier work a new run is enqueued`() {
        assertEquals(ExistingWorkPolicy.KEEP, policyFor(emptyList()))
        assertEquals(ExistingWorkPolicy.KEEP, policyFor(listOf(job(State.SUCCEEDED))))
    }

    @Test
    fun `a run that has not started will read the change itself`() {
        assertEquals(ExistingWorkPolicy.KEEP, policyFor(listOf(job(State.ENQUEUED))))
    }

    @Test
    fun `a nudge during a running run appends one more`() {
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, policyFor(listOf(job(State.RUNNING))))
    }

    @Test
    fun `further nudges do not append a second follow-up`() {
        assertEquals(ExistingWorkPolicy.KEEP, policyFor(listOf(job(State.RUNNING), job(State.BLOCKED))))
    }

    @Test
    fun `a run waiting in backoff is replaced by a fresh one`() {
        assertEquals(ExistingWorkPolicy.REPLACE, policyFor(listOf(job(State.ENQUEUED, attempts = 2))))
    }

    @Test
    fun `a run that fell into backoff with a follow-up behind it is replaced as well`() {
        assertEquals(ExistingWorkPolicy.REPLACE, policyFor(listOf(job(State.ENQUEUED, attempts = 1), job(State.BLOCKED))))
    }

    @Test
    fun `before playback a recent exchange counts, an old or missing one does not`() {
        assertFalse(isFresh(pulledAt = null, now = 10_000))
        assertTrue(isFresh(pulledAt = 10_000, now = 10_000))
        assertTrue(isFresh(pulledAt = 10_000, now = 10_000 + PULL_FRESH_MS - 1))
        assertFalse(isFresh(pulledAt = 10_000, now = 10_000 + PULL_FRESH_MS))
    }

    @Test
    fun `an exchange from before a reboot does not count`() {
        // elapsedRealtime starts again at 0 after a reboot of the car; the process is new then anyway, but the rule holds on its own.
        assertFalse(isFresh(pulledAt = 50_000, now = 1_000))
    }

    @Test
    fun `the car sends right after a pause and leaves a run for Garage Mode, the phone does neither`() {
        assertEquals(0L, SyncTiming.CAR.pauseDelaySeconds)
        assertTrue(SyncTiming.CAR.pullForPlayback)
        assertTrue(SyncTiming.CAR.idleRun)
        assertEquals(DeviceSync.SOON_DELAY_S, SyncTiming.PHONE.pauseDelaySeconds)
        assertFalse(SyncTiming.PHONE.pullForPlayback)
        assertFalse(SyncTiming.PHONE.idleRun)
        assertTrue(DeviceSync.IDLE_NETWORK.requiresDeviceIdle())
    }

    @Test
    fun `the run for Garage Mode can be built`() {
        // Android refuses backoff criteria on a job that waits for an idle device (it threw on the car before).
        assertTrue(DeviceSync.idleRunRequest().workSpec.constraints.requiresDeviceIdle())
    }
}
