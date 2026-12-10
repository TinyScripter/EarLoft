package de.kleinabersmart.earloft.core.data.source

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.repository.PlexSignIn
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.datasource.jellyfin.JellyfinDataSourceFactory
import de.kleinabersmart.earloft.core.datasource.local.LocalDataSource
import de.kleinabersmart.earloft.core.datasource.plex.PlexDataSource
import de.kleinabersmart.earloft.core.datasource.plex.PlexDataSourceFactory
import de.kleinabersmart.earloft.core.datasource.subsonic.SubsonicDataSourceFactory
import de.kleinabersmart.earloft.core.datasource.tags.RemoteTagReader
import de.kleinabersmart.earloft.core.datasource.webdav.WebDavDataSourceFactory
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinApi
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinClientInfo
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinServerRegistry
import de.kleinabersmart.earloft.core.network.plex.PlexApi
import de.kleinabersmart.earloft.core.network.plex.PlexClientInfo
import de.kleinabersmart.earloft.core.network.plex.PlexServerRegistry
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicApi
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicServerRegistry
import de.kleinabersmart.earloft.core.network.webdav.WebDavClient
import de.kleinabersmart.earloft.core.network.webdav.WebDavServerRegistry
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.ServerSocket

/** Checking a Plex server's address after a network change: plex.tv only when the stored address doesn't answer (concept 16). */
@RunWith(RobolectricTestRunner::class)
class PlexAddressesTest {

    private class MemorySecrets : SecretStore {
        val values = HashMap<String, String>()
        override suspend fun get(key: String): String? = values[key]
        override suspend fun put(key: String, value: String) { values[key] = value }
        override suspend fun remove(key: String) { values.remove(key) }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: EarLoftDatabase
    private lateinit var mockServer: MockWebServer
    private lateinit var registry: DataSourceRegistry
    private lateinit var addresses: PlexAddresses
    private val secrets = MemorySecrets()
    private val requests = mutableListOf<String>()

    /** An address where nothing listens (the home network seen from outside). */
    private val deadAddress: HttpUrl = ServerSocket(0).use { "http://127.0.0.1:${it.localPort}/".toHttpUrl() }

    @Before
    fun setUp() {
        mockServer = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    synchronized(requests) { requests += request.url.encodedPath }
                    return when (request.url.encodedPath) {
                        "/identity" -> json("""{"MediaContainer":{"machineIdentifier":"m1"}}""")
                        "/plextv/api/v2/resources" -> json(
                            """[{"name":"plex","provides":"server","clientIdentifier":"m1","owned":true,"connections":[""" +
                                connection(deadAddress, local = true) + "," + connection(url("/"), local = false) + "]}]",
                        )
                        else -> MockResponse.Builder().code(404).build()
                    }
                }
            }
            start()
        }
        // plex.tv is the mock server too.
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                if (request.url.host != "clients.plex.tv") return@addInterceptor chain.proceed(request)
                val url = mockServer.url("/plextv" + request.url.encodedPath).newBuilder().encodedQuery(request.url.encodedQuery).build()
                chain.proceed(request.newBuilder().url(url).build())
            }
            .build()
        val api = PlexApi(client, PlexClientInfo("Pixel", "1.0"))
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        registry = DataSourceRegistry(
            localDataSource = LocalDataSource(context),
            sourceDao = db.sourceDao(),
            secretStore = secrets,
            subsonicFactory = SubsonicDataSourceFactory(context, SubsonicApi(client)),
            serverRegistry = SubsonicServerRegistry(),
            jellyfinFactory = JellyfinDataSourceFactory(context, JellyfinApi(client, JellyfinClientInfo("Test", "1"))),
            jellyfinRegistry = JellyfinServerRegistry(),
            plexFactory = PlexDataSourceFactory(context, api),
            plexRegistry = PlexServerRegistry(),
            webDavFactory = WebDavDataSourceFactory(context, WebDavClient(client), RemoteTagReader(context, client)),
            webDavRegistry = WebDavServerRegistry(),
            librarySettings = LibrarySettings(context),
        )
        addresses = PlexAddresses(db.sourceDao(), registry, PlexSignIn(api), secrets)
    }

    @After
    fun tearDown() {
        db.close()
        mockServer.close()
    }

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private fun connection(url: HttpUrl, local: Boolean) =
        """{"protocol":"http","address":"${url.host}","port":${url.port},"uri":"${url.toString().trimEnd('/')}","local":$local,"relay":false}"""

    private suspend fun plexServer(baseUrl: HttpUrl): PlexDataSource {
        db.sourceDao().upsert(
            SourceEntity("px", SourceType.PLEX, "Plex", baseUrl.toString(), "anna", serverCapabilities = PlexCapabilities.of("m1")),
        )
        secrets.put(DataSourceRegistry.passwordKey("px"), PlexSecret("m1", "account").encode())
        registry.reload()
        return registry["px"] as PlexDataSource
    }

    @Test
    fun `a network change with an address that answers asks nothing of plex_tv`() = runTest {
        val source = plexServer(mockServer.url("/"))

        assertNull(addresses.check(source))
        assertEquals(listOf("/identity"), requests)
    }

    @Test
    fun `a network change with an address that doesn't answer looks for a new one at plex_tv`() = runTest {
        val source = plexServer(deadAddress)

        val moved = addresses.check(source) as PlexDataSource
        assertEquals(mockServer.url("/"), moved.server.baseUrl)
        assertEquals(mockServer.url("/").toString(), db.sourceDao().get("px")?.baseUrl)
        assertTrue(requests.any { it.startsWith("/plextv") })
    }
}
