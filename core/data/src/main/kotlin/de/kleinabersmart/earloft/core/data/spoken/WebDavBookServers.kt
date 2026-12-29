package de.kleinabersmart.earloft.core.data.spoken

import android.util.Log
import de.kleinabersmart.earloft.core.data.devicesync.SyncKeys
import de.kleinabersmart.earloft.core.data.repository.ConnectionResult
import de.kleinabersmart.earloft.core.data.repository.connectionFailureOf
import de.kleinabersmart.earloft.core.network.keepsCredentialsOf
import de.kleinabersmart.earloft.core.data.security.SecretNotStoredException
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.sync.LongScans
import de.kleinabersmart.earloft.core.data.sync.SweepGuard
import de.kleinabersmart.earloft.core.data.wear.CredentialsStamps
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.entity.WebDavBookServerEntity
import de.kleinabersmart.earloft.core.model.WEBDAV_BOOK_PREFIX
import de.kleinabersmart.earloft.core.model.isWebDavBook
import de.kleinabersmart.earloft.core.network.webdav.WebDavClient
import de.kleinabersmart.earloft.core.network.webdav.WebDavServer
import de.kleinabersmart.earloft.core.network.webdav.WebDavServerRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** A WebDAV share with audiobooks as the settings show it; the password never leaves [WebDavBookServers]. */
data class WebDavBookShare(
    val serverId: String,
    val name: String,
    val baseUrl: String,
    val username: String,
    val enabled: Boolean,
    /** End of the last complete scan (Unix ms); 0 = none yet. */
    val lastFullSyncAt: Long,
)

/**
 * A share as the phone hands it to the watch, without password (decision E5). [credentialsStamp] changes with the password
 * ([CredentialsStamps]); `null` if the phone has none. Not [enabled]: its books are hidden on the watch too, nothing is deleted.
 */
data class MirroredBookShare(
    val serverId: String,
    val name: String,
    val baseUrl: String,
    val username: String,
    val credentialsStamp: String? = null,
    val enabled: Boolean = true,
)

/** A sync of share [serverId] stopped because the share is being changed or removed. */
internal class ShareChangedException(serverId: String) : Exception("Share $serverId changed during its sync")

private fun WebDavBookServerEntity.toShare() = WebDavBookShare(serverId, name, baseUrl, username, enabled, lastFullSyncAt)

/**
 * The WebDAV shares with audiobooks (`datasource_webdav_plex.md` 5, decision E3: entries of their own, apart from the music shares).
 * Set up like a music share: the folder must answer as a WebDAV collection, the password goes to the secret store (Basic auth needs
 * it in plain text) and never into the backup. Loaded shares are registered with the [WebDavServerRegistry], so streams, downloads and
 * covers of their books are signed in.
 */
