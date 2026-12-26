package de.kleinabersmart.earloft.core.playback

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** When the queue has to lose the titles of a server that was switched off ([switchedOff]). */
class SwitchedOffTest {

    private suspend fun signals(vararg disabled: Set<String>): Int = flowOf(*disabled).switchedOff().toList().size

    @Test
    fun `every source switched off counts, also while another one is off already`() = runTest {
        assertEquals(2, signals(emptySet(), setOf("a"), setOf("a", "b")))
        assertEquals("one on, another off", 1, signals(setOf("a"), setOf("b")))
    }

    @Test
    fun `sources that were off from the start or are switched on or removed don't count`() = runTest {
        assertEquals(0, signals(setOf("a", "b")))
        assertEquals(0, signals(setOf("a", "b"), setOf("b"), emptySet()))
    }
}
