package de.kleinabersmart.earloft.core.ui.settings

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.repository.ConnectionResult
import de.kleinabersmart.earloft.core.data.repository.PlexPinExpiredException
import de.kleinabersmart.earloft.core.data.repository.PlexServerChoice
import de.kleinabersmart.earloft.core.data.repository.PlexSignIn
import de.kleinabersmart.earloft.core.data.repository.ServerRepository
import de.kleinabersmart.earloft.core.data.repository.UnencryptedProbe
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.download.DownloadSettings
import de.kleinabersmart.earloft.core.download.SharedDownloadLimit
import de.kleinabersmart.earloft.core.model.ServerInfo
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.network.plex.PlexServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Optional

data class ServerFormUiState(
    /** `true` = edit an existing server, otherwise create a new one. */
    val isEditing: Boolean = false,
    val isLoading: Boolean = false,
    /** Selectable only when creating. */
    val type: SourceType = SourceType.SUBSONIC,
    /** Creating: the type was picked from the list ([choosesType]); the type's form shows. */
    val typeChosen: Boolean = false,
    val name: String = "",
    val url: String = "",
    val username: String = "",
    /** When editing: empty = keep the stored password. */
    val password: String = "",
    /** When editing: there is a readable stored password (for Jellyfin: a sign-in). */
    val hasStoredPassword: Boolean = false,
    val allowHttp: Boolean = false,
    /**
     * The address was typed without a scheme, HTTPS failed and the server answers over HTTP (review G63): the form now shows the
     * `http://` address with the checkbox; only after ticking it does the app connect unencrypted.
     */
    val onlyHttp: Boolean = false,
    /** Automatically download everything from this server. */
    val autoDownload: Boolean = false,
    /** `false` under a [SharedDownloadLimit] (car): whole servers never download there, so the form has no switch for it. */
    val autoDownloadOffered: Boolean = true,
    val isBusy: Boolean = false,
    val result: ConnectionResult? = null,
    /** Saved, or the server no longer exists → close the form. */
    val done: Boolean = false,
    /**
     * The fields when the form opened (new: empty, edit: as loaded); `null` while loading. Kept here rather than in the
     * composition, which a rotation or a theme or language change rebuilds with the typed values as the start (review H11).
     */
    val initialFields: List<Any?>? = null,
    /**
     * Plex: address and token typed in instead of the sign-in via plex.tv (E9). Editing starts with the fields; signing in again
     * via plex.tv brings a new token (e.g. after a restore).
     */
    val plexManual: Boolean = false,
    /** Plex: the sign-in via plex.tv; `null` until started. */
    val plex: PlexSignInUi? = null,
    /**
     * Plex, signing in via plex.tv: the chosen server answers only unencrypted, at this address. Like [onlyHttp], the form shows it
     * with the checkbox; only after ticking it does the app connect.
     */
    val plexHttpUrl: String? = null,
) {
    val isHttp: Boolean get() = url.trim().startsWith("http://", ignoreCase = true)

    /** Something was typed since the form opened: leaving asks first. */
    val isDirty: Boolean get() = initialFields != null && !done && fields() != initialFields

    /** Picking a type is no input of its own: the list comes before any field (`datasource_webdav_plex.md` 2.5). */
    fun fields(): List<Any?> = listOf(url, username, password, name, allowHttp, autoDownload, plex?.selected)

    /** Creating a server starts with the list of types; editing keeps the type the server has. */
    val choosesType: Boolean get() = !isEditing && !typeChosen

    val keepsStoredPassword: Boolean get() = isEditing && hasStoredPassword && password.isEmpty()

    /** Plex, signing in via plex.tv: no address, user or password to type. */
    val signsInViaPlex: Boolean get() = type == SourceType.PLEX && !plexManual

    val canSubmit: Boolean
        get() = !isBusy && !isLoading && when {
            signsInViaPlex -> plex?.selected != null && (plexHttpUrl == null || allowHttp)
            // Plex has no user name to type; the token goes in the password field.
            type == SourceType.PLEX -> url.isNotBlank() && (password.isNotBlank() || keepsStoredPassword) && (!isHttp || allowHttp)
            else -> url.isNotBlank() && username.isNotBlank() &&
                (password.isNotEmpty() || keepsStoredPassword || (!isEditing && type != SourceType.SUBSONIC)) &&
                (!isHttp || allowHttp)
        }
}

