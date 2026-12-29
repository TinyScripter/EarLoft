package de.kleinabersmart.earloft.core.network.plex

import de.kleinabersmart.earloft.core.network.acceptsCredentialsOf
import de.kleinabersmart.earloft.core.network.account
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsServerRegistry
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinServerRegistry
import de.kleinabersmart.earloft.core.network.podcast.FeedAuth
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicServerRegistry
import de.kleinabersmart.earloft.core.network.webdav.WebDavServerRegistry
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject

/**
 * Sets `X-Plex-Token` and the `X-Plex-*` client headers for requests to known Plex servers (concept 16).
 *
 * Registered as a *network* interceptor like the Jellyfin one: stream, download and cover URLs contain no token, cache keys stay
 * stable. The server comes from the request tag [PlexServer] (set by [PlexApi], after a redirect only to the same host) or from
 * the [PlexServerRegistry], in both cases only on its host and port ([PlexServer.owns]). A request that already names a token (cast
 * URLs, the token check while signing in) or carries another sign-in (`Authorization`) stays as it is. Another signed-in server
 * below a Plex base, e.g. a Navidrome at `/navidrome/` behind the same reverse proxy, gets no Plex token (review9 R9-1, as G35 for
 * Jellyfin).
 */
class PlexAuthInterceptor @Inject constructor(
    private val registry: PlexServerRegistry,
    private val clientInfo: PlexClientInfo,
    private val subsonic: SubsonicServerRegistry,
    private val abs: AbsServerRegistry,
    private val jellyfin: JellyfinServerRegistry,
    private val webDav: WebDavServerRegistry,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.header(TOKEN) != null || original.url.queryParameter(TOKEN) != null) return chain.proceed(original)
        if (original.header(AUTHORIZATION) != null) return chain.proceed(original)
        val tagged = original.tag(PlexServer::class.java)?.takeIf { it.owns(original.url) }
        if (tagged == null && original.tag(FeedAuth::class.java) != null) return chain.proceed(original)
        val server = tagged
            ?: registry.forUrl(original.url, original.account)?.takeUnless { inOtherServer(original.url, it) }
            ?: return chain.proceed(original)
        val authorized = clientInfo.applyTo(original.newBuilder(), server.clientId).header(TOKEN, server.token).build()
        return chain.proceed(authorized).newBuilder().request(original).build()
    }

    /**
     * Whether [url] lies below another signed-in server (Navidrome, Audiobookshelf, Jellyfin, a file share) whose base path is deeper than
     * that of [server]: everything below a Plex base belongs to it, except what is visibly someone else's.
     */
    private fun inOtherServer(url: HttpUrl, server: PlexServer): Boolean {
        val depth = server.baseUrl.encodedPath.length
        return sequenceOf(subsonic.baseUrls(), abs.baseUrls(), jellyfin.baseUrls(), webDav.baseUrls()).flatten().any { base ->
            base.encodedPath.length > depth && url.acceptsCredentialsOf(base) && url.encodedPath.startsWith(base.encodedPath)
        }
    }

    internal companion object {
        const val TOKEN = "X-Plex-Token"
        const val AUTHORIZATION = "Authorization"
    }
}

/**
 * Sends the same request to `…/decision` before every conversion ([PlexApi.transcodeUrl]) starts, as Plex' own clients do. On PMS
 * 1.43.6 the start also works without it as long as the profile is in the URL (measured 2026-12-07; the 400 of the spike came from a
 * start without profile), and cast receivers fetch the start URL alone. One exception (measured 2026-12-29): without a decision Plex
 * answers 400 when the song it converted last is requested under another session. A failed decision is the more telling answer.
 * This *application* interceptor lets the player and the downloader get by with a plain URL like for the other servers. The
 * decision goes through the network interceptors and thus gets the token.
 */
class PlexTranscodeInterceptor @Inject constructor(
    private val registry: PlexServerRegistry,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!isTranscodeStart(request.url)) return chain.proceed(request)
        val known = request.tag(PlexServer::class.java) != null || registry.forUrl(request.url) != null ||
            request.url.queryParameter(PlexAuthInterceptor.TOKEN) != null
        if (!known) return chain.proceed(request)
        val decisionUrl = request.url.newBuilder().setPathSegment(request.url.pathSize - 1, "decision").build()
        val decision = chain.proceed(request.newBuilder().url(decisionUrl).get().build())
        // A failed decision is the more telling answer (e.g. 401); the start would only say 400.
        if (!decision.isSuccessful) return decision
        decision.close()
        return chain.proceed(request)
    }

    private companion object {
        /** `/{music|audio}/:/transcode/universal/start.{ext}`. */
        fun isTranscodeStart(url: HttpUrl): Boolean {
            val segments = url.pathSegments
            return segments.size >= 4 &&
                segments.last().startsWith("start.") &&
                segments[segments.size - 2] == "universal" &&
                segments[segments.size - 3] == "transcode" &&
                segments[segments.size - 4] == ":"
        }
    }
}
