package de.kleinabersmart.earloft.core.data.source

import android.util.Log
import de.kleinabersmart.earloft.core.data.repository.PlexSignIn
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.plex.PlexDataSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** A server whose stored address doesn't answer may have another one that does (Plex, concept 16). */
interface ServerAddressRecovery {
    /** The source at its new address (stored), or `null` if the address stays. */
    suspend fun recover(source: MusicDataSource): MusicDataSource?

    /**
     * After [recover]: the source back at the address it had before (stored) once that answers again, e.g. at home after the relay
     * was used away from home. `null` if the address stays.
     */
    suspend fun returnHome(source: MusicDataSource): MusicDataSource? = null

    /**
     * Without a failed request (after a network change, [ServerAddressWatcher]): back home, or a new address only if the stored one
     * doesn't answer. `null` if the address stays.
     */
    suspend fun check(source: MusicDataSource): MusicDataSource? = returnHome(source) ?: recover(source)

    object None : ServerAddressRecovery {
        override suspend fun recover(source: MusicDataSource): MusicDataSource? = null
    }
}

/**
 * A Plex server has several addresses (home network, from outside, relay); the sign-in chose the first that answered. Away from home
 * that one may not answer anymore: then the first current address that does replaces it ([PlexSignIn.newAddress]). `sourceId` and all
 * cache keys stay; only the stored address and the registries change. Asked by the sync and by the playback. plex.tv is asked with
 * the account's token: for an own server that is the server's, for a shared one the stored [DataSourceRegistry.plexAccountKey].
 *
 * The address before the first change is kept ([DataSourceRegistry.plexHomeKey]): the relay or the address from outside still answer
 * at home, so without it the app would stay with the slower one. Each sync tries it first ([returnHome]).
 */
@Singleton
class PlexAddresses @Inject constructor(
    private val sourceDao: SourceDao,
    private val registry: DataSourceRegistry,
    private val signIn: PlexSignIn,
    private val secretStore: SecretStore,
) : ServerAddressRecovery {

    private val mutex = Mutex()

    override suspend fun recover(source: MusicDataSource): MusicDataSource? {
        val server = (source as? PlexDataSource)?.server ?: return null
        val address = mutex.withLock {
            // Another sync (or the user) may have changed it meanwhile: then that one is tried.
            if (sourceDao.get(server.sourceId)?.baseUrl != server.baseUrl.toString()) return@withLock null
            val accountToken = secretStore.get(DataSourceRegistry.plexAccountKey(server.sourceId)) ?: server.token
            val homeKey = DataSourceRegistry.plexHomeKey(server.sourceId)
            // Unencrypted only if the user agreed to it for this server (its address, or the one at home, is `http://`), and then
            // only on the home network (PlexSignIn.newAddress).
            val allowPlain = !server.baseUrl.isHttps || secretStore.get(homeKey)?.toHttpUrlOrNull()?.isHttps == false
            signIn.newAddress(server, accountToken, allowPlain)?.also {
                // Moving on (e.g. from outside to the relay) keeps the first address; the relay itself is never worth returning to.
                if (!server.relay && secretStore.get(homeKey) == null) secretStore.put(homeKey, server.baseUrl.toString())
                sourceDao.setAddress(server.sourceId, it.url.toString(), PlexCapabilities.of(server.machineId, it.relay))
            }
        }
        if (address != null) {
            Log.i(TAG, "${server.sourceId}: ${server.baseUrl.host} doesn't answer, now ${address.url.host}${if (address.relay) " (relay)" else ""}")
            registry.reload()
        }
        return movedFrom(server.sourceId, server.baseUrl)
    }

    /**
     * Unlike [recover] (called after a request failed), the stored address is probed first and plex.tv only asked if it doesn't
     * answer: a network change alone sends nothing to plex.tv (privacy policy).
     */
    override suspend fun check(source: MusicDataSource): MusicDataSource? {
        returnHome(source)?.let { return it }
        val server = (source as? PlexDataSource)?.server ?: return null
        val timeoutMs = if (server.relay) PlexSignIn.RELAY_PROBE_TIMEOUT_MS else PlexSignIn.PROBE_TIMEOUT_MS
        if (signIn.answersAs(server.baseUrl, server.machineId, timeoutMs)) return null
        return recover(source)
    }

    override suspend fun returnHome(source: MusicDataSource): MusicDataSource? {
        val server = (source as? PlexDataSource)?.server ?: return null
        val homeKey = DataSourceRegistry.plexHomeKey(server.sourceId)
        val home = secretStore.get(homeKey)?.toHttpUrlOrNull() ?: return null
        if (home == server.baseUrl) {
            secretStore.remove(homeKey)
            return null
        }
        // Short: away from home every sync asks.
        if (!signIn.answersAs(home, server.machineId, HOME_PROBE_TIMEOUT_MS)) return null
        val moved = mutex.withLock {
            if (sourceDao.get(server.sourceId)?.baseUrl != server.baseUrl.toString()) return@withLock false
            sourceDao.setAddress(server.sourceId, home.toString(), PlexCapabilities.of(server.machineId))
            secretStore.remove(homeKey)
            true
        }
        if (moved) {
            Log.i(TAG, "${server.sourceId}: back at ${home.host}")
            registry.reload()
        }
        return movedFrom(server.sourceId, server.baseUrl)
    }

    private suspend fun movedFrom(sourceId: String, baseUrl: HttpUrl): MusicDataSource? =
        registry[sourceId]?.takeIf { (it as? PlexDataSource)?.server?.baseUrl != baseUrl }

    private companion object {
        const val TAG = "PlexAddresses"
        const val HOME_PROBE_TIMEOUT_MS = 2_000L
    }
}
