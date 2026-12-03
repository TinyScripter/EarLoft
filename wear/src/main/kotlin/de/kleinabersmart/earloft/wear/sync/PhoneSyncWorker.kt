package de.kleinabersmart.earloft.wear.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Applies server and manifest from the phone ([PhoneLibrarySync]). As a worker because the
 * `WatchListenerService` only runs briefly and a large manifest takes longer.
 */
class PhoneSyncWorker internal constructor(
    context: Context,
    params: WorkerParameters,
    /** [PhoneLibrarySync.sync]; `null` = the app's. */
    private val syncOverride: (suspend () -> Boolean)?,
) : CoroutineWorker(context, params) {

    constructor(context: Context, params: WorkerParameters) : this(context, params, syncOverride = null)

    private suspend fun sync(): Boolean = syncOverride?.invoke()
        ?: EntryPointAccessors.fromApplication(applicationContext, PhoneSyncEntryPoint::class.java).phoneLibrarySync().sync()

    override suspend fun doWork(): Result {
        return try {
            if (sync()) {
                Result.success()
            } else if (runAttemptCount >= MAX_ATTEMPTS) {
                // Without a new change on the phone nothing would apply it until the process restarts: again later (review6 X81).
                val round = inputData.getInt(KEY_LATER_ROUND, 0)
                if (round < MAX_LATER_ROUNDS) enqueueLater(applicationContext, round + 1)
                Result.success()
            } else {
                // An asset not readable yet (phone out of range, transfer running): again with the backoff (review5 P71).
                Log.w(TAG, "Asset from the phone not readable yet, trying again")
                Result.retry()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Sync from the phone failed", e)
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface PhoneSyncEntryPoint {
        fun phoneLibrarySync(): PhoneLibrarySync
    }

    companion object {
        private const val TAG = "PhoneSyncWorker"
        private const val WORK_NAME = "phone-sync"
        private const val MAX_ATTEMPTS = 3

        /** If one is currently running, another follows – it then reads the latest state. */
        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<PhoneSyncWorker>().build(),
            )
        }

        /** A run after [delayMs], when a held state from the phone applies by itself ([RemovalGuard]). */
        fun enqueueIn(context: Context, delayMs: Long) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                HELD_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<PhoneSyncWorker>().setInitialDelay(delayMs.coerceAtLeast(0), TimeUnit.MILLISECONDS).build(),
            )
        }

        private const val HELD_WORK_NAME = "phone-sync-held"

        /** A new try in a quarter of an hour; its own name, so it doesn't replace the run of a held state. */
        private fun enqueueLater(context: Context, round: Int) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                LATER_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<PhoneSyncWorker>()
                    .setInitialDelay(LATER_DELAY_MINUTES, TimeUnit.MINUTES)
                    .setInputData(workDataOf(KEY_LATER_ROUND to round))
                    .build(),
            )
        }

        internal const val LATER_WORK_NAME = "phone-sync-later"
        internal const val LATER_DELAY_MINUTES = 15L
        internal const val KEY_LATER_ROUND = "later_round"

        /** About two hours; after that the next change or start of the app applies it. */
        private const val MAX_LATER_ROUNDS = 8
    }
}
