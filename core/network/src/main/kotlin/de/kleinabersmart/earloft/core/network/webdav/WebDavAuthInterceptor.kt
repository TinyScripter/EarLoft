package de.kleinabersmart.earloft.core.network.webdav

import de.kleinabersmart.earloft.core.network.acceptsCredentialsOf
import de.kleinabersmart.earloft.core.network.account
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsServerRegistry
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinServerRegistry
import de.kleinabersmart.earloft.core.network.plex.PlexServerRegistry
import de.kleinabersmart.earloft.core.network.podcast.FeedAuth
import de.kleinabersmart.earloft.core.network.podcast.FeedAuthRegistry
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
 * not go to it (review G35). Likewise a protected feed: its fetch (tag [FeedAuth]) and the files in its folder, if that lies deeper
 * ([FeedAuthRegistry]), keep the feed's own credentials, which the feed's interceptor only sets after this one.
 */
class WebDavAuthInterceptor @Inject constructor(
    private val registry: WebDavServerRegistry,
    private val subsonic: SubsonicServerRegistry,
    private val jellyfin: JellyfinServerRegistry,
    private val abs: AbsServerRegistry,
    private val plex: PlexServerRegistry,
    private val feedAuth: FeedAuthRegistry,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.header(AUTHORIZATION) != null) return chain.proceed(original)
        val tagged = original.tag(WebDavServer::class.java)?.takeIf { original.url.acceptsCredentialsOf(it.baseUrl) }
        if (tagged == null && original.tag(FeedAuth::class.java) != null) return chain.proceed(original)
        val server = tagged
            ?: registry.forUrl(original.url, original.account)?.takeUnless { inProtectedFeedFolder(original.url, it) || inOtherServer(original.url, it) }
            ?: return chain.proceed(original)
        val authorized = original.newBuilder().header(AUTHORIZATION, server.authorization).build()
        return chain.proceed(authorized).newBuilder().request(original).build()
    }

    /** Whether [url] lies in the folder of a protected feed that is deeper than the folder of [server]. */
    private fun inProtectedFeedFolder(url: HttpUrl, server: WebDavServer): Boolean {
        val feed = feedAuth.forUrl(url) ?: return false
        val folder = feed.scope.pathSegments.dropLast(1)
        val base = server.baseUrl.pathSegments.filter { it.isNotEmpty() }
        return folder.size > base.size && url.pathSegments.take(folder.size) == folder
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
