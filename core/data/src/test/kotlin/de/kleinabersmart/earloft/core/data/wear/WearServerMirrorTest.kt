package de.kleinabersmart.earloft.core.data.wear

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.datasource.jellyfin.JellyfinDataSourceFactory
import de.kleinabersmart.earloft.core.datasource.local.LocalDataSource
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The watch's copy of the phone's servers: when it keeps the credentials and when it asks again (Wear concept 6). */
@RunWith(RobolectricTestRunner::class)
class WearServerMirrorTest {

    private class MemorySecrets : SecretStore {
        val values = HashMap<String, String>()
        override suspend fun get(key: String): String? = values[key]
        override suspend fun put(key: String, value: String) { values[key] = value }
        override suspend fun remove(key: String) { values.remove(key) }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: EarLoftDatabase
    private val secrets = MemorySecrets()
    private lateinit var mirror: WearServerMirror

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient()
        val registry = DataSourceRegistry(
            localDataSource = LocalDataSource(context),
            sourceDao = db.sourceDao(),
            secretStore = secrets,
            subsonicFactory = SubsonicDataSourceFactory(context, SubsonicApi(client)),
            serverRegistry = SubsonicServerRegistry(),
            jellyfinFactory = JellyfinDataSourceFactory(context, JellyfinApi(client, JellyfinClientInfo("Test", "1"))),
            jellyfinRegistry = JellyfinServerRegistry(),
            plexFactory = PlexDataSourceFactory(context, PlexApi(client, PlexClientInfo("Test", "1"))),
            plexRegistry = PlexServerRegistry(),
            webDavFactory = WebDavDataSourceFactory(context, WebDavClient(client), RemoteTagReader(context, client)),
            webDavRegistry = WebDavServerRegistry(),
            librarySettings = LibrarySettings(context),
        )
        mirror = WearServerMirror(db, db.sourceDao(), db.libraryDao(), secrets, registry, CredentialsStamps(secrets), emptySet())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun server(type: SourceType, baseUrl: String, stamp: String? = "s1", username: String = "anna") =
        MirroredServer("px", type, "Server", baseUrl, username, 0, formPost = false, credentialsStamp = stamp)

    /** Mirrors [first], stores a secret for it as the phone's answer would, then mirrors [then]. @return the servers asked again. */
    private suspend fun move(first: MirroredServer, then: MirroredServer): Set<String> {
        mirror.apply(listOf(first))
        mirror.storePassword("px", "secret", deviceId = "earloft-c1")
        return mirror.apply(listOf(then))
    }

    private suspend fun secret() = secrets.get(DataSourceRegistry.passwordKey("px"))

    @Test
    fun `a server switched off on the phone is switched off here and keeps its password`() = runTest {
        val on = server(SourceType.SUBSONIC, "https://music.example.org/")

        assertEquals(emptySet<String>(), move(on, on.copy(enabled = false)))
        assertEquals(false, db.sourceDao().get("px")?.enabled)
        assertEquals("secret", secret())
        // What the phone publishes says so too.
        assertEquals(listOf(false), mirror.servers().first().map { it.enabled })

        mirror.apply(listOf(on))
        assertEquals(true, db.sourceDao().get("px")?.enabled)
        assertEquals("secret", secret())
    }

    @Test
    fun `a Plex server keeps its token when the phone moves it to another address`() = runTest {
        val home = server(SourceType.PLEX, "http://192.168.0.144:32400/")
        val relay = server(SourceType.PLEX, "https://1-2-3-4.abc.plex.direct:8443/")

        assertEquals(emptySet<String>(), move(home, relay))
        assertEquals("secret", secret())
        assertEquals("earloft-c1", secrets.get(DataSourceRegistry.deviceIdKey("px")))
        assertEquals("https://1-2-3-4.abc.plex.direct:8443/", db.sourceDao().get("px")?.baseUrl)
    }

    @Test
    fun `a Plex server with a new token on the phone is asked again, also at the same address`() = runTest {
        val home = server(SourceType.PLEX, "http://192.168.0.144:32400/")

        assertEquals(setOf("px"), move(home, home.copy(credentialsStamp = "s2")))
        assertNull(secret())
    }

    @Test
    fun `a Plex server of another user or without a stamp is asked again on another host`() = runTest {
        val home = server(SourceType.PLEX, "http://192.168.0.144:32400/")
        val relay = server(SourceType.PLEX, "https://1-2-3-4.abc.plex.direct:8443/")

        assertEquals(setOf("px"), move(home, relay.copy(username = "ben")))
        assertEquals(setOf("px"), move(home.copy(credentialsStamp = null), relay.copy(credentialsStamp = null)))
        assertNull(secret())
    }

    @Test
    fun `other servers still give their credentials up on another host`() = runTest {
        val first = server(SourceType.JELLYFIN, "https://music.example.org/")

        assertEquals(setOf("px"), move(first, first.copy(baseUrl = "https://other.example.org/")))
        assertNull(secret())
    }
}
