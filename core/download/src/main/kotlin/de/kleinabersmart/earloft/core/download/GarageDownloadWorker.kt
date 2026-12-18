package de.kleinabersmart.earloft.core.download

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.delay

/**
 * Downloads in Garage Mode (car, concept 18.8): after the car is switched off it only runs jobs that wait for the device to be idle
 * (as the device sync's run for Garage Mode, concept 18.5), and stays awake only while such a job runs. The download jobs don't wait
 * for idle; this one starts them again and holds Garage Mode open while they work through what is waiting on the home Wi-Fi, at
 * most [MAX_WAIT_MS]. Enqueued by [SharedLimitDownloads] whenever something waits.
 */
class GarageDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val downloads = EntryPointAccessors.fromApplication(applicationContext, GarageEntryPoint::class.java).sharedLimitDownloads()
        if (!downloads.hasPending()) return Result.success()
        downloads.resumeJobs()
        val start = SystemClock.elapsedRealtime()
        while (downloads.hasPending() && SystemClock.elapsedRealtime() - start < MAX_WAIT_MS) delay(POLL_MS)
        Log.i(TAG, "Garage Mode downloads: ${if (downloads.hasPending()) "still waiting" else "done"}")
        return Result.success()
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface GarageEntryPoint {
        fun sharedLimitDownloads(): SharedLimitDownloads
    }

    companion object {
        private const val TAG = "GarageDownloadWorker"
        private const val WORK_NAME = "downloads-garage"
        private const val POLL_MS = 15_000L

        /** Below the 10 minutes the system gives a job. */
        private const val MAX_WAIT_MS = 9 * 60 * 1000L

        /** Wi-Fi and idle; no backoff criteria, Android refuses them for idle jobs. */
        fun request(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<GarageDownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.UNMETERED)
                    .setRequiresDeviceIdle(true)
                    .build(),
            )
            .build()

        /** One waiting job is enough: it runs in the next Garage Mode and looks at what waits then. */
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request())
        }
    }
}
