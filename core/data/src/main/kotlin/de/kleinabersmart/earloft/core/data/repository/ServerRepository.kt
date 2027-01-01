package de.kleinabersmart.earloft.core.data.repository

import android.util.Log
import androidx.room.withTransaction
import de.kleinabersmart.earloft.core.data.security.SecretNotStoredException
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.source.JellyfinSecret
import de.kleinabersmart.earloft.core.data.source.PlexCapabilities
import de.kleinabersmart.earloft.core.data.source.PlexSecret
import de.kleinabersmart.earloft.core.data.sync.LibraryChangeListener
import de.kleinabersmart.earloft.core.data.sync.LibraryRefresher
import de.kleinabersmart.earloft.core.data.sync.LongScans
import de.kleinabersmart.earloft.core.data.sync.SweepGuard
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.dao.LibraryDao
import de.kleinabersmart.earloft.core.database.dao.PlaylistDao
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.datasource.plex.PlexDataSource
import de.kleinabersmart.earloft.core.model.ServerInfo
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.ServerApiException
import de.kleinabersmart.earloft.core.network.UnexpectedResponseException
import de.kleinabersmart.earloft.core.network.keepsCredentialsOf
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinApi
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinFlavor
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinServer
import de.kleinabersmart.earloft.core.network.plex.PlexApi
import de.kleinabersmart.earloft.core.network.plex.PlexServer
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicApi
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicCredentials
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicServer
import de.kleinabersmart.earloft.core.network.webdav.WebDavClient
import de.kleinabersmart.earloft.core.network.webdav.WebDavServer
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.sync.UnreachableCause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Result of a connection test. */
sealed interface ConnectionResult {
    /** [sourceId]: only set after [ServerRepository.addServer] – the ID of the new server. */
    data class Success(val serverName: String, val serverVersion: String?, val sourceId: String? = null) : ConnectionResult
    data object InvalidUrl : ConnectionResult
    data object WrongCredentials : ConnectionResult

    /** Editing: the new address is on another host, so the stored password or sign-in doesn't go there (review J28). */
    data object CredentialsNeeded : ConnectionResult

    /** No server of the chosen type responds at this address. */
    data object UnexpectedServer : ConnectionResult

    /** [reason]: the technical text, only for details; [cause] decides what the user reads. */
    data class Unreachable(val reason: String?, val cause: UnreachableCause = UnreachableCause.OTHER) : ConnectionResult {
        constructor(e: IOException) : this(e.message, UnreachableCause.of(e))
    }

    data class ServerError(val code: Int, val message: String?) : ConnectionResult

    /** A server of this type with this address and user name exists already ([sourceId]); nothing was created (review H23). */
    data class AlreadySetUp(val sourceId: String) : ConnectionResult

    /** Plex sign-in: the server answers only unencrypted, at [url]; nothing was created until the user agrees. */
    data class PlexOnlyUnencrypted(val url: String) : ConnectionResult

    /** The connection works, but the Keystore refused to encrypt password or token; the server entry was neither created nor changed. */
    data object SecretNotStored : ConnectionResult
}

/**
 * A server for editing; password or token never leave the repository. [plexMachineId]: the Plex server a new sign-in via plex.tv must
 * find in the account (also known after a restore, which brings no token).
 */
data class EditableServer(val info: ServerInfo, val hasPassword: Boolean, val plexMachineId: String? = null)

