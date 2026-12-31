package de.kleinabersmart.earloft.core.data.sync

import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.model.SpokenMode
import kotlinx.coroutines.flow.first
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import de.kleinabersmart.earloft.core.data.repository.wifiWorkNetwork
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.core.data.refresh.NewContent
import de.kleinabersmart.earloft.core.data.refresh.NewContentNotifier
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.work.ensurePeriodicWork
import java.util.concurrent.TimeUnit

/**
 * Periodic full sync of all servers (daily, weekly or monthly, [LibrarySettings.syncIntervalDays]) (mark-and-sweep only finds deleted songs this way).
 * Runs only on Wi-Fi (unmetered; without a modem on any connection, [wifiWorkNetwork]) and while charging, because large libraries
 * query many pages.
 *
 * A server whose sweep is postponed ([SweepGuard]: the list looks empty or much smaller) is no failure to retry: the retries (30 s,
 * 60 s, 120 s) would all fall within the 30 minutes the guard waits. The run ends with success, and one follow-up run after
 * [SweepGuard.FOLLOW_UP_MS] brings the second opinion, also for someone who rarely opens the app (review6 X46). A drop to nothing
 * is not confirmed in the background, only lifted when the list is back; the app confirms it when it is opened (review6 XN12).
 * The follow-up asks for no further one: for such a drop it would run every half hour as long as the phone charges.
 */
class ServerSyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val entryPoint = EntryPointAccessors.fromApplication(applicationContext, SyncEntryPoint::class.java)
        // Hidden music (Appearance and sections): no sync with the servers.
        if (SpokenMode.MUSIC !in entryPoint.spokenSettings().areas.first()) return Result.success()
        val all = entryPoint.registry().servers()
        // A retry only for the servers that failed: a healthy one was otherwise scanned up to four times per run (review G37).
        val recently = System.currentTimeMillis() - RETRY_SKIP_MS
        val guard = entryPoint.sweepGuard()
        val servers = if (runAttemptCount == 0) {
            all
        } else {
            all.filter {
                (entryPoint.sourceDao().get(it.sourceId)?.lastFullSyncAt ?: 0L) < recently && !guard.isPending(SweepGuard.serverArea(it.sourceId))
            }
        }
        // New means, as with a manual refresh: created after the start; nothing on the first read of a server.
        val baseline = entryPoint.newSongs().begin(servers.map { it.sourceId })
        val results = servers.map { it to entryPoint.syncer().syncSafely(it, background = true) }
        val postponed = results.filter { (server, done) -> !done && guard.isPending(SweepGuard.serverArea(server.sourceId)) }
        val allSucceeded = results.all { (_, done) -> done } || results.filter { (_, done) -> !done }.all { it in postponed }
        if (postponed.isNotEmpty() && !inputData.getBoolean(KEY_FOLLOW_UP, false)) scheduleFollowUp(applicationContext)
        val albums = entryPoint.newSongs().newAlbums(baseline)
        if (albums.isNotEmpty()) entryPoint.notifier().show(NewContent.Music(albums))
        return if (allSucceeded || runAttemptCount >= MAX_ATTEMPTS) Result.success() else Result.retry()
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface SyncEntryPoint {
        fun syncer(): LibrarySyncer
        fun registry(): DataSourceRegistry
        fun newSongs(): NewSongsCounter
        fun notifier(): NewContentNotifier
        fun spokenSettings(): SpokenSettings
        fun sourceDao(): SourceDao
        fun sweepGuard(): SweepGuard
    }

    companion object {
        private const val WORK_NAME = "server-sync"
        private const val FOLLOW_UP_WORK_NAME = "server-sync-follow-up"
        private const val MAX_ATTEMPTS = 3
        private const val KEY_FOLLOW_UP = "follow_up"

        /** Fully synced this recently: done in this period, not part of a retry. */
        private const val RETRY_SKIP_MS = 12 * 60 * 60 * 1000L

        /**
         * One more run after [SweepGuard.FOLLOW_UP_MS], same conditions as the periodic one. Appended, not kept or replaced: a
         * periodic run may ask for one while an earlier follow-up is still running.
         */
        internal fun scheduleFollowUp(context: Context) {
            val request = OneTimeWorkRequestBuilder<ServerSyncWorker>()
                .setInitialDelay(SweepGuard.FOLLOW_UP_MS, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(KEY_FOLLOW_UP to true))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(context.wifiWorkNetwork()).setRequiresCharging(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(FOLLOW_UP_WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        /** [days] = [LibrarySettings.SYNC_NEVER] ends the scheduling, a waiting follow-up as well (review6 9.3). */
        suspend fun schedule(context: Context, days: Int) {
            if (days <= LibrarySettings.SYNC_NEVER) {
                WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
                WorkManager.getInstance(context).cancelUniqueWork(FOLLOW_UP_WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(context.wifiWorkNetwork())
                .setRequiresCharging(true)
                .build()
            WorkManager.getInstance(context).ensurePeriodicWork(WORK_NAME, ServerSyncWorker::class.java, days.toLong(), TimeUnit.DAYS, constraints)
        }
    }
}
