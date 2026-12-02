package de.kleinabersmart.earloft.core.data.devicesync

import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkInfo.State
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSync.Companion.policyFor
import org.junit.Assert.assertEquals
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
}
