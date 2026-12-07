package de.kleinabersmart.earloft.core.data.source

import android.util.Log
import de.kleinabersmart.earloft.core.data.repository.PlexSignIn
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.plex.PlexDataSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** A server whose stored address doesn't answer may have another one that does (Plex, concept 16). */
interface ServerAddressRecovery {
    /** The source at its new address (stored), or `null` if the address stays. */
    suspend fun recover(source: MusicDataSource): MusicDataSource?

    object None : ServerAddressRecovery {
        override suspend fun recover(source: MusicDataSource): MusicDataSource? = null
    }
}

/**
 * A Plex server has several addresses (home network, from outside, relay); the sign-in chose the first that answered. Away from home
 * that one may not answer anymore: then the first current address that does replaces it ([PlexSignIn.newAddress]). `sourceId` and all
 * cache keys stay; only the stored address and the registries change.
 */
@Singleton
class PlexAddresses @Inject constructor(
    private val sourceDao: SourceDao,
    private val registry: DataSourceRegistry,
    private val signIn: PlexSignIn,
) : ServerAddressRecovery {

    private val mutex = Mutex()

    override suspend fun recover(source: MusicDataSource): MusicDataSource? {
        val server = (source as? PlexDataSource)?.server ?: return null
        val address = mutex.withLock {
            // Another sync (or the user) may have changed it meanwhile: then that one is tried.
            if (sourceDao.get(server.sourceId)?.baseUrl != server.baseUrl.toString()) return@withLock null
            signIn.newAddress(server)?.also { sourceDao.setBaseUrl(server.sourceId, it.toString()) }
        }
        if (address != null) {
            Log.i(TAG, "${server.sourceId}: ${server.baseUrl.host} doesn't answer, now ${address.host}")
            registry.reload()
        }
        return registry[server.sourceId]?.takeIf { (it as? PlexDataSource)?.server?.baseUrl != server.baseUrl }
    }

    private companion object {
        const val TAG = "PlexAddresses"
    }
}
