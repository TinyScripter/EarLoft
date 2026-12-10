package de.kleinabersmart.earloft.core.network.webdav

import de.kleinabersmart.earloft.core.network.acceptsCredentialsOf
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsServerRegistry
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinServerRegistry
import de.kleinabersmart.earloft.core.network.plex.PlexServerRegistry
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicServerRegistry
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject

/**
 * Sets `Authorization: Basic …` for requests into a known file share (`datasource_webdav_plex.md` 3.2).
 *
 * A *network* interceptor like the other servers' ones: stream, download and cover URLs contain no credentials, cache keys stay
 * stable, and an authorization a request already carries (Jellyfin, Audiobookshelf, a protected feed on the same host) stays
 * untouched. The share comes from the request tag [WebDavServer] (set by [WebDavClient]; after a redirect only on the same host,
 * HTTP → HTTPS allowed) or from the [WebDavServerRegistry] (only exactly the share's scheme, host and port, [WebDavServer.owns]).
 * Below a share's folder, another signed-in server whose base lies deeper keeps its requests to itself: the share's password must
 * not go to it (review G35).
 */
class WebDavAuthInterceptor @Inject constructor(
    private val registry: WebDavServerRegistry,
    private val subsonic: SubsonicServerRegistry,
    private val jellyfin: JellyfinServerRegistry,
    private val abs: AbsServerRegistry,
    private val plex: PlexServerRegistry,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.header(AUTHORIZATION) != null) return chain.proceed(original)
        val server = original.tag(WebDavServer::class.java)?.takeIf { original.url.acceptsCredentialsOf(it.baseUrl) }
            ?: registry.forUrl(original.url)?.takeUnless { inOtherServer(original.url, it) }
            ?: return chain.proceed(original)
        val authorized = original.newBuilder().header(AUTHORIZATION, server.authorization).build()
        return chain.proceed(authorized).newBuilder().request(original).build()
    }

    private fun inOtherServer(url: HttpUrl, server: WebDavServer): Boolean {
        val depth = server.baseUrl.encodedPath.length
        return sequenceOf(subsonic.baseUrls(), jellyfin.baseUrls(), abs.baseUrls(), plex.baseUrls()).flatten().any { base ->
            base.encodedPath.length > depth && url.acceptsCredentialsOf(base) && url.encodedPath.startsWith(base.encodedPath)
        }
    }

    private companion object {
        const val AUTHORIZATION = "Authorization"
    }
}
