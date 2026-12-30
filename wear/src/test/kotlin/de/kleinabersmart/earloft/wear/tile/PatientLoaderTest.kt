package de.kleinabersmart.earloft.wear.tile

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** A cover that is slow or missing must not hold back the tile. */
@OptIn(ExperimentalCoroutinesApi::class)
class PatientLoaderTest {

    private val loads = mutableListOf<String>()
    private var late = 0

    private fun TestScope.loader(load: suspend (String) -> String?) = PatientLoader<String, String>(backgroundScope, { currentTime }) {
        loads += it
        load(it)
    }

    @Test
    fun `a loaded value is kept`() = runTest {
        val loader = loader { "cover $it" }
        assertEquals("cover a", loader.get("a") { late++ })
        assertEquals("cover a", loader.get("a") { late++ })
        assertEquals(listOf("a"), loads)
        assertEquals(0, late)
    }

    @Test
    fun `a slow value is waited for once, then handed in later`() = runTest {
        val server = CompletableDeferred<String?>()
        val loader = loader { server.await() }
        assertNull(loader.get("a") { late++ })
        val waited = currentTime
        assertTrue("$waited ms", waited in 1..2_000)
        assertNull(loader.get("a") { late++ })
        assertEquals("no second wait", waited, currentTime)
        server.complete("cover")
        runCurrent()
        assertEquals(1, late)
        assertEquals("cover", loader.get("a") { late++ })
        assertEquals(listOf("a"), loads)
    }

    @Test
    fun `a missing value is only asked for again after a while`() = runTest {
        val loader = loader { null }
        repeat(3) { assertNull(loader.get("a") { late++ }) }
        assertEquals(listOf("a"), loads)
        advanceTimeBy(60_000)
        assertNull(loader.get("a") { late++ })
        assertEquals(listOf("a", "a"), loads)
        assertEquals(0, late)
    }

    @Test
    fun `a value that comes after the next item has no effect`() = runTest {
        val server = CompletableDeferred<String?>()
        val loader = loader { if (it == "a") server.await() else "cover $it" }
        assertNull(loader.get("a") { late++ })
        assertEquals("cover b", loader.get("b") { late++ })
        server.complete("cover a")
        runCurrent()
        assertEquals(0, late)
        assertEquals("cover b", loader.get("b") { late++ })
    }

    @Test
    fun `an error counts as missing`() = runTest {
        val scope = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob() + CoroutineExceptionHandler { _, _ -> })
        val loader = PatientLoader<String, String>(scope, { currentTime }) { throw IOException("broken") }
        assertNull(loader.get("a") { late++ })
    }
}
