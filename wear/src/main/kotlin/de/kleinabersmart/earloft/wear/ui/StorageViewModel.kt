package de.kleinabersmart.earloft.wear.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import de.kleinabersmart.earloft.core.wearsync.WearClearScope
import de.kleinabersmart.earloft.core.wearsync.WearThumbnailFile
import de.kleinabersmart.earloft.wear.download.SelectionItem
import de.kleinabersmart.earloft.wear.download.DownloadsState
import de.kleinabersmart.earloft.wear.download.StoredSpoken
import de.kleinabersmart.earloft.wear.download.WatchDownloads
import de.kleinabersmart.earloft.wear.download.WatchState
import de.kleinabersmart.earloft.wear.download.WearDownloadScheduler
import de.kleinabersmart.earloft.wear.download.WatchStorageRepository
import de.kleinabersmart.earloft.wear.download.isCharging
import de.kleinabersmart.earloft.wear.sync.PhoneSelections
import de.kleinabersmart.earloft.wear.sync.SelectionChange
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class StoredSection { MUSIC, PODCASTS, BOOKS }

/** What the phone needs for deselecting: kind and ID on the phone, or server/subscription and identifier. */
sealed interface StoredRef {
    data class Music(val kind: WearSelectionKind, val phoneRefId: Long?) : StoredRef

    data class Spoken(val serverId: String, val remoteId: String) : StoredRef
}

/**
 * An album (or playlist, favorites), an episode or a book on the watch, removable individually. [key] is unique across
 * all sections. [removing]: deselected, the phone has not sent the new manifest yet.
 */
data class StoredEntry(
    val key: String,
    val section: StoredSection,
    val title: String,
    val bytes: Long,
    val loaded: Boolean,
    val ref: StoredRef,
    val cover: CoverRef? = null,
    val removing: Boolean = false,
)

@HiltViewModel
class StorageViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val watchDownloads: WatchDownloads,
    private val phoneSelections: PhoneSelections,
    private val storage: WatchStorageRepository,
    private val watchState: WatchState,
    private val scheduler: WearDownloadScheduler,
) : ViewModel() {

    private val _removeRefused = MutableStateFlow<SelectionChange?>(null)

    /**
     * Why "Remove all" or removing an entry changed nothing: the phone was unreachable, or a state from the phone is held
     * (review6 XN15); `null` otherwise.
     */
    val removeRefused: StateFlow<SelectionChange?> = _removeRefused

    /** Deselected entries ([StoredEntry.key]) until the manifest removes them or [REMOVING_TIMEOUT_MS] passes. */
    private val removing = MutableStateFlow<Set<String>>(emptySet())

    /** Music in the phone's order, then episodes and books by title. */
    val entries: StateFlow<List<StoredEntry>> = combine(storage.selections(), storage.storedSpoken(), removing) { selections, spoken, removingNow ->
        val music = selections.map { it.toEntry() }
        val (episodes, books) = spoken.partition { it.kind == BookKind.EPISODE }
        val spokenEntries = episodes.map { it.toEntry(StoredSection.PODCASTS) } + books.map { it.toEntry(StoredSection.BOOKS) }
        (music + spokenEntries).map { it.copy(removing = it.key in removingNow) }
    }.orOnError(emptyList()).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val state: StateFlow<DownloadsState> = watchDownloads.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsState())

    /**
     * Clears the selection on the phone: everything or just one section ([section]). The phone determines the selection; deleting locally
     * would be downloaded again on the next sync.
     */
    fun clear(section: StoredSection?) {
        viewModelScope.launch {
            _removeRefused.value = null
            val scope = when (section) {
                null -> WearClearScope.ALL
                StoredSection.MUSIC -> WearClearScope.MUSIC
                StoredSection.PODCASTS -> WearClearScope.PODCASTS
                StoredSection.BOOKS -> WearClearScope.BOOKS
            }
            // Asked for here: the phone's empty answer is no drop to hold (review5 P1; PhoneSelections tells RemovalGuard).
            val change = phoneSelections.clearSelections(scope)
            if (change != SelectionChange.SENT) {
                _removeRefused.value = change
                return@launch
            }
            markRemoving(entries.value.filter { section == null || it.section == section }.map { it.key })
        }
    }

    /** Deselects the entry on the phone (like the "On the watch" switch); the watch deletes it with the next manifest. */
    fun remove(entry: StoredEntry) {
        viewModelScope.launch {
            _removeRefused.value = null
            val change = when (val ref = entry.ref) {
                is StoredRef.Music -> phoneSelections.setSelected(ref.kind, ref.phoneRefId, selected = false)
                is StoredRef.Spoken -> phoneSelections.deselectSpoken(ref.serverId, ref.remoteId)
            }
            if (change != SelectionChange.SENT) {
                _removeRefused.value = change
                return@launch
            }
            markRemoving(listOf(entry.key))
        }
    }

    /** If an entry remains although the phone got the message (e.g. episode already gone there), it becomes selectable again. */
    private fun markRemoving(keys: Collection<String>) {
        removing.update { it + keys }
        viewModelScope.launch {
            delay(REMOVING_TIMEOUT_MS)
            removing.update { it - keys.toSet() }
        }
    }

    fun dismissRemoveRefused() {
        _removeRefused.value = null
    }

    private var wifiWatch: Job? = null

    /**
     * While the screen is shown: if the waiting job only starts on the charger after repeated attempts without Wi-Fi, but the
     * watch is on Wi-Fi (now or later), a normal job replaces it once and the downloads continue right away (review4 T58).
     * Otherwise turning on Wi-Fi after the hint "Continues on the charger" changed nothing until the watch was on power.
     * Only a connected Wi-Fi counts: Wi-Fi switched on without a known network in reach would start the attempts again each
     * time the screen is opened.
     */
    fun watchWifi() {
        wifiWatch?.cancel()
        wifiWatch = viewModelScope.launch {
            combine(scheduler.nextJobOnCharger, watchState.waitingForWifi, context.wifiConnectedFlow(), ::Triple)
                .first { (jobOnCharger, jobWaitsForWifi, wifi) ->
                    replacesChargerJob(
                        jobOnCharger, jobWaitsForWifi, watchState.waitingForPhone, watchState.settings.value.requireCharging,
                        context.isCharging(), wifi,
                    )
                }
            scheduler.enqueue(replace = true)
        }
    }

    fun stopWatchingWifi() {
        wifiWatch?.cancel()
        wifiWatch = null
    }

    /** The permission for the home network was just given: what waited for it starts now (review6 X84). */
    fun onHomeNetworkAllowed() {
        watchState.setLastError(null)
        retryFailed()
        viewModelScope.launch { scheduler.enqueue(replace = true) }
    }

    fun retryFailed() {
        viewModelScope.launch { watchDownloads.retryFailed() }
    }

    fun loadNow() {
        viewModelScope.launch { watchDownloads.loadNow() }
    }
}

