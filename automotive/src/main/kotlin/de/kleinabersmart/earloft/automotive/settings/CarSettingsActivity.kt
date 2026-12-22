package de.kleinabersmart.earloft.automotive.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import dagger.hilt.android.AndroidEntryPoint
import de.kleinabersmart.earloft.core.ui.devicesync.DeviceSyncScreen
import de.kleinabersmart.earloft.core.playback.EXTRA_REQUEST_HOME_NETWORK
import de.kleinabersmart.earloft.core.ui.devicesync.GpodderConnectScreen
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkPermissionPrompt
import de.kleinabersmart.earloft.core.ui.settings.ServerFormScreen
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import de.kleinabersmart.earloft.core.ui.snackbar.SnackbarViewModel
import de.kleinabersmart.earloft.core.ui.spoken.AudiobookshelfFormScreen
import de.kleinabersmart.earloft.core.ui.spoken.WebDavBookFormScreen
import de.kleinabersmart.earloft.core.ui.spoken.authTabBrowser
import kotlinx.serialization.Serializable

/**
 * Settings and sign-in in the car (concept 18.4), opened by the car's media app (`APPLICATION_PREFERENCES`) and by the resolution of a
 * playback hint ([CarHintTarget]). Not distraction-optimized: the car shows it only while parked (car app quality PE-1). The forms are
 * the phone's, from `:core:ui`.
 *
 * Also where the home network permission is asked for (Android 17 and newer): servers that came with the pairing never went
 * through a form that asks. Once per process as soon as a server or feed at home exists, and right away when the hint of the
 * media app opened the settings for it ([EXTRA_REQUEST_HOME_NETWORK]).
 */
@AndroidEntryPoint
class CarSettingsActivity : ComponentActivity() {

    /** Opened from the home network hint and not asked yet. */
    private var requestHomeNetwork by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestHomeNetwork = savedInstanceState?.getBoolean(STATE_REQUEST_HOME_NETWORK) ?: intent.requestsHomeNetwork()
        setContent {
            CarTheme {
                HomeNetworkPermissionPrompt(forceRequest = requestHomeNetwork, onForceRequestHandled = { requestHomeNetwork = false })
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val snackbarModel = hiltViewModel<SnackbarViewModel>()
                    // Messages of the pages (device sync) as on the phone; queue and host live in the view model.
                    LaunchedEffect(snackbarModel) { snackbarModel.runQueue() }
                    CompositionLocalProvider(LocalSnackbars provides snackbarModel.snackbars) {
                        Box(Modifier.fillMaxSize()) {
                            CarSettingsNavigation(onClose = ::finish)
                            SnackbarHost(snackbarModel.host, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
                        }
                    }
                }
            }
        }
    }

    /** The settings were open already when the hint was tapped. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.requestsHomeNetwork()) requestHomeNetwork = true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_REQUEST_HOME_NETWORK, requestHomeNetwork)
    }

    /** The activity is exported: extras that can't be read count as none. */
    private fun Intent.requestsHomeNetwork(): Boolean = try {
        getBooleanExtra(EXTRA_REQUEST_HOME_NETWORK, false)
    } catch (_: RuntimeException) {
        false
    }

    companion object {
        private const val STATE_REQUEST_HOME_NETWORK = "request_home_network"

        fun intent(context: Context): Intent = Intent(context, CarSettingsActivity::class.java)
    }
}

@Serializable
private data object CarHomeRoute : NavKey

@Serializable
private data object AddServerRoute : NavKey

@Serializable
private data class EditServerRoute(val sourceId: String, val alreadySetUp: Boolean = false) : NavKey

/** [serverId] `null` = a new Audiobookshelf server. */
@Serializable
private data class AudiobookshelfRoute(val serverId: String?) : NavKey

/** [serverId] `null` = a new share with audiobooks. */
@Serializable
private data class WebDavBooksRoute(val serverId: String?) : NavKey

@Serializable
private data object DeviceSyncRoute : NavKey

@Serializable
private data class GpodderConnectRoute(val reconnect: Boolean = false) : NavKey

@Serializable
private data object PairingRoute : NavKey

@Serializable
private data object DownloadsRoute : NavKey

@Composable
private fun CarSettingsNavigation(onClose: () -> Unit) {
    val backStack = rememberNavBackStack(CarHomeRoute)
    val context = LocalContext.current
    // Without a browser that returns the sign-in itself (Auth Tab), OpenID can't finish in the car (decision A2).
    val openIdAvailable = remember { authTabBrowser(context) != null }
    NavDisplay(
        backStack = backStack,
        onBack = { if (backStack.size > 1) backStack.removeLastOrNull() else onClose() },
        entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
        entryProvider = entryProvider {
            entry<CarHomeRoute> {
                CarSettingsScreen(
                    onClose = onClose,
                    onAddServer = { backStack.add(AddServerRoute) },
                    onEditServer = { backStack.add(EditServerRoute(it)) },
                    onAddAudiobookshelf = { backStack.add(AudiobookshelfRoute(null)) },
                    onEditAudiobookshelf = { backStack.add(AudiobookshelfRoute(it)) },
                    onAddWebDavBooks = { backStack.add(WebDavBooksRoute(null)) },
                    onEditWebDavBooks = { backStack.add(WebDavBooksRoute(it)) },
                    onOpenDeviceSync = { backStack.add(DeviceSyncRoute) },
                    onPairWithPhone = { backStack.add(PairingRoute) },
                    onOpenDownloads = { backStack.add(DownloadsRoute) },
                )
            }
            entry<DownloadsRoute> { route ->
                CarDownloadsScreen(onBack = { backStack.pop(route) })
            }
            entry<PairingRoute> { route ->
                CarPairingScreen(onBack = { backStack.pop(route) }, onOpenDeviceSync = { backStack.add(DeviceSyncRoute) })
            }
            entry<DeviceSyncRoute> { route ->
                DeviceSyncScreen(
                    onBack = { backStack.pop(route) },
                    onConnect = { backStack.add(GpodderConnectRoute()) },
                    onReconnect = { backStack.add(GpodderConnectRoute(reconnect = true)) },
                )
            }
            entry<GpodderConnectRoute> { route ->
                GpodderConnectScreen(onBack = { backStack.pop(route) }, onDone = { backStack.pop(route) }, reconnect = route.reconnect)
            }
            entry<AddServerRoute> { route ->
                ServerFormScreen(
                    sourceId = null,
                    onDone = { backStack.pop(route) },
                    onAlreadySetUp = { backStack.replaceTop(route, EditServerRoute(it, alreadySetUp = true)) },
                )
            }
            entry<EditServerRoute> { route ->
                ServerFormScreen(sourceId = route.sourceId, onDone = { backStack.pop(route) }, alreadySetUp = route.alreadySetUp)
            }
            entry<AudiobookshelfRoute> { route ->
                AudiobookshelfFormScreen(serverId = route.serverId, onDone = { backStack.pop(route) }, openIdAvailable = openIdAvailable)
            }
            entry<WebDavBooksRoute> { route ->
                WebDavBookFormScreen(serverId = route.serverId, onDone = { backStack.pop(route) })
            }
        },
    )
}

/** Leaves [route] if it is still on top; a second "done" of the same form (saved, then removed) changes nothing. */
private fun NavBackStack<NavKey>.pop(route: NavKey) {
    if (lastOrNull() == route && size > 1) removeAt(lastIndex)
}

private fun NavBackStack<NavKey>.replaceTop(route: NavKey, next: NavKey) {
    if (lastOrNull() == route) set(lastIndex, next)
}