/**
 * The sign-in via plex.tv: [code] for the user to confirm at [signInUrl] (or at plex.tv/link), then the account's [servers] to choose
 * from. [pinId] changes with every new code; the form opens the browser once per code.
 */
data class PlexSignInUi(
    val pinId: Long? = null,
    val code: String? = null,
    val signInUrl: String? = null,
    val expired: Boolean = false,
    /** `null` while waiting for the confirmation. */
    val servers: List<PlexServerChoice>? = null,
    /** Machine ID of the chosen server. */
    val selected: String? = null,
    /** Signing in again: the account doesn't have the server being edited ([servers] is empty then). */
    val serverMissing: Boolean = false,
) {
    val selectedServer: PlexServerChoice? get() = servers?.firstOrNull { it.machineId == selected }
}

/**
 * Form for creating ([sourceId] `null`) or editing a server. Type, name, address, user name and the HTTP checkbox survive the
 * end of the process in [savedStateHandle] (e.g. while a password manager is open, review H21); the password only lives in
 * memory.
 */
@HiltViewModel(assistedFactory = ServerFormViewModel.Factory::class)
class ServerFormViewModel @AssistedInject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val serverRepository: ServerRepository,
    private val downloadSettings: DownloadSettings,
    private val downloads: DownloadRepository,
    private val unencryptedProbe: UnencryptedProbe,
    private val plexSignIn: PlexSignIn,
    sharedLimit: Optional<SharedDownloadLimit>,
    @Assisted private val sourceId: String?,
) : ViewModel() {

    private val empty = ServerFormUiState(autoDownloadOffered = !sharedLimit.isPresent)

    private val _state = MutableStateFlow(
        if (sourceId == null) empty.withInitialFields() else empty.copy(isEditing = true, isLoading = true),
    )
    val state: StateFlow<ServerFormUiState> = _state.asStateFlow()

    /** When editing: the loaded values, to save download-only changes without a connection test. */
    private var loaded: ServerInfo? = null

    /** When editing a Plex server: the server a new sign-in via plex.tv must find in the account. */
    private var plexMachineId: String? = null

    /** Plex sign-in: the client identifier the new server will use, and the account token (only in memory, like the password). */
    private val plexClientId: String = PlexServer.newClientId()
    private var plexAccountToken: String? = null
    private var plexJob: Job? = null

    /** The connection test with saving that "Connect" started; going back to the type list must stop it. */
    private var submitJob: Job? = null

    /** What was typed before the process ended; applied over the empty or loaded fields. */
    private val restored: SavedFields? = SavedFields.from(savedStateHandle)

    init {
        if (sourceId != null) load(sourceId) else restored?.let { saved -> _state.update { saved.applyTo(it) } }
        viewModelScope.launch {
            _state.collect { current -> if (current.initialFields != null) SavedFields.of(current).writeTo(savedStateHandle) }
        }
    }

    private fun load(sourceId: String) {
        viewModelScope.launch {
            val server = serverRepository.editableServer(sourceId)
            if (server == null) {
                _state.update { it.copy(isLoading = false, done = true) }
                return@launch
            }
            loaded = server.info
            plexMachineId = server.plexMachineId
            val autoDownload = sourceId in downloadSettings.autoDownloadServers.first()
            _state.update {
                it.copy(
                    isLoading = false,
                    plexManual = true,
                    type = server.info.type,
                    name = server.info.name,
                    url = server.info.baseUrl,
                    username = server.info.username.orEmpty(),
                    hasStoredPassword = server.hasPassword,
                    // The unencrypted connection was already confirmed during setup.
                    allowHttp = server.info.baseUrl.startsWith("http://", ignoreCase = true),
                    autoDownload = autoDownload,
                ).withInitialFields().let { loadedState -> restored?.applyTo(loadedState) ?: loadedState }
            }
        }
    }

    fun onTypeChange(value: SourceType) = _state.update { if (it.isEditing) it else it.copy(type = value, typeChosen = true, result = null) }

    /** Back from a type's form to the list of types: what was typed there is dropped (the form asked first if anything was). */
    fun backToTypeChoice() {
        plexJob?.cancel()
        // Discarded while the test runs: the server must not be added after all, nor its result show up on the type list. Before the
        // type list was part of the form, leaving cleared the ViewModel and with it the test.
        submitJob?.cancel()
        plexAccountToken = null
        _state.value = empty.withInitialFields()
    }
    fun onPlexManualChange(value: Boolean) = _state.update { it.copy(plexManual = value, result = null, plexHttpUrl = null) }
    fun onPlexServerSelect(machineId: String) =
        _state.update { it.copy(plex = it.plex?.copy(selected = machineId), result = null, plexHttpUrl = null) }

    /**
     * Requests a code from plex.tv and waits for the confirmation (every 2 s, as long as the form is open). Then lists the
     * account's servers; with only one it is chosen already. When editing, only the server being edited counts.
     */
    fun startPlexSignIn() {
        plexJob?.cancel()
        plexAccountToken = null
        _state.update { it.copy(plex = PlexSignInUi(), result = null, isBusy = true, plexHttpUrl = null) }
        plexJob = viewModelScope.launch {
            try {
                val pin = plexSignIn.start(plexClientId)
                _state.update { it.copy(isBusy = false, plex = PlexSignInUi(pin.pinId, pin.code, pin.signInUrl)) }
                var token: String? = null
                while (token == null) {
                    delay(PLEX_POLL_MS)
                    token = try {
                        plexSignIn.token(plexClientId, pin.pinId)
                    } catch (e: PlexPinExpiredException) {
                        _state.update { it.copy(plex = it.plex?.copy(expired = true)) }
                        return@launch
                    } catch (e: IOException) {
                        // Offline for a moment: keep waiting, the code is valid for 15 minutes.
                        null
                    }
                }
                plexAccountToken = token
                val all = plexSignIn.servers(plexClientId, token)
                val wanted = plexMachineId
                val servers = if (wanted == null) all else all.filter { it.machineId == wanted }
                val missing = all.isNotEmpty() && servers.isEmpty()
                _state.update {
                    it.copy(plex = it.plex?.copy(servers = servers, selected = servers.singleOrNull()?.machineId, serverMissing = missing))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                _state.update { it.copy(isBusy = false, plex = null, result = ConnectionResult.Unreachable(e.message)) }
            }
        }
    }

    fun onNameChange(value: String) = _state.update { it.copy(name = value) }
    fun onUrlChange(value: String) = _state.update { it.copy(url = value, result = null, onlyHttp = false) }
    fun onUsernameChange(value: String) = _state.update { it.copy(username = value, result = null) }
    fun onPasswordChange(value: String) = _state.update { it.copy(password = value, result = null) }
    fun onAllowHttpChange(value: Boolean) = _state.update { it.copy(allowHttp = value) }
    fun onAutoDownloadChange(value: Boolean) = _state.update { it.copy(autoDownload = value) }

    /** For a new server the download option is only saved once it has been created. */
    fun save() {
        val current = _state.value
        val original = loaded
        // Only the download option changed: no connection test, no new full sync.
        if (sourceId != null && original != null && current.canSubmit && !current.signsInViaPlex &&
            current.onlyLocalOptionsDifferFrom(original)
        ) {
            viewModelScope.launch {
                saveAutoDownload(sourceId, current)
                _state.update { it.copy(done = true) }
            }
            return
        }
        submit { s ->
            val plexChoice = s.plex?.selectedServer
            val accountToken = plexAccountToken
            val result = if (s.signsInViaPlex && plexChoice != null && accountToken != null) {
                // Only the unencrypted address the form showed was agreed to, not the checkbox of the typed-in address.
                val allowHttp = s.plexHttpUrl != null && s.allowHttp
                if (sourceId == null) {
                    serverRepository.addPlexServer(s.name, plexChoice, plexClientId, accountToken, allowHttp)
                } else {
                    serverRepository.signInPlexServerAgain(sourceId, s.name, plexChoice, plexClientId, accountToken, allowHttp)
                }
            } else if (sourceId == null) {
                // Trimmed: a keyboard often appends a space, the server then reports a wrong password (review G62).
                serverRepository.addServer(s.type, s.name, s.url, s.username.trim(), s.password)
            } else {
                serverRepository.updateServer(sourceId, s.name, s.url, s.username.trim(), s.newPassword)
            }
            if (result is ConnectionResult.Success) {
                // Order doesn't matter: downloads start when the setting changes and after every sync.
                (sourceId ?: result.sourceId)?.let { saveAutoDownload(it, s) }
                // The corrected sign-in retries downloads that failed due to rejected credentials.
                sourceId?.let { downloads.retryFailedOf(it) }
                _state.update { it.copy(done = true) }
            }
            result
        }
    }

    private suspend fun saveAutoDownload(sourceId: String, state: ServerFormUiState) {
        if (state.autoDownloadOffered) downloadSettings.setAutoDownloadServer(sourceId, state.autoDownload)
    }

    /** "Remove server" in the edit form (moved there from the list row, away from the switch). */
    fun remove() {
        val id = sourceId ?: return
        viewModelScope.launch {
            serverRepository.removeServer(id)
            downloadSettings.setAutoDownloadServer(id, false)
            _state.update { it.copy(done = true) }
        }
    }

    private fun ServerFormUiState.withInitialFields() = copy(initialFields = fields())

    private fun ServerFormUiState.onlyLocalOptionsDifferFrom(original: ServerInfo): Boolean =
        name == original.name && url == original.baseUrl && username == original.username.orEmpty() && password.isEmpty()

    private val ServerFormUiState.newPassword: String? get() = password.ifEmpty { null }

    private fun submit(action: suspend (ServerFormUiState) -> ConnectionResult) {
        val current = _state.value
        if (!current.canSubmit) return
        _state.update { it.copy(isBusy = true, result = null) }
        submitJob = viewModelScope.launch {
            val result = action(current)
            // Typed without "http(s)://": never switch to HTTP silently, but offer it if the server answers there.
            if (result is ConnectionResult.Unreachable && !current.signsInViaPlex && "://" !in current.url &&
                unencryptedProbe.answers(current.url)
            ) {
                _state.update {
                    it.copy(isBusy = false, result = null, url = "http://${current.url.trim()}", allowHttp = false, onlyHttp = true)
                }
                return@launch
            }
            if (result is ConnectionResult.PlexOnlyUnencrypted) {
                _state.update { it.copy(isBusy = false, result = null, plexHttpUrl = result.url, allowHttp = false) }
                return@launch
            }
            _state.update { it.copy(isBusy = false, result = result) }
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(sourceId: String?): ServerFormViewModel
    }

    private companion object {
        const val PLEX_POLL_MS = 2_000L
    }
}

/** The form fields that go into the saved instance state: no password. */
data class SavedFields(
    val type: SourceType,
    val typeChosen: Boolean,
    val name: String,
    val url: String,
    val username: String,
    val allowHttp: Boolean,
) {
    /** Over [state]'s values; [ServerFormUiState.initialFields] stays, so leaving still asks if this differs from it. */
    fun applyTo(state: ServerFormUiState): ServerFormUiState = state.copy(
        type = if (state.isEditing) state.type else type,
        typeChosen = if (state.isEditing) state.typeChosen else typeChosen,
        name = name,
        url = url,
        username = username,
        allowHttp = allowHttp,
    )

    fun writeTo(handle: SavedStateHandle) {
        handle[KEY_TYPE] = type.name
        handle[KEY_TYPE_CHOSEN] = typeChosen
        handle[KEY_NAME] = name
        handle[KEY_URL] = url
        handle[KEY_USERNAME] = username
        handle[KEY_ALLOW_HTTP] = allowHttp
    }

    companion object {
        private const val KEY_TYPE = "server_form_type"
        private const val KEY_TYPE_CHOSEN = "server_form_type_chosen"
        private const val KEY_NAME = "server_form_name"
        private const val KEY_URL = "server_form_url"
        private const val KEY_USERNAME = "server_form_username"
        private const val KEY_ALLOW_HTTP = "server_form_allow_http"

        fun of(state: ServerFormUiState) =
            SavedFields(state.type, state.typeChosen, state.name, state.url, state.username, state.allowHttp)

        /** `null` on a fresh start of the form. */
        fun from(handle: SavedStateHandle): SavedFields? {
            val url = handle.get<String>(KEY_URL) ?: return null
            return SavedFields(
                type = handle.get<String>(KEY_TYPE)?.let { name -> SourceType.entries.find { it.name == name } } ?: SourceType.SUBSONIC,
                // Saved before the list of types existed: the form was already showing.
                typeChosen = handle.get<Boolean>(KEY_TYPE_CHOSEN) ?: true,
                name = handle.get<String>(KEY_NAME).orEmpty(),
                url = url,
                username = handle.get<String>(KEY_USERNAME).orEmpty(),
                allowHttp = handle.get<Boolean>(KEY_ALLOW_HTTP) ?: false,
            )
        }
    }
}
