package de.kleinabersmart.earloft.wear.download

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.core.download.DownloadScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.await
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts the [WearDownloadWorker]. Unlike on the phone there is no network constraint: the worker requests
 * Wi-Fi itself, because the phone's Bluetooth proxy also counts as a network for WorkManager (Wear concept 8.2).
 * Never on low battery; depending on the setting or after several attempts without Wi-Fi ([enqueueOnCharger]) only on the charger.
 * The worker schedules retries itself ([enqueueRetry]) instead of using WorkManager's backoff (Review W1).
 */
@Singleton
class WearDownloadScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val state: WatchState,
) : DownloadScheduler {

    /** The phone's setting, unless "Load now" lifted it for what is waiting. */
    private val needsCharger: Boolean get() = needsCharger(state.settings.value.requireCharging, state.loadNow.value)

    /**
     * "Load now" on the watch: the waiting job starts at once, without the charger and without the pause after failed attempts. The
     * low-battery constraint stays, and the worker still only loads over Wi-Fi. A running job goes on undisturbed.
     * [WatchState.loadNow] ends when nothing is left ([WearDownloadWorker]) or the job gives up until the charger ([enqueueOnCharger]).
     */
    suspend fun loadNow() {
        state.setLoadNow(true)
        // Also for a running job: if it has to pause again, it starts from the short interval.
        state.clearRetries()
        val states = WorkManager.getInstance(context).getWorkInfosForUniqueWork(WORK_NAME).await().map { it.state }
        if (WorkInfo.State.RUNNING in states) return
        enqueue(requireCharging = false, policy = ExistingWorkPolicy.REPLACE)
    }

    override suspend fun enqueue(replace: Boolean) {
        // Only a waiting job is replaced. A running one takes new entries from the database itself; replacing it would start the
        // song it is loading from 0 again and restart the foreground service and the Wi-Fi request with every new selection
        // (review4 T63). Then appending is enough, and only if nothing waits behind it yet: each new selection appended a job
        // without delay, which started at once after a run that failed for want of Wi-Fi (review5 P70).
        val states = WorkManager.getInstance(context).getWorkInfosForUniqueWork(WORK_NAME).await().map { it.state }
        if (!needsAppendedJob(states)) return
        val replaceNow = replace && WorkInfo.State.RUNNING !in states
        // A replaced job starts from scratch, including the attempts without Wi-Fi (like a fresh runAttemptCount used to).
        if (replaceNow) state.clearRetries()
        enqueue(
            requireCharging = needsCharger,
            policy = if (replaceNow) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
        )
    }

    /**
     * Also replaces a running job: it reads the quality once and keeps the charger constraint it was started with, so after a change
     * on the phone it would load the rest of its queue under the old setting (review4 8.6 Y3).
     */
    override suspend fun restart() {
        state.clearRetries()
        enqueue(requireCharging = needsCharger, policy = ExistingWorkPolicy.REPLACE)
    }

    /**
     * From the running worker, before it appends its retry or charger job: a job appended behind it for a new selection would start
     * right after it without delay, around the backoff (review5 P70). Its entries are in the database; the retry takes them along.
     * Blocking: only called from the worker's own thread.
     */
    private fun cancelAppendedJobs() {
        val manager = WorkManager.getInstance(context)
        manager.getWorkInfosForUniqueWork(WORK_NAME).get()
            .filter { it.state == WorkInfo.State.BLOCKED }
            .forEach { manager.cancelWorkById(it.id).result.get() }
    }

    /**
     * On every process start and sync: a waiting job stays – including one that only runs on the charger or is waiting for
     * its retry. Otherwise each append would start a new one with five fresh Wi-Fi attempts.
     */
    override suspend fun resume() {
        enqueue(requireCharging = needsCharger, policy = ExistingWorkPolicy.KEEP)
    }

    /**
     * From the running worker when there was repeatedly no Wi-Fi or the phone was missing: continue only on the charger (the
     * watch is usually on Wi-Fi there) instead of turning on Wi-Fi every few minutes. It is appended, so it runs after the
     * current job; a new selection replaces it with a normal one again.
     */
    fun enqueueOnCharger() {
        state.setLoadNow(false)
        state.clearRetries()
        cancelAppendedJobs()
        enqueue(requireCharging = true, policy = ExistingWorkPolicy.APPEND_OR_REPLACE, onCharger = true)
    }

    /**
     * From the running worker: the same job again after [delayMs], appended to the current one (which then ends
     * successfully). A new job instead of `Result.retry()`: if the system stops it (e.g. during the brief disconnect of adaptive
     * charging), WorkManager reschedules it without a growing backoff (Review W1). [onCharger] keeps the current one's charging constraint.
     */
    fun enqueueRetry(delayMs: Long, onCharger: Boolean) {
        if (onCharger) state.setLoadNow(false)
        cancelAppendedJobs()
        enqueue(
            requireCharging = onCharger || needsCharger,
            policy = ExistingWorkPolicy.APPEND_OR_REPLACE,
            onCharger = onCharger,
            delayMs = delayMs,
        )
    }

    /**
     * The download job that starts next only starts on the charger because Wi-Fi or the phone was missing repeatedly
     * ([enqueueOnCharger]); the setting of the phone is another reason. Without it the watch would keep asking for Wi-Fi although
     * turning it on changes nothing until it is on power (review4 T58). Read from WorkManager: with jobs appended to a running one
     * a flag described the one appended last, not the next (8.6 Y28).
     */
    val nextJobOnCharger: Flow<Boolean> = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WORK_NAME)
        .map(::startsNextOnCharger)
        .distinctUntilChanged()

    private fun enqueue(requireCharging: Boolean, policy: ExistingWorkPolicy, onCharger: Boolean = false, delayMs: Long = 0) {
        val request = OneTimeWorkRequestBuilder<WearDownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                    .setRequiresCharging(requireCharging)
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(WearDownloadWorker.KEY_ON_CHARGER to onCharger))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .apply { if (onCharger) addTag(TAG_ON_CHARGER) }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request)
    }

    internal companion object {
        const val WORK_NAME = "wear-downloads"
        const val TAG_ON_CHARGER = "on-charger"

        fun needsCharger(setting: Boolean, loadNow: Boolean): Boolean = setting && !loadNow

        /** While a job runs nothing waits; otherwise the job that starts next (the enqueued one, later ones are blocked behind it). */
        fun startsNextOnCharger(jobs: List<WorkInfo>): Boolean =
            jobs.none { it.state == WorkInfo.State.RUNNING } &&
                jobs.firstOrNull { it.state == WorkInfo.State.ENQUEUED }?.tags?.contains(TAG_ON_CHARGER) == true
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface WearDownloadModule {
    @Binds
    fun bindScheduler(scheduler: WearDownloadScheduler): DownloadScheduler
}

/**
 * Whether a new selection needs a job of its own: not while one runs and another already waits behind it (review5 P70); the waiting
 * one takes the new entries from the database.
 */
internal fun needsAppendedJob(states: List<WorkInfo.State>): Boolean =
    WorkInfo.State.RUNNING !in states || states.none { it == WorkInfo.State.BLOCKED || it == WorkInfo.State.ENQUEUED }
