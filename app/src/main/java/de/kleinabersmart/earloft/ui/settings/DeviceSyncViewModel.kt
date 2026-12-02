package de.kleinabersmart.earloft.ui.settings

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.devicesync.ChannelStatus
import de.kleinabersmart.earloft.core.data.devicesync.ClockOffset
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSync
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSyncSettings
import de.kleinabersmart.earloft.core.data.devicesync.DriveConnection
import de.kleinabersmart.earloft.core.data.devicesync.DriveDevice
import de.kleinabersmart.earloft.core.data.devicesync.GpodderAccount
import de.kleinabersmart.earloft.core.data.devicesync.GpodderConnection
import de.kleinabersmart.earloft.core.data.devicesync.OtherDeviceFeeds
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.UnexpectedResponseException
import de.kleinabersmart.earloft.core.network.gpodder.GpodderDialect
import de.kleinabersmart.earloft.devicesync.DriveUnavailableException
import de.kleinabersmart.earloft.devicesync.GoogleDriveAuth
import de.kleinabersmart.earloft.ui.snackbar.Snackbars
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

/** The kinds of server in the connect form; gpodder.net is a gpodder server with a fixed address. */
enum class GpodderKind(val dialect: GpodderDialect) {
    GPODDER_NET(GpodderDialect.GPODDER),
    GPODDER(GpodderDialect.GPODDER),
    NEXTCLOUD(GpodderDialect.NEXTCLOUD),
}

data class DeviceSyncState(
    val loaded: Boolean = false,
    val account: GpodderAccount? = null,
    val status: ChannelStatus? = null,
    val syncing: Boolean = false,
    /** Subscriptions of other devices of the account that are not here; `null` while not checked. */
    val otherFeeds: List<OtherDeviceFeeds>? = null,
    /** The clock of this device is far off the servers' ([ClockOffset.isFarOff]): the newest change may not win. */
    val clockFarOff: Boolean = false,
    /** Subscriptions of other devices that ask for a login and so are missing here; the user can add them by hand. */
    val loginNeededFeeds: Int = 0,
) {
    val otherFeedCount: Int get() = otherFeeds.orEmpty().sumOf { it.urls.size }
}

data class DriveUiState(
    val enabled: Boolean = false,
    val status: ChannelStatus? = null,
    /** The devices with a file in Drive; `null` while not loaded. */
    val devices: List<DriveDevice>? = null,
)

sealed interface GpodderConnectState {
    data object Idle : GpodderConnectState
    data object Connecting : GpodderConnectState
    data object Connected : GpodderConnectState
    data class Failed(@param:StringRes val message: Int) : GpodderConnectState
}

/** What asking Google for access to Drive gave. */
sealed interface DriveConsent {
    /** The consent screen has to be shown. */
    data class Ask(val sender: IntentSender) : DriveConsent
    data object Granted : DriveConsent
    data object Unavailable : DriveConsent
}

