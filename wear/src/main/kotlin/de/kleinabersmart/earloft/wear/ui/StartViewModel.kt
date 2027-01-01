package de.kleinabersmart.earloft.wear.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.podcast.ContinueListening
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.wearsync.WearDownloadError
import de.kleinabersmart.earloft.wear.download.HomeNetworkAddresses
import de.kleinabersmart.earloft.wear.download.LocalNetwork
import de.kleinabersmart.earloft.wear.download.WatchState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import de.kleinabersmart.earloft.wear.download.WatchStorageRepository
import de.kleinabersmart.earloft.wear.sync.PhoneConnection
import de.kleinabersmart.earloft.wear.sync.PhoneRemote
import de.kleinabersmart.earloft.wear.sync.PhoneStatus
import de.kleinabersmart.earloft.wear.sync.PhoneSyncWorker
import de.kleinabersmart.earloft.wear.sync.RemovalGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Result of "Open on phone". */
enum class OpenOnPhoneResult { OPENED, FAILED }

data class StartUiState(
    val phone: PhoneStatus = PhoneStatus.Checking,
    /**
     * Music is selected on the phone, even if it is still downloading; then the watch shows it, even without the phone. Only
     * this, not the selections with their progress: those change twice a second while downloading (review H47).
     */
    val hasMusic: Boolean = false,
    val openOnPhone: OpenOnPhoneResult? = null,
    /** Track or episode currently playing on the watch; `null` as long as nothing is loaded. */
    val nowPlaying: String? = null,
    /** Track currently playing on the phone (remote control). */
    val phoneNowPlaying: String? = null,
    /** There are episodes from the phone on the watch (Wear concept 16.1). */
    val hasEpisodes: Boolean = false,
    /** There are open audiobooks from the phone on the watch (Wear concept 16.2). */
    val hasBooks: Boolean = false,
    /** Sections enabled on the phone (Appearance and sections); the others are missing on the watch and on the phone. */
    val areas: List<SpokenMode> = SpokenMode.entries,
    /** The phone removed most of what is on the watch; it stays until confirmed ([RemovalGuard]). */
    val removalHeld: Boolean = false,
) {
    /** The remote control exists as long as a phone with the app is connected. */
    val phoneConnected: Boolean get() = phone is PhoneStatus.Connected

    val hasContent: Boolean get() = hasMusic || hasEpisodes || hasBooks
}

@HiltViewModel
class StartViewModel @Inject constructor(
    private val phoneConnection: PhoneConnection,
    storage: WatchStorageRepository,
    remote: PhoneRemote,
    playback: PlaybackConnection,
    continueListening: ContinueListening,
    books: BookRepository,
    private val watchState: WatchState,
    private val removalGuard: RemovalGuard,
    private val homeAddresses: HomeNetworkAddresses,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {

    private val openOnPhone = MutableStateFlow<OpenOnPhoneResult?>(null)

    /** What is currently playing on the phone and whether episodes or books are on the watch; combined so that `combine` stays type-safe. */
    // The Room sources are guarded individually (orOnError): if the watch cannot read its content, phone and remote control
    // stay usable instead of the app being terminated.
    private val phoneAndSpoken = combine(
        remote.state,
        continueListening.episodes.orOnError(emptyList()),
        books.books().orOnError(emptyList()),
    ) { phonePlayer, episodes, allBooks ->
        Triple(phonePlayer?.takeIf { it.hasMedia }?.title, episodes.isNotEmpty(), allBooks.any { it.progress?.finished != true })
    }

    val state: StateFlow<StartUiState> = combine(
        // The page for the phone has its own view model: with the last known state it doesn't open with a progress indicator every time.
        phoneConnection.status.onStart { phoneConnection.lastStatus?.let { emit(it) } }.distinctUntilChanged(),
        storage.selections().orOnError(emptyList()).map { it.isNotEmpty() }.distinctUntilChanged(),
        openOnPhone,
        playback.state.map { it.current?.title ?: it.spoken?.title }.distinctUntilChanged(),
        phoneAndSpoken,
    ) { phone, hasMusic, opened, nowPlaying, (phoneTitle, hasEpisodes, hasBooks) ->
        StartUiState(
            phone = phone,
            hasMusic = hasMusic,
            openOnPhone = opened,
            nowPlaying = nowPlaying,
            phoneNowPlaying = phoneTitle,
            hasEpisodes = hasEpisodes,
            hasBooks = hasBooks,
        )
    }.combine(watchState.settings.map { it.areas }.distinctUntilChanged()) { state, areas ->
        // The start screen does not show hidden sections; whatever of them is on the watch stays there (Storage & downloads).
        state.copy(
            hasMusic = state.hasMusic && SpokenMode.MUSIC in areas,
            hasEpisodes = state.hasEpisodes && SpokenMode.PODCASTS in areas,
            hasBooks = state.hasBooks && SpokenMode.BOOKS in areas,
            areas = areas,
        )
    }.combine(removalGuard.held) { state, held -> state.copy(removalHeld = held) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StartUiState())

    /** Counted up on every return to the start screen: permissions may have been given in the system settings meanwhile. */
    private val permissionRecheck = MutableStateFlow(0)

    /**
     * The permissions to explain and ask for now ([permissionsToExplain], W3). The home network counts as needed if a server the phone
     * handed over is at home or downloads already wait for it (e.g. an episode feed at home).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val permissionsToAsk: StateFlow<List<String>> = combine(
        state.map { it.hasContent }.distinctUntilChanged(),
        watchState.lastError,
        watchState.explainedPermissions,
        permissionRecheck,
    ) { setUp, lastError, explained, _ -> Triple(setUp, lastError, explained) }
        .mapLatest { (setUp, lastError, explained) ->
            val homeNetworkNeeded = setUp && LocalNetwork.PERMISSION !in explained && !LocalNetwork.isGranted(context) &&
                (lastError == WearDownloadError.LOCAL_NETWORK_DENIED || homeAddresses.anyServerAtHome())
            permissionsToExplain(setUp, homeNetworkNeeded, explained) { isPermissionGranted(context, it) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Downloads from the home network wait for the permission: the start screen offers it (not only Storage & downloads). */
    val homeNetworkWaiting: StateFlow<Boolean> = combine(watchState.lastError, permissionRecheck) { lastError, _ ->
        lastError == WearDownloadError.LOCAL_NETWORK_DENIED && !LocalNetwork.isGranted(context)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun refresh() {
        phoneConnection.refresh()
        permissionRecheck.update { it + 1 }
    }

    /** Explained once, whatever the answer: afterwards only the hints ask again. */
    fun markExplained(permissions: List<String>) = watchState.markPermissionsExplained(permissions)

    /** Applies the phone's state here too, with what it removes. */
    fun confirmRemoval() {
        removalGuard.confirm()
        PhoneSyncWorker.enqueue(context)
    }

    fun openStoreOnPhone(nodeId: String) {
        viewModelScope.launch {
            val opened = phoneConnection.openStoreOnPhone(nodeId)
            openOnPhone.update { if (opened) OpenOnPhoneResult.OPENED else OpenOnPhoneResult.FAILED }
        }
    }
}
