package de.kleinabersmart.earloft.core.data.pairing

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.backup.BackupCounts
import de.kleinabersmart.earloft.core.data.backup.UserDataBackup
import de.kleinabersmart.earloft.core.data.backup.UserDataSnapshot
import de.kleinabersmart.earloft.core.data.backup.snapshot
import de.kleinabersmart.earloft.core.data.devicesync.DeviceIdentity
import de.kleinabersmart.earloft.core.data.podcast.FeedCredentials
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.spoken.AbsSecrets
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.data.spoken.WebDavBookServers
import de.kleinabersmart.earloft.core.database.UserDatabase
import de.kleinabersmart.earloft.core.database.entity.UserSpokenServerEntity
import de.kleinabersmart.earloft.core.model.LOCAL_PODCAST_PREFIX
import de.kleinabersmart.earloft.core.model.isLocalSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Outcome of [PairingPackage.import]: what came from the phone [phoneName]. */
data class PairingImport(
    val phoneName: String,
    /** Everything in the package, also what was here already (its credentials were renewed). */
    val counts: BackupCounts,
    /** Audiobookshelf servers that still need a sign-in here (OpenID without the car's own login). */
    val loginsNeeded: Int,
)

/**
 * Login of an Audiobookshelf server via OpenID made by the phone for the car (concept 18.4a, A2). [refreshToken] `null`: server
 * before 2.26. [loginId] is random per login, like the phone's own (the stamp for a watch).
 */
data class AbsLogin(val accessToken: String, val refreshToken: String?, val loginId: String) {
    override fun toString() = "AbsLogin(***)"
}

/**
 * The package the phone hands to the car (concept 18.4a): a ZIP like the full backup with `earloft-pairing.json` (format, version of
 * `user.db`, time, the phone's name), `user.db` with only the music servers, Audiobookshelf servers, WebDAV shares with audiobooks
 * and subscriptions (not those from the phone's own folders), and `secrets.json` with their credentials per ID. No settings: the car
 * has its own. Subscriptions come along for their credentials; progress and the rest follow through the device sync.
 */
