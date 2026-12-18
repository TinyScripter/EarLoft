package de.kleinabersmart.earloft.ui.settings

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.devicesync.DriveAuthRequiredException
import de.kleinabersmart.earloft.core.data.pairing.PairingCode
import de.kleinabersmart.earloft.core.data.pairing.PairingCrypto
import de.kleinabersmart.earloft.core.data.pairing.PairingPackage
import de.kleinabersmart.earloft.core.data.pairing.PairingTransfer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

enum class PairCarError { NOT_A_CODE, SCANNER_UNAVAILABLE, DRIVE_OFF, OTHER_ACCOUNT, DRIVE_UNREACHABLE, NOT_PICKED_UP }

sealed interface PairCarState {
    data object Idle : PairCarState

    /** Opened as link: the user confirms before anything goes to [carName]. */
    data class Confirm(val carName: String) : PairCarState

    data object Sending : PairCarState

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
) : ViewModel() {
    private val _state = MutableStateFlow<PairCarState>(PairCarState.Idle)
    val state: StateFlow<PairCarState> = _state.asStateFlow()

    val busy: Boolean get() = _state.value is PairCarState.Sending || _state.value is PairCarState.Waiting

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
            transfer.upload(code, PairingCrypto.seal(pairingPackage.export(), code))
        } catch (e: CancellationException) {
            throw e
        } catch (_: DriveAuthRequiredException) {
            return fail(PairCarError.DRIVE_OFF)
        } catch (e: IOException) {
            Log.w(TAG, "Pairing package not uploaded", e)
            return fail(PairCarError.DRIVE_UNREACHABLE)
        }
        _state.value = PairCarState.Waiting(code.deviceName)
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            delay(POLL_MS)
            val taken = try {
                transfer.pickedUp(fileId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.i(TAG, "Drive not reachable: ${e.message}")
                false
            }
            if (taken) {
                _state.value = PairCarState.Done(code.deviceName)
                return
            }
        }
        // The credentials must not wait in Drive for a car that doesn't come.
        try {
            transfer.withdraw(fileId)
        } catch (e: IOException) {
            Log.w(TAG, "Pairing package not withdrawn; removed as stale later", e)
        }
        fail(PairCarError.NOT_PICKED_UP)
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