/** Setting up, checking, editing and removing music servers (Navidrome/Subsonic, Jellyfin, Emby, Plex) and WebDAV shares. */
@Singleton
class ServerRepository @Inject constructor(
    private val database: EarLoftDatabase,
    private val sourceDao: SourceDao,
    private val libraryDao: LibraryDao,
    private val playlistDao: PlaylistDao,
    private val secretStore: SecretStore,
    private val registry: DataSourceRegistry,
    private val api: SubsonicApi,
    private val jellyfinApi: JellyfinApi,
    private val plexApi: PlexApi,
    private val plexSignIn: PlexSignIn,
    private val webDavClient: WebDavClient,
    private val refresher: LibraryRefresher,
    private val longScans: LongScans,
    private val sweepGuard: SweepGuard,
    private val changeListeners: Set<@JvmSuppressWildcards LibraryChangeListener>,
    @ApplicationScope private val applicationScope: CoroutineScope,
) {
    fun servers(): Flow<List<ServerInfo>> =
        sourceDao.observeServers().map { sources -> sources.map { it.toServerInfo() } }

    /**
     * Plex servers among [sourceIds] with a music library that replaces the files' tags with online data ("Prefer local metadata"
     * off, concept 16): their songs don't merge with the same files from other sources. Asks each server; unknown counts as no.
     */
    suspend fun plexServersReplacingTags(sourceIds: List<String>): Set<String> = coroutineScope {
        sourceIds.map { sourceId ->
            async { sourceId.takeIf { (registry[it] as? PlexDataSource)?.replacesTags() == true } }
        }.awaitAll().filterNotNull().toSet()
    }

    /** @return `null` if the server doesn't exist (anymore). */
    suspend fun editableServer(sourceId: String): EditableServer? {
        val entity = sourceDao.get(sourceId)?.takeIf { it.type.isServer } ?: return null
        val hasSecret = when (entity.type) {
            SourceType.JELLYFIN, SourceType.EMBY -> storedJellyfinSecret(sourceId) != null
            SourceType.PLEX -> storedPlexSecret(sourceId) != null
            SourceType.SUBSONIC, SourceType.WEBDAV -> storedPassword(sourceId) != null
            SourceType.LOCAL, SourceType.PHONE -> false
        }
        val machineId = if (entity.type == SourceType.PLEX) PlexCapabilities.machineId(entity.serverCapabilities) else null
        return EditableServer(entity.toServerInfo(), hasPassword = hasSecret, plexMachineId = machineId)
    }

    /**
     * Checks the connection and only creates the server on success. The first sync starts
     * immediately afterwards. For Plex this is the way with address and token ([password]); the sign-in via plex.tv goes through
     * [addPlexServer]. @return the test result.
     */
    suspend fun addServer(type: SourceType, name: String, url: String, username: String, password: String): ConnectionResult =
        storingSecrets {
            existingServer(type, url, username)?.let { return@storingSecrets ConnectionResult.AlreadySetUp(it) }
            when (type) {
                SourceType.SUBSONIC -> addSubsonicServer(name, url, username, password)
                SourceType.JELLYFIN -> addJellyfinServer(JellyfinFlavor.JELLYFIN, name, url, username, password)
                SourceType.EMBY -> addJellyfinServer(JellyfinFlavor.EMBY, name, url, username, password)
                SourceType.PLEX -> addPlexServerWithToken(name, url, password)
                SourceType.WEBDAV -> addWebDavServer(name, url, username, password)
                SourceType.LOCAL, SourceType.PHONE -> ConnectionResult.InvalidUrl
            }
        }

    /**
     * The server of [type] at [url] for [username], if set up already (address as stored, user name without regard to case,
     * as the servers sign in). Another user on the same server is a server of its own.
     */
    private suspend fun existingServer(type: SourceType, url: String, username: String): String? {
        val baseUrl = when (type) {
            SourceType.SUBSONIC -> SubsonicServer.normalizeBaseUrl(url)
            SourceType.JELLYFIN, SourceType.EMBY -> JellyfinServer.normalizeBaseUrl(url)
            SourceType.WEBDAV -> WebDavServer.normalizeBaseUrl(url)
            // Plex: the same server under another address is found by its machine ID ([existingPlexServer]).
            SourceType.PLEX, SourceType.LOCAL, SourceType.PHONE -> null
        }?.toString() ?: return null
        val user = username.trim()
        return sourceDao.observeServers().first().firstOrNull {
            it.type == type && it.baseUrl.equals(baseUrl, ignoreCase = true) && it.username.orEmpty().equals(user, ignoreCase = true)
        }?.sourceId
    }

    /**
     * Changes name, address, user or password of a server, only if the connection works with the
     * new details. The `sourceId` stays, so songs, downloads, favorites and playlists
     * are kept (and the watch doesn't have to reload anything). [newPassword] `null` = unchanged.
     *
     * A full sync follows: if the address now points to a different library, the
     * mark-and-sweep removes the old songs.
     */
    suspend fun updateServer(
        sourceId: String,
        name: String,
        url: String,
        username: String,
        newPassword: String?,
    ): ConnectionResult = storingSecrets {
        val existing = sourceDao.get(sourceId) ?: return@storingSecrets ConnectionResult.InvalidUrl
        when (existing.type) {
            SourceType.SUBSONIC -> updateSubsonicServer(existing, name, url, username, newPassword)
            SourceType.JELLYFIN -> updateJellyfinServer(JellyfinFlavor.JELLYFIN, existing, name, url, username, newPassword)
            SourceType.EMBY -> updateJellyfinServer(JellyfinFlavor.EMBY, existing, name, url, username, newPassword)
            SourceType.PLEX -> updatePlexServer(existing, name, url, newPassword)
            SourceType.WEBDAV -> updateWebDavServer(existing, name, url, username, newPassword)
            SourceType.LOCAL, SourceType.PHONE -> ConnectionResult.InvalidUrl
        }
    }

    // --- Subsonic ---

    private suspend fun testSubsonic(url: String, username: String, password: String): ConnectionResult {
        val baseUrl = SubsonicServer.normalizeBaseUrl(url) ?: return ConnectionResult.InvalidUrl
        val server = SubsonicServer(TEST_SOURCE_ID, baseUrl, SubsonicCredentials.Password(username, password))
        return try {
            val pong = api.ping(server)
            ConnectionResult.Success(
                serverName = pong.type ?: baseUrl.host,
                serverVersion = pong.serverVersion ?: pong.version,
            )
        } catch (e: IOException) {
            connectionFailure(e)
        }
    }

    private suspend fun addSubsonicServer(name: String, url: String, username: String, password: String): ConnectionResult {
        val result = testSubsonic(url, username, password)
        if (result !is ConnectionResult.Success) return result

        val baseUrl = SubsonicServer.normalizeBaseUrl(url) ?: return ConnectionResult.InvalidUrl
        val sourceId = UUID.randomUUID().toString()
        val server = SubsonicServer(sourceId, baseUrl, SubsonicCredentials.Password(username, password))
        // Before storing anything: a connection that breaks off right here is a failed test, not a crash (review G43).
        val capabilities = capabilitiesOrFailure(server) ?: return ConnectionResult.Unreachable(null)

        committing {
            secretStore.put(DataSourceRegistry.passwordKey(sourceId), password)
            sourceDao.upsert(
                SourceEntity(
                    sourceId = sourceId,
                    type = SourceType.SUBSONIC,
                    name = name.trim().ifEmpty { baseUrl.host },
                    baseUrl = baseUrl.toString(),
                    username = username,
                    serverCapabilities = capabilities,
                ),
            )
            registry.reload()
            refresher.refreshSource(sourceId)
        }
        return result.copy(sourceId = sourceId)
    }

    private suspend fun updateSubsonicServer(
        existing: SourceEntity,
        name: String,
        url: String,
        username: String,
        newPassword: String?,
    ): ConnectionResult {
        val sourceId = existing.sourceId
        val baseUrl = SubsonicServer.normalizeBaseUrl(url) ?: return ConnectionResult.InvalidUrl
        if (newPassword == null && !baseUrl.keepsCredentialsOf(existing.baseUrl)) return ConnectionResult.CredentialsNeeded
        val password = newPassword ?: storedPassword(sourceId) ?: return ConnectionResult.WrongCredentials
        val result = testSubsonic(url, username, password)
        if (result !is ConnectionResult.Success) return result

        val server = SubsonicServer(sourceId, baseUrl, SubsonicCredentials.Password(username, password))
        val capabilities = capabilitiesOrFailure(server) ?: return ConnectionResult.Unreachable(null)
        committing {
            if (newPassword != null) secretStore.put(DataSourceRegistry.passwordKey(sourceId), newPassword)
            // Sync generation and timestamp stay, otherwise the mark-and-sweep would consider everything new.
            sourceDao.upsert(
                existing.copy(
                    name = name.trim().ifEmpty { baseUrl.host },
                    baseUrl = baseUrl.toString(),
                    username = username,
                    serverCapabilities = capabilities,
                ),
            )
            registry.reload()
            refresher.refreshSource(sourceId)
        }
        return result
    }

    // --- WebDAV (`datasource_webdav_plex.md` 3): a folder with Basic auth; the password is stored like a Subsonic one ---

    /**
     * The folder must answer as a WebDAV collection; the success names the server (Nextcloud, copyparty, rclone, Apache …). With it
     * the folder's address as the share answered: after a redirect on the same host (to HTTPS) that one is stored, because the
     * password only goes to exactly the stored scheme and port ([WebDavServer.owns]).
     */
    private suspend fun testWebDav(baseUrl: HttpUrl, username: String, password: String): Pair<ConnectionResult, HttpUrl> {
        val server = WebDavServer(TEST_SOURCE_ID, baseUrl, username, password)
        return try {
            val probe = webDavClient.probe(server)
            ConnectionResult.Success(serverName = probe.product, serverVersion = probe.version) to probe.baseUrl
        } catch (e: IOException) {
            connectionFailure(e) to baseUrl
        }
    }

    private suspend fun addWebDavServer(name: String, url: String, username: String, password: String): ConnectionResult {
        val typed = WebDavServer.normalizeBaseUrl(url) ?: return ConnectionResult.InvalidUrl
        val (result, baseUrl) = testWebDav(typed, username, password)
        if (result !is ConnectionResult.Success) return result
        // Typed as HTTP, the share may already be set up at the HTTPS address it redirects to.
        if (baseUrl != typed) {
            existingServer(SourceType.WEBDAV, baseUrl.toString(), username)?.let { return ConnectionResult.AlreadySetUp(it) }
        }

        val sourceId = UUID.randomUUID().toString()
        committing {
            secretStore.put(DataSourceRegistry.passwordKey(sourceId), password)
            sourceDao.upsert(
                SourceEntity(
                    sourceId = sourceId,
                    type = SourceType.WEBDAV,
                    name = name.trim().ifEmpty { webDavName(baseUrl) },
                    baseUrl = baseUrl.toString(),
                    username = username,
                ),
            )
            registry.reload()
            refresher.refreshSource(sourceId)
        }
        return result.copy(sourceId = sourceId)
    }

    private suspend fun updateWebDavServer(
        existing: SourceEntity,
        name: String,
        url: String,
        username: String,
        newPassword: String?,
    ): ConnectionResult {
        val sourceId = existing.sourceId
        val typed = WebDavServer.normalizeBaseUrl(url) ?: return ConnectionResult.InvalidUrl
        if (newPassword == null && !typed.keepsCredentialsOf(existing.baseUrl)) return ConnectionResult.CredentialsNeeded
        val password = newPassword ?: storedPassword(sourceId) ?: return ConnectionResult.WrongCredentials
        val (result, baseUrl) = testWebDav(typed, username, password)
        if (result !is ConnectionResult.Success) return result

        committing {
            if (newPassword != null) secretStore.put(DataSourceRegistry.passwordKey(sourceId), newPassword)
            // Another folder is another library: the full sync that follows removes what isn't there anymore (songs keep their IDs
            // where the paths below the new folder are the same).
            sourceDao.upsert(
                existing.copy(name = name.trim().ifEmpty { webDavName(baseUrl) }, baseUrl = baseUrl.toString(), username = username),
            )
            registry.reload()
            // A long scan holds the share it started with: it would finish reading the old folder (or fail with the old password),
            // and the sync below would be skipped as long as it runs. Stopped, the sync hands the new folder to a new scan.
            val sameShare = baseUrl.toString() == existing.baseUrl && username == existing.username && newPassword == null
            if (!sameShare) longScans.cancel(sourceId)
            // Another folder: the songs of the old one are not "gone for now" but no longer part of the share. Without this the
            // sweep would wait for a second scan half an hour later, and meanwhile the old songs would point to paths below the new
            // address.
            if (baseUrl.toString() != existing.baseUrl) sweepGuard.expectChange(SweepGuard.serverArea(sourceId))
            refresher.refreshSource(sourceId)
        }
        return result
    }

    /** Without a name: the share's last folder ("Musik"), or the host for the server's root. */
    private fun webDavName(baseUrl: HttpUrl): String = baseUrl.pathSegments.lastOrNull { it.isNotEmpty() } ?: baseUrl.host

    // --- Jellyfin and Emby (concept 14): only user ID and token are stored, never the password ---

    /**
     * Logs this device in for the source [sourceId]; with Jellyfin, an earlier token of the same device becomes invalid.
     * The device stays the same per installation; a login from before gets its own next time (R28).
     */
    private suspend fun loginJellyfin(
        flavor: JellyfinFlavor,
        sourceId: String,
        baseUrl: HttpUrl,
        username: String,
        password: String,
    ): Pair<ConnectionResult, JellyfinSecret?> =
        try {
            val info = jellyfinApi.publicInfo(baseUrl, flavor)
            val deviceKey = DataSourceRegistry.deviceIdKey(sourceId)
            val deviceId = secretStore.get(deviceKey) ?: JellyfinServer.newDeviceId()
            val auth = jellyfinApi.authenticate(baseUrl, deviceId, username, password)
            secretStore.put(deviceKey, deviceId)
            ConnectionResult.Success(info.productName ?: flavor.productName, info.version) to JellyfinSecret(auth.user.id, auth.accessToken)
        } catch (e: IOException) {
            connectionFailure(e) to null
        }

    private suspend fun addJellyfinServer(
        flavor: JellyfinFlavor,
        name: String,
        url: String,
        username: String,
        password: String,
    ): ConnectionResult {
        val baseUrl = try {
            jellyfinBaseUrl(url) ?: return ConnectionResult.InvalidUrl
        } catch (e: IOException) {
            return connectionFailure(e)
        }
        // Entered as HTTP, the server may already be set up at its HTTPS address.
        existingServer(flavor.sourceType, baseUrl.toString(), username)?.let { return ConnectionResult.AlreadySetUp(it) }
        val sourceId = UUID.randomUUID().toString()
        val (result, secret) = loginJellyfin(flavor, sourceId, baseUrl, username, password)
        if (result !is ConnectionResult.Success || secret == null) return result

        committing {
            secretStore.put(DataSourceRegistry.passwordKey(sourceId), secret.encode())
            sourceDao.upsert(
                SourceEntity(
                    sourceId = sourceId,
                    type = flavor.sourceType,
                    name = name.trim().ifEmpty { baseUrl.host },
                    baseUrl = baseUrl.toString(),
                    username = username,
                ),
            )
            registry.reload()
            refresher.refreshSource(sourceId)
        }
        return result.copy(sourceId = sourceId)
    }

    /** Without a new password the token stays, as long as it belongs to the account [username] at the (new) address. */
    private suspend fun updateJellyfinServer(
        flavor: JellyfinFlavor,
        existing: SourceEntity,
        name: String,
        url: String,
        username: String,
        newPassword: String?,
    ): ConnectionResult {
        val sourceId = existing.sourceId
        val baseUrl = try {
            jellyfinBaseUrl(url) ?: return ConnectionResult.InvalidUrl
        } catch (e: IOException) {
            return connectionFailure(e)
        }
        var newLogin: Pair<JellyfinSecret, JellyfinServer?>? = null
        val result = if (newPassword != null) {
            val previous = jellyfinLogin(existing)
            val (result, secret) = loginJellyfin(flavor, sourceId, baseUrl, username, newPassword)
            if (result !is ConnectionResult.Success || secret == null) return result
            newLogin = secret to previous
            result
        } else {
            if (!baseUrl.keepsCredentialsOf(existing.baseUrl)) return ConnectionResult.CredentialsNeeded
            val stored = storedJellyfinSecret(sourceId) ?: return ConnectionResult.WrongCredentials
            try {
                val info = jellyfinApi.publicInfo(baseUrl, flavor)
                val me = jellyfinApi.me(JellyfinServer(sourceId, baseUrl, stored.userId, stored.token, flavor, registry.jellyfinDeviceId(sourceId)))
                if (!me.name.equals(username.trim(), ignoreCase = true)) return ConnectionResult.WrongCredentials
                ConnectionResult.Success(info.productName ?: flavor.productName, info.version)
            } catch (e: IOException) {
                return connectionFailure(e)
            }
        }
        committing {
            newLogin?.let { (secret, previous) ->
                secretStore.put(DataSourceRegistry.passwordKey(sourceId), secret.encode())
                // Otherwise the old token would stay on the server: always with Emby, with Jellyfin if it comes from a login
                // under the earlier device.
                if (previous != null && previous.token != secret.token) {
                    applicationScope.launch { logoutJellyfin(previous) }
                }
            }
            sourceDao.upsert(
                existing.copy(
                    name = name.trim().ifEmpty { baseUrl.host },
                    baseUrl = baseUrl.toString(),
                    username = username,
                ),
            )
            registry.reload()
            refresher.refreshSource(sourceId)
        }
        return result
    }

    /**
     * The normalized address, on HTTPS if the server redirects HTTP there on the same host (review G33): the login, which follows no
     * redirects, goes there, and it is stored that way. `IOException` if the address doesn't answer at all: the test fails right
     * away instead of waiting a second time for the login at the same address.
     */
    private suspend fun jellyfinBaseUrl(url: String): HttpUrl? {
        val baseUrl = JellyfinServer.normalizeBaseUrl(url) ?: return null
        return jellyfinApi.secureAddressOf(baseUrl)
    }

    /** The login that [logoutJellyfin] releases; `null` without a valid address or token. */
    private suspend fun jellyfinLogin(entity: SourceEntity): JellyfinServer? {
        val flavor = JellyfinFlavor.of(entity.type) ?: return null
        val baseUrl = entity.baseUrl?.toHttpUrlOrNull() ?: return null
        val secret = storedJellyfinSecret(entity.sourceId) ?: return null
        return JellyfinServer(entity.sourceId, baseUrl, secret.userId, secret.token, flavor, registry.jellyfinDeviceId(entity.sourceId))
    }

    /** Releases the token; offline or without a response it simply stays on the server. */
    private suspend fun logoutJellyfin(server: JellyfinServer) {
        try {
            withTimeoutOrNull(LOGOUT_TIMEOUT_MS) { jellyfinApi.logout(server) }
        } catch (e: IOException) {
            Log.w(TAG, "Logout at ${server.baseUrl.host} failed: ${e.message}")
        }
    }

    // --- Plex (concept 16): machine ID and token are stored; the user name comes from plex.tv ---

    /**
     * Sets up [choice] from the sign-in via plex.tv ([PlexSignIn]) at the first address that answers. [clientId] is the identifier
     * the sign-in ran under; it stays with the server. [accountToken] only serves to read the user name. An unencrypted address
     * only with [allowHttp], otherwise [ConnectionResult.PlexOnlyUnencrypted] asks the user first.
     */
    suspend fun addPlexServer(
        name: String,
        choice: PlexServerChoice,
        clientId: String,
        accountToken: String,
        allowHttp: Boolean = false,
    ): ConnectionResult = storingSecrets { addPlexServerFromSignIn(name, choice, clientId, accountToken, allowHttp) }

    private suspend fun addPlexServerFromSignIn(
        name: String,
        choice: PlexServerChoice,
        clientId: String,
        accountToken: String,
        allowHttp: Boolean,
    ): ConnectionResult {
        val username = plexUsername(clientId, accountToken)
        existingPlexServer(choice.machineId, username)?.let { return ConnectionResult.AlreadySetUp(it) }
        val address = try {
            plexSignIn.reachableAddress(choice)
        } catch (e: IOException) {
            return connectionFailure(e)
        } ?: return ConnectionResult.Unreachable(null)
        if (!address.url.isHttps && !allowHttp) return ConnectionResult.PlexOnlyUnencrypted(address.url.toString())
        val sourceId = UUID.randomUUID().toString()
        val result = checkPlex(PlexServer(sourceId, address.url, choice.token, choice.machineId, clientId))
        if (result !is ConnectionResult.Success) return result
        storePlexAccountToken(sourceId, choice, accountToken)
        storeNewPlexServer(sourceId, clientId, name.ifBlank { choice.name }, address, PlexSecret(choice.machineId, choice.token), username)
        return result.copy(sourceId = sourceId)
    }

    /**
     * A new sign-in via plex.tv for an existing server (e.g. after a restore, which brings no token): its token, the user name and
     * [clientId] (the identifier the sign-in ran under) replace the stored ones. The address stays if it still answers as this
     * server and isn't the relay (an unencrypted one was agreed to when it was set up), otherwise the first one that does; an
     * unencrypted new one only with [allowHttp]. `sourceId` stays, so songs, favorites and playlists are kept.
     */
    suspend fun signInPlexServerAgain(
        sourceId: String,
        name: String,
        choice: PlexServerChoice,
        clientId: String,
        accountToken: String,
        allowHttp: Boolean = false,
    ): ConnectionResult = storingSecrets { signInPlexServerAgainChecked(sourceId, name, choice, clientId, accountToken, allowHttp) }

    private suspend fun signInPlexServerAgainChecked(
        sourceId: String,
        name: String,
        choice: PlexServerChoice,
        clientId: String,
        accountToken: String,
        allowHttp: Boolean,
    ): ConnectionResult {
        val existing = sourceDao.get(sourceId)?.takeIf { it.type == SourceType.PLEX } ?: return ConnectionResult.InvalidUrl
        val stored = existing.baseUrl?.toHttpUrlOrNull()
            ?.takeIf { !PlexCapabilities.relay(existing.serverCapabilities) && plexSignIn.answersAs(it, choice.machineId) }
            ?.let { PlexAddress(it) }
        val address = stored
            ?: plexSignIn.reachableAddress(choice)
            ?: return ConnectionResult.Unreachable(null)
        if (stored == null && !address.url.isHttps && !allowHttp) return ConnectionResult.PlexOnlyUnencrypted(address.url.toString())
        val result = checkPlex(PlexServer(sourceId, address.url, choice.token, choice.machineId, clientId))
        if (result !is ConnectionResult.Success) return result
        val username = plexUsername(clientId, accountToken) ?: existing.username
        committing {
            secretStore.put(DataSourceRegistry.passwordKey(sourceId), PlexSecret(choice.machineId, choice.token).encode())
            secretStore.put(DataSourceRegistry.deviceIdKey(sourceId), clientId)
            storePlexAccountToken(sourceId, choice, accountToken)
            secretStore.remove(DataSourceRegistry.plexHomeKey(sourceId))
            sourceDao.upsert(
                existing.copy(
                    name = name.trim().ifEmpty { choice.name },
                    baseUrl = address.url.toString(),
                    username = username,
                    serverCapabilities = PlexCapabilities.of(choice.machineId, address.relay),
                ),
            )
            registry.reload()
            refresher.refreshSource(sourceId)
        }
        return result
    }

    /**
     * A shared server's token isn't valid at plex.tv; the account's is kept to look up its addresses later
     * ([de.kleinabersmart.earloft.core.data.source.PlexAddresses]).
     */
    private suspend fun storePlexAccountToken(sourceId: String, choice: PlexServerChoice, accountToken: String) {
        val key = DataSourceRegistry.plexAccountKey(sourceId)
        if (choice.token == accountToken) secretStore.remove(key) else secretStore.put(key, accountToken)
    }

    /** For experienced users (E9): address and token typed in; no choice of address later. */
    private suspend fun addPlexServerWithToken(name: String, url: String, token: String): ConnectionResult {
        val baseUrl = PlexServer.normalizeBaseUrl(url) ?: return ConnectionResult.InvalidUrl
        val trimmed = token.trim().ifEmpty { return ConnectionResult.WrongCredentials }
        val clientId = PlexServer.newClientId()
        val machineId = try {
            plexApi.identity(baseUrl).machineIdentifier.orEmpty()
        } catch (e: IOException) {
            return connectionFailure(e)
        }
        val sourceId = UUID.randomUUID().toString()
        val result = checkPlex(PlexServer(sourceId, baseUrl, trimmed, machineId, clientId))
        if (result !is ConnectionResult.Success) return result
        // A token of a shared server may not be valid at plex.tv; the server's name stands in for the user then.
        val username = plexUsername(clientId, trimmed) ?: result.serverName
        existingPlexServer(machineId, username)?.let { return ConnectionResult.AlreadySetUp(it) }
        storeNewPlexServer(sourceId, clientId, name.ifBlank { result.serverName }, PlexAddress(baseUrl), PlexSecret(machineId, trimmed), username)
        return result.copy(sourceId = sourceId)
    }

    /** The token is checked at the server itself; 401 = wrong token. */
    private suspend fun checkPlex(server: PlexServer): ConnectionResult =
        try {
            val info = plexApi.serverInfo(server)
            ConnectionResult.Success(info.friendlyName ?: server.baseUrl.host, info.version)
        } catch (e: IOException) {
            connectionFailure(e)
        }

    private suspend fun plexUsername(clientId: String, token: String): String? =
        try {
            plexSignIn.username(clientId, token)
        } catch (e: IOException) {
            Log.w(TAG, "Plex user name not readable: ${e.message}")
            null
        }

    /** The same Plex server for the same account, whatever address it was set up with. */
    private suspend fun existingPlexServer(machineId: String, username: String?): String? =
        sourceDao.observeServers().first().firstOrNull {
            it.type == SourceType.PLEX && PlexCapabilities.machineId(it.serverCapabilities) == machineId &&
                it.username.orEmpty().equals(username.orEmpty(), ignoreCase = true)
        }?.sourceId

    private suspend fun storeNewPlexServer(
        sourceId: String,
        clientId: String,
        name: String,
        address: PlexAddress,
        secret: PlexSecret,
        username: String?,
    ) = committing {
        val baseUrl = address.url
        secretStore.put(DataSourceRegistry.passwordKey(sourceId), secret.encode())
        secretStore.put(DataSourceRegistry.deviceIdKey(sourceId), clientId)
        sourceDao.upsert(
            SourceEntity(
                sourceId = sourceId,
                type = SourceType.PLEX,
                name = name.trim().ifEmpty { baseUrl.host },
                baseUrl = baseUrl.toString(),
                // The watch mirrors only servers with a user name.
                username = username ?: name.trim().ifEmpty { baseUrl.host },
                serverCapabilities = PlexCapabilities.of(secret.machineId, address.relay),
            ),
        )
        registry.reload()
        refresher.refreshSource(sourceId)
    }

    /**
     * Name, address or token. Without a new token the stored one only goes to an address on the same host or to one that answers
     * with the same machine ID (Plex' `plex.direct` names and the local address are the same server, review J28).
     */
    private suspend fun updatePlexServer(existing: SourceEntity, name: String, url: String, newToken: String?): ConnectionResult {
        val sourceId = existing.sourceId
        val baseUrl = PlexServer.normalizeBaseUrl(url) ?: return ConnectionResult.InvalidUrl
        val stored = storedPlexSecret(sourceId)
        val token = newToken?.trim()?.ifEmpty { null } ?: stored?.token ?: return ConnectionResult.WrongCredentials
        val machineId = try {
            plexApi.identity(baseUrl).machineIdentifier.orEmpty()
        } catch (e: IOException) {
            return connectionFailure(e)
        }
        if (newToken == null && !baseUrl.keepsCredentialsOf(existing.baseUrl) && machineId != stored?.machineId) {
            return ConnectionResult.CredentialsNeeded
        }
        val result = checkPlex(PlexServer(sourceId, baseUrl, token, machineId, registry.plexClientId(sourceId)))
        if (result !is ConnectionResult.Success) return result
        committing {
            secretStore.put(DataSourceRegistry.passwordKey(sourceId), PlexSecret(machineId, token).encode())
            // An address the user chose replaces the one the app would return to; the same address stays what it was (e.g. the
            // relay).
            val sameAddress = baseUrl.toString() == existing.baseUrl
            if (!sameAddress) secretStore.remove(DataSourceRegistry.plexHomeKey(sourceId))
            sourceDao.upsert(
                existing.copy(
                    name = name.trim().ifEmpty { baseUrl.host },
                    baseUrl = baseUrl.toString(),
                    serverCapabilities = PlexCapabilities.of(
                        machineId,
                        sameAddress && PlexCapabilities.relay(existing.serverCapabilities),
                    ),
                ),
            )
            registry.reload()
            refresher.refreshSource(sourceId)
        }
        return result
    }

    /**
     * Once the test has passed, storing runs to the end even if the form is left meanwhile ("Discard" cancels the test): cancelled
     * between the server entry and [DataSourceRegistry.reload], the server would be set up but unknown to playback and sync until the
     * next start. A cancelled caller still ends with the cancellation afterwards.
     */
    private suspend fun <T> committing(block: suspend () -> T): T = withContext(NonCancellable) { block() }

    /**
     * [block] with a Keystore that refuses to encrypt as a result instead of an exception, which the form's coroutine would not survive.
     * Secrets are stored before the server entry, so the entry was neither created nor changed then.
     */
    private inline fun storingSecrets(block: () -> ConnectionResult): ConnectionResult =
        try {
            block()
        } catch (e: SecretNotStoredException) {
            Log.e(TAG, "Credentials not stored", e)
            ConnectionResult.SecretNotStored
        }

    private fun connectionFailure(e: IOException): ConnectionResult = connectionFailureOf(e)

    /**
     * Turns the server on or off. When off, everything is kept (songs, downloads, favorites,
     * playlists); only display, playback sources and sync are paused. Turning it on syncs immediately.
     */
    suspend fun setEnabled(sourceId: String, enabled: Boolean) = committing {
        sourceDao.setEnabled(sourceId, enabled)
        registry.reload()
        // A long scan of it stops; turned on again, the first sync hands what is left to the worker.
        if (enabled) refresher.refreshSource(sourceId) else longScans.cancel(sourceId)
    }

    /**
     * Removes the server along with all songs only it provided. Runs to completion even if the caller (e.g. the
     * settings) is gone in the meantime; logging out of Jellyfin and Emby follows in the background afterwards, so that a server without
     * response doesn't hold up the removal.
     */
    suspend fun removeServer(sourceId: String) = withContext(NonCancellable) {
        val login = sourceDao.get(sourceId)?.let { jellyfinLogin(it) }
        // Its long scan must not add songs to a source that is gone.
        longScans.cancel(sourceId)
        database.withTransaction {
            sourceDao.delete(sourceId)
            // The server's playlists remain there; locally they disappear with it.
            playlistDao.deleteBoundTo(sourceId)
            libraryDao.cleanupOrphans()
        }
        secretStore.remove(DataSourceRegistry.passwordKey(sourceId))
        secretStore.remove(DataSourceRegistry.deviceIdKey(sourceId))
        secretStore.remove(DataSourceRegistry.plexAccountKey(sourceId))
        secretStore.remove(DataSourceRegistry.plexHomeKey(sourceId))
        registry.reload()
        changeListeners.forEach { it.onSongSourcesRemoved() }
        if (login != null) applicationScope.launch { logoutJellyfin(login) }
    }

    fun syncNow(sourceId: String) = refresher.refreshSource(sourceId)

    private suspend fun storedPassword(sourceId: String): String? =
        secretStore.get(DataSourceRegistry.passwordKey(sourceId))

    private suspend fun storedJellyfinSecret(sourceId: String): JellyfinSecret? =
        storedPassword(sourceId)?.let(JellyfinSecret::decode)

    private suspend fun storedPlexSecret(sourceId: String): PlexSecret? =
        storedPassword(sourceId)?.let(PlexSecret::decode)

    /** OpenSubsonic extensions as a JSON list, see [DataSourceRegistry]. */
    private suspend fun capabilities(server: SubsonicServer): String =
        api.openSubsonicExtensions(server).joinToString(",", prefix = "[", postfix = "]") { "\"${it.name}\"" }

    /** [capabilities]; `null` if the connection broke off. */
    private suspend fun capabilitiesOrFailure(server: SubsonicServer): String? =
        try {
            capabilities(server)
        } catch (e: IOException) {
            Log.w(TAG, "Extensions of ${server.baseUrl.host} not readable", e)
            null
        }

    private fun SourceEntity.toServerInfo() = ServerInfo(
        sourceId = sourceId,
        name = name,
        baseUrl = baseUrl.orEmpty(),
        username = username,
        lastFullSyncAt = lastFullSyncAt,
        enabled = enabled,
        type = type,
    )

    private companion object {
        const val TAG = "ServerRepository"
        const val TEST_SOURCE_ID = "connection-test"
        const val LOGOUT_TIMEOUT_MS = 5_000L
    }
}

/** What a failed connection test tells the user (also for the audiobook shares, `WebDavBookServers`). */
internal fun connectionFailureOf(e: IOException): ConnectionResult = when (e) {
    is SecretNotStoredException -> ConnectionResult.SecretNotStored
    is ServerApiException ->
        if (e.isAuthError) ConnectionResult.WrongCredentials else ConnectionResult.ServerError(e.code, e.serverMessage)
    is UnexpectedResponseException -> ConnectionResult.UnexpectedServer
    is HttpStatusException -> when {
        e.isAuthError -> ConnectionResult.WrongCredentials
        e.status == 404 -> ConnectionResult.UnexpectedServer
        else -> ConnectionResult.Unreachable(e.message)
    }
    else -> ConnectionResult.Unreachable(e)
}
