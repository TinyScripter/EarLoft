package de.kleinabersmart.earloft.wear.sync

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.DataClient
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.WearDao
import de.kleinabersmart.earloft.core.database.model.WearSelectionProgressRow
import de.kleinabersmart.earloft.core.download.DownloadStorage
import de.kleinabersmart.earloft.core.wearsync.WearCodec
import de.kleinabersmart.earloft.core.wearsync.WearPaths
import de.kleinabersmart.earloft.core.wearsync.WearSelectionStatusDto
import de.kleinabersmart.earloft.core.wearsync.WearStatusDto
import de.kleinabersmart.earloft.core.wearsync.putPayload
import de.kleinabersmart.earloft.wear.download.WatchState
import de.kleinabersmart.earloft.wear.download.budgetReference
import de.kleinabersmart.earloft.wear.download.WearDownloadPlanner
import de.kleinabersmart.earloft.wear.download.downloadBudget
import de.kleinabersmart.earloft.wear.download.shouldReplanForRoom
import de.kleinabersmart.earloft.wear.download.textRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reports storage (songs, episodes and books) and progress per selection to the phone ([WearPaths.WATCH_STATUS], Wear concept 4). The
 * report is throttled (at most every [THROTTLE_MS]): while downloading, the progress changes with every song. The end of a download run
 * reports at once ([publishNow]).
 */
@Singleton
class WatchStatusPublisher @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dataClient: DataClient,
    private val wearDao: WearDao,
    private val storage: DownloadStorage,
    private val state: WatchState,
    private val bookDao: BookDao,
    private val planner: WearDownloadPlanner,
    private val removalGuard: RemovalGuard,
) {
    fun start(scope: CoroutineScope) {
        scope.launch {
            combine(
                wearDao.observeSelectionProgress(),
                state.missingForStorage,
                state.lastErrorInfo,
                state.settings,
                bookDao.observeTrackTotals(),
            ) { progress, _, _, _, _ ->
                progress
            }
                .combine(removalGuard.held) { progress, _ -> progress }
                .conflate()
                .collect { progress ->
                    // One failed report must not end the reports to the phone until the next start (review2 J92).
                    publishSafely { publish(progress.toStatus(), mayReplan = true) }
                    delay(THROTTLE_MS)
                }
        }
    }

    /**
     * Reports the current state without waiting for the throttle. For the end of a download run: Android freezes the process of
     * a watch app in the background seconds after its job ends, before the throttled report goes out, and the phone kept showing
     * "0 of 2" until the app was opened again.
     *
     * It never plans: a run that ends must not queue the next one; the throttled report does that. Sent as urgent, once per run:
     * the data layer may otherwise hold a non-urgent item for many minutes.
     */
    suspend fun publishNow() {
        publishSafely { publish(wearDao.observeSelectionProgress().first().toStatus(), mayReplan = false, urgent = true) }
    }

    /** One report at a time: both kinds share [last] and [lastBudget]. */
    private val publishing = Mutex()

    private suspend fun publishSafely(block: suspend () -> Unit) {
        try {
            publishing.withLock { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Status not sent to the phone", e)
        }
    }

    private fun List<WearSelectionProgressRow>.toStatus() = map { WearSelectionStatusDto(it.key, it.done, it.total, it.failed) }

    /** Last sent report; only a different one is sent (review G47). */
    private var last: WearStatusDto? = null

    /** Whether [last] went out as urgent. */
    private var lastUrgent = false

    /** Download budget to measure freed space from ([shouldReplanForRoom], [budgetReference]). */
    private var lastBudget: Long? = null

    private suspend fun publish(selections: List<WearSelectionStatusDto>, mayReplan: Boolean, urgent: Boolean = false) {
        val settings = state.settings.value
        val spoken = bookDao.trackTotals()
        val used = wearDao.getDoneBytes() + spoken.doneBytes
        val free = withContext(Dispatchers.IO) { storage.freeBytes() }
        // Room again after a full storage (or for titles left out): "storage full" is no longer true, and what it kept out
        // downloads by itself instead of waiting for "Retry" or the next change on the phone.
        if (mayReplan) {
            val budget = downloadBudget(settings, free, used, reservedBytes = 0)
            val replan = shouldReplanForRoom(budget, state.isStorageFull, state.missingForStorage.value, lastBudget, FREE_BYTES_STEP)
            lastBudget = budgetReference(lastBudget, budget, replan)
            if (replan) {
                state.clearStorageFullError()
                planner.plan()
            }
        }
        val spokenOpen = spoken.pendingCount + spoken.failedCount
        if (isErrorSettled(selections, state.missingForStorage.value, spokenOpen, state.isStorageFull)) state.setLastError(null)
        val status = WearStatusDto(
            usedBytes = used,
            freeBytes = free,
            limitBytes = settings.storageLimitBytes,
            selections = selections,
            missingForStorage = state.missingForStorage.value,
            // The text only for phones of an older version; a newer one shows the code in its own language (review2 Z20).
            lastError = state.lastError.value?.let { context.getString(it.textRes) },
            updatedAt = System.currentTimeMillis(),
            lastErrorCode = state.lastError.value?.name,
            holdingRemovals = removalGuard.held.value,
            lastErrorTitle = state.lastErrorInfo.value?.title,
            lastErrorAt = state.lastErrorInfo.value?.at,
            retrySupported = true,
        )
        if (!shouldSendStatus(last, lastUrgent, status, urgent)) return
        dataClient.putPayload(WearPaths.WATCH_STATUS, WearCodec.encode(status), urgent = urgent)
        last = status
        lastUrgent = urgent
    }

    internal companion object {
        private const val TAG = "WatchStatusPublisher"
        private const val THROTTLE_MS = 10_000L
        const val FREE_BYTES_STEP = 50L * 1024 * 1024

        /**
         * Everything chosen is on the watch: what failed was removed or arrived in the meantime, so the last error says nothing any
         * more and there is nothing left to try again. [spokenOpen]: files of episodes and books that wait or failed. Not while the
         * storage is full ([storageFull]): an episode or book file that did not fit is neither waiting nor failed, and counts as missing
         * only after the next planning, which also ends that error.
         */
        fun isErrorSettled(selections: List<WearSelectionStatusDto>, missingForStorage: Int, spokenOpen: Int, storageFull: Boolean): Boolean =
            !storageFull && missingForStorage == 0 && spokenOpen == 0 && selections.all { it.failed == 0 && it.done >= it.total }

        /**
         * Whether [status] goes out after [previous] (sent as urgent if [previousUrgent]). While a file is being written, the free space
         * and the progress of the running file (not in the report) change all the time: without a real change the phone isn't woken
         * every 10 s. An [urgent] report at the end of a run still goes out when the throttled one already sent the same state, which
         * the data layer may hold for minutes; only one that already went out as urgent is not repeated.
         */
        fun shouldSendStatus(previous: WearStatusDto?, previousUrgent: Boolean, status: WearStatusDto, urgent: Boolean): Boolean {
            if (previous == null) return true
            val unchanged = previous.copy(updatedAt = status.updatedAt, freeBytes = status.freeBytes) == status &&
                kotlin.math.abs(previous.freeBytes - status.freeBytes) < FREE_BYTES_STEP
            return !unchanged || (urgent && !previousUrgent)
        }
    }
}
