package de.kleinabersmart.earloft.ui.settings

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.devicesync.DriveAuthRequiredException
import de.kleinabersmart.earloft.core.data.pairing.AbsLogin
import de.kleinabersmart.earloft.core.data.pairing.PairingCode
import de.kleinabersmart.earloft.core.data.pairing.PairingCrypto
import de.kleinabersmart.earloft.core.data.pairing.PairingPackage
import de.kleinabersmart.earloft.core.data.pairing.PairingTransfer
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.data.spoken.BeginOpenIdResult
import de.kleinabersmart.earloft.core.model.SpokenServer
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsOpenIdLogin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import javax.inject.Inject

enum class PairCarError { NOT_A_CODE, SCANNER_UNAVAILABLE, DRIVE_OFF, OTHER_ACCOUNT, DRIVE_UNREACHABLE, NOT_PICKED_UP }

sealed interface PairCarState {
    data object Idle : PairCarState

    /** Opened as link: the user confirms before anything goes to [carName]. */
    data class Confirm(val carName: String) : PairCarState

    data object Sending : PairCarState

    /**
     * An Audiobookshelf server [serverName] signed in via OpenID: the car gets a login of its own, made here (concept 18.4a, A2).
     * [busy] while the sign-in is started or completed; [failed] after a rejected or unreachable attempt.
     */
    data class SignIn(val carName: String, val serverName: String, val busy: Boolean = false, val failed: Boolean = false) : PairCarState

    /** Uploaded; the car [carName] picks it up while its pairing page is open. */
    data class Waiting(val carName: String) : PairCarState

    data class Done(val carName: String) : PairCarState

    data class Failed(val error: PairCarError) : PairCarState
}

/**
 * Phone → Sync between devices → "Pair car" (concept 18.4a): reads the car's code, seals the package for it and puts it into
 * Google Drive, then waits until the car has taken it.
 */