/** Settings → General → Sync between devices (`sync_konzept.md` 6). */
@HiltViewModel
class DeviceSyncViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: DeviceSyncSettings,
    private val deviceSync: DeviceSync,
    clock: ClockOffset,
    private val connection: GpodderConnection,
    private val driveConnection: DriveConnection,
    private val driveAuth: GoogleDriveAuth,
    private val snackbars: Snackbars,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) : ViewModel() {

    private val otherFeeds = MutableStateFlow<List<OtherDeviceFeeds>?>(null)
    private val driveDevices = MutableStateFlow<List<DriveDevice>?>(null)

    val state: StateFlow<DeviceSyncState> =
        combine(settings.gpodder, deviceSync.gpodderStatus, deviceSync.running, otherFeeds) { account, status, busy, others ->
            DeviceSyncState(loaded = true, account = account, status = status, syncing = busy, otherFeeds = others)
        }.combine(clock.farOff) { state, farOff -> state.copy(clockFarOff = farOff) }
            .combine(deviceSync.feedsNeedingLogin) { state, feeds -> state.copy(loginNeededFeeds = feeds.size) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeviceSyncState())

    val drive: StateFlow<DriveUiState> =
        combine(settings.driveEnabled, deviceSync.driveStatus, driveDevices) { enabled, status, devices ->
            DriveUiState(enabled, status, devices.takeIf { enabled })
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DriveUiState())

    init {
        // Each successful exchange may change the devices in Drive, also one the page didn't start (worker, the first one
        // after the consent while another run was going).
        viewModelScope.launch {
            deviceSync.driveStatus.map { it?.lastSuccessAt }.distinctUntilChanged().drop(1).collect { loadDriveDevices() }
        }
    }

    private val _connectState = MutableStateFlow<GpodderConnectState>(GpodderConnectState.Idle)
    val connectState: StateFlow<GpodderConnectState> = _connectState.asStateFlow()

    val deviceCaption: String get() = connection.deviceCaption

    /**
     * The password typed into the connect form. Only here in memory: in the form's `rememberSaveable` it would go into the saved
     * instance state, a plain bundle that is handed to the system (review6 X30, like [ServerFormViewModel]). It survives turning the
     * screen, not the end of the process.
     */
    var connectPassword by mutableStateOf("")
        private set

    fun onConnectPasswordChange(value: String) {
        connectPassword = value
    }

    /** Exchanges right away; in the app scope, so leaving the page doesn't stop it. */
    fun syncNow() {
        if (deviceSync.running.value) return
        applicationScope.launch {
            val ok = deviceSync.runAll()
            snackbars.show(context.getString(if (ok) R.string.device_sync_done else R.string.device_sync_failed_short))
            checkOtherDevices()
            loadDriveDevices()
        }
    }

    fun checkOtherDevices() {
        viewModelScope.launch {
            if (settings.currentGpodder() == null) return@launch
            otherFeeds.value = quietly("Other devices not read") { connection.otherDevicesFeeds() }
        }
    }

    fun adopt(urls: Collection<String>) {
        applicationScope.launch {
            quietly("Adopting failed") {
                connection.adopt(urls)
                otherFeeds.value = otherFeeds.value?.map { device -> device.copy(urls = device.urls - urls.toSet()) }?.filter { it.urls.isNotEmpty() }
                deviceSync.runAll()
            }
        }
    }

    fun disconnect() {
        otherFeeds.value = null
        applicationScope.launch { connection.disconnect() }
    }

    fun resetConnect() {
        _connectState.value = GpodderConnectState.Idle
    }

    /** Connects and runs the first exchange in the background; the page shows its result. */
    fun connect(kind: GpodderKind, address: String, username: String, password: String) {
        if (_connectState.value == GpodderConnectState.Connecting) return
        _connectState.value = GpodderConnectState.Connecting
        viewModelScope.launch {
            _connectState.value = try {
                val url = if (kind == GpodderKind.GPODDER_NET) GpodderConnection.GPODDER_NET else address
                connection.connect(kind.dialect, url, username, password)
                connectPassword = ""
                syncNow()
                GpodderConnectState.Connected
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Connecting failed", e)
                GpodderConnectState.Failed(errorText(e))
            }
        }
    }

    /** Asks Google for access; [activity] shows the account choice if needed. */
    suspend fun requestDrive(activity: Context): DriveConsent = try {
        val result = driveAuth.authorizeFresh(activity)
        val sender = result.pendingIntent?.intentSender
        if (result.hasResolution() && sender != null) {
            DriveConsent.Ask(sender)
        } else {
            enableDrive()
            DriveConsent.Granted
        }
    } catch (e: DriveUnavailableException) {
        Log.w(TAG, "Drive not available", e)
        snackbars.show(context.getString(R.string.device_sync_drive_unavailable))
        DriveConsent.Unavailable
    }

    /** The answer of the consent screen. */
    fun onDriveConsent(data: Intent?) {
        try {
            if (driveAuth.resultOf(data).accessToken != null) enableDrive()
        } catch (e: DriveUnavailableException) {
            Log.w(TAG, "Drive consent refused", e)
        }
    }

    private fun enableDrive() {
        applicationScope.launch {
            // Already on (consent again after it was revoked): only exchange.
            if (!settings.currentDriveEnabled()) driveConnection.enable()
            deviceSync.onAppOpened()
            syncNow()
        }
    }

    fun loadDriveDevices() {
        viewModelScope.launch {
            if (!settings.currentDriveEnabled()) return@launch
            driveDevices.value = quietly("Drive devices not read") { driveConnection.devices() }
        }
    }

    fun removeDriveDevice(device: DriveDevice) {
        applicationScope.launch {
            quietly("Device not removed") { driveConnection.removeDevice(device.fileId) }
            loadDriveDevices()
        }
    }

    fun disableDrive(deleteOwnFile: Boolean) {
        applicationScope.launch {
            val deleted = quietly("Drive not turned off cleanly") { driveConnection.disable(deleteOwnFile) }
                ?: driveConnection.disable(deleteOwnFile = false).let { false }
            // Syncing is off either way; without network or access (the usual reason to turn it off) the file stays in Drive.
            if (deleteOwnFile && !deleted) snackbars.show(context.getString(R.string.device_sync_drive_file_kept))
            driveDevices.value = null
        }
    }

    fun deleteDriveData() {
        applicationScope.launch {
            if (quietly("Drive data not deleted") { driveConnection.deleteAll() } == null) {
                snackbars.show(context.getString(R.string.device_sync_failed_short))
            }
            driveDevices.value = null
        }
    }

    private suspend fun <T> quietly(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, what, e)
        null
    }

    private fun errorText(e: Exception): Int = when {
        e is HttpStatusException && e.isAuthError -> R.string.device_sync_error_credentials
        e is HttpStatusException && e.status == 404 -> R.string.device_sync_error_not_server
        e is UnexpectedResponseException -> R.string.device_sync_error_not_server
        e is IllegalArgumentException -> R.string.device_sync_error_address
        e is IOException -> R.string.device_sync_error_unreachable
        else -> R.string.device_sync_error_unreachable
    }

    private companion object {
        const val TAG = "DeviceSyncViewModel"
    }
}
