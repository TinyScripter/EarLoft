package de.kleinabersmart.earloft.core.data.sync

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.core.data.R
import de.kleinabersmart.earloft.core.data.repository.wifiWorkNetwork
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.data.spoken.WebDavBooks
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.model.isWebDavBook
import de.kleinabersmart.earloft.core.datasource.LongScan
import de.kleinabersmart.earloft.core.model.SpokenMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The full scan of a source that reads many files (a WebDAV share with music or audiobooks, [LongScan], `datasource_webdav_plex.md`
 * 2.3, 5.3): only on Wi-Fi
 * (decision E6), as a foreground worker with its progress in a notification, so it may take an hour. Every other sync of the
 * source is skipped meanwhile ([LibrarySyncer.syncSafely]).
 *
 * Stopped halfway (Wi-Fi gone, process ended), WorkManager starts it again: the batches committed so far count as known, so the
 * next run only lists the share again and goes on where it was. Nothing is removed until a run saw the whole share. Started while
 * the app is in the background, the system refuses the foreground: the scan then runs as a normal job, which the system ends after
 * about ten minutes and WorkManager resumes later, in steps. The same once scans have used their share of the foreground time
 * ([ScanForegroundBudget]), so that downloads keep theirs; a run that uses it up in the foreground ends and starts again without.
 */
class LibraryScanWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    private val sourceId: String? = params.inputData.getString(KEY_SOURCE_ID)
    private var displayName: String = ""
    private var title: Int = R.string.library_scan_title
    private var foregroundDenied = false
    private val foreground = ScanForegroundTime(ScanForegroundBudget(context))

    override suspend fun doWork(): Result {
        val sourceId = sourceId ?: return Result.failure()
        val entryPoint = EntryPointAccessors.fromApplication(applicationContext, ScanEntryPoint::class.java)
        val books = isWebDavBook(sourceId)
        // Hidden music or books (Appearance and sections), a source removed or turned off: nothing to read.
        if ((if (books) SpokenMode.BOOKS else SpokenMode.MUSIC) !in entryPoint.spokenSettings().areas.first()) return Result.success()
        val sync: suspend () -> Boolean = if (books) {
            val share = entryPoint.bookDao().webDavServer(sourceId)?.takeIf { it.enabled } ?: return Result.success()
            displayName = share.name
            title = R.string.library_scan_books_title
            // As below: a background scan.
            suspend { entryPoint.webDavBooks().syncSafely(sourceId, background = true).complete }
        } else {
            val source = entryPoint.registry().servers().firstOrNull { it.sourceId == sourceId } ?: return Result.success()
            displayName = source.displayName
            // A background scan (SweepGuard): WorkManager starts it whenever Wi-Fi is there, also at night or as a retry, so a
            // share that is asleep or not mounted must not confirm a drop to nothing that an earlier sync postponed.
            suspend { entryPoint.syncer().syncSafely(source, background = true) }
        }
        val scans = entryPoint.longScans()
        scans.started(sourceId)
        try {
            val complete = try {
                coroutineScope {
                    val shown = launch { showProgress(scans, sourceId) }
                    val scan = LongScan(onPlanned = { scans.planned(sourceId, it) }, onRead = { scans.read(sourceId) })
                    withContext(scan) { sync() }.also { shown.cancel() }
                }
            } catch (_: ForegroundUsedUpException) {
                // The batches committed so far count as known: the next run, without the foreground, goes on from there.
                Log.i(TAG, "Foreground time of scans used up for today, the scan goes on in the background")
                return Result.retry()
            }
            val postponed = !complete && entryPoint.sweepGuard().isPending(SweepGuard.serverArea(sourceId))
            return when {
                // Everything seen is in the library; the removals wait for the guard's second opinion of the next sync.
                complete || postponed -> Result.success()
                runAttemptCount + 1 < MAX_ATTEMPTS -> Result.retry()
                // The error stays in the server's row; the next sync of the source hands the scan over again.
                else -> Result.success()
            }
        } finally {
            foreground.count()
            scans.finished(sourceId)
        }
    }

    /** The notification follows the progress, at most once every [UPDATE_INTERVAL_MS]. */
    private suspend fun showProgress(scans: LongScans, sourceId: String) {
        var shown: LongScanState.Running? = null
        while (true) {
            val current = scans.current(sourceId)
            if (current != null && current != shown) {
                startForeground(current)
                shown = current
            }
            // Counted along the way: a process that is ended takes its time along otherwise. Used up, the run ends (review8 I3).
            if (foreground.due() && !foreground.count()) throw ForegroundUsedUpException()
            delay(UPDATE_INTERVAL_MS)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(buildNotification(LongScanState.Running(0, null)))

    private suspend fun startForeground(progress: LongScanState.Running) {
        if (foregroundDenied) return
        if (!foreground.mayStart()) {
            foregroundDenied = true
            Log.i(TAG, "Foreground time of scans used up for today, scanning in the background")
            return
        }
        try {
            setForeground(foregroundInfo(buildNotification(progress)))
            foreground.started()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            // Started from the background: the scan goes on as a normal job (see the class).
            foregroundDenied = true
            Log.i(TAG, "Foreground start not possible, scanning in the background (${e.javaClass.simpleName})")
        }
    }

    private fun foregroundInfo(notification: Notification): ForegroundInfo {
        val id = notificationId(sourceId.orEmpty())
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    private fun buildNotification(progress: LongScanState.Running): Notification {
        val context = applicationContext
        createChannel(context)
        val total = progress.total
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_library_scan)
            .setContentTitle(context.getString(title, displayName))
            .setContentText(progressText(context, progress))
            .setProgress(total ?: 0, progress.read, total == null || total == 0)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
    }

    /** Ends a run that used up the foreground time of scans while in the foreground. */
    private class ForegroundUsedUpException : Exception()

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface ScanEntryPoint {
        fun syncer(): LibrarySyncer
        fun registry(): DataSourceRegistry
        fun spokenSettings(): SpokenSettings
        fun sweepGuard(): SweepGuard
        fun longScans(): LongScans
        fun webDavBooks(): WebDavBooks
        fun bookDao(): BookDao
    }

    companion object {
        internal const val TAG = "library-scan"
        private const val SOURCE_TAG_PREFIX = "library-scan:"
        private const val KEY_SOURCE_ID = "source_id"
        /** The scan's notification channel; the notification settings link to its page in the Android settings. */
        const val CHANNEL_ID = "library_scan"
        private const val NOTIFICATION_ID_BASE = 0x5300
        private const val NOTIFICATION_IDS = 0x100
        private const val MAX_ATTEMPTS = 5
        private const val UPDATE_INTERVAL_MS = 1_000L

        internal fun workName(sourceId: String): String = SOURCE_TAG_PREFIX + sourceId

        internal fun sourceIdOf(tags: Set<String>): String? =
            tags.firstOrNull { it.startsWith(SOURCE_TAG_PREFIX) }?.removePrefix(SOURCE_TAG_PREFIX)

        /** "120 of 1,608 files read", or "Listing folders …" before the number is known; also for the server's row. */
        fun progressText(context: Context, progress: LongScanState.Running): String {
            val total = progress.total ?: return context.getString(R.string.library_scan_listing)
            return context.resources.getQuantityString(R.plurals.library_scan_progress, total, progress.read, total)
        }

        /** Before the first notification, and for the notification settings. */
        fun createChannel(context: Context) {
            NotificationManagerCompat.from(context).createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.library_scan_channel_name))
                    .build(),
            )
        }

        /** One notification per source: two shares may be read at the same time. */
        private fun notificationId(sourceId: String): Int = NOTIFICATION_ID_BASE + Math.floorMod(sourceId.hashCode(), NOTIFICATION_IDS)

        /** Kept if the scan already waits or runs: a running one must not start over. */
        internal fun enqueue(context: Context, sourceId: String) {
            val request = OneTimeWorkRequestBuilder<LibraryScanWorker>()
                .setInputData(workDataOf(KEY_SOURCE_ID to sourceId))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(context.wifiWorkNetwork()).build())
                .addTag(TAG)
                .addTag(workName(sourceId))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(workName(sourceId), ExistingWorkPolicy.KEEP, request)
        }
    }
}
