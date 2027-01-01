package de.kleinabersmart.earloft.core.download

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.await
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Optional
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Starts processing the download queue. */
interface DownloadScheduler {
    /**
     * A running worker picks up newly enqueued downloads itself; the appended job covers
     * the case that it is just finishing. With [replace] a waiting job is replaced, e.g.
     * after changing the Wi-Fi setting (on the phone a running one is cancelled and restarted as well, the watch keeps it; see
     * [restart]).
     */
    suspend fun enqueue(replace: Boolean = false)

    /**
     * Like [enqueue], for a request of the user: it doesn't wait behind a job in backoff (unreachable server, up to 5 h), which starts
     * over instead (review13 R13-1). Not for the automations: they would reset the backoff with every change.
     */
    suspend fun enqueueNow() = enqueue()

    /**
     * After a process death: only enqueue if no job is waiting or running. If the worker itself started the process,
     * [enqueue] would otherwise append a second one, which then starts with an empty queue.
     */
    suspend fun resume() = enqueue()

    /**
     * Like [resume], when the user opens the app: a job in backoff starts over, as the server may be reachable again. Not on every
     * process start: if the job itself started the process, this would cancel it and begin its backoff anew each time.
     */
    suspend fun resumeNow() = resume()

    /**
     * After a change of a setting the job depends on (quality, charger): a waiting and a running job start over, so the rest
     * is not loaded under the old setting. Unlike [enqueue], where a scheduler may keep a running job.
     */
    suspend fun restart() = enqueue(replace = true)
}

/**
 * Starts the [DownloadWorker]; at most one ever runs. The phone app binds it as
 * [DownloadScheduler], the watch has its own.
 */
@Singleton
class WorkManagerDownloadScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: DownloadSettings,
    private val sharedLimit: Optional<SharedDownloadLimit>,
) : DownloadScheduler {
    // Check and enqueue together: otherwise a second caller that also saw the backoff replaces the job the first one just started.
    private val enqueueing = Mutex()

    override suspend fun enqueue(replace: Boolean) = enqueueing.withLock {
        enqueue(if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE)
    }

    override suspend fun enqueueNow() = enqueueing.withLock { enqueue(WorkManager.getInstance(context).manualDownloadPolicy(WORK_NAME)) }

    override suspend fun resume() = enqueueing.withLock { enqueue(ExistingWorkPolicy.KEEP) }

    override suspend fun resumeNow() = enqueueing.withLock {
        enqueue(if (WorkManager.getInstance(context).waitsInBackoff(WORK_NAME)) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)
    }

    // Awaited: the next caller's check must see this job.
    private suspend fun enqueue(policy: ExistingWorkPolicy) {
        // Under a shared limit only unmetered networks, whatever the device says about a modem ([SharedDownloadLimit]).
        val wifiOnly = sharedLimit.isPresent || settings.wifiOnly.first()
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .setRequiresStorageNotLow(true)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request).await()
    }

    internal companion object {
        const val WORK_NAME = "downloads"
    }
}
