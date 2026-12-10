package de.kleinabersmart.earloft.core.data.sync

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.core.datasource.LongScan
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** Hands a full scan that reads many files to the [LibraryScanWorker] ([LongScan]). */
interface LongScanScheduler {
    /** Leaves the full scan of [sourceId] to the worker (Wi-Fi only); nothing changes if it already waits for or runs it. */
    fun schedule(sourceId: String)

    /** Whether the worker waits for or runs the scan of [sourceId]: any other sync of it would only list the share again. */
    suspend fun isPending(sourceId: String): Boolean

    /** For tests and sources that never read files. */
    object None : LongScanScheduler {
        override fun schedule(sourceId: String) = Unit
        override suspend fun isPending(sourceId: String): Boolean = false
    }
}

/** A long scan the user can see in the server's row. */
sealed interface LongScanState {
    /** Handed to the worker, which waits for Wi-Fi (or for its next attempt). */
    data object Waiting : LongScanState

    /** [read] of [total] files; [total] is `null` while the share is still being listed. */
    data class Running(val read: Int, val total: Int?) : LongScanState
}

/**
 * The long scans (`datasource_webdav_plex.md` 2.3, decision E6): what waits comes from WorkManager, so it survives a restart of the
 * app; the progress of a running scan only exists in the process that runs it.
 */
@Singleton
class LongScans @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : LongScanScheduler {
    private val progress = MutableStateFlow<Map<String, LongScanState.Running>>(emptyMap())

    /** Per source id; sources without a long scan are missing. WorkManager is only asked once someone collects. */
    val states: Flow<Map<String, LongScanState>> = combine(
        flow { emitAll(WorkManager.getInstance(context).getWorkInfosByTagFlow(LibraryScanWorker.TAG)) },
        progress,
    ) { infos, running ->
        infos.filter { !it.state.isFinished }.mapNotNull { info ->
            val sourceId = LibraryScanWorker.sourceIdOf(info.tags) ?: return@mapNotNull null
            val state: LongScanState = running[sourceId] ?: if (info.state == WorkInfo.State.RUNNING) STARTING else LongScanState.Waiting
            sourceId to state
        }.toMap()
    }

    override fun schedule(sourceId: String) = LibraryScanWorker.enqueue(context, sourceId)

    override suspend fun isPending(sourceId: String): Boolean =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(LibraryScanWorker.workName(sourceId)).first()
            .any { !it.state.isFinished }

    /**
     * The source was removed, turned off or points to another folder: its scan must not bring back what it would read. Returns once
     * WorkManager has taken note, so a sync started afterwards isn't skipped as one the worker still runs ([isPending]); a scan
     * that is running holds the source's sync lock until it has stopped.
     */
    suspend fun cancel(sourceId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(LibraryScanWorker.workName(sourceId)).await()
    }

    internal fun started(sourceId: String) = progress.update { it + (sourceId to STARTING) }

    internal fun planned(sourceId: String, total: Int) = progress.update { it + (sourceId to LongScanState.Running(0, total)) }

    internal fun read(sourceId: String) = progress.update { all ->
        val current = all[sourceId] ?: return@update all
        all + (sourceId to current.copy(read = current.read + 1))
    }

    internal fun finished(sourceId: String) = progress.update { it - sourceId }

    internal fun current(sourceId: String): LongScanState.Running? = progress.value[sourceId]

    private companion object {
        val STARTING = LongScanState.Running(0, null)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface LongScanBindings {
    @Binds
    fun bindScheduler(scans: LongScans): LongScanScheduler
}
