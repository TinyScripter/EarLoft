package de.kleinabersmart.earloft.core.data.repository

import android.util.Log
import de.kleinabersmart.earloft.core.data.share.ShareLinks
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.plex.PlexApi
import de.kleinabersmart.earloft.core.network.plex.PlexConnection
import de.kleinabersmart.earloft.core.network.plex.PlexResource
import de.kleinabersmart.earloft.core.network.plex.PlexServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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

/** An address of a Plex server; [relay]: Plex' relay, which passes only transcoded streams. */
data class PlexAddress(val url: HttpUrl, val relay: Boolean = false)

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
     * The first address at which [choice] answers as itself (`/identity` with its machine ID), see [candidates]. Unencrypted
     * (`http://`) ones only with [allowPlain]; the sign-in asks the user before using one. `null` if none answers.
     */
    suspend fun reachableAddress(choice: PlexServerChoice, allowPlain: Boolean = true): PlexAddress? = coroutineScope {
        firstAnswering(candidates(choice.connections).filter { allowPlain || it.url.isHttps }.map { it to probe(it, choice.machineId) })
    }

    /**
     * For a set-up [server] whose address doesn't answer (away from home): the first of its current addresses at plex.tv that does,
     * asked with [accountToken] (for an own server its token, for a shared one the account's – the server's token isn't valid at
     * plex.tv). Only an address from plex.tv is replaced: one it lists for the server, or one Plex issued ([isPlexIssued]) that it
     * no longer lists (new public IP, other relay). One typed in by hand (e.g. behind a reverse proxy) stays. Unencrypted addresses
     * only with [allowPlain] (the user agreed to one for this server), and only on the home network ([ShareLinks.isLocalAddress]):
     * the consent was given for the server at home, the token must not cross other networks in plain text (review8 I2).
     * `null` if the address answers, plex.tv doesn't know the server or no other address answers.
     *
     * The stored address is probed while plex.tv is asked, and the others along with it: the search takes about as long as the
     * slowest probe it has to wait for, not their sum (playback waits for it, concept 16).
     */
    suspend fun newAddress(server: PlexServer, accountToken: String = server.token, allowPlain: Boolean = true): PlexAddress? =
        coroutineScope {
            val stored = PlexAddress(server.baseUrl, server.relay)
            val storedAnswers = probe(stored, server.machineId)
            try {
                val resource = try {
                    api.servers(server.clientId, accountToken).firstOrNull { it.clientIdentifier == server.machineId }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    Log.i(TAG, "Addresses of ${server.sourceId} not available at plex.tv: ${e.message}")
                    null
                } ?: return@coroutineScope null
                val others = candidates(resource.connections)
                val fromPlex = server.relay || isPlexIssued(server.baseUrl) || others.any { it.url == server.baseUrl }
                if (!fromPlex) return@coroutineScope null
                // The stored address first: if it answers after all, it stays.
                val probes = listOf(stored to storedAnswers) + others
                    .filter { (it.url.isHttps || (allowPlain && ShareLinks.isLocalAddress(it.url))) && it.url != server.baseUrl }
                    .map { it to probe(it, server.machineId) }
                firstAnswering(probes)?.takeIf { it.url != server.baseUrl }
            } finally {
                storedAnswers.cancel()
            }
        }

    private fun CoroutineScope.probe(address: PlexAddress, machineId: String): Deferred<Boolean> =
        async { answersAs(address.url, machineId, if (address.relay) RELAY_PROBE_TIMEOUT_MS else PROBE_TIMEOUT_MS) }

    /**
     * The first address in order whose probe (all running at once) answered, once every one before it failed: the order of
     * [candidates] decides, not who answers first. The probes still running are cancelled.
     */
    private suspend fun firstAnswering(probes: List<Pair<PlexAddress, Deferred<Boolean>>>): PlexAddress? =
        try {
            probes.firstOrNull { (_, answers) -> answers.await() }?.first
        } finally {
            probes.forEach { (_, answers) -> answers.cancel() }
        }

    /** Whether the server [machineId] answers at [baseUrl] (`/identity`, without a token). */
    suspend fun answersAs(baseUrl: HttpUrl, machineId: String, timeoutMs: Long = PROBE_TIMEOUT_MS): Boolean =
        try {
            api.identity(baseUrl, timeoutMs).machineIdentifier == machineId
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.i(TAG, "${baseUrl.host} doesn't answer: ${e.message}")
            false
        }

    internal companion object {
        private const val TAG = "PlexSignIn"
        const val PROBE_TIMEOUT_MS = 5_000L

        /** The relay first sets up its way to the server: its first answer took more than 5 s at times (measured 2026-12-07). */
        const val RELAY_PROBE_TIMEOUT_MS = 15_000L

        /** `…plex.direct`: a name with the server's IP that plex.tv hands out (with a certificate); it goes stale when that IP changes. */
        fun isPlexIssued(url: HttpUrl): Boolean = url.host.endsWith(".plex.direct")

        /**
         * Addresses to try, in this order: on the home network via `plex.direct` (valid certificate); from outside (also encrypted,
         * and at home too if the router passes its own public address back in); the plain local address (unencrypted, plex.tv
         * doesn't list it, but routers with DNS rebind protection block `plex.direct` at home); the relay last (slow, limited
         * without Plex Pass, only transcoded streams).
         */
        fun candidates(connections: List<PlexConnection>): List<PlexAddress> {
            val local = connections.filter { it.local && !it.relay }
            val plainLocal = local.filter { !it.ipv6 && it.address.isNotBlank() && it.port > 0 }
                .mapNotNull { "http://${it.address}:${it.port}/".toHttpUrlOrNull() }
                .map { PlexAddress(it) }
            val remote = connections.filter { !it.local && !it.relay }
            val relay = connections.filter { it.relay }
            return (local.addresses() + remote.addresses() + plainLocal + relay.addresses(relay = true)).distinctBy { it.url }
        }

        private fun List<PlexConnection>.addresses(relay: Boolean = false): List<PlexAddress> =
            mapNotNull { "${it.uri.trimEnd('/')}/".toHttpUrlOrNull()?.let { url -> PlexAddress(url, relay) } }
    }
}
