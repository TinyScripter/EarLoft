package de.kleinabersmart.earloft.core.playback

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** When a connected car is told that a folder has changed ([BrowseChanges]). */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowseChangesTest {

    private val favorites = MutableStateFlow(listOf(1L))
    private val feeds = MutableStateFlow(listOf("a"))
    private val connected = MutableStateFlow(false)
    private val told = mutableListOf<List<String>>()

    private val changes = connected.whileConnected {
        merge(favorites.changing(MediaIds.FAVORITES), feeds.changing(MediaIds.FEEDS, MediaIds.EPISODES_NEW))
    }

    @Test
    fun `a change is told once, several in a row together, and only for its folders`() = runTest {
        backgroundScope.launch { changes.collect(told::add) }
        connected.value = true
        advanceTimeBy(2 * CHANGE_DEBOUNCE_MS)
        assertEquals("the car has just fetched the lists itself", emptyList<List<String>>(), told)

        favorites.value = listOf(1, 2)
        runCurrent()
        favorites.value = listOf(1, 2, 3)
        advanceTimeBy(2 * CHANGE_DEBOUNCE_MS)
        assertEquals(listOf(listOf(MediaIds.FAVORITES)), told)

        feeds.value = listOf("a", "b")
        advanceTimeBy(2 * CHANGE_DEBOUNCE_MS)
        assertEquals(listOf(MediaIds.FEEDS, MediaIds.EPISODES_NEW), told.last())
        assertEquals(2, told.size)
    }

    @Test
    fun `without a car nothing is observed`() = runTest {
        backgroundScope.launch { changes.collect(told::add) }
        favorites.value = listOf(1, 2)
        advanceTimeBy(2 * CHANGE_DEBOUNCE_MS)
        assertEquals(0, favorites.subscriptionCount.value)

        connected.value = true
        runCurrent()
        assertEquals(1, favorites.subscriptionCount.value)
        connected.value = false
        runCurrent()
        favorites.value = listOf(1)
        advanceTimeBy(2 * CHANGE_DEBOUNCE_MS)

        assertEquals(0, favorites.subscriptionCount.value)
        assertEquals(emptyList<List<String>>(), told)
    }
}
