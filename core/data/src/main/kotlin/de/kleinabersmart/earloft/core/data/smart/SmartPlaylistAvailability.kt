package de.kleinabersmart.earloft.core.data.smart

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.repository.countsAsWifi
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** The kind of network the device is on right now. */
enum class NetworkKind {
    NONE,

    /** Unmetered, or any network on a device without mobile data (`countsAsWifi`). */
    WIFI,
    MOBILE,
}

/**
 * Which songs a smart playlist lists right now (decision E4, `music_additions.md` 5): on Wi-Fi those on the device (local file or
 * finished download) and those of the servers that answer; over mobile data the same if the user switched it on
 * ([LibrarySettings.smartPlaylistsOverMobileData]), otherwise only those on the device; without a network only those on the device.
 *
 * As a set of reachable server IDs for `SmartPlaylistQueryBuilder`: `null` = no restriction (every enabled server answers).
 */
@Singleton
open class SmartPlaylistAvailability @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val librarySettings: LibrarySettings,
    private val sourceDao: SourceDao,
    private val reachability: ServerReachability,
) {
    /** Follows network changes, the setting and the servers; probes again every [RECHECK_MS] while a server is missing. */
    @OptIn(ExperimentalCoroutinesApi::class)
    open fun reachableSources(): Flow<Set<String>?> =
        combine(network(), librarySettings.smartPlaylistsOverMobileData, sourceDao.observeServers()) { network, mobile, servers ->
            Triple(network, mobile, servers.filter { it.enabled })
        }.distinctUntilChanged().transformLatest { (network, mobile, servers) ->
            reachability.forget()
            while (true) {
                val sources = availableSources(network, mobile, servers.map { it.sourceId }.toSet()) {
                    reachability.answers(servers, currentNetworkHandle())
                }
                emit(sources)
                if (sources == null || network == NetworkKind.NONE || (network == NetworkKind.MOBILE && !mobile)) break
                delay(RECHECK_MS)
                reachability.forget()
            }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)

    /**
     * Once, for playing, counting or Android Auto. Nothing may be collecting [reachableSources] then (in the car, the app's pages
     * are closed), so the answers it reuses are only those of the same network and at most [ServerReachability.MAX_AGE_MS] old.
     */
    open suspend fun current(): Set<String>? {
        val servers = sourceDao.getServers().filter { it.enabled }
        return availableSources(currentNetwork(), librarySettings.smartPlaylistsOverMobileData.first(), servers.map { it.sourceId }.toSet()) {
            reachability.answers(servers, currentNetworkHandle())
        }
    }

    /** Identifies the network the device is on, so an answer from another one (home Wi-Fi vs. on the road) isn't reused. */
    private fun currentNetworkHandle(): Long =
        context.getSystemService(ConnectivityManager::class.java)?.activeNetwork?.networkHandle ?: ServerReachability.NO_NETWORK

    private fun network(): Flow<NetworkKind> = callbackFlow {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        if (manager == null) {
            trySend(NetworkKind.NONE)
            awaitClose()
            return@callbackFlow
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(kindOf(capabilities))
            }

            override fun onLost(network: Network) {
                trySend(NetworkKind.NONE)
            }
        }
        trySend(currentNetwork())
        manager.registerDefaultNetworkCallback(callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    private fun currentNetwork(): NetworkKind {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return NetworkKind.NONE
        val capabilities = manager.activeNetwork?.let { manager.getNetworkCapabilities(it) } ?: return NetworkKind.NONE
        return kindOf(capabilities)
    }

    private fun kindOf(capabilities: NetworkCapabilities): NetworkKind = when {
        !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> NetworkKind.NONE
        context.countsAsWifi(capabilities) -> NetworkKind.WIFI
        else -> NetworkKind.MOBILE
    }

    private companion object {
        const val RECHECK_MS = ServerReachability.MAX_AGE_MS
    }
}

/**
 * The decision of [SmartPlaylistAvailability]: [servers] are the enabled ones, [reachable] probes them (only called when streaming
 * is allowed). `null` if all of them answer.
 */
internal suspend fun availableSources(
    network: NetworkKind,
    overMobileData: Boolean,
    servers: Set<String>,
    reachable: suspend () -> Set<String>,
): Set<String>? = when {
    network == NetworkKind.NONE -> emptySet()
    network == NetworkKind.MOBILE && !overMobileData -> emptySet()
    servers.isEmpty() -> null
    else -> (reachable() intersect servers).takeIf { it != servers }
}

/**
 * Whether a music server answers right now: any HTTP answer at its address within [PROBE_TIMEOUT_S] counts, even an error. Its own
 * client without interceptors, so no credentials go along. An answer is reused only on the same network and for at most
 * [MAX_AGE_MS], or until [forget] (a network change or the next check).
 */
@Singleton
open class ServerReachability internal constructor(private val now: () -> Long) {
    @Inject constructor() : this(SystemClock::elapsedRealtime)

    private class Answer(val answered: Boolean, val network: Long, val at: Long)

    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(PROBE_TIMEOUT_S, TimeUnit.SECONDS)
            .build()
    }

    private val known = ConcurrentHashMap<String, Answer>()

    fun forget() = known.clear()

    /** The IDs of the [servers] that answer on [network] (`Network.networkHandle`), probed in parallel. */
    suspend fun answers(servers: List<SourceEntity>, network: Long): Set<String> = coroutineScope {
        servers.map { server -> async { server.sourceId.takeIf { answers(server, network) } } }.awaitAll().filterNotNull().toSet()
    }

    private suspend fun answers(server: SourceEntity, network: Long): Boolean {
        known[server.sourceId]?.takeIf { it.network == network && now() - it.at < MAX_AGE_MS }?.let { return it.answered }
        return probe(server).also { known[server.sourceId] = Answer(it, network, now()) }
    }

    internal open suspend fun probe(server: SourceEntity): Boolean = withContext(Dispatchers.IO) {
        val url = server.baseUrl?.toHttpUrlOrNull() ?: return@withContext false
        try {
            client.newCall(Request.Builder().url(url).head().build()).execute().use { true }
        } catch (e: IOException) {
            Log.i(TAG, "Server ${server.sourceId} does not answer: ${e.javaClass.simpleName}")
            false
        }
    }

    companion object {
        /** As long as the check of an open page waits before probing a missing server again. */
        const val MAX_AGE_MS = 2 * 60_000L
        const val NO_NETWORK = 0L
        private const val TAG = "ServerReachability"
        private const val PROBE_TIMEOUT_S = 4L
    }
}
