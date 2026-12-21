package de.kleinabersmart.earloft.ui.spoken

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSyncSettings
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.data.stats.ServerStatsRepository
import de.kleinabersmart.earloft.core.data.stats.StatsRepository
import de.kleinabersmart.earloft.core.model.DeviceBookStats
import de.kleinabersmart.earloft.core.model.ServerBookStats
import de.kleinabersmart.earloft.core.model.SpokenServer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import de.kleinabersmart.earloft.core.ui.orOnError

enum class StatsRefresh { IDLE, RUNNING, FAILED }

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class BookStatsViewModel internal constructor(
    stats: StatsRepository,
    private val serverStats: ServerStatsRepository,
    audiobookServers: AudiobookshelfServers,
    /** Whether the device sync over Google Drive is on ([DeviceSyncSettings.driveEnabled]). */
    driveSync: Flow<Boolean> = flowOf(false),
    /** Fetches a server's state if it is old ([ServerStatsRepository.refresh]); `true` if it is current. */
    private val fetch: suspend (serverId: String) -> Boolean,
) : ViewModel() {
    @Inject constructor(
        stats: StatsRepository,
        serverStats: ServerStatsRepository,
        audiobookServers: AudiobookshelfServers,
        deviceSync: DeviceSyncSettings,
    ) : this(stats, serverStats, audiobookServers, deviceSync.driveEnabled, fetch = { serverStats.refresh(it) })

    /**
     * The app's own numbers include the other devices that sync over Google Drive (books from the device, WebDAV and ARD Sounds,
     * `SyncKind.BOOK_LISTENING`): then they are no longer only "on this device".
     */
    val synced: StateFlow<Boolean> = driveSync.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** What this app counted itself; `null` while loading. */
    private val yearFlow = MutableStateFlow<Int?>(null)

    val device: StateFlow<DeviceBookStats?> =
        yearFlow.flatMapLatest { stats.bookStats(it) }.orOnError(null).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Enabled Audiobookshelf servers. */
    val servers: StateFlow<List<SpokenServer>> = audiobookServers.servers
        .map { list -> list.filter { it.enabled } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val chosen = MutableStateFlow<String?>(null)

    /** The displayed server: the selected one, otherwise the first. */
    val selectedServerId: StateFlow<String?> = combine(servers, chosen) { list, id ->
        list.firstOrNull { it.serverId == id }?.serverId ?: list.firstOrNull()?.serverId
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Last known state of the selected server (also offline). */
    val server: StateFlow<ServerBookStats?> = selectedServerId
        .combine(yearFlow, ::Pair)
        .flatMapLatest { (id, year) -> if (id == null) flowOf(null) else serverStats.stats(id, year) }
        .orOnError(null)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Shows this year's numbers; `null` for "Total". */
    fun selectYear(value: Int?) {
        yearFlow.value = value
    }

    /**
     * Fetch state per server: switching from a server only reachable at home to another one used to wait for the first one's timeout,
     * and showed "fetch failed" for the second one, which had never been asked (review5 P50).
     */
    private val refreshStates = MutableStateFlow<Map<String, StatsRefresh>>(emptyMap())

    /** Fetch state of the displayed server. */
    val refresh: StateFlow<StatsRefresh> = combine(selectedServerId, refreshStates) { id, states -> states[id] ?: StatsRefresh.IDLE }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StatsRefresh.IDLE)

    init {
        // On opening and on every server change, fetch the state if it is older than an hour; a change ends the fetch before.
        viewModelScope.launch {
            selectedServerId.filterNotNull().collectLatest { id -> refresh(id) }
        }
    }

    /** "Try again" after a failed fetch. */
    fun retry() {
        val id = selectedServerId.value ?: return
        viewModelScope.launch { refresh(id) }
    }

    private suspend fun refresh(serverId: String) {
        refreshStates.update { it + (serverId to StatsRefresh.RUNNING) }
        // Ended by a server change: no state of its own left behind.
        var result = StatsRefresh.IDLE
        try {
            if (!fetch(serverId)) result = StatsRefresh.FAILED
        } finally {
            refreshStates.update { it + (serverId to result) }
        }
    }

    fun select(serverId: String) {
        chosen.value = serverId
    }
}
