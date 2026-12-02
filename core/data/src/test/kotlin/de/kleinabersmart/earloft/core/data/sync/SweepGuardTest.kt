package de.kleinabersmart.earloft.core.data.sync

import de.kleinabersmart.earloft.core.data.sync.SweepGuard.Companion.CONFIRM_AFTER_MS
import org.junit.Assert.assertEquals
import org.junit.Test

class SweepGuardTest {

    @Test
    fun `a small drop sweeps right away and clears a pending drop`() {
        assertEquals(true to null, SweepGuard.decide(known = 10, listed = 5, pendingSince = null, nowMs = 1_000))
        assertEquals(true to null, SweepGuard.decide(known = 10, listed = 9, pendingSince = 500, nowMs = 1_000))
    }

    @Test
    fun `an empty library never counts as a drop`() {
        assertEquals(true to null, SweepGuard.decide(known = 0, listed = 0, pendingSince = null, nowMs = 1_000))
    }

    @Test
    fun `a drop to nothing or by more than half waits for a later scan`() {
        assertEquals(false to 1_000L, SweepGuard.decide(known = 10, listed = 0, pendingSince = null, nowMs = 1_000))
        assertEquals(false to 1_000L, SweepGuard.decide(known = 10, listed = 4, pendingSince = null, nowMs = 1_000))
    }

    @Test
    fun `a server's drop is only confirmed by a scan soon after the one before it`() {
        val gap = SweepGuard.SERVER_MAX_GAP_MS
        // Night 1: the share sleeps (0 songs), noted. A day later it is gone again: no confirmation, the waiting starts anew.
        val day = 24L * 60 * 60 * 1000
        assertEquals(false to 1_000L + day, SweepGuard.decide(10, 0, pendingSince = 1_000, nowMs = 1_000 + day, lastSeenMs = 1_000, maxGapMs = gap))
        // The follow-up scan after the waiting time confirms it.
        assertEquals(
            true to null,
            SweepGuard.decide(10, 0, pendingSince = 1_000, nowMs = 1_000 + SweepGuard.FOLLOW_UP_MS, lastSeenMs = 1_000, maxGapMs = gap),
        )
        // Every scan that sees the drop moves the last observation, so repeated scans keep the pending drop alive.
        assertEquals(
            true to null,
            SweepGuard.decide(10, 0, pendingSince = 1_000, nowMs = 1_000 + 2 * gap, lastSeenMs = 1_000 + gap, maxGapMs = gap),
        )
        // Without a limit (media on the device) a late scan still confirms.
        assertEquals(true to null, SweepGuard.decide(10, 0, pendingSince = 1_000, nowMs = 1_000 + day, lastSeenMs = 1_000))
    }

    @Test
    fun `a scan right after the first confirms nothing, a later one does`() {
        assertEquals(false to 1_000L, SweepGuard.decide(10, 0, pendingSince = 1_000, nowMs = 1_000 + CONFIRM_AFTER_MS - 1))
        assertEquals(true to null, SweepGuard.decide(10, 0, pendingSince = 1_000, nowMs = 1_000 + CONFIRM_AFTER_MS))
    }
}
