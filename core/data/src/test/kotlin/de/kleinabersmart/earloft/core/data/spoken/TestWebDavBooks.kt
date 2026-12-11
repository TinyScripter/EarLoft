package de.kleinabersmart.earloft.core.data.spoken

import android.content.Context
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.data.sync.LongScanScheduler
import de.kleinabersmart.earloft.core.data.sync.LongScans
import de.kleinabersmart.earloft.core.data.sync.SweepGuard
import de.kleinabersmart.earloft.core.data.wear.CredentialsStamps
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.datasource.tags.RemoteTagReader
import de.kleinabersmart.earloft.core.datasource.webdav.WebDavBookScannerFactory
import de.kleinabersmart.earloft.core.network.webdav.WebDavClient
import de.kleinabersmart.earloft.core.network.webdav.WebDavServerRegistry
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/** A [SecretStore] in memory. */
class MemorySecrets : SecretStore {
    private val values = ConcurrentHashMap<String, String>()
    override suspend fun get(key: String): String? = values[key]
    override suspend fun put(key: String, value: String) {
        values[key] = value
    }

    override suspend fun remove(key: String) {
        values.remove(key)
    }
}

/** [WebDavBookServers] for tests; without shares until a test adds one. */
fun testWebDavBookServers(
    context: Context,
    dao: BookDao,
    secrets: SecretStore = MemorySecrets(),
    client: OkHttpClient = OkHttpClient(),
    registry: WebDavServerRegistry = WebDavServerRegistry(),
    longScans: LongScans = LongScans(context),
): WebDavBookServers = WebDavBookServers(dao, secrets, WebDavClient(client), registry, longScans, SweepGuard(context), CredentialsStamps(secrets))

/** [WebDavBooks] for tests, reading the shares of [servers] through [client]. */
fun testWebDavBooks(
    context: Context,
    dao: BookDao,
    covers: BookCovers,
    servers: WebDavBookServers = testWebDavBookServers(context, dao),
    client: OkHttpClient = OkHttpClient(),
    longScans: LongScanScheduler = LongScans(context),
): WebDavBooks = WebDavBooks(
    dao, servers, WebDavBookScannerFactory(WebDavClient(client), RemoteTagReader(context, client)), covers, SweepGuard(context), longScans,
)
