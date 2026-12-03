package de.kleinabersmart.earloft.wear.sync

import de.kleinabersmart.earloft.core.wearsync.WearRemoteSubscription
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The remote control's subscription at the phone when the phone goes away and comes back (review5 P64). */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteSubscriptionTest {

    private val connected = MutableStateFlow(true)
    private var sent = 0

    /** Since the boot of the watch; long enough that the first subscription counts as a new one. */
    private fun TestScope.subscription() = RemoteSubscription(
        connected = connected,
        send = { if (connected.value) true.also { sent++ } else false },
        scope = backgroundScope,
        elapsedRealtime = { BOOTED_MS + currentTime },
        wallClock = { WALL_CLOCK_MS + currentTime },
    )

    @Test
    fun `the subscription goes out again as soon as the phone is back, not with the next renewal`() = runTest {
        val subscription = subscription()
        backgroundScope.launch { subscription.active.collect {} }
        runCurrent()
        assertEquals(1, sent)
        advanceTimeBy(WearRemoteSubscription.RENEW_MS + 1)
        assertEquals("renewed", 2, sent)

        connected.value = false
        advanceTimeBy(5_000)
        connected.value = true
        runCurrent()

        assertEquals("right away", 3, sent)
    }

    @Test
    fun `after a lapsed subscription the last state is not counted on until a new report comes`() = runTest {
        val subscription = subscription()
        val awaiting = mutableListOf<Boolean>()
        backgroundScope.launch { subscription.awaitingReport.collect { awaiting += it } }
        backgroundScope.launch { subscription.active.collect {} }
        runCurrent()
        // The first subscription after the start: the phone may have forgotten an earlier one.
        assertEquals(true, awaiting.last())
        subscription.onReport(sampledAt = WALL_CLOCK_MS + currentTime)
        runCurrent()
        assertEquals(false, awaiting.last())

        // Away longer than the phone keeps a subscription.
        connected.value = false
        advanceTimeBy(WearRemoteSubscription.TTL_MS + 1_000)
        connected.value = true
        runCurrent()
        assertEquals(true, awaiting.last())

        // A report from before the new subscription doesn't end it.
        subscription.onReport(sampledAt = WALL_CLOCK_MS + currentTime - 60_000)
        runCurrent()
        assertEquals(true, awaiting.last())

        // Without a new report it ends by itself after 10 s.
        advanceTimeBy(10_001)
        runCurrent()
        assertEquals(false, awaiting.last())
    }

    @Test
    fun `a subscription renewed in time doesn't wait for a report`() = runTest {
        val subscription = subscription()
        val awaiting = mutableListOf<Boolean>()
        backgroundScope.launch { subscription.awaitingReport.collect { awaiting += it } }
        backgroundScope.launch { subscription.active.collect {} }
        runCurrent()
        subscription.onReport(sampledAt = WALL_CLOCK_MS + currentTime)
        runCurrent()

        advanceTimeBy(WearRemoteSubscription.RENEW_MS + 1)

        assertEquals(false, awaiting.last())
    }

    private companion object {
        const val BOOTED_MS = 3_600_000L
        const val WALL_CLOCK_MS = 1_800_000_000_000L
    }
}
