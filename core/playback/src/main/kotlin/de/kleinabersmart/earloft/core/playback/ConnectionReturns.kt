package de.kleinabersmart.earloft.core.playback

import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/**
 * Emits when the device has a connection again: another default network than at the start, or the same one has internet again (mobile
 * data often stays "connected" in a dead zone). Nothing for the network that is there when the collection starts.
 */
internal fun connectionReturns(context: Context): Flow<Unit> = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    if (manager == null) {
        awaitClose()
        return@callbackFlow
    }
    val atStart = manager.activeNetwork
    val callback = object : ConnectivityManager.NetworkCallback() {
        private var network: Network? = atStart
        private var validated = manager.getNetworkCapabilities(atStart)?.isValidated == true

        override fun onAvailable(network: Network) {
            if (network == this.network) return
            this.network = network
            validated = false
            trySend(Unit)
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val now = networkCapabilities.isValidated
            if (now && !validated) trySend(Unit)
            validated = now
        }

        override fun onLost(network: Network) {
            this.network = null
            validated = false
        }
    }
    manager.registerDefaultNetworkCallback(callback)
    awaitClose { manager.unregisterNetworkCallback(callback) }
}.conflate()

private val NetworkCapabilities.isValidated: Boolean get() = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

/** Whether nobody else uses the speaker or headphones: no other app plays, and there is no call. */
internal fun isAudioFree(context: Context): Boolean {
    val manager = context.getSystemService(AudioManager::class.java) ?: return true
    return !manager.isMusicActive && manager.mode == AudioManager.MODE_NORMAL
}
