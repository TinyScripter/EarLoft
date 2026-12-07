package de.kleinabersmart.earloft.core.data.repository

import android.util.Log
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.plex.PlexApi
import de.kleinabersmart.earloft.core.network.plex.PlexConnection
import de.kleinabersmart.earloft.core.network.plex.PlexResource
import de.kleinabersmart.earloft.core.network.plex.PlexServer
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** A started sign-in: the user confirms [code] at [signInUrl] or types it in at plex.tv/link. */
data class PlexPinRequest(val pinId: Long, val code: String, val signInUrl: String)

/** A server the account may use; [token] is its access token (for shared servers its own). */
data class PlexServerChoice(
    val name: String,
    val machineId: String,
    val owned: Boolean,
    val token: String,
    val connections: List<PlexConnection>,
) {
    override fun toString() = "PlexServerChoice($name, $machineId)"
}

/** The code expired before the user confirmed it. */
class PlexPinExpiredException : IOException("Plex sign-in code expired")

/**
 * Sign-in via plex.tv (concept 16, E9): a short code the user confirms, then the account's servers and for the chosen one an address
 * that answers. [clientId] is the `X-Plex-Client-Identifier` of the server to be (see `PlexServer.newClientId`): plex.tv lists this
 * installation under it.
 */
@Singleton
class PlexSignIn @Inject constructor(
    private val api: PlexApi,
) {
    suspend fun start(clientId: String): PlexPinRequest {
        val pin = api.createPin(clientId)
        return PlexPinRequest(pin.id, pin.code, api.signInUrl(clientId, pin.code))
    }

    /** The account token once the user has confirmed, otherwise `null`. @throws PlexPinExpiredException */
    suspend fun token(clientId: String, pinId: Long): String? =
        try {
            api.pin(clientId, pinId).authToken?.takeIf { it.isNotBlank() }
        } catch (e: HttpStatusException) {
            if (e.status == 404) throw PlexPinExpiredException() else throw e
        }

    /** The account's user name, for the server list and the watch (which needs one). */
    suspend fun username(clientId: String, accountToken: String): String? =
        api.user(clientId, accountToken).let { it.username ?: it.title }?.trim()?.takeIf { it.isNotEmpty() }

    /** Own servers first. */
    suspend fun servers(clientId: String, accountToken: String): List<PlexServerChoice> =
        api.servers(clientId, accountToken)
            .mapNotNull { it.toChoice(accountToken) }
            .sortedWith(compareByDescending<PlexServerChoice> { it.owned }.thenBy { it.name.lowercase() })

    private fun PlexResource.toChoice(accountToken: String): PlexServerChoice? {
        if (clientIdentifier.isBlank()) return null
        return PlexServerChoice(name.ifBlank { clientIdentifier }, clientIdentifier, owned, accessToken ?: accountToken, connections)
    }

    /**
     * The first address at which [choice] answers as itself (`/identity` with its machine ID). Order: on the home network via
     * `plex.direct` (valid certificate), the plain local address (plex.tv doesn't list it; routers with DNS rebind protection
     * block `plex.direct` at home), from outside, the relay last (slow, limited without Plex Pass). `null` if none answers.
     */
    suspend fun reachableAddress(choice: PlexServerChoice): HttpUrl? =
        candidates(choice.connections).firstOrNull { answersAs(it, choice.machineId) }

    /**
     * For a set-up [server] whose address doesn't answer (away from home): the first of its current addresses at plex.tv that does,
     * asked with the stored token (works for own servers, whose token is the account's). Only an address plex.tv lists for the
     * server is replaced; one typed in by hand (e.g. behind a reverse proxy) stays. `null` if the address answers, plex.tv doesn't
     * know the server or no other address answers.
     */
    suspend fun newAddress(server: PlexServer): HttpUrl? {
        if (answersAs(server.baseUrl, server.machineId)) return null
        val resource = try {
            api.servers(server.clientId, server.token).firstOrNull { it.clientIdentifier == server.machineId }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.i(TAG, "Addresses of ${server.sourceId} not available at plex.tv: ${e.message}")
            null
        } ?: return null
        if (server.baseUrl !in candidates(resource.connections)) return null
        val choice = PlexServerChoice(resource.name, server.machineId, resource.owned, server.token, resource.connections)
        return reachableAddress(choice)?.takeIf { it != server.baseUrl }
    }

    /** Whether the server [machineId] answers at [baseUrl] (`/identity`, without a token, [PROBE_TIMEOUT_MS]). */
    suspend fun answersAs(baseUrl: HttpUrl, machineId: String): Boolean =
        try {
            api.identity(baseUrl, PROBE_TIMEOUT_MS).machineIdentifier == machineId
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.i(TAG, "${baseUrl.host} doesn't answer: ${e.message}")
            false
        }

    internal companion object {
        private const val TAG = "PlexSignIn"
        const val PROBE_TIMEOUT_MS = 5_000L

        fun candidates(connections: List<PlexConnection>): List<HttpUrl> {
            val local = connections.filter { it.local && !it.relay }
            val plainLocal = local.filter { !it.ipv6 && it.address.isNotBlank() && it.port > 0 }
                .mapNotNull { "http://${it.address}:${it.port}/".toHttpUrlOrNull() }
            val remote = connections.filter { !it.local && !it.relay }
            val relay = connections.filter { it.relay }
            return (local.urls() + plainLocal + remote.urls() + relay.urls()).distinct()
        }

        private fun List<PlexConnection>.urls(): List<HttpUrl> = mapNotNull { "${it.uri.trimEnd('/')}/".toHttpUrlOrNull() }
    }
}
