package de.kleinabersmart.earloft.core.network.audiobookshelf

import dagger.Lazy
import de.kleinabersmart.earloft.core.network.account
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import javax.inject.Inject

/** Refreshes expired access tokens of servers signed in via OpenID (concept 12.11). */
interface AbsTokenRefresher {
    /**
     * Blocks until it's clear what a request rejected with [rejected] should be retried with: the already refreshed or
     * a freshly refreshed access token. `null`: don't retry (API key, no refresh token, foreign token, refresh token rejected).
     * @throws java.io.IOException if the server couldn't be asked right now (network, server error): the request then fails as a
     * network error, not as a rejected login, and is retried later (review4 T29).
     */
    fun renewBlocking(serverId: String, rejected: String): String?
}

/**
 * Retries a request to an Audiobookshelf server rejected with 401 once with a refreshed access token. Applies to all
 * requests of the shared client: API, covers and streams.
 */
class AbsTokenAuthenticator @Inject constructor(
    private val registry: AbsServerRegistry,
    // Lazy: the refresh itself needs the client this authenticator is part of.
    private val refresher: Lazy<AbsTokenRefresher>,
) : Authenticator {

    override fun authenticate(route: Route?, response: Response): Request? {
        if (generateSequence(response.priorResponse) { it.priorResponse }.any { it.code == 401 }) return null
        val request = response.request
        // The tag of the account survives up to here: the token of the account that was rejected is renewed.
        val server = registry.forUrl(request.url, request.account) ?: return null
        val rejected = request.header("Authorization")?.removePrefix("Bearer ")
            // Streams, downloads and covers: the token [AbsAuthInterceptor] sent (review H3).
            ?: request.tag(AbsSentToken::class.java)?.token
            ?: return null
        val token = try {
            refresher.get().renewBlocking(server.serverId, rejected)
        } catch (e: AbsTokenRenewalFailed) {
            throw e
        } catch (e: IOException) {
            throw AbsTokenRenewalFailed(e)
        } ?: return null
        return request.newBuilder().header("Authorization", "Bearer $token").build()
    }
}

/**
 * The server rejected a request (401) and the token could not be renewed right now (network, server error). Still a network error
 * (review4 T29), but the server did answer: an upload whose bytes were all sent was rejected, not left unconfirmed (8.6 Y14).
 */
class AbsTokenRenewalFailed(cause: IOException) : IOException("Rejected, and the token could not be renewed", cause)