@HiltViewModel
class PairCarViewModel @Inject constructor(
    private val transfer: PairingTransfer,
    private val pairingPackage: PairingPackage,
    private val absServers: AudiobookshelfServers,
) : ViewModel() {
    private val _state = MutableStateFlow<PairCarState>(PairCarState.Idle)
    val state: StateFlow<PairCarState> = _state.asStateFlow()

    val busy: Boolean
        get() = _state.value.let { it is PairCarState.Sending || it is PairCarState.Waiting || it is PairCarState.SignIn }

    fun scannerUnavailable() {
        _state.value = PairCarState.Failed(PairCarError.SCANNER_UNAVAILABLE)
    }

    private var offered: PairingCode? = null

    /** The car's code opened as `earloft://pair?…` from another scanner: only sent after [confirm]. */
    fun offer(link: String) {
        if (_state.value != PairCarState.Idle) return
        val code = PairingCode.parse(link) ?: return fail(PairCarError.NOT_A_CODE)
        offered = code
        _state.value = PairCarState.Confirm(code.deviceName)
    }

    fun confirm() {
        val code = offered ?: return
        offered = null
        viewModelScope.launch { pair(code) }
    }

    fun onScanned(text: String?) {
        if (busy) return
        val code = text?.let(PairingCode::parse)
        if (code == null) {
            _state.value = PairCarState.Failed(PairCarError.NOT_A_CODE)
            return
        }
        viewModelScope.launch { pair(code) }
    }

    private suspend fun pair(code: PairingCode) {
        _state.value = PairCarState.Sending
        val fileId = try {
            if (!transfer.driveReady()) return fail(PairCarError.DRIVE_OFF)
            if (!code.matchesAccount(transfer.accountEmail())) return fail(PairCarError.OTHER_ACCOUNT)
            val logins = carLogins(code.deviceName)
            _state.value = PairCarState.Sending
            transfer.upload(code, PairingCrypto.seal(pairingPackage.export(logins), code))
        } catch (e: CancellationException) {
            throw e
        } catch (_: DriveAuthRequiredException) {
            return fail(PairCarError.DRIVE_OFF)
        } catch (e: IOException) {
            Log.w(TAG, "Pairing package not uploaded", e)
            return fail(PairCarError.DRIVE_UNREACHABLE)
        }
        _state.value = PairCarState.Waiting(code.deviceName)
        var taken = false
        try {
            val deadline = System.currentTimeMillis() + WAIT_MS
            while (!taken && System.currentTimeMillis() < deadline) {
                delay(POLL_MS)
                taken = try {
                    transfer.pickedUp(fileId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    Log.i(TAG, "Drive not reachable: ${e.message}")
                    false
                }
            }
        } finally {
            // The credentials must not wait in Drive for a car that doesn't come, also if the page is left while waiting.
            if (!taken) withContext(NonCancellable) { withdraw(fileId) }
        }
        if (taken) _state.value = PairCarState.Done(code.deviceName) else fail(PairCarError.NOT_PICKED_UP)
    }

    private suspend fun withdraw(fileId: String) {
        try {
            transfer.withdraw(fileId)
        } catch (e: IOException) {
            Log.w(TAG, "Pairing package not withdrawn; removed as stale later", e)
        }
    }

    /** The server whose sign-in for the car is asked ([PairCarState.SignIn]) and the answer the pairing waits for. */
    private var signInServer: SpokenServer? = null
    private var signInAnswer: CompletableDeferred<AbsLogin?>? = null

    /** The running sign-in in the browser; only in memory (PKCE verifier and cookies). */
    private var pendingLogin: AbsOpenIdLogin? = null

    /** Address of the identity provider that the page opens once in the browser ([browserOpened]). */
    private val _browser = MutableStateFlow<String?>(null)
    val browser: StateFlow<String?> = _browser.asStateFlow()

    /**
     * A login of its own for each enabled Audiobookshelf server signed in via OpenID: the phone's never leaves it (its refresh
     * token rotates), and the car has no browser for the identity provider. Skipped ones need a sign-in in the car later.
     */
    private suspend fun carLogins(carName: String): Map<String, AbsLogin> {
        val logins = mutableMapOf<String, AbsLogin>()
        try {
            for (server in absServers.servers.first().filter { it.openId && it.enabled }) {
                val answer = CompletableDeferred<AbsLogin?>()
                signInServer = server
                signInAnswer = answer
                _state.value = PairCarState.SignIn(carName, server.name)
                answer.await()?.let { logins[server.serverId] = it }
            }
        } finally {
            signInServer = null
            signInAnswer = null
            pendingLogin = null
        }
        return logins
    }

    /** [redirectUri]: `audiobookshelf://oauth` with Auth Tab, otherwise the app's own address (as in the server form). */
    fun signIn(redirectUri: String) {
        val server = signInServer ?: return
        val current = _state.value as? PairCarState.SignIn ?: return
        if (current.busy) return
        _state.value = current.copy(busy = true, failed = false)
        viewModelScope.launch {
            when (val result = absServers.beginOpenId(server.baseUrl, redirectUri)) {
                is BeginOpenIdResult.Started -> {
                    pendingLogin = result.login
                    _browser.value = result.login.authorizationUrl.toString()
                    // Not busy while the browser is open: one without Auth Tab says nothing when it is closed.
                    _state.value = current
                }
                else -> {
                    Log.w(TAG, "OpenID sign-in for the car not started: $result")
                    _state.value = current.copy(failed = true)
                }
            }
        }
    }

    fun browserOpened() {
        _browser.value = null
    }

    /** The browser's redirect; `null` if the user closed it. */
    fun onBrowserResult(redirect: String?) {
        val login = pendingLogin ?: return
        val current = _state.value as? PairCarState.SignIn ?: return
        if (redirect == null) {
            pendingLogin = null
            _state.value = current.copy(busy = false)
            return
        }
        // Any app can send `earloft://oauth?…`: only the redirect with this sign-in's `state` ends it.
        if (!login.isAnsweredBy(redirect)) {
            Log.w(TAG, "OpenID redirect without the state of the running sign-in, ignored")
            return
        }
        pendingLogin = null
        viewModelScope.launch {
            val tokens = absServers.finishOpenIdForOtherDevice(login, redirect)
            if (tokens == null) {
                _state.value = current.copy(busy = false, failed = true)
            } else {
                Log.i(TAG, "Own Audiobookshelf login for the car made (refresh token: ${tokens.refreshToken != null})")
                signInAnswer?.complete(AbsLogin(tokens.accessToken, tokens.refreshToken, UUID.randomUUID().toString()))
            }
        }
    }

    /** Without a login of its own the car shows the server as needing a sign-in. */
    fun skipSignIn() {
        pendingLogin = null
        signInAnswer?.complete(null)
    }

    private fun fail(error: PairCarError) {
        _state.value = PairCarState.Failed(error)
    }

    private companion object {
        const val TAG = "PairCar"
        const val POLL_MS = 3_000L
        const val WAIT_MS = 2 * 60_000L
    }
}
