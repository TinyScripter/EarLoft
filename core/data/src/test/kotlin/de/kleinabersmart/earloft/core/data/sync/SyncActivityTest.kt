package de.kleinabersmart.earloft.core.data.sync

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncActivityTest {

    private val activity = SyncActivity()

    /** Like a Room flow, the list keeps only its latest state while the collector waits. */
    private val list = MutableStateFlow(0)
    private val seen = mutableListOf<Pair<Long, Int>>()

    private fun TestScope.collect() = backgroundScope.launch {
        activity.throttle(list, intervalMs = 5_000).collect { seen += testScheduler.currentTime to it }
    }

    @Test
    fun `outside a sync every change passes at once`() = runTest {
        collect()
        runCurrent()
        list.value = 1
        runCurrent()
        list.value = 2
        runCurrent()

        assertEquals(listOf(0L to 0, 0L to 1, 0L to 2), seen)
    }

    @Test
    fun `during a sync a list passes at most every interval, with its latest state`() = runTest {
        activity.started()
        collect()
        runCurrent()
        list.value = 1
        advanceTimeBy(1_000)
        list.value = 2
        advanceTimeBy(1_000)
        list.value = 3
        advanceTimeBy(3_001)

        assertEquals(listOf(0L to 0, 5_000L to 3), seen)
    }

    @Test
    fun `the end of the sync ends the pause`() = runTest {
        activity.started()
        collect()
        runCurrent()
        list.value = 1
        advanceTimeBy(2_000)
        activity.finished()
        runCurrent()

        assertEquals(listOf(0L to 0, 2_000L to 1), seen)
    }

    @Test
    fun `the pause lasts while any of two syncs runs`() = runTest {
        activity.started()
        activity.started()
        collect()
        runCurrent()
        list.value = 1
        activity.finished()
        advanceTimeBy(1_000)

        assertEquals(listOf(0L to 0), seen)
        assertEquals(1, activity.count.value)
    }
}
