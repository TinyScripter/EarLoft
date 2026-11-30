package de.kleinabersmart.earloft.ui.settings

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSync
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSyncSettings
import de.kleinabersmart.earloft.core.data.devicesync.GpodderAccount
import de.kleinabersmart.earloft.core.data.devicesync.GpodderConnection
import de.kleinabersmart.earloft.core.data.devicesync.OtherDeviceFeeds
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.devicesync.ChannelStatus
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.UnexpectedResponseException
import de.kleinabersmart.earloft.core.network.gpodder.GpodderDialect
import de.kleinabersmart.earloft.ui.snackbar.Snackbars
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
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
) {
    val otherFeedCount: Int get() = otherFeeds.orEmpty().sumOf { it.urls.size }
}

sealed interface GpodderConnectState {
    data object Idle : GpodderConnectState
    data object Connecting : GpodderConnectState
    data object Connected : GpodderConnectState
    data class Failed(@param:StringRes val message: Int) : GpodderConnectState
}

/** Settings → General → Sync between devices (`sync_konzept.md` 6). */
@HiltViewModel
class DeviceSyncViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    settings: DeviceSyncSettings,
    private val deviceSync: DeviceSync,
    private val connection: GpodderConnection,
    private val snackbars: Snackbars,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) : ViewModel() {

    private val syncing = MutableStateFlow(false)
    private val otherFeeds = MutableStateFlow<List<OtherDeviceFeeds>?>(null)

    val state: StateFlow<DeviceSyncState> =
        combine(settings.gpodder, deviceSync.gpodderStatus, syncing, otherFeeds) { account, status, busy, others ->
            DeviceSyncState(loaded = true, account = account, status = status, syncing = busy, otherFeeds = others)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeviceSyncState())

    private val _connectState = MutableStateFlow<GpodderConnectState>(GpodderConnectState.Idle)
    val connectState: StateFlow<GpodderConnectState> = _connectState.asStateFlow()

    val deviceCaption: String get() = connection.deviceCaption

    /** Exchanges right away; in the app scope, so leaving the page doesn't stop it. */
    fun syncNow() {
        if (syncing.value) return
        syncing.value = true
        applicationScope.launch {
            try {
                val ok = deviceSync.runAll()
                snackbars.show(context.getString(if (ok) R.string.device_sync_done else R.string.device_sync_failed_short))
            } finally {
                syncing.value = false
            }
            checkOtherDevices()
        }
    }

    fun checkOtherDevices() {
        viewModelScope.launch {
            otherFeeds.value = try {
                connection.otherDevicesFeeds()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Other devices not read", e)
                null
            }
        }
    }

    fun adopt(urls: Collection<String>) {
        applicationScope.launch {
            try {
                connection.adopt(urls)
                otherFeeds.value = otherFeeds.value?.map { device -> device.copy(urls = device.urls - urls.toSet()) }?.filter { it.urls.isNotEmpty() }
                deviceSync.runAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Adopting failed", e)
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