@Singleton
class PairingPackage @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val userData: UserDataBackup,
    private val secrets: SecretStore,
    private val feedCredentials: FeedCredentials,
    private val musicSources: DataSourceRegistry,
    private val absServers: AudiobookshelfServers,
    private val webDavBooks: WebDavBookServers,
    private val identity: DeviceIdentity,
) {
    // --- Phone ---

    /**
     * The package as ZIP. Audiobookshelf servers signed in via OpenID only carry a login from [absLogins] (made for the car); the
     * phone's own one never leaves it, its refresh token rotates.
     */
    suspend fun export(absLogins: Map<String, AbsLogin> = emptyMap()): ByteArray {
        val all = userData.exportSnapshot()
        val snapshot = UserDataSnapshot(
            servers = all.servers.filterValues { it.type.isServer },
            spokenServers = all.spokenServers.filterKeys { !isLocalSource(it) },
            webDavBookServers = all.webDavBookServers,
            podcasts = all.podcasts.filterKeys { !it.startsWith(LOCAL_PODCAST_PREFIX) },
        )
        val secretsJson = JSONObject()
            .put(MUSIC, JSONObject().apply {
                for (id in snapshot.servers.keys) {
                    val entry = JSONObject()
                    secrets.get(DataSourceRegistry.passwordKey(id))?.let { entry.put(PASSWORD, it) }
                    secrets.get(DataSourceRegistry.deviceIdKey(id))?.let { entry.put(DEVICE, it) }
                    secrets.get(DataSourceRegistry.plexAccountKey(id))?.let { entry.put(PLEX_ACCOUNT, it) }
                    if (entry.length() > 0) put(id, entry)
                }
            })
            .put(ABS, JSONObject().apply {
                for (server in snapshot.spokenServers.values) {
                    val entry = if (server.openId) {
                        absLogins[server.serverId]?.let {
                            JSONObject().put(TOKEN, it.accessToken).put(LOGIN, it.loginId).apply { it.refreshToken?.let { refresh -> put(REFRESH, refresh) } }
                        }
                    } else {
                        secrets.get(AbsSecrets.token(server.serverId))?.let { JSONObject().put(TOKEN, it) }
                    }
                    entry?.let { put(server.serverId, it) }
                }
            })
            .put(WEBDAV, JSONObject().apply {
                for (id in snapshot.webDavBookServers.keys) secrets.get(DataSourceRegistry.passwordKey(id))?.let { put(id, it) }
            })
            .put(FEEDS, JSONObject().apply {
                for (id in snapshot.podcasts.keys) feedCredentials.forFeed(id)?.let { put(id, FeedCredentials.encode(it)) }
            })
        val manifest = JSONObject()
            .put(FORMAT, CURRENT_FORMAT)
            .put(CREATED_AT, System.currentTimeMillis())
            .put(USER_DB_VERSION, UserDatabase.VERSION)
            .put(DEVICE_NAME, identity.deviceName)
        return withContext(Dispatchers.IO) {
            withWorkDir { dir ->
                val db = File(dir, USER_DB)
                val database = UserDatabase.openFile(context, db)
                try {
                    database.openHelper.writableDatabase
                    database.userDataDao().apply(snapshot.changesSince(UserDataSnapshot()))
                } finally {
                    database.close()
                }
                val bytes = ByteArrayOutputStream()
                ZipOutputStream(bytes).use { zip ->
                    zip.putNextEntry(ZipEntry(MANIFEST))
                    zip.write(manifest.toString().toByteArray())
                    zip.putNextEntry(ZipEntry(USER_DB))
                    db.inputStream().use { it.copyTo(zip) }
                    zip.putNextEntry(ZipEntry(SECRETS))
                    zip.write(secretsJson.toString().toByteArray())
                    zip.closeEntry()
                }
                bytes.toByteArray()
            }
        }
    }

    // --- Car ---

    /**
     * Adopts the servers and subscriptions of the package and stores their credentials. Servers that exist here already (same address
     * and account) keep their ID; their credentials are replaced, so pairing again renews them instead of doubling servers.
     * @throws PairingPackageException if it is no package or comes from a newer version.
     */
    suspend fun import(zip: ByteArray): PairingImport = withWorkDir { dir ->
        val db = File(dir, USER_DB)
        val (manifest, secretsJson) = withContext(Dispatchers.IO) { unpack(zip.inputStream(), db) }
        if (manifest == null || secretsJson == null || !db.exists()) throw PairingPackageException("Incomplete pairing package")
        if (manifest.optInt(FORMAT) > CURRENT_FORMAT || manifest.optInt(USER_DB_VERSION) > UserDatabase.VERSION) {
            throw PairingPackageException("Pairing package from a newer version")
        }
        val snapshot = try {
            withContext(Dispatchers.IO) {
                val database = UserDatabase.openFile(context, db)
                try {
                    database.userDataDao().snapshot()
                } finally {
                    database.close()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            throw PairingPackageException("user.db of the pairing package not readable", e)
        }
        val ids = userData.import(snapshot).ids
        fun local(id: String) = ids[id] ?: id

        val music = secretsJson.optJSONObject(MUSIC) ?: JSONObject()
        for (id in snapshot.servers.keys) {
            val entry = music.optJSONObject(id) ?: continue
            val localId = local(id)
            putOrRemove(DataSourceRegistry.passwordKey(localId), entry.optStringOrNull(PASSWORD))
            putOrRemove(DataSourceRegistry.deviceIdKey(localId), entry.optStringOrNull(DEVICE))
            putOrRemove(DataSourceRegistry.plexAccountKey(localId), entry.optStringOrNull(PLEX_ACCOUNT))
        }
        if (snapshot.servers.isNotEmpty()) musicSources.reload()

        val abs = secretsJson.optJSONObject(ABS) ?: JSONObject()
        var loginsNeeded = 0
        // Audiobookshelf servers match by address: several of the phone's entries may be one server here. The enabled one decides
        // (with credentials first among equals); a turned-off one's credentials don't replace a login made for the car.
        for ((localId, servers) in snapshot.spokenServers.values.groupBy { local(it.serverId) }) {
            fun entryOf(server: UserSpokenServerEntity) = abs.optJSONObject(server.serverId)?.takeIf { it.optStringOrNull(TOKEN) != null }
            val server = servers.sortedByDescending { entryOf(it) != null }.maxBy { it.enabled }
            val entry = entryOf(server)
            if (entry == null) {
                // Skipped on the phone: a login the car got with an earlier pairing stays.
                if (server.openId && secrets.get(AbsSecrets.token(localId)) == null) loginsNeeded++
                continue
            }
            val stored = absServers.storeHandedOver(
                localId,
                token = entry.optString(TOKEN),
                refreshToken = entry.optStringOrNull(REFRESH),
                loginId = entry.optStringOrNull(LOGIN),
                openId = server.openId,
            )
            if (!stored) Log.w(TAG, "Audiobookshelf server of the package missing after the import")
        }

        val webDav = secretsJson.optJSONObject(WEBDAV) ?: JSONObject()
        for (id in snapshot.webDavBookServers.keys) {
            val password = webDav.optStringOrNull(id) ?: continue
            if (!webDavBooks.storePassword(local(id), password)) Log.w(TAG, "WebDAV share of the package missing after the import")
        }

        val feeds = secretsJson.optJSONObject(FEEDS) ?: JSONObject()
        for (id in snapshot.podcasts.keys) {
            val auth = feeds.optStringOrNull(id)?.let { FeedCredentials.decode(it) } ?: continue
            feedCredentials.set(local(id), auth)
        }

        val counts = BackupCounts(
            musicServers = snapshot.servers.size,
            audiobookServers = snapshot.spokenServers.size + snapshot.webDavBookServers.size,
            podcasts = snapshot.podcasts.size,
        )
        Log.i(TAG, "Pairing package adopted: $counts, $loginsNeeded sign-ins needed")
        PairingImport(manifest.optString(DEVICE_NAME), counts, loginsNeeded)
    }

    private suspend fun putOrRemove(key: String, value: String?) {
        if (value != null) secrets.put(key, value) else secrets.remove(key)
    }

    private fun JSONObject.optStringOrNull(name: String): String? = if (has(name) && !isNull(name)) optString(name).takeIf { it.isNotEmpty() } else null

    /** Places `user.db` at [db]; every entry has an upper limit, as with the full backup. */
    private fun unpack(input: InputStream, db: File): Pair<JSONObject?, JSONObject?> {
        var manifest: JSONObject? = null
        var secretsJson: JSONObject? = null
        try {
            ZipInputStream(input).use { zip ->
                generateSequence { zip.nextEntry }.forEach { entry ->
                    when (entry.name) {
                        MANIFEST -> manifest = JSONObject(zip.readAtMost(MAX_JSON_BYTES).decodeToString())
                        SECRETS -> secretsJson = JSONObject(zip.readAtMost(MAX_JSON_BYTES).decodeToString())
                        USER_DB -> db.outputStream().use { zip.copyAtMost(it, MAX_USER_DB_BYTES) }
                    }
                }
            }
        } catch (e: JSONException) {
            throw PairingPackageException("Corrupted pairing package", e)
        }
        return manifest to secretsJson
    }

    private fun InputStream.readAtMost(limit: Long): ByteArray = ByteArrayOutputStream().also { copyAtMost(it, limit) }.toByteArray()

    private fun InputStream.copyAtMost(output: OutputStream, limit: Long) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = read(buffer)
            if (read < 0) return
            total += read
            if (total > limit) throw PairingPackageException("Pairing package entry larger than $limit bytes")
            output.write(buffer, 0, read)
        }
    }

    private suspend fun <T> withWorkDir(block: suspend (File) -> T): T {
        val dir = File(context.cacheDir, "pairing-${UUID.randomUUID()}")
        withContext(Dispatchers.IO) { dir.mkdirs() }
        return try {
            block(dir)
        } finally {
            withContext(Dispatchers.IO) { dir.deleteRecursively() }
        }
    }

    private companion object {
        const val TAG = "PairingPackage"
        const val MANIFEST = "earloft-pairing.json"
        const val USER_DB = UserDatabase.NAME
        const val SECRETS = "secrets.json"
        const val FORMAT = "format"
        const val CREATED_AT = "createdAt"
        const val USER_DB_VERSION = "userDatabaseVersion"
        const val DEVICE_NAME = "deviceName"
        const val CURRENT_FORMAT = 1

        const val MUSIC = "music"
        const val ABS = "audiobookshelf"
        const val WEBDAV = "webdavBooks"
        const val FEEDS = "feeds"
        const val PASSWORD = "password"
        const val DEVICE = "device"
        const val PLEX_ACCOUNT = "plexAccount"
        const val TOKEN = "token"
        const val REFRESH = "refresh"
        const val LOGIN = "login"

        // The package holds a few servers and subscriptions: kilobytes.
        const val MAX_JSON_BYTES = 1024L * 1024
        const val MAX_USER_DB_BYTES = 32L * 1024 * 1024
    }
}
