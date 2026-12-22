package de.kleinabersmart.earloft.core.data.devicesync

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.podcast.episodeQueueDataStore
import de.kleinabersmart.earloft.core.data.spoken.BookProgressSync
import de.kleinabersmart.earloft.core.data.work.ensurePeriodicWork
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.dao.DeviceSyncDao
import de.kleinabersmart.earloft.core.database.entity.ListeningStatEntity
import de.kleinabersmart.earloft.core.database.entity.SyncCursorEntity
import de.kleinabersmart.earloft.core.data.devicesync.SyncEngine.Companion.needsLogin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Optional
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * When the device sync runs (`sync_konzept.md` 2.7): when the app is opened, shortly after an episode or book was paused or
 * stopped, a little later after other changes (subscriptions, stars, bookmarks, the queue, new episodes from a feed sync), and every
 * few hours. Only with a connected channel; the work needs a network and backs off on errors. A device can add occasions of its own
 * ([SyncTiming], the car).
 */
@Singleton
class DeviceSync @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val engine: SyncEngine,
    private val applier: SyncApplier,
    private val drive: DriveChannel,
    private val gpodder: GpodderChannel,
    private val ledger: SyncLedger,
    private val dao: DeviceSyncDao,
    private val settings: DeviceSyncSettings,
    private val progressSync: BookProgressSync,
    private val database: EarLoftDatabase,
    private val identity: DeviceIdentity,
    private val clock: ClockOffset,
    private val notifier: Optional<DeviceSyncNotifier>,
    timing: Optional<SyncTiming>,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val timing = timing.orElse(SyncTiming.PHONE)
    private val started = AtomicBoolean(false)
    private val enqueueing = Mutex()
    private val runs = AtomicInteger()
    private val _running = MutableStateFlow(false)

    /** An exchange is running (worker or "Sync now"). */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** Drive first: what it brings goes to gpodder in the same run. */
    private val channels: List<SyncChannel> get() = listOf(drive, gpodder)

    /**
     * [channels], those whose first exchange is still due last: what this device removed meanwhile first goes out through the
     * channels that run already, before the new one leaves it out ([SyncLedger.dropOwnTombstonesLocked]).
     */
    private suspend fun channelsInOrder(): List<SyncChannel> {
        val firstDue = channels.associate { it.id to (dao.cursor(it.id)?.firstSyncDone != true) }
        return channels.sortedBy { firstDue.getValue(it.id) }
    }

    /**
     * Subscriptions of other devices that ask for a login here and so are not subscribed ([SyncApplier.feedsNeedingLogin]); none while
     * no channel is connected, nothing is tried then (review6 9.13).
     */
    val feedsNeedingLogin: Flow<Set<String>>
        get() = combine(applier.feedsNeedingLogin, settings.driveEnabled, settings.gpodder) { feeds, drive, gpodder ->
            if (drive || gpodder != null) feeds else emptySet()
        }

    /** State of the gpodder channel: last success and error; `null` before the first exchange. */
    val gpodderStatus: Flow<ChannelStatus?> get() = dao.observeCursor(GpodderChannel.ID).map { it?.toStatus() }

    /** State of the Google Drive channel. */
    val driveStatus: Flow<ChannelStatus?> get() = dao.observeCursor(DriveChannel.ID).map { it?.toStatus() }

    @OptIn(FlowPreview::class)
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch { dropOwnShareCopies() }
        // The first value is the one before anything was restored or measured: it must not overwrite the stored one.
        scope.launch { clock.offset.drop(1).distinctUntilChanged().collect { settings.setClockOffset(it) } }
        scope.launch {
            combine(settings.gpodder, settings.driveEnabled) { account, drive -> account != null || drive }
                .distinctUntilChanged()
                .collect { connected -> schedulePeriodic(connected) }
        }
        // Paused or stopped: the other devices should know soon.
        scope.launch { progressSync.held.collect { schedule(SOON_WORK, timing.pauseDelaySeconds) } }
        scope.launch {
            // Not book_progress: it changes every 15 s while playing; pausing covers it.
            merge(
                database.invalidationTracker.createFlow(*CHANGE_TABLES, emitInitialState = false),
                context.episodeQueueDataStore.data.drop(1),
            ).debounce(CHANGE_DEBOUNCE_MS).collect { schedule(LATER_WORK, LATER_DELAY_S) }
        }
        // Music plays: one run a while after the first, which takes all played until then, instead of one per song. Only Google
        // Drive carries them: with only a gpodder server connected such a run would exchange nothing new.
        scope.launch {
            database.invalidationTracker.createFlow(MUSIC_TABLE, emitInitialState = false)
                .debounce(CHANGE_DEBOUNCE_MS)
                .collect { if (settings.driveEnabled.first()) schedule(MUSIC_WORK, MUSIC_DELAY_S) }
        }
    }

    /**
     * An import of another device's backup used to leave this device's own listening time as a share of another device (`device:<own
     * ID>`) next to the real one, and it counted twice. Such rows are copies; the real numbers stay. The next run replaces the records
     * with the corrected ones.
     */
    private suspend fun dropOwnShareCopies() {
        try {
            ledger.lock.withLock { database.statsDao().deleteSource(ListeningStatEntity.deviceSource(identity.deviceId)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Copies of the own listening time not removed", e)
        }
    }

    /** The app was opened. */
    fun onAppOpened() = schedule(SOON_WORK, 0)

    private val pullLock = Mutex()
    private var pull: Deferred<Boolean>? = null

    /** [SystemClock.elapsedRealtime] when the last exchange of [startPull] succeeded; `null` before. */
    @Volatile private var pulledAt: Long? = null

    /**
     * A media system connected to the playback service (the car's when it starts). With [SyncTiming.pullForPlayback] one exchange
     * right away: a paused book or episode then jumps to where another device stopped before the driver presses play.
     */
    fun onMediaConnected() {
        if (!timing.pullForPlayback) return
        scope.launch { startPull()?.join() }
    }

    /**
     * Before playback resumes. With [SyncTiming.pullForPlayback] waits at most [PULL_WAIT_MS] for an exchange; one that is running
     * or succeeded less than [PULL_FRESH_MS] ago counts. After that the run goes on in the background.
     */
    suspend fun pullForPlayback() {
        if (!timing.pullForPlayback) return
        val run = startPull() ?: return
        withTimeoutOrNull(PULL_WAIT_MS) { run.await() }
    }

    /** The running or a fresh exchange, otherwise a new one; `null` without a connected channel. */
    private suspend fun startPull(): Deferred<Boolean>? = pullLock.withLock {
        pull?.takeIf { it.isActive || isFresh(pulledAt, SystemClock.elapsedRealtime()) }?.let { return@withLock it }
        if (channels.none { it.isConnected() }) return@withLock null
        scope.async {
            val ok = runAll()
            if (ok) {
                pulledAt = SystemClock.elapsedRealtime()
            } else {
                // Right after the car starts there is often no network yet: the work waits for it and backs off.
                schedule(SOON_WORK, 0)
            }
            ok
        }.also { pull = it }
    }

    /**
     * Exchanges with every connected channel, one after the other. `true` if all succeeded; throws nothing but cancellation. Wrong
     * credentials count as done: retrying wouldn't help, the status shows the error.
     */
    suspend fun runAll(): Boolean {
        _running.value = runs.incrementAndGet() > 0
        try {
            return runChannels()
        } finally {
            _running.value = runs.decrementAndGet() > 0
        }
    }

    private val clockRestored = AtomicBoolean(false)

    /** A new process knows no offset of the clock until a server answers; the last one found is better than none (review6 X20). */
    private suspend fun restoreClock() {
        if (clockRestored.compareAndSet(false, true)) clock.restore(settings.clockOffset())
    }

    private suspend fun runChannels(): Boolean {
        restoreClock()
        var ok = true
        for (channel in channelsInOrder()) {
            if (!channel.isConnected()) {
                loginFixed(channel.id)
                continue
            }
            val wasRejected = authRejected(channel.id)
            try {
                engine.run(channel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "${channel.id} failed", e)
                if (!e.needsLogin && e is IOException) ok = false
            }
            // Only when it starts: a notification swiped away doesn't come back with every run.
            when {
                !authRejected(channel.id) -> loginFixed(channel.id)
                !wasRejected -> notifier.ifPresent { it.loginNeeded(channel.id) }
            }
        }
        try {
            ledger.prune()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Pruning failed", e)
        }
        return ok
    }

    private suspend fun authRejected(channelId: String): Boolean = dao.cursor(channelId)?.toStatus()?.authRejected == true

    /** The channel works again, or was turned off. */
    private fun loginFixed(channelId: String) = notifier.ifPresent { it.loginFixed(channelId) }

    private fun schedule(name: String, delaySeconds: Long) {
        scope.launch {
            if (channels.none { it.isConnected() }) return@launch
            // Look and enqueue together: two nudges that both saw a running run would append two follow-ups.
            enqueueing.withLock {
                val manager = WorkManager.getInstance(context)
                val policy = policyFor(manager.getWorkInfosForUniqueWorkFlow(name).first())
                val request = OneTimeWorkRequestBuilder<DeviceSyncWorker>()
                    .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                    .setConstraints(NETWORK)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
                    .build()
                manager.enqueueUniqueWork(name, policy, request).await()
                if (timing.idleRun) enqueueIdleRun(manager)
            }
        }
    }

    /**
     * One run once the device is idle ([SyncTiming.idleRun]); in a car that is its Garage Mode after it was switched off. One
     * waiting run covers every change before it, a newer change keeps it. Without backoff criteria: Android allows none on a job
     * that waits for an idle device.
     */
    private suspend fun enqueueIdleRun(manager: WorkManager) {
        manager.enqueueUniqueWork(IDLE_WORK, ExistingWorkPolicy.KEEP, idleRunRequest()).await()
    }

    private suspend fun schedulePeriodic(connected: Boolean) {
        val manager = WorkManager.getInstance(context)
        if (connected) {
            manager.ensurePeriodicWork(PERIODIC_WORK, DeviceSyncWorker::class.java, PERIODIC_HOURS, TimeUnit.HOURS, NETWORK)
        } else {
            manager.cancelUniqueWork(PERIODIC_WORK)
        }
    }

    internal companion object {
        /**
         * What a new nudge does to the work of the same name (X7): a run that has not started will read this change as well, so it
         * stays. A run waiting in backoff (up to ~30 min after an error) is replaced by one in 30 s. A run that is already going has
         * read the state at its start, so one more is appended behind it; one appended run is enough for any number of nudges. The
         * backoff comes first: a run that fell into it with a follow-up appended behind would otherwise keep both waiting
         * (review6 XN16).
         */
        fun policyFor(infos: List<WorkInfo>): ExistingWorkPolicy = when {
            infos.any { it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 } -> ExistingWorkPolicy.REPLACE
            infos.any { it.state == WorkInfo.State.BLOCKED } -> ExistingWorkPolicy.KEEP
            infos.any { it.state == WorkInfo.State.ENQUEUED } -> ExistingWorkPolicy.KEEP
            infos.any { it.state == WorkInfo.State.RUNNING } -> ExistingWorkPolicy.APPEND_OR_REPLACE
            else -> ExistingWorkPolicy.KEEP
        }

        /** The run of [enqueueIdleRun]. */
        fun idleRunRequest(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<DeviceSyncWorker>().setConstraints(IDLE_NETWORK).build()

        /** Whether an exchange that succeeded at [pulledAt] still counts before playback at [now] ([SystemClock.elapsedRealtime]). */
        fun isFresh(pulledAt: Long?, now: Long): Boolean = pulledAt != null && now - pulledAt in 0 until PULL_FRESH_MS

        private const val TAG = "DeviceSync"
        const val SOON_WORK = "device-sync-soon"
        const val IDLE_WORK = "device-sync-idle"
        const val LATER_WORK = "device-sync-later"
        const val PERIODIC_WORK = "device-sync-periodic"
        const val MUSIC_WORK = "device-sync-music"
        const val MUSIC_DELAY_S = 15L * 60
        const val MUSIC_TABLE = "play_events"
        const val SOON_DELAY_S = 30L
        const val LATER_DELAY_S = 120L
        const val PERIODIC_HOURS = 6L
        const val CHANGE_DEBOUNCE_MS = 2_000L

        /** How long playback waits for the exchange before it resumes ([pullForPlayback]). */
        const val PULL_WAIT_MS = 5_000L

        /** An exchange this recent needs no new one before playback. */
        const val PULL_FRESH_MS = 60_000L
        val CHANGE_TABLES = arrayOf("podcast_feeds", "books", "bookmarks")
        val NETWORK: Constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val IDLE_NETWORK: Constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresDeviceIdle(true)
            .build()
    }
}

/** The last exchange of a channel: when it last succeeded and, if the last one failed, why (ms, device clock). */
data class ChannelStatus(val lastSuccessAt: Long, val lastError: String?, val lastErrorAt: Long) {
    val failing: Boolean get() = lastError != null && lastErrorAt >= lastSuccessAt

    /** The server rejected the credentials. */
    val authRejected: Boolean get() = failing && lastError == SyncEngine.ERROR_AUTH

    /** The last attempt did not reach the server (timeout, refused, unknown host), as opposed to a server that answered badly. */
    val unreachable: Boolean get() = failing && lastError?.substringBefore(':') in UNREACHABLE_ERRORS
}

/** [SyncEngine] stores the simple class name of the exception; these are the ones of a connection that did not come about. */
private val UNREACHABLE_ERRORS = setOf(
    "SocketTimeoutException",
    "ConnectException",
    "UnknownHostException",
    "NoRouteToHostException",
    "SocketException",
    "InterruptedIOException",
)

private fun SyncCursorEntity.toStatus() = ChannelStatus(lastSuccessAt, lastError, lastErrorAt)

/** Runs [DeviceSync.runAll]; retries a few times when a server or the network failed. */
class DeviceSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val sync = EntryPointAccessors.fromApplication(applicationContext, DeviceSyncEntryPoint::class.java).deviceSync()
        return when {
            sync.runAll() -> Result.success()
            runAttemptCount + 1 < MAX_ATTEMPTS -> Result.retry()
            else -> Result.success()
        }
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface DeviceSyncEntryPoint {
        fun deviceSync(): DeviceSync
    }

    private companion object {
        const val MAX_ATTEMPTS = 6
    }
}
