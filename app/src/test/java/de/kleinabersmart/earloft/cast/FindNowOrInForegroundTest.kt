package de.kleinabersmart.earloft.cast

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FindNowOrInForegroundTest {

    @Test
    fun `a device found at once needs no second look`() = runTest {
        var looks = 0
        val found = findNowOrInForeground(inForeground = { false }, awaitForeground = { error("must not wait") }) {
            looks++
            "device"
        }
        assertEquals("device", found)
        assertEquals(1, looks)
    }

    @Test
    fun `in the foreground a device not found stays not found`() = runTest {
        var looks = 0
        val found = findNowOrInForeground<String>(inForeground = { true }, awaitForeground = { error("must not wait") }) {
            looks++
            null
        }
        assertNull(found)
        assertEquals(1, looks)
    }

    @Test
    fun `opened only during the first search it still looks again`() = runTest {
        var foreground = false
        var looks = 0
        val found = findNowOrInForeground(inForeground = { foreground }, awaitForeground = {}) {
            looks++
            // The app comes to the foreground in the last seconds of the background search.
            foreground = true
            if (looks == 2) "device" else null
        }
        assertEquals("device", found)
        assertEquals(2, looks)
    }

    @Test
    fun `in the background it looks again once the app is opened`() = runTest {
        val opened = CompletableDeferred<Unit>()
        var looks = 0
        val result = async {
            findNowOrInForeground(inForeground = { false }, awaitForeground = { opened.await() }) {
                looks++
                if (opened.isCompleted) "device" else null
            }
        }
        runCurrent()
        assertFalse("Waits for the app to be opened", result.isCompleted)
        assertEquals(1, looks)

        opened.complete(Unit)
        assertEquals("device", result.await())
        assertEquals(2, looks)
    }

    @Test
    fun `waiting for the app ends when it is opened`() = runTest {
        val opened = MutableStateFlow(false)
        val result = async { awaitOpened(opened, MutableStateFlow(false), timeoutMs = HOUR_MS) }
        runCurrent()
        assertFalse(result.isCompleted)

        opened.value = true
        runCurrent()
        assertTrue(result.isCompleted)
        assertTrue(result.await())
    }

    @Test
    fun `waiting for the app gives up once the phone plays itself`() = runTest {
        val playing = MutableStateFlow(false)
        // review5 8.16 C2: opened hours later, rejoining would take over what the phone plays meanwhile.
        val result = async { awaitOpened(MutableStateFlow(false), playing, timeoutMs = HOUR_MS) }
        runCurrent()
        assertFalse(result.isCompleted)

        playing.value = true
        runCurrent()
        // At once, not only when the session would be over.
        assertTrue(result.isCompleted)
        assertFalse(result.await())
    }

    @Test
    fun `waiting for the app ends with the remembered session`() = runTest {
        val result = async { awaitOpened(MutableStateFlow(false), MutableStateFlow(false), timeoutMs = HOUR_MS) }
        advanceTimeBy(HOUR_MS - 1)
        assertFalse(result.isCompleted)
        advanceTimeBy(2)
        assertTrue(result.isCompleted)
        assertFalse(result.await())
    }

    private companion object {
        const val HOUR_MS = 60 * 60_000L
    }
}
