package de.kleinabersmart.earloft.core.ui.spoken

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.repository.ConnectionResult
import de.kleinabersmart.earloft.core.data.repository.ServerRepository
import de.kleinabersmart.earloft.core.data.spoken.SpokenRefresher
import de.kleinabersmart.earloft.core.data.spoken.WebDavBookServers
import de.kleinabersmart.earloft.core.data.spoken.WebDavBooks
import de.kleinabersmart.earloft.core.data.sync.LongScanState
import de.kleinabersmart.earloft.core.data.sync.LongScans
import de.kleinabersmart.earloft.core.data.sync.SyncFailure
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A WebDAV share with audiobooks in the settings and the setup wizard: its row and what it says about its state. */
data class WebDavBookItem(
    val serverId: String,
    val name: String,
    val baseUrl: String,
    val username: String,
    val enabled: Boolean,
    /** End of the last complete scan; 0 = none yet. */
    val lastFullSyncAt: Long,
    /** The password can't be read (after a restore): the form asks for it. */
    val passwordLost: Boolean,
    val failure: SyncFailure? = null,
    val longScan: LongScanState? = null,
)

/** The audiobook shares (`datasource_webdav_plex.md` 5.6): list, "Sync now" and the switch of each row. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class WebDavBooksViewModel @Inject constructor(
    private val servers: WebDavBookServers,
    books: WebDavBooks,
    longScans: LongScans,
    private val refresher: SpokenRefresher,
) : ViewModel() {

    val items: StateFlow<List<WebDavBookItem>> = combine(servers.entries, books.failures, longScans.states) { list, failures, scans ->
        Triple(list, failures, scans)
    }.mapLatest { (list, failures, scans) ->
        val lost = servers.withoutPassword()
        list.map {
            WebDavBookItem(
                it.serverId, it.name, it.baseUrl, it.username, it.enabled, it.lastFullSyncAt,
                passwordLost = it.serverId in lost, failure = failures[it.serverId], longScan = scans[it.serverId],
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun syncNow(serverId: String) = refresher.refreshServer(serverId)

    fun setEnabled(serverId: String, enabled: Boolean) {
        viewModelScope.launch {
            servers.setEnabled(serverId, enabled)
            if (enabled) refresher.refreshServer(serverId)
        }
    }
}

/** A music share whose sign-in the form can take over (decision E3). */
data class MusicShare(val sourceId: String, val name: String, val baseUrl: String, val username: String)

data class WebDavBookFormState(
    val isEditing: Boolean = false,
    val isLoading: Boolean = false,
    val name: String = "",
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val allowHttp: Boolean = false,
    val hasStoredPassword: Boolean = false,
    /** The music share whose password is used while [password] is empty. */
    val copyFrom: MusicShare? = null,
    val musicShares: List<MusicShare> = emptyList(),
    val isBusy: Boolean = false,
    val result: ConnectionResult? = null,
    val done: Boolean = false,
    /** The fields as the form opened, for "discard changes?". */
    val initial: List<Any?>? = null,
) {
    val isHttp: Boolean get() = url.trim().startsWith("http://", ignoreCase = true)

    val isDirty: Boolean get() = initial != null && !done && fields() != initial

    fun fields(): List<Any?> = listOf(name, url, username, password, allowHttp, copyFrom)

    val canSubmit: Boolean
        get() = !isBusy && url.isNotBlank() && username.isNotBlank() &&
            (password.isNotEmpty() || copyFrom != null || (isEditing && hasStoredPassword)) && (!isHttp || allowHttp)
}

/**
 * Form for a new ([serverId] `null`) or an existing audiobook share. Name, address and user survive the end of the process in the
 * [SavedStateHandle]; the password only lives in memory (as in the music server form).
 */
