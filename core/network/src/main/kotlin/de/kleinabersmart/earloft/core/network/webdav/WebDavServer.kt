package de.kleinabersmart.earloft.core.network.webdav

import de.kleinabersmart.earloft.core.network.forAccount
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A folder on a WebDAV server (`datasource_webdav_plex.md` 3.1): [baseUrl] is the folder itself and always ends with `/`. Only HTTP
 * Basic; the password goes with every request, so it is stored in plain text in the secret store like a Subsonic password.
 */
data class WebDavServer(
    val sourceId: String,
    val baseUrl: HttpUrl,
    val username: String,
    val password: String,
) {
    override fun toString() = "WebDavServer($sourceId, $baseUrl, $username)"

    internal val authorization: String get() = Credentials.basic(username, password, Charsets.UTF_8)

    /**
     * Everything below the folder at exactly this scheme, host and port. Narrower than the other servers: a share often lies at
     * the root of its server (copyparty, rclone, NAS), and with the HTTP → HTTPS leeway every HTTPS request to the host would carry
     * its password, to a Navidrome or a feed on the same machine too. The connection test stores the address the share answers at
     * ([DavProbe.baseUrl]), so its own requests don't need the leeway; [WebDavClient]'s requests follow redirects with their tag.
     */
    fun owns(url: HttpUrl): Boolean =
        url.scheme == baseUrl.scheme && url.host == baseUrl.host && url.port == baseUrl.port &&
            url.encodedPath.startsWith(baseUrl.encodedPath)

    /** The address of [relativePath] (a file's `remoteId`, decoded, segments separated by `/`); every segment is encoded on its own. */
    fun fileUrl(relativePath: String): HttpUrl =
        // The base ends with an empty segment; OkHttp puts the first added segment in its place.
        baseUrl.newBuilder().apply { relativePath.split('/').forEach { addPathSegment(it) } }.build()

    /**
     * [fileUrl] for loading without the request tag (Media3, tag reading, downloads): it names this share ([forAccount]), so that two
     * users of one folder each sign in as themselves. Never stored, only loaded through our own client.
     */
    fun loadUrl(relativePath: String): HttpUrl = fileUrl(relativePath).forAccount(sourceId)

    companion object {
        /**
         * Adds `https://`, strips credentials, query and fragment and ensures the closing `/` of a folder. The path stays as typed
         * (Nextcloud: `/remote.php/dav/files/<user>/Music/`). `null` for invalid input.
         */
        fun normalizeBaseUrl(input: String): HttpUrl? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null
            val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
            val url = withScheme.toHttpUrlOrNull()?.takeIf { it.host.isNotEmpty() } ?: return null
            if (url.scheme != "http" && url.scheme != "https") return null
            val builder = url.newBuilder().username("").password("").query(null).fragment(null)
            if (!url.encodedPath.endsWith("/")) builder.addPathSegment("")
            return builder.build()
        }
    }
}

/**
 * Known file shares, so that [WebDavAuthInterceptor] also signs in requests that don't come from [WebDavClient] (Media3 streams,
 * tag reading, downloads, cover pictures). The music shares and the audiobook shares are kept by their owners each as a [Group].
 */
@Singleton
class WebDavServerRegistry @Inject constructor() {

    /** Who keeps a set of shares: they replace only their own. */
    enum class Group { MUSIC, BOOKS }

    @Volatile
    private var groups: Map<Group, Map<String, WebDavServer>> = emptyMap()

    @Volatile
    private var servers: Map<String, WebDavServer> = emptyMap()

    @Synchronized
    fun replaceAll(newServers: Collection<WebDavServer>, group: Group = Group.MUSIC) {
        groups = groups + (group to newServers.associateBy { it.sourceId })
        servers = groups.values.fold(emptyMap()) { all, some -> all + some }
    }

    operator fun get(sourceId: String): WebDavServer? = servers[sourceId]

    /**
     * The [account] the request names ([de.kleinabersmart.earloft.core.network.AccountTag]) if it owns [url] (two users of one folder
     * may see different files); otherwise with nested folders the deepest one.
     */
    fun forUrl(url: HttpUrl, account: String? = null): WebDavServer? =
        account?.let(servers::get)?.takeIf { it.owns(url) }
            ?: servers.values.filter { it.owns(url) }.maxByOrNull { it.baseUrl.encodedPath.length }

    /** The folders of all shares, so another server's interceptor leaves them alone (review G35). */
    fun baseUrls(): List<HttpUrl> = servers.values.map { it.baseUrl }
}
