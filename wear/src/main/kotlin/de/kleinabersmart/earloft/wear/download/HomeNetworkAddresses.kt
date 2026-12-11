package de.kleinabersmart.earloft.wear.download

import android.util.Log
import de.kleinabersmart.earloft.core.data.share.ShareLinks
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import java.io.IOException
import java.net.InetAddress
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "HomeNetworkAddresses"

/**
 * Whether addresses lead into the home network, which needs `ACCESS_LOCAL_NETWORK` from Android 17 on ([LocalNetwork]). A name
 * on the internet counts by what it resolves to ([ShareLinks.leadsToHomeNetwork]).
 */
class HomeNetworkAddresses @Inject constructor(
    private val sourceDao: SourceDao,
    private val bookDao: BookDao,
) {
    suspend fun isHomeNetwork(address: String?): Boolean =
        address != null && ShareLinks.leadsToHomeNetwork(address, ::resolve)

    /**
     * Whether a music or Audiobookshelf server or a WebDAV share with books the phone handed over is on the home network: then
     * the watch downloads from there and needs the permission before the first download (W3).
     */
    suspend fun anyServerAtHome(): Boolean =
        (sourceDao.getServers().map { it.baseUrl } + bookDao.servers().map { it.baseUrl } + bookDao.webDavServers().map { it.baseUrl })
            .any { isHomeNetwork(it) }

    /** The addresses of [host] as text; none if it does not resolve (no network, unknown name). */
    private suspend fun resolve(host: String): List<String> = withContext(Dispatchers.IO) {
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
}