@HiltViewModel(assistedFactory = WebDavBookFormViewModel.Factory::class)
class WebDavBookFormViewModel @AssistedInject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val servers: WebDavBookServers,
    private val refresher: SpokenRefresher,
    serverRepository: ServerRepository,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
    @Assisted private val serverId: String?,
) : ViewModel() {

    private val _state = MutableStateFlow(WebDavBookFormState(isEditing = serverId != null, isLoading = serverId != null))
    val state: StateFlow<WebDavBookFormState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            serverRepository.servers().map { list ->
                list.filter { it.type == SourceType.WEBDAV }.map { MusicShare(it.sourceId, it.name, it.baseUrl, it.username.orEmpty()) }
            }.collect { shares -> _state.update { it.copy(musicShares = shares) } }
        }
        viewModelScope.launch {
            val entity = serverId?.let { id -> servers.entries.first().firstOrNull { it.serverId == id } }
            val stored = serverId != null && servers.hasPassword(serverId)
            _state.update { current ->
                val loaded = if (entity != null) {
                    current.copy(
                        name = entity.name,
                        url = entity.baseUrl,
                        username = entity.username,
                        allowHttp = entity.baseUrl.startsWith("http://", ignoreCase = true),
                        hasStoredPassword = stored,
                    )
                } else {
                    current
                }
                val restored = loaded.copy(
                    name = savedStateHandle[KEY_NAME] ?: loaded.name,
                    url = savedStateHandle[KEY_URL] ?: loaded.url,
                    username = savedStateHandle[KEY_USER] ?: loaded.username,
                    allowHttp = savedStateHandle[KEY_ALLOW_HTTP] ?: loaded.allowHttp,
                    isLoading = false,
                )
                restored.copy(initial = loaded.copy(isLoading = false).fields())
            }
        }
    }

    fun onNameChange(value: String) = edit { it.copy(name = value) }

    fun onUrlChange(value: String) = edit { it.copy(url = value) }

    fun onUsernameChange(value: String) = edit { it.copy(username = value, copyFrom = it.copyFrom?.takeIf { share -> share.username == value }) }

    fun onPasswordChange(value: String) = edit { it.copy(password = value) }

    fun onAllowHttpChange(value: Boolean) = edit { it.copy(allowHttp = value) }

    /** Takes over the user of [share] and uses its password; an empty address gets the share's, to be changed to the books' folder. */
    fun copyFrom(share: MusicShare) = edit {
        it.copy(copyFrom = share, username = share.username, password = "", url = it.url.ifBlank { share.baseUrl })
    }

    fun save() {
        val current = _state.value
        if (!current.canSubmit) return
        _state.update { it.copy(isBusy = true, result = null) }
        viewModelScope.launch {
            val result = if (serverId == null) {
                servers.add(current.name, current.url, current.username.trim(), current.password, current.copyFrom?.sourceId)
            } else {
                servers.update(serverId, current.name, current.url, current.username.trim(), current.password.ifEmpty { null })
            }
            val id = (result as? ConnectionResult.Success)?.sourceId ?: serverId
            if (result is ConnectionResult.Success && id != null) refresher.refreshServer(id)
            _state.update { it.copy(isBusy = false, result = result, done = result is ConnectionResult.Success) }
        }
    }

    /**
     * Removing waits for a running sync of the share and finishes in the app scope even if the form is left meanwhile, so neither
     * the share nor its password stays behind (as for an Audiobookshelf server, review H12).
     */
    fun remove() {
        val id = serverId ?: return
        if (_state.value.isBusy) return
        _state.update { it.copy(isBusy = true, result = null) }
        val removal = applicationScope.launch(Dispatchers.Main.immediate) { servers.remove(id) }
        viewModelScope.launch {
            removal.join()
            _state.update { it.copy(isBusy = false, done = true) }
        }
    }

    private fun edit(change: (WebDavBookFormState) -> WebDavBookFormState) {
        _state.update { change(it).copy(result = null) }
        val s = _state.value
        savedStateHandle[KEY_NAME] = s.name
        savedStateHandle[KEY_URL] = s.url
        savedStateHandle[KEY_USER] = s.username
        savedStateHandle[KEY_ALLOW_HTTP] = s.allowHttp
    }

    @AssistedFactory
    interface Factory {
        fun create(serverId: String?): WebDavBookFormViewModel
    }

    private companion object {
        const val KEY_NAME = "name"
        const val KEY_URL = "url"
        const val KEY_USER = "user"
        const val KEY_ALLOW_HTTP = "allowHttp"
    }
}
