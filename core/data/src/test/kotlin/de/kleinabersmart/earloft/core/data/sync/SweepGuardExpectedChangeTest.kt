package de.kleinabersmart.earloft.core.data.sync

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** [SweepGuard.expectChange] as stored: used up by the scan that sweeps, kept by one that saw nothing. */
@RunWith(RobolectricTestRunner::class)
class SweepGuardExpectedChangeTest {

    private val guard = SweepGuard(ApplicationProvider.getApplicationContext())
    private val area = SweepGuard.serverArea("share")

    @Test
    fun `a changed folder sweeps once without waiting, later drops wait again`() {
        assertFalse(guard.allows(area, known = 230, listed = 100, nowMs = 1_000))
        assertTrue(guard.isPending(area))

        guard.expectChange(area)

        assertFalse("the waiting drop is forgotten", guard.isPending(area))
        assertTrue(guard.allows(area, known = 230, listed = 22, nowMs = 2_000))
        assertFalse(guard.allows(area, known = 22, listed = 5, nowMs = 3_000))
    }

    @Test
    fun `a new folder that lists nothing keeps the expectation for the scan that sees something`() {
        guard.expectChange(area)

        assertFalse(guard.allows(area, known = 230, listed = 0, nowMs = 1_000))
        assertTrue(guard.allows(area, known = 230, listed = 22, nowMs = 2_000))
    }
}
