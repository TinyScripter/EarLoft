package de.kleinabersmart.earloft.core.data.setup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import de.kleinabersmart.earloft.core.model.SpokenMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SetupStateTest {

    @get:Rule val folder = TemporaryFolder()

    private fun TestScope.setupState(
        awaitRestore: suspend () -> Unit = {},
        areasWithSource: suspend () -> Set<SpokenMode> = { emptySet() },
        openStartArea: suspend (Set<SpokenMode>) -> SpokenMode? = { null },
    ): SetupState {
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { folder.newFile("setup.preferences_pb") }
        return SetupState(dataStore, awaitRestore, areasWithSource, openStartArea)
    }

    @Test
    fun `a fresh install without content shows the assistant`() = runTest {
        assertTrue(setupState().pending.first())
    }

    @Test
    fun `existing content counts as already set up`() = runTest {
        assertFalse(setupState(areasWithSource = { setOf(SpokenMode.PODCASTS) }).pending.first())
    }

    @Test
    fun `finishing hides it for good`() = runTest {
        val state = setupState()
        assertTrue(state.pending.first())

        state.finish()

        assertFalse(state.pending.first())
    }

    @Test
    fun `the decision stays once made, even when content appears`() = runTest {
        var content = emptySet<SpokenMode>()
        val state = setupState(areasWithSource = { content })
        assertTrue(state.pending.first())

        content = setOf(SpokenMode.MUSIC)

        assertTrue(state.pending.first())
    }

    @Test
    fun `waits for the restore before looking at the content`() = runTest(UnconfinedTestDispatcher()) {
        val restored = CompletableDeferred<Unit>()
        var content = emptySet<SpokenMode>()
        val state = setupState(awaitRestore = { restored.await() }, areasWithSource = { content })
        val pending = async { state.pending.first() }
        runCurrent()
        assertFalse(pending.isCompleted)

        // The restore brings a server along.
        content = setOf(SpokenMode.MUSIC)
        restored.complete(Unit)

        assertEquals(false, pending.await())
    }

    @Test
    fun `finishing opens an area with a source, only the first time`() = runTest {
        val asked = mutableListOf<Set<SpokenMode>>()
        var content = emptySet<SpokenMode>()
        val state = setupState(areasWithSource = { content }, openStartArea = { asked += it; SpokenMode.PODCASTS })
        assertTrue(state.pending.first())
        content = setOf(SpokenMode.PODCASTS)

        assertEquals(SpokenMode.PODCASTS, state.finish())
        // Opened again from the settings: the user is in an area of their choice by now.
        assertEquals(null, state.finish())

        assertEquals(listOf(setOf(SpokenMode.PODCASTS)), asked.toList())
    }

    @Test
    fun `the start area is the first enabled one with a source, unless the selected one has one`() {
        val all = SpokenMode.entries.toList()
        assertEquals(SpokenMode.PODCASTS, startArea(SpokenMode.MUSIC, all, setOf(SpokenMode.BOOKS, SpokenMode.PODCASTS)))
        assertEquals(null, startArea(SpokenMode.BOOKS, all, setOf(SpokenMode.BOOKS, SpokenMode.PODCASTS)))
        assertEquals(null, startArea(SpokenMode.MUSIC, listOf(SpokenMode.MUSIC), setOf(SpokenMode.BOOKS)))
        assertEquals(null, startArea(SpokenMode.MUSIC, all, emptySet()))
    }
}