@Singleton
class WebDavBookServers @Inject constructor(
    private val dao: BookDao,
    private val secretStore: SecretStore,
    private val client: WebDavClient,
    private val registry: WebDavServerRegistry,
    private val longScans: LongScans,
    private val sweepGuard: SweepGuard,
    private val stamps: CredentialsStamps,
) {
    private val mutex = Mutex()

    @Volatile
    private var loaded: Map<String, WebDavServer>? = null

    /** One lock per share (decision E7): its sync ([WebDavBooks]) and changing or removing it never overlap. */
    private val shareLocks = ConcurrentHashMap<String, Mutex>()

    /** Shares being changed or removed: a running sync stops at its next book ([checkNotStopping]). */
    private val stopping: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Runs [block] (a sync of the share) under the share's lock. */
    internal suspend fun <T> withShare(serverId: String, block: suspend () -> T): T =
        shareLocks.getOrPut(serverId) { Mutex() }.withLock { block() }

    /** For a running sync: throws [ShareChangedException] once the share is being changed or removed. */
    internal fun checkNotStopping(serverId: String) {
        if (serverId in stopping) throw ShareChangedException(serverId)
    }

    /**
     * Changes the share [serverId] with [block] once a running sync of it has stopped: otherwise it would store books of a removed
     * share again, or file addresses below the old folder.
     */
    private suspend fun <T> exclusive(serverId: String, block: suspend () -> T): T {
        stopping += serverId
        try {
            return withShare(serverId) {
                stopping -= serverId
                block()
            }
        } finally {
            stopping -= serverId
        }
    }

    val entries: Flow<List<WebDavBookShare>> = dao.observeWebDavServers().map { list -> list.map { it.toShare() } }

    /**
     * Phone: all shares for the watch, like the Audiobookshelf servers ([AudiobookshelfServers.mirrored]). Disabling one only hides
     * its books there as well: they stay chosen, downloaded and in their place, and come back when it is enabled again.
     */
    val mirrored: Flow<List<MirroredBookShare>> = dao.observeWebDavServers().map { list ->
        list.map { MirroredBookShare(it.serverId, it.name, it.baseUrl, it.username, stamps.stamp(it.serverId), it.enabled) }
    }.flowOn(Dispatchers.IO) // Keystore, not on the collector's main thread (StrictMode).

    /** The enabled shares that have their password. */
    suspend fun all(): List<WebDavServer> {
        val enabled = dao.webDavServers().filter { it.enabled }.mapTo(HashSet()) { it.serverId }
        return loaded().values.filter { it.sourceId in enabled }
    }

    /** The share [serverId], also when disabled (downloads, covers); `null` without it or its password. */
    suspend fun server(serverId: String): WebDavServer? = if (isWebDavBook(serverId)) loaded()[serverId] else null

    /** The folder of the share [serverId] if it is enabled (the home network hint). */
    suspend fun enabledBaseUrl(serverId: String): String? = dao.webDavServer(serverId)?.takeIf { it.enabled }?.baseUrl

    /** Makes sure the shares are known to the [WebDavServerRegistry] (before streaming or downloading a book of theirs). */
    suspend fun ensureLoaded() {
        loaded()
    }

    /** Enabled shares without a stored password (after restoring on another device): the settings ask for it. */
    suspend fun withoutPassword(): Set<String> = dao.webDavServers().filter { it.enabled && it.serverId !in loaded() }.mapTo(HashSet()) { it.serverId }

    /** The password for the watch (Wear concept 16.2, decision E5); `null` for any other ID. */
    suspend fun password(serverId: String): String? = if (isWebDavBook(serverId)) secretStore.get(passwordKey(serverId)) else null

    suspend fun hasPassword(serverId: String): Boolean = secretStore.get(passwordKey(serverId)) != null

    /**
     * Checks the folder and only then creates the share. [copyFrom]: a music share whose password is taken over when [password] is
     * empty (decision E3: a share often holds music and books in two folders under the same account).
     */
    suspend fun add(name: String, url: String, username: String, password: String, copyFrom: String? = null): ConnectionResult = storing {
        val typed = WebDavServer.normalizeBaseUrl(url) ?: return@storing ConnectionResult.InvalidUrl
        // The music share's password only goes where its own may go (same scheme, host and port).
        val copied = copyFrom?.takeIf { id -> registry[id]?.let { typed.keepsCredentialsOf(it.baseUrl.toString()) } == true }
        val secret = password.ifEmpty { copied?.let { secretStore.get(DataSourceRegistry.passwordKey(it)) }.orEmpty() }
        existing(typed, username)?.let { return@storing ConnectionResult.AlreadySetUp(it) }
        val (result, baseUrl) = test(typed, username, secret)
        if (result !is ConnectionResult.Success) return@storing result
        if (baseUrl != typed) existing(baseUrl, username)?.let { return@storing ConnectionResult.AlreadySetUp(it) }
        val serverId = WEBDAV_BOOK_PREFIX + UUID.randomUUID()
        // Not cancelled halfway: the password would be left without a share.
        withContext(NonCancellable) {
            secretStore.put(passwordKey(serverId), secret)
            dao.upsertWebDavServer(WebDavBookServerEntity(serverId, name.trim().ifEmpty { defaultName(baseUrl) }, baseUrl.toString(), username))
            reload()
        }
        result.copy(sourceId = serverId)
    }

    /**
     * Changes name, address, user or password, only if the folder answers with them. [newPassword] `null` = unchanged; another host
     * needs it typed again (it would go to a server it was not meant for). Another place of the same folder (host, port, path): the
     * books keep their IDs and their stored file addresses move along. A parent or child folder of the old one: the files stay
     * where they are, only their paths below the share change; the next sync gives the books their new paths and keeps their
     * progress ([adoptMovedBooks], review8 I4/I5). Once begun it is not cancelled halfway: the new password would be left with the
     * old address, or the new address with files at the old one.
     */
    suspend fun update(serverId: String, name: String, url: String, username: String, newPassword: String?): ConnectionResult = storing {
        val entity = dao.webDavServer(serverId) ?: return@storing ConnectionResult.InvalidUrl
        val typed = WebDavServer.normalizeBaseUrl(url) ?: return@storing ConnectionResult.InvalidUrl
        if (newPassword == null && !typed.keepsCredentialsOf(entity.baseUrl)) return@storing ConnectionResult.CredentialsNeeded
        val password = newPassword ?: secretStore.get(passwordKey(serverId)) ?: return@storing ConnectionResult.WrongCredentials
        val (result, baseUrl) = test(typed, username, password)
        if (result !is ConnectionResult.Success) return@storing result
        val newBase = baseUrl.toString()
        exclusive(serverId) {
            withContext(NonCancellable) {
                if (newPassword != null) secretStore.put(passwordKey(serverId), newPassword)
                val changed = entity.copy(name = name.trim().ifEmpty { defaultName(baseUrl) }, baseUrl = newBase, username = username)
                if (newBase != entity.baseUrl && !nested(entity.baseUrl, newBase)) {
                    dao.moveWebDavServer(changed, oldBase = entity.baseUrl)
                } else {
                    dao.upsertWebDavServer(changed)
                }
                // Another folder: what isn't below it is no longer part of the share (as with a music share).
                if (newBase != entity.baseUrl) sweepGuard.expectChange(SweepGuard.serverArea(serverId))
                reload()
                // A long scan holds the share it started with: stopped, the next sync hands the new folder to a new one.
                if (newBase != entity.baseUrl || username != entity.username || newPassword != null) longScans.cancel(serverId)
            }
        }
        result
    }

    /**
     * Removes the share with its books, their progress, bookmarks and downloads. Their listening time stays, under the share's
     * address ([SyncKeys.davScope]): so it keeps syncing over Google Drive like that of a share not set up here, instead of being
     * cleared on the other devices as well. Once begun it is not cancelled halfway, which would leave the password behind.
     */
    suspend fun remove(serverId: String) {
        longScans.cancel(serverId)
        exclusive(serverId) {
            withContext(NonCancellable) {
                dao.deleteWebDavServer(serverId, statsGroup = dao.webDavServer(serverId)?.let { SyncKeys.davScope(it.baseUrl) })
                secretStore.remove(passwordKey(serverId))
                reload()
            }
        }
    }

    /** Off: no sync, books hidden; everything is kept. */
    suspend fun setEnabled(serverId: String, enabled: Boolean) {
        dao.setWebDavServerEnabled(serverId, enabled)
        if (!enabled) longScans.cancel(serverId)
    }

    /** Watch: the password arrived from the phone; the share is usable again. @return `false` if the share isn't mirrored (yet). */
    suspend fun storePassword(serverId: String, password: String): Boolean {
        if (!isWebDavBook(serverId) || dao.webDavServer(serverId) == null) return false
        secretStore.put(passwordKey(serverId), password)
        reload()
        return true
    }

    /**
     * Watch: adopts the phone's shares (decision E5), switched on or off as there. One missing there disappears with its books and
     * password; the others keep their books (same `serverId`). The password stays with an address on the same host and the same user, otherwise it is dropped (it
     * belongs to the old one) and requested again.
     * @return the shares whose password was dropped: the watch requests it from the phone right away.
     */
    suspend fun mirror(shares: List<MirroredBookShare>): Set<String> {
        val existing = dao.webDavServers().associateBy { it.serverId }
        val renewed = stamps.renewChanged(shares.associate { it.serverId to it.credentialsStamp }).filterTo(HashSet()) { it in existing }
        shares.forEach { share ->
            val old = existing[share.serverId]
            val entity = (old ?: WebDavBookServerEntity(share.serverId, share.name, share.baseUrl, share.username))
                .copy(name = share.name, baseUrl = share.baseUrl, username = share.username, enabled = share.enabled)
            if (entity != old) dao.upsertWebDavServer(entity)
            val moved = old != null && old.baseUrl != share.baseUrl && share.baseUrl.toHttpUrlOrNull()?.keepsCredentialsOf(old.baseUrl) != true
            if (old != null && (moved || old.username != share.username)) {
                secretStore.remove(passwordKey(share.serverId))
                renewed += share.serverId
            }
        }
        (existing.keys - shares.mapTo(HashSet()) { it.serverId }).forEach { serverId ->
            dao.deleteWebDavServer(serverId)
            secretStore.remove(passwordKey(serverId))
            stamps.forget(serverId)
        }
        reload()
        return renewed
    }

    /** Call after shares entered the database without this class (restore, watch mirror). */
    suspend fun reload() {
        mutex.withLock { loaded = load() }
    }

    private suspend fun loaded(): Map<String, WebDavServer> = loaded ?: mutex.withLock { loaded ?: load().also { loaded = it } }

    private suspend fun load(): Map<String, WebDavServer> {
        val servers = dao.webDavServers().mapNotNull { entity ->
            val baseUrl = entity.baseUrl.toHttpUrlOrNull()
            val password = secretStore.get(passwordKey(entity.serverId))
            if (baseUrl == null || password == null) {
                Log.w(TAG, "Share ${entity.name} is incompletely set up and is skipped")
                null
            } else {
                WebDavServer(entity.serverId, baseUrl, entity.username, password)
            }
        }
        registry.replaceAll(servers, WebDavServerRegistry.Group.BOOKS)
        return servers.associateBy { it.sourceId }
    }

    private suspend fun existing(baseUrl: HttpUrl, username: String): String? = dao.webDavServers().firstOrNull {
        it.baseUrl.equals(baseUrl.toString(), ignoreCase = true) && it.username.equals(username.trim(), ignoreCase = true)
    }?.serverId

    /** As for a music share: the folder must answer as a collection; the address it answers at is the one stored. */
    private suspend fun test(baseUrl: HttpUrl, username: String, password: String): Pair<ConnectionResult, HttpUrl> {
        val server = WebDavServer(TEST_ID, baseUrl, username, password)
        return try {
            val probe = client.probe(server)
            ConnectionResult.Success(serverName = probe.product, serverVersion = probe.version) to probe.baseUrl
        } catch (e: IOException) {
            connectionFailureOf(e) to baseUrl
        }
    }

    private inline fun storing(block: () -> ConnectionResult): ConnectionResult = try {
        block()
    } catch (e: SecretNotStoredException) {
        Log.e(TAG, "Password not stored", e)
        ConnectionResult.SecretNotStored
    }

    /** Whether one of the two folders (both ending with `/`) holds the other on the same server: the files' addresses stay. */
    private fun nested(oldBase: String, newBase: String): Boolean = oldBase.startsWith(newBase) || newBase.startsWith(oldBase)

    /** Without a name: the share's last folder ("Hörbücher"), or the host for the server's root. */
    private fun defaultName(baseUrl: HttpUrl): String = baseUrl.pathSegments.lastOrNull { it.isNotEmpty() } ?: baseUrl.host

    private companion object {
        const val TAG = "WebDavBookServers"
        const val TEST_ID = "connection-test"

        /** Stored like a music share's password. */
        fun passwordKey(serverId: String) = DataSourceRegistry.passwordKey(serverId)
    }
}
