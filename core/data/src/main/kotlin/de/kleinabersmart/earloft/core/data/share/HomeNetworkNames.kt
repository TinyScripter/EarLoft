package de.kleinabersmart.earloft.core.data.share

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Names on the internet that lead to the home network ([ShareLinks.leadsToHomeNetwork]): a home server under a public name is blocked
 * by Android 17 without the permission just like a private address, but its text doesn't tell. The checks of the phone's screens run
 * while composing, so they ask this cache ([isHomeNetwork]); [learn] fills it in the background. Process-wide; a name is looked up
 * again after [TTL_MS]. A name that doesn't resolve counts as on the internet (review6 9.9, XN13 on the phone).
 */
object HomeNetworkNames {
    private class Entry(val home: Boolean, val at: Long)

    private val hosts = ConcurrentHashMap<String, Entry>()
    private val learned = MutableStateFlow(0)

    /** Changes whenever what [isHomeNetwork] says about a name changed: screens read it to check again. */
    val changes: StateFlow<Int> = learned.asStateFlow()

    /** [ShareLinks.isHomeNetworkAddress], or a name that [learn] found to lead to the home network. */
    fun isHomeNetwork(url: String): Boolean {
        if (ShareLinks.isHomeNetworkAddress(url)) return true
        val host = hostOf(url) ?: return false
        return hosts[host]?.home == true
    }

    /** Looks up the names of [urls] that aren't known (or not for [TTL_MS]); addresses and names of the home network need none. */
    suspend fun learn(
        urls: Collection<String>,
        now: Long = SystemClock.elapsedRealtime(),
        resolve: suspend (host: String) -> List<String> = ::systemResolve,
    ) {
        for (url in urls) {
            if (ShareLinks.isHomeNetworkAddress(url)) continue
            val host = hostOf(url) ?: continue
            val known = hosts[host]
            if (known != null && now - known.at < TTL_MS) continue
            val home = ShareLinks.leadsToHomeNetwork(url, resolve)
            hosts[host] = Entry(home, now)
            if (known?.home != home && (home || known != null)) learned.update { it + 1 }
        }
    }

    /** For tests. */
    internal fun clear() {
        hosts.clear()
    }

    private fun hostOf(url: String): String? = url.trim().toHttpUrlOrNull()?.host?.lowercase()

    private suspend fun systemResolve(host: String): List<String> = withContext(Dispatchers.IO) {
        try {
            InetAddress.getAllByName(host).mapNotNull { it.hostAddress }
        } catch (e: IOException) {
            Log.i(TAG, "Could not resolve a server name: ${e.javaClass.simpleName}")
            emptyList()
        } catch (e: SecurityException) {
            Log.i(TAG, "Could not resolve a server name: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    private const val TAG = "HomeNetworkNames"
    const val TTL_MS = 10 * 60_000L
}
