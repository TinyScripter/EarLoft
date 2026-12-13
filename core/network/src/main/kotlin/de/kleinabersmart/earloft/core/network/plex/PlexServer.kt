package de.kleinabersmart.earloft.core.network.plex

import de.kleinabersmart.earloft.core.network.bestFor
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinServer
import okhttp3.HttpUrl
import okhttp3.Request
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A Plex Media Server (concept 16) at the address chosen at sign-in, with a normalized base URL (always ends with `/`).
 * [token] is the server's access token (for shared servers not the account's own), [clientId] the
 * `X-Plex-Client-Identifier` this installation signed in as. [relay]: [baseUrl] is Plex' relay, which passes only transcoded streams.
 */
data class PlexServer(
    val sourceId: String,
    val baseUrl: HttpUrl,
    val token: String,
    val machineId: String,
    val clientId: String,
    val relay: Boolean = false,
) {
    override fun toString() = "PlexServer($sourceId, $baseUrl)"

    fun endpoint(path: String): HttpUrl.Builder = baseUrl.newBuilder().addPathSegments(path.trimStart('/'))

    /**
     * Everything below the base URL on the same host *and port*, also via HTTPS when the base is HTTP (never the reverse). Stricter
     * than the other servers' `acceptsCredentialsOf`: Plex serves HTTP and HTTPS on one port, so another port of the host is
     * another service (e.g. Navidrome at `https://nas/` next to Plex at `http://nas:32400/`), which must not get the token.
     */
    fun owns(url: HttpUrl): Boolean =
        url.host == baseUrl.host && url.port == baseUrl.port && (url.isHttps || !baseUrl.isHttps) &&
            url.encodedPath.startsWith(baseUrl.encodedPath)

    companion object {
        /** A separate client per server and installation, like the Jellyfin device. */
        fun newClientId(): String = "earloft-${UUID.randomUUID()}"

        /** As for Jellyfin: adds `https://`, cuts off the web UI (`/web/index.html#!/…`), ensures the trailing `/`. */
        fun normalizeBaseUrl(input: String): HttpUrl? = JellyfinServer.normalizeBaseUrl(input)
    }
}

/**
 * How the app introduces itself to plex.tv and the server (`X-Plex-*` headers). plex.tv shows product and device in the account's
 * device list; the client identifier comes per server ([PlexServer.clientId]).
 */
class PlexClientInfo(
    private val deviceName: String,
    private val version: String,
) {
    fun applyTo(builder: Request.Builder, clientId: String): Request.Builder = builder
        .header(CLIENT_IDENTIFIER, clientId)
        .header("X-Plex-Product", PRODUCT)
        .header("X-Plex-Version", version)
        .header("X-Plex-Platform", "Android")
        .header("X-Plex-Device", "Android")
        .header("X-Plex-Device-Name", ascii(deviceName))

    /** For the address of the sign-in page, which takes the product name as a parameter. */
    val product: String get() = PRODUCT

    /** OkHttp rejects non-ASCII header values; a device name with umlauts loses them instead. */
    private fun ascii(value: String): String = value.filter { it.code in 0x20..0x7E }.ifBlank { "Android" }

    companion object {
        const val PRODUCT = "EarLoft"
        const val CLIENT_IDENTIFIER = "X-Plex-Client-Identifier"
    }
}

/**
 * Known servers, so that [PlexAuthInterceptor] also authenticates requests that don't come from [PlexApi] (Media3 streams,
 * downloads, covers).
 */
@Singleton
class PlexServerRegistry @Inject constructor() {

    @Volatile
    private var servers: Map<String, PlexServer> = emptyMap()

    fun replaceAll(newServers: Collection<PlexServer>) {
        servers = newServers.associateBy { it.sourceId }
    }

    operator fun get(sourceId: String): PlexServer? = servers[sourceId]

    /**
     * The [account] the request names ([de.kleinabersmart.earloft.core.network.AccountTag]) if it owns [url]; otherwise exactly this
     * scheme and port first ([bestFor]), with nested base URLs the longest one. Two users of one server (Plex Home, shared servers)
     * see different libraries.
     */
    fun forUrl(url: HttpUrl, account: String? = null): PlexServer? =
        account?.let(servers::get)?.takeIf { it.owns(url) }
            ?: servers.values.filter { it.owns(url) }.bestFor(url, PlexServer::baseUrl) { it.baseUrl.encodedPath.length }

    /** The base addresses of all known servers, so another server's interceptor can leave their paths alone (review G35). */
    fun baseUrls(): List<HttpUrl> = servers.values.map { it.baseUrl }
}
