package de.kleinabersmart.earloft.core.data.sync

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How many full syncs ([LibrarySyncer.sync]) are running right now. A class of its own so that readers of the library such as
 * `LibraryRepository` can ask without depending on [LibrarySyncer], whose listeners use them.
 */
@Singleton
class SyncActivity @Inject constructor() {
    private val running = MutableStateFlow(0)

    val count: StateFlow<Int> = running.asStateFlow()

    val isActive: Boolean get() = running.value > 0

    internal fun started() = running.update { it + 1 }

    internal fun finished() = running.update { it - 1 }

    /**
     * While a sync runs, passes on at most one list every [intervalMs] (Spike S3). A sync commits a batch every few hundred songs,
     * and each commit re-ran every open list over the whole library: with 60 000 songs and the library open, the first sync took
     * 111 s instead of 46 s, and scrolling stuttered. Room's flows keep only the latest change while their collector waits, so
     * the pause costs one re-query, not the changes in between; the first list and every list outside a sync pass at once, and
     * the pause ends when the last sync does, so the finished library shows without waiting.
     */
    fun <T> throttle(flow: Flow<T>, intervalMs: Long = SYNC_LIST_INTERVAL_MS): Flow<T> = flow.transform { value ->
        emit(value)
        if (isActive) withTimeoutOrNull(intervalMs) { running.first { it == 0 } }
    }

    companion object {
        const val SYNC_LIST_INTERVAL_MS = 5_000L
    }
}
