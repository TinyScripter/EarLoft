package de.kleinabersmart.earloft.wear.download

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.model.DownloadOverview
import de.kleinabersmart.earloft.core.wearsync.WearDownloadError
import de.kleinabersmart.earloft.core.wearsync.WearSettingsDto
import de.kleinabersmart.earloft.wear.ui.orOnError
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/** The watch's downloads and what holds them back (storage page, explanation of an entry that isn't loaded yet). */
data class DownloadsState(
    val overview: DownloadOverview? = null,
    /** Fixed upper limit for downloads (setting on the phone), otherwise `null`. */
    val limitBytes: Long? = null,
    val missingForStorage: Int = 0,
    val lastError: WatchError? = null,
    /** Bytes still to be transferred via the phone (original); 0 if nothing is waiting. */
    val phoneBacklogBytes: Long = 0,
    /** Downloads only on the charger: setting from the phone, until "Load now" lifts it for the waiting ones. */
    val requireCharging: Boolean = false,
    val charging: Boolean = true,
    /** The last run got no Wi-Fi. */
    val noWifi: Boolean = false,
    /** The waiting job only starts on the charger after repeated attempts without Wi-Fi or phone (review4 T58). */
    val jobOnCharger: Boolean = false,
    /** Android starts no download then, and "Load now" wouldn't either. */
    val batteryLow: Boolean = false,
) {
    val pending: Int get() = overview?.pendingSongs ?: 0

    /** Something is waiting, but the watch gets no Wi-Fi (the charger takes precedence, as it does not even start the run). */
    val waitingForWifi: Boolean get() = noWifi && !waitingForCharger && pending > 0

    /** Something is waiting, but the job only starts on the charger (by the setting of the phone or after repeated attempts). */
    val waitingForCharger: Boolean get() = (requireCharging || jobOnCharger) && !charging && pending > 0

    /** Something is waiting, but the battery is too low for the job to start; the charger ends that, too. */
    val waitingForBattery: Boolean get() = batteryLow && pending > 0

    /** The last runs didn't reach the phone, and something still waits for it. */
    val waitingForPhone: Boolean get() = lastError?.error == WearDownloadError.PHONE_UNREACHABLE && pending > 0

    /** The last run left files waiting because the watch may not reach the home network. */
    val waitingForHomeNetwork: Boolean get() = lastError?.error == WearDownloadError.LOCAL_NETWORK_DENIED && pending > 0

    /** "Load now" changes something: waiting files are held back by something other than the battery or a missing permission. */
    val canLoadNow: Boolean
        get() = !waitingForBattery && !waitingForHomeNetwork && (waitingForCharger || waitingForWifi || waitingForPhone)
}

/** State and commands of the watch's downloads, for its pages and for the phone ([de.kleinabersmart.earloft.core.wearsync.WearPaths.WATCH_RETRY]). */
@Singleton
class WatchDownloads @Inject constructor(
    @ApplicationContext context: Context,
    private val downloads: DownloadRepository,
    storage: WatchStorageRepository,
    private val watchState: WatchState,
    private val bookDao: BookDao,
    private val planner: WearDownloadPlanner,
    private val scheduler: WearDownloadScheduler,
) {
    val state: Flow<DownloadsState> = combine(
        storage.overview(),
        combine(watchState.settings, watchState.loadNow, ::Pair),
        watchState.missingForStorage,
        watchState.lastErrorInfo,
        combine(context.powerFlow(), watchState.waitingForWifi, scheduler.nextJobOnCharger, ::Triple),
    ) { overview, (settings: WearSettingsDto, loadNow), missing, error, (power, noWifi, jobOnCharger) ->
        DownloadsState(
            overview = overview,
            limitBytes = settings.storageLimitBytes,
            missingForStorage = missing,
            lastError = error,
            phoneBacklogBytes = if (overview.pendingSongs > 0) storage.phoneBacklogBytes(settings.quality) else 0,
            requireCharging = settings.requireCharging && !loadNow,
            charging = power.charging,
            noWifi = noWifi,
            jobOnCharger = jobOnCharger,
            batteryLow = power.low,
        )
    }.orOnError(DownloadsState())

    /**
     * Songs as well as episodes and books; the latter would otherwise wait until the phone adds them to the manifest again. Starts at
     * once like [loadNow], also without the charger: with "only on the charger" (the default) the tap changed nothing, while the phone
     * said that the watch was trying again.
     */
    suspend fun retryFailed() {
        watchState.clearAllServerFailures()
        watchState.clearPhoneUnreachable()
        watchState.setWaitingForWifi(false)
        // Out of date with the new attempt. The full storage and the missing permission are states: one goes once there is room, the
        // other with the next download that works, and until then the button that allows the home network stays.
        if (!watchState.isStorageFull && watchState.lastError.value != WearDownloadError.LOCAL_NETWORK_DENIED) watchState.setLastError(null)
        // Replacing: otherwise the songs waited behind a delayed or charger-only job for hours, unlike books and episodes (review4 T62).
        downloads.retryFailed(replace = true)
        if (bookDao.resetFailedDownloads() > 0) planner.plan()
        // What only pauses after failed attempts starts at once, too (the phone offers "Try again" for these as well).
        scheduler.loadNow()
    }

    /**
     * "Load now" for what is waiting (U5): without the charger, and without the pauses after attempts that found no Wi-Fi or phone.
     * Still only over Wi-Fi and not on low battery. It counts for what waits now; afterwards the phone's setting applies again.
     */
    suspend fun loadNow() {
        watchState.clearPhoneUnreachable()
        watchState.setWaitingForWifi(false)
        if (watchState.lastError.value == WearDownloadError.PHONE_UNREACHABLE) watchState.setLastError(null)
        scheduler.loadNow()
    }
}

/** [charging] like the job constraint: on a cable or dock; [low] as Android counts a low battery (never on the charger). */
private data class Power(val charging: Boolean, val low: Boolean)

private fun Intent.power() = Power(charging = isPlugged(), low = getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false))

/** The sticky broadcast delivers the state immediately. */
private fun Context.powerFlow(): Flow<Power> = callbackFlow {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trySend(intent.power())
        }
    }
    val current = ContextCompat.registerReceiver(
        this@powerFlow,
        receiver,
        IntentFilter(Intent.ACTION_BATTERY_CHANGED),
        ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    current?.let { trySend(it.power()) }
    awaitClose { unregisterReceiver(receiver) }
}.distinctUntilChanged()

private fun Intent.isPlugged(): Boolean = getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0

/** Like [powerFlow], once: the sticky broadcast without a receiver. */
internal fun Context.isCharging(): Boolean =
    ContextCompat.registerReceiver(this, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        ?.isPlugged() == true
