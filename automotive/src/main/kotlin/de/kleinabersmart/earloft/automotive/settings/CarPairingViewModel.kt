package de.kleinabersmart.earloft.automotive.settings

import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.devicesync.DeviceIdentity
import de.kleinabersmart.earloft.core.data.devicesync.DriveAuthRequiredException
import de.kleinabersmart.earloft.core.data.pairing.PairingCode
import de.kleinabersmart.earloft.core.data.pairing.PairingCrypto
import de.kleinabersmart.earloft.core.data.pairing.PairingImport
import de.kleinabersmart.earloft.core.data.pairing.PairingPackage
import de.kleinabersmart.earloft.core.data.pairing.PairingTransfer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.KeyPair
import java.security.SecureRandom
import javax.inject.Inject

sealed interface CarPairingState {
    data object Checking : CarPairingState

    /** The pairing goes through Google Drive: it must be on first, and this app allowed to use it. */
    data object DriveOff : CarPairingState

    /** [uri] for the QR code; [account] the Drive account, for the user to compare with the phone's. */
    data class ShowingCode(val uri: String, val account: String?, val offline: Boolean = false) : CarPairingState

    data object Importing : CarPairingState

    data class Done(val result: PairingImport) : CarPairingState

    /** The package arrived but can't be read (other key, newer app version on the phone) or couldn't be stored. */
    data object Failed : CarPairingState
}

/**
 * Car → Settings → "Pair with phone" (concept 18.4a): shows a one-time code and waits for the phone's package in Drive. Key pair and
 * code live in this ViewModel only, at most [CODE_LIFETIME_MS]; [run] polls only while the page is shown.
 */
@HiltViewModel
class CarPairingViewModel @Inject constructor(
    private val transfer: PairingTransfer,
    private val pairingPackage: PairingPackage,
    private val identity: DeviceIdentity,
) : ViewModel() {
    private val _state = MutableStateFlow<CarPairingState>(CarPairingState.Checking)
    val state: StateFlow<CarPairingState> = _state.asStateFlow()

    /** Counts [restart]s: the page runs [run] again for each. */
    private val _runs = MutableStateFlow(0)
    val runs: StateFlow<Int> = _runs.asStateFlow()

    private var current: Pending? = null
    private var account: String? = null

    @VisibleForTesting
    internal var clock: () -> Long = System::currentTimeMillis

    private class Pending(val code: PairingCode, val keyPair: KeyPair, val createdAt: Long)

    /**
     * Runs while the page is shown; ends with the result or when the page goes. Started again when the page is back, it goes on
     * with the code that is still valid.
     */
    suspend fun run() {
        // The activity rebuilt while a package is being adopted (e.g. day/night): that run finishes on its own, a second one would
        // import the same package once more beside it.
        when (_state.value) {
            is CarPairingState.Done, CarPairingState.Failed, CarPairingState.Importing -> return
            else -> Unit
        }
        if (!transfer.driveReady()) {
            _state.value = CarPairingState.DriveOff
            return
        }
        try {
            poll()
        } catch (e: DriveAuthRequiredException) {
            // Drive is on, but Google wants the consent again: waiting wouldn't help, the device sync page asks for it.
            Log.i(TAG, "Drive needs the authorization again")
            _state.value = CarPairingState.DriveOff
        }
    }

    private suspend fun poll() {
        tryDrive { transfer.removeStale() }
        while (true) {
            val pending = current?.takeIf { clock() - it.createdAt < CODE_LIFETIME_MS } ?: newCode().also { current = it }
            val fetched = try {
                transfer.fetch(pending.code).also { show(pending, offline = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: DriveAuthRequiredException) {
                throw e
            } catch (e: IOException) {
                Log.i(TAG, "Drive not reachable: ${e.message}")
                show(pending, offline = true)
                null
            }
            if (fetched != null) {
                // Not cancelled halfway when the page goes: servers without their credentials would stay behind.
                withContext(NonCancellable) { adopt(pending, fetched.first, fetched.second) }
                return
            }
            delay(POLL_MS)
        }
    }

    private suspend fun adopt(pending: Pending, fileId: String, sealed: ByteArray) {
        _state.value = CarPairingState.Importing
        val outcome = try {
            CarPairingState.Done(pairingPackage.import(PairingCrypto.open(sealed, pending.keyPair, pending.code.id)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not readable (other key, newer version), or storing it failed (database, key store): the page says so instead of
            // the app ending; pairing again repeats the import.
            Log.w(TAG, "Pairing package not adopted", e)
            CarPairingState.Failed
        }
        current = null
        // Done or not: the package mustn't stay in Drive either way. If it can't be removed now, the cleanup after an hour does it.
        try {
            transfer.remove(fileId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.i(TAG, "Pairing package not removed: ${e.message}")
        }
        _state.value = outcome
    }

    /** With the hash of the Drive account; if Drive was out of reach so far, it is asked for again with every new code. */
    private suspend fun newCode(): Pending {
        if (account == null) account = tryDrive { transfer.accountEmail() }
        val id = ByteArray(PairingCode.ID_BYTES).also { SecureRandom().nextBytes(it) }
        val keyPair = PairingCrypto.newKeyPair()
        val code = PairingCode(id, keyPair.public.encoded, account?.let(PairingCode::accountHash), identity.deviceName)
        return Pending(code, keyPair, clock())
    }

    private fun show(pending: Pending, offline: Boolean) {
        _state.value = CarPairingState.ShowingCode(pending.code.toUri(), account, offline)
    }

    /** "Pair again" after a result. */
    fun restart() {
        current = null
        _state.value = CarPairingState.Checking
        _runs.value++
    }

    private suspend fun <T> tryDrive(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: DriveAuthRequiredException) {
        throw e
    } catch (e: IOException) {
        Log.i(TAG, "Drive not reachable: ${e.message}")
        null
    }

    private companion object {
        const val TAG = "CarPairing"
        const val POLL_MS = 5_000L
        const val CODE_LIFETIME_MS = 10 * 60_000L
    }
}
