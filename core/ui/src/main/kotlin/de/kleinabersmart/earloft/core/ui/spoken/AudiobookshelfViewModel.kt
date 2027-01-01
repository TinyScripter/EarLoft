package de.kleinabersmart.earloft.core.ui.spoken

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.ui.R
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.spoken.AddServerResult
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.data.spoken.BeginOpenIdResult
import de.kleinabersmart.earloft.core.data.spoken.BookSyncer
import de.kleinabersmart.earloft.core.data.spoken.SpokenRefresher
import de.kleinabersmart.earloft.core.data.sync.SyncFailure
import de.kleinabersmart.earloft.core.model.SpokenServer
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsLoginOptions
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsOpenIdLogin
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.asLoadState
import de.kleinabersmart.earloft.core.ui.orOnError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import de.kleinabersmart.earloft.core.data.sync.UnreachableCause
import de.kleinabersmart.earloft.core.ui.settings.unreachableText

sealed interface ConnectState {
    data object Idle : ConnectState
    data object Connecting : ConnectState
    /** [arg] fills `%1$s` in [message]; [details]: the technical text behind it; [unreachable]: the server didn't answer. */
    data class Failed(val message: Int, val arg: String? = null, val details: String? = null, val unreachable: Boolean = false) : ConnectState {
        constructor(cause: UnreachableCause, details: String?) : this(unreachableText(cause), details = details, unreachable = true)
    }
    data object Connected : ConnectState
}

/**
 * Redirects from the browser without Auth Tab (`earloft://oauth`, concept 12.11); [OpenIdRedirectActivity] passes them on
 * to here, the form waits for them. The last one waits until a form takes it ([take]): after the process ended during the
 * sign-in, the form is created only after the redirect arrived and then says the sign-in was lost instead of nothing
 * (review H37). One older than the server keeps a sign-in open no longer counts.
 */
object OpenIdRedirects {
    private class Redirect(val uri: String, val atMs: Long)

    private val waiting = MutableStateFlow<Redirect?>(null)

    /** Redirects not taken yet, newest first; collect and [take] each. */
    val received: Flow<String> = waiting.filterNotNull()
        .filter { SystemClock.elapsedRealtime() - it.atMs < MAX_AGE_MS }
        .map { it.uri }

    fun deliver(uri: String) {
        waiting.value = Redirect(uri, SystemClock.elapsedRealtime())
    }

    /** Marks [uri] as handled; `false` if another form took it already. */
    fun take(uri: String): Boolean {
        val current = waiting.value ?: return false
        return current.uri == uri && waiting.compareAndSet(current, null)
    }

    /** As long as Audiobookshelf keeps the `state` of a sign-in (concept 12.11). */
    private const val MAX_AGE_MS = 10 * 60 * 1000L
}

@OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
class AudiobookshelfViewModel @Inject constructor(
    private val servers: AudiobookshelfServers,
    private val refresher: SpokenRefresher,
    syncer: BookSyncer,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) : ViewModel() {

    /** Entered API key: only in memory here, not in the activity's saved state (like the password in the music form). */
    var keyInput by mutableStateOf("")

    val list: StateFlow<LoadState<List<SpokenServer>>> = servers.servers
        .asLoadState()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LoadState.Loading)

    /** Servers without a readable API key; the list shows "Re-enter API key" for them. */
    val withoutKey: StateFlow<Set<String>> = servers.serversWithoutKey
        .orOnError(emptySet())
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Error of the last sync per server, for its row in the settings (review H39). */
    val failures: StateFlow<Map<String, SyncFailure>> = syncer.failures

    private val _connect = MutableStateFlow<ConnectState>(ConnectState.Idle)
    val connect: StateFlow<ConnectState> = _connect.asStateFlow()

    private val urlInput = MutableStateFlow("")

    /** What the server offers at the entered address; `null` as long as unknown or not Audiobookshelf. */
    val loginOptions: StateFlow<AbsLoginOptions?> = urlInput
        .debounce(URL_CHECK_DELAY_MS)
        .mapLatest { if (it.isBlank()) null else servers.loginOptions(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Address of the identity provider that the form should open once in the browser ([browserOpened]). */
    private val _browser = MutableStateFlow<String?>(null)
    val browser: StateFlow<String?> = _browser.asStateFlow()

    /** The running OpenID login and what it is for (server, name); only in memory. */
    private var pendingLogin: Triple<AbsOpenIdLogin, String?, String>? = null

    /**
     * Takes the browser's redirects while the form is shown ([AudiobookshelfFormScreen]). Only the form collects: before, every
     * instance did so in `init`, including those of Settings → Books and the setup wizard alive in the back stack, and whichever
     * took the redirect first won. One without a running sign-in only failed in its own, invisible state while the form stayed
     * "idle" (review2 J9). [startedHere]: this form (also before the process ended) opened the browser for a sign-in; only
     * then does a redirect without a running sign-in mean it was lost. Otherwise it is a leftover of a form closed meanwhile,
     * maybe for another server, and is dropped (review3 Q28).
     */
    suspend fun collectRedirects(startedHere: () -> Boolean) {
        OpenIdRedirects.received.collect { if (OpenIdRedirects.take(it)) onBrowserResult(it, lostIfUnknown = startedHere()) }
    }

    fun onUrlChanged(url: String) {
        urlInput.value = url
    }

    /** [serverId] `null` = new server, otherwise this server's details are changed. */
    fun connect(serverId: String?, name: String, url: String, apiKey: String) {
        if (_connect.value == ConnectState.Connecting) return
        _connect.value = ConnectState.Connecting
        viewModelScope.launch {
            val result = if (serverId == null) servers.add(name, url, apiKey) else servers.update(serverId, name, url, apiKey)
            _connect.value = connected(result)
        }
    }

    private fun connected(result: AddServerResult): ConnectState = when (result) {
        is AddServerResult.Added -> {
            refresher.refreshAll()
            ConnectState.Connected
        }
        AddServerResult.InvalidUrl -> ConnectState.Failed(R.string.spoken_abs_error_url)
        is AddServerResult.Unreachable -> ConnectState.Failed(result.cause, result.reason)
        AddServerResult.UnexpectedServer -> ConnectState.Failed(R.string.spoken_abs_error_not_server)
        AddServerResult.AuthFailed -> ConnectState.Failed(R.string.spoken_abs_error_auth)
        AddServerResult.CredentialsNeeded -> ConnectState.Failed(R.string.spoken_abs_error_credentials_needed)
        AddServerResult.OpenIdFailed -> ConnectState.Failed(R.string.spoken_abs_error_openid)
        AddServerResult.NoBookLibrary -> ConnectState.Failed(R.string.spoken_abs_error_library)
        AddServerResult.SecretNotStored -> ConnectState.Failed(R.string.secret_not_stored)
    }

    /**
     * Start the OpenID login: the server names the identity provider's page, the form opens it ([browser]).
     * [redirectUri] is `audiobookshelf://oauth` with Auth Tab, otherwise the app's own address.
     */
    fun startOpenId(serverId: String?, name: String, url: String, redirectUri: String) {
        if (_connect.value == ConnectState.Connecting) return
        _connect.value = ConnectState.Connecting
        viewModelScope.launch {
            _connect.value = when (val result = servers.beginOpenId(url, redirectUri)) {
                is BeginOpenIdResult.Started -> {
                    pendingLogin = Triple(result.login, serverId, name)
                    _browser.value = result.login.authorizationUrl.toString()
                    ConnectState.Idle
                }
                BeginOpenIdResult.InvalidUrl -> ConnectState.Failed(R.string.spoken_abs_error_url)
                is BeginOpenIdResult.Unreachable -> ConnectState.Failed(result.cause, result.reason)
                is BeginOpenIdResult.RedirectNotAllowed -> ConnectState.Failed(R.string.spoken_abs_error_redirect, result.redirectUri)
            }
        }
    }

    fun browserOpened() {
        _browser.value = null
    }

    /** The browser's redirect; `null` if the user cancelled. [lostIfUnknown]: see [collectRedirects]. */
    fun onBrowserResult(redirect: String?, lostIfUnknown: Boolean = true) {
        val (login, serverId, name) = pendingLogin ?: run {
            // After the process ended during the login, the PKCE verifier and cookies are missing. A second redirect after a
            // finished sign-in changes nothing.
            val busyOrDone = _connect.value == ConnectState.Connecting || _connect.value == ConnectState.Connected
            if (redirect != null && !busyOrDone) {
                if (lostIfUnknown) {
                    _connect.value = ConnectState.Failed(R.string.spoken_abs_error_openid_lost)
                } else {
                    Log.i(TAG, "OpenID redirect of a form closed meanwhile, dropped")
                }
            }
            return
        }
        if (redirect == null) return
        // Any app can send `earloft://oauth?…`: a redirect without this sign-in's `state` doesn't end it (review H37).
        if (!login.isAnsweredBy(redirect)) {
            // Names and lengths only: code and state are secrets of the sign-in.
            val uri = redirect.toUri()
            val params = runCatching { uri.queryParameterNames.joinToString() }.getOrDefault("?")
            val received = runCatching { uri.getQueryParameter("state")?.length }.getOrNull()
            Log.w(TAG, "OpenID redirect without the state of the running sign-in, ignored (${uri.scheme}://${uri.host}${uri.path}, parameters: $params, state length $received)")
            return
        }
        pendingLogin = null
        _connect.value = ConnectState.Connecting
        viewModelScope.launch {
            _connect.value = connected(servers.connectOpenId(serverId, name, login, redirect))
        }
    }

    fun syncNow() = refresher.refreshAll()

    /** "Sync now" on a server's row: only this server, as with music servers. */
    fun syncNow(serverId: String) = refresher.refreshServer(serverId)

    suspend fun editable(serverId: String) = servers.editable(serverId)

    /** Deselects or selects a book library; when selected again it syncs afterwards so its books are brought up to date. */
    fun setLibraryShown(serverId: String, libraryId: String, shown: Boolean) {
        viewModelScope.launch { if (servers.setLibraryShown(serverId, libraryId, shown) && shown) refresher.refreshAll() }
    }

    fun setEnabled(serverId: String, enabled: Boolean) {
        viewModelScope.launch {
            servers.setEnabled(serverId, enabled)
            if (enabled) refresher.refreshAll()
        }
    }

    private val _removing = MutableStateFlow(false)

    /** A server is being removed; the form shows only the loading bar meanwhile. */
    val removing: StateFlow<Boolean> = _removing.asStateFlow()

    /**
     * Removing finishes in the app scope even if the form is left meanwhile, so no tokens stay behind in the secret store
     * (review H12). [onRemoved] only afterwards and only while the form is still open: it navigates.
     */
    fun remove(serverId: String, onRemoved: () -> Unit = {}) {
        if (_removing.value) return
        _removing.value = true
        val removal = applicationScope.launch(Dispatchers.Main.immediate) { servers.remove(serverId) }
        viewModelScope.launch {
            removal.join()
            onRemoved()
        }
    }

    /** The form's fields as last seen; only in memory, they contain the API key. */
    private var lastFields: List<String>? = null

    /** Clears the last error once the user changes a field, not when the form is only composed anew with the same ones. */
    fun onFieldsChanged(fields: List<String>) {
        if (lastFields != null && lastFields != fields) clearFailure()
        lastFields = fields
    }

    fun clearFailure() {
        if (_connect.value is ConnectState.Failed) _connect.value = ConnectState.Idle
    }

    private companion object {
        const val URL_CHECK_DELAY_MS = 500L
        const val TAG = "AudiobookshelfForm"
    }
}
