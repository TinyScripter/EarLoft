package de.kleinabersmart.earloft.core.data.source

import de.kleinabersmart.earloft.core.data.sync.FakeServer
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Checking the servers' addresses when the device changes networks (concept 16). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ServerAddressWatcherTest {

    private val calls = mutableListOf<String>()
    private val a = FakeServer("a")
    private val b = FakeServer("b")

    private fun recovery(homeFor: Set<String> = emptySet()) = object : ServerAddressRecovery {
        override suspend fun recover(source: MusicDataSource): MusicDataSource? {
            calls += "recover ${source.sourceId}"
            return null
        }

        override suspend fun returnHome(source: MusicDataSource): MusicDataSource? {
            calls += "home ${source.sourceId}"
            return source.takeIf { it.sourceId in homeFor }
        }
    }

    @Test
    fun `nothing at the start, every later network change checks each server`() = runTest {
        val networks = MutableSharedFlow<Any>()
        val watcher = ServerAddressWatcher({ listOf(a, b) }, recovery(), { networks })
        val job = launch { watcher.follow(networks) }
        runCurrent()

        networks.emit("wifi")
        advanceUntilIdle()
        assertEquals(emptyList<String>(), calls)

        networks.emit("mobile")
        advanceUntilIdle()
        assertEquals(listOf("home a", "recover a", "home b", "recover b"), calls)

        // The same network again (e.g. its capabilities changed) is no change.
        calls.clear()
        networks.emit("mobile")
        advanceUntilIdle()
        assertEquals(emptyList<String>(), calls)
        job.cancel()
    }

    @Test
    fun `back at home no new address is looked for`() = runTest {
        val networks = MutableSharedFlow<Any>()
        val watcher = ServerAddressWatcher({ listOf(a) }, recovery(homeFor = setOf("a")), { networks })
        val job = launch { watcher.follow(networks) }
        runCurrent()

        networks.emit("mobile")
        networks.emit("wifi")
        advanceUntilIdle()

        assertEquals(listOf("home a"), calls)
        job.cancel()
    }

    @Test
    fun `a quick second change replaces the check of the first`() = runTest {
        val networks = MutableSharedFlow<Any>()
        val watcher = ServerAddressWatcher({ listOf(a) }, recovery(), { networks })
        val job = launch { watcher.follow(networks) }
        runCurrent()

        networks.emit("wifi")
        networks.emit("mobile")
        runCurrent()
        networks.emit("other wifi")
        advanceUntilIdle()

        assertEquals(listOf("home a", "recover a"), calls)
        job.cancel()
    }
}
