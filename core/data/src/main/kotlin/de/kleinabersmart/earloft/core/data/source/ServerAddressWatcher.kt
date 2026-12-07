package de.kleinabersmart.earloft.core.data.source

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

/**
 * Checks the servers' addresses when the device changes networks (Wi-Fi to mobile data and back, concept 16): back to the address at
 * home, or a new one if the stored one no longer answers ([ServerAddressRecovery]). Otherwise the first song after leaving home
 * would wait for that search (a server's stream first has to time out at the old address).
 */
@Singleton
class ServerAddressWatcher internal constructor(
    private val servers: suspend () -> List<MusicDataSource>,
    private val recovery: ServerAddressRecovery,
    private val networkChanges: () -> Flow<Any>,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        registry: DataSourceRegistry,
        recovery: ServerAddressRecovery,
    ) : this(registry::servers, recovery, { defaultNetworkChanges(context) })

    fun start(scope: CoroutineScope) {
        scope.launch { follow(networkChanges()) }
    }

    /** Each change after the first (the network at the start: the syncs when the app is opened check it). */
    internal suspend fun follow(changes: Flow<Any>) {
        changes.distinctUntilChanged().drop(1).collectLatest {
            // A new network needs a moment until it carries traffic (DNS, captive portal check).
            delay(SETTLE)
            servers().forEach { check(it) }
        }
    }

    private suspend fun check(source: MusicDataSource) {
        try {
            recovery.returnHome(source) ?: recovery.recover(source)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Address of ${source.sourceId} not checked", e)
        }
    }

    internal companion object {
        private const val TAG = "ServerAddressWatcher"
        val SETTLE = 2.seconds

        /** The device's default network, once at the start and on every change; nothing while there is none. */
        private fun defaultNetworkChanges(context: Context): Flow<Any> = callbackFlow {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            if (manager == null) {
                awaitClose()
                return@callbackFlow
            }
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    trySend(network)
                }
            }
            manager.registerDefaultNetworkCallback(callback)
            awaitClose { manager.unregisterNetworkCallback(callback) }
        }
    }
}
