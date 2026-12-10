package de.kleinabersmart.earloft.ui.spoken

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * How the episode menu's facts are shared (review5 P46). With the test's own scheduler instead of Room: the view model test with the
 * database was flaky here, because Room answers on its own threads and a late answer could land after the reset.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MenuFactsSharingTest {

    private fun facts(queued: Long) = EpisodeMenuFacts(
        queued = setOf(queued),
        downloaded = emptySet(),
        downloadedEpisodes = emptySet(),
        queueHead = queued,
        queueSecond = null,
        trialFeeds = emptySet(),
        loadedBookId = null,
    )

    @Test
    fun `the facts are forgotten five seconds after the menu closed`() = runTest {
        val source = MutableStateFlow(facts(queued = 1))
        val shared = source.stateIn(backgroundScope, MENU_FACTS_SHARING, null)
        val menu = launch { shared.collect {} }
        runCurrent()
        assertEquals(facts(queued = 1), shared.value)

        menu.cancel()
        advanceTimeBy(4_999)
        runCurrent()
        assertEquals("Reopened right away: still live", facts(queued = 1), shared.value)

        advanceTimeBy(2)
        runCurrent()
        assertNull(shared.value)
    }

    @Test
    fun `a menu opened later never shows the facts of the last opening`() = runTest {
        val source = MutableStateFlow(facts(queued = 1))
        val shared = source.stateIn(backgroundScope, MENU_FACTS_SHARING, null)
        val first = launch { shared.collect {} }
        runCurrent()
        first.cancel()
        advanceTimeBy(10_000)
        // Meanwhile the episode left the queue and another one came in.
        source.value = facts(queued = 2)

        val seen = mutableListOf<EpisodeMenuFacts?>()
        val second = launch { shared.collect { seen += it } }
        runCurrent()
        second.cancel()

        // `null` keeps the menu closed until the facts are known (review4 Y20); before, it showed queued = 1 for a moment.
        assertEquals(listOf(null, facts(queued = 2)), seen)
    }
}
