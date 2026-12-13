package de.kleinabersmart.earloft.core.network.subsonic

import de.kleinabersmart.earloft.core.network.bestFor
import okhttp3.HttpUrl
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Known servers, so that [SubsonicAuthInterceptor] can also authenticate requests that do not
 * come from [SubsonicApi] (Media3 streams, covers).
 */
@Singleton
class SubsonicServerRegistry @Inject constructor() {

    @Volatile
    private var servers: Map<String, SubsonicServer> = emptyMap()

    fun replaceAll(newServers: Collection<SubsonicServer>) {
        servers = newServers.associateBy { it.sourceId }
    }

    fun register(server: SubsonicServer) {
        servers = servers + (server.sourceId to server)
    }

    fun unregister(sourceId: String) {
        servers = servers - sourceId
    }

    operator fun get(sourceId: String): SubsonicServer? = servers[sourceId]

    /** The [account] the request names ([de.kleinabersmart.earloft.core.network.AccountTag]) if it owns [url], otherwise by address. */
    fun forUrl(url: HttpUrl, account: String? = null): SubsonicServer? =
        account?.let(servers::get)?.takeIf { it.owns(url) }
            ?: servers.values.filter { it.owns(url) }.bestFor(url, SubsonicServer::baseUrl) { it.baseUrl.encodedPath.length }

    /** The base addresses of all known servers, so another server's interceptor can leave their paths alone (review G35). */
    fun baseUrls(): List<HttpUrl> = servers.values.map { it.baseUrl }
}