/**
 * Whether a job that only starts on the charger after repeated attempts without Wi-Fi ([jobOnCharger]) should be replaced by a
 * normal one: the watch is on Wi-Fi now ([wifiOn]) and nothing else holds it back.
 * - Only while the job waits for Wi-Fi ([jobWaitsForWifi]: the last run got none). After a server error it waits out its growing
 *   backoff; a replacement would reset it, and after three quick failures the songs came over Bluetooth (review5 P65).
 * - Not while the job waits for the phone ([waitingForPhone], it uses the same charger job): Wi-Fi doesn't bring the phone back, and
 *   each replacement would start the foreground service only to fail on the phone again (review V1). Its return replans by itself.
 * - Not with the phone's setting "only on the charger" off the charger: the normal job would wait just the same.
 * - On the charger, too: there the job is a delayed retry for Wi-Fi whose wait grows up to hours ([charging]).
 */
internal fun replacesChargerJob(
    jobOnCharger: Boolean,
    jobWaitsForWifi: Boolean,
    waitingForPhone: Boolean,
    requireCharging: Boolean,
    charging: Boolean,
    wifiOn: Boolean,
): Boolean = jobOnCharger && jobWaitsForWifi && wifiOn && !waitingForPhone && (!requireCharging || charging)

/** The phone sends the manifest after 2 s of quiet; as with the "On the watch" switch, the desired state applies at most that long. */
private const val REMOVING_TIMEOUT_MS = 20_000L

private fun SelectionItem.toEntry(): StoredEntry {
    // Album covers from the phone (as in the "Phone" section); playlists and favorites have none.
    val cover = phoneRefId?.takeIf { kind == WearSelectionKind.ALBUM }?.let { CoverRef.Phone(WearThumbnailFile.Ref.Album(it)) }
    // Distinct songs: a playlist with a song twice would otherwise never count as loaded (review G49).
    return StoredEntry(key, StoredSection.MUSIC, title, bytes, downloadedCount >= distinctSongs, StoredRef.Music(kind, phoneRefId), cover)
}

private fun StoredSpoken.toEntry(section: StoredSection) =
    StoredEntry("book:$bookId", section, title, bytes, loaded, StoredRef.Spoken(serverId, remoteId), CoverRef.Book(bookId))

/**
 * Whether the watch is connected to a Wi-Fi with internet. Only listens: unlike the worker's request (`WifiNetwork`) it does not
 * turn Wi-Fi on.
 */
private fun Context.wifiConnectedFlow(): Flow<Boolean> = callbackFlow {
    val connectivity = getSystemService(ConnectivityManager::class.java)
    val networks = mutableSetOf<Network>()
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networks += network
            trySend(true)
        }

        override fun onLost(network: Network) {
            networks -= network
            trySend(networks.isNotEmpty())
        }
    }
    trySend(false)
    val request = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .build()
    connectivity.registerNetworkCallback(request, callback)
    awaitClose { connectivity.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()
