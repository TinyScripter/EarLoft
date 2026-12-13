package de.kleinabersmart.earloft.core.network

import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsApi
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsAuthInterceptor
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsSentTokenInterceptor
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsServer
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsServerRegistry
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsTokenAuthenticator
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsTokenRefresher
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinServerRegistry
import de.kleinabersmart.earloft.core.network.plex.PlexServerRegistry
import de.kleinabersmart.earloft.core.network.podcast.FeedAuthRegistry
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicServerRegistry
import de.kleinabersmart.earloft.core.network.webdav.WebDavAuthInterceptor
import de.kleinabersmart.earloft.core.network.webdav.WebDavServer
import de.kleinabersmart.earloft.core.network.webdav.WebDavServerRegistry
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** Two accounts on one server: each stream signs in as the account it names ([forAccount]), never visible to the server. */
class AccountInterceptorTest {

    private lateinit var mockServer: MockWebServer
    private val abs = AbsServerRegistry()
    private val webDav = WebDavServerRegistry()
    private val renewed = mutableListOf<Pair<String, String>>()
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        mockServer = MockWebServer().apply { start() }
        val refresher = object : AbsTokenRefresher {
            override fun renewBlocking(serverId: String, rejected: String): String {
                renewed += serverId to rejected
                return "$serverId-new"
            }
        }
        client = OkHttpClient.Builder()
            .addInterceptor(AccountInterceptor())
            .addInterceptor(AbsSentTokenInterceptor(abs))
            .addNetworkInterceptor(AbsAuthInterceptor(abs))
            .addNetworkInterceptor(
                WebDavAuthInterceptor(webDav, SubsonicServerRegistry(), JellyfinServerRegistry(), abs, PlexServerRegistry(), FeedAuthRegistry()),
            )
            .authenticator(AbsTokenAuthenticator(abs) { refresher })
            .build()
    }

    @After
    fun tearDown() {
        mockServer.close()
    }

    private fun load(url: HttpUrl) = client.newCall(Request.Builder().url(url).build()).execute().close()

    @Test
    fun `two users of one audiobookshelf each stream with their own token`() {
        val parent = AbsServer("parent", mockServer.url("/abs/"), "t1")
        val kids = AbsServer("kids", parent.baseUrl, "t2")
        abs.replaceAll(listOf(parent, kids))
        repeat(2) { mockServer.enqueue(MockResponse.Builder().body("audio").build()) }

        for ([server, token] in listOf(parent to "t1", kids to "t2")) {
            load(AbsApi(client).fileUrl(server, "item", "ino").forAccount(server.serverId))
            val sent = mockServer.takeRequest()
            assertEquals("Bearer $token", sent.headers["Authorization"])
            assertNull(sent.url.queryParameter(ACCOUNT_PARAMETER))
        }
    }

    @Test
    fun `a rejected stream renews the token of its own account`() {
        val parent = AbsServer("parent", mockServer.url("/abs/"), "t1")
        val kids = AbsServer("kids", parent.baseUrl, "t2")
        abs.replaceAll(listOf(parent, kids))
        mockServer.enqueue(MockResponse.Builder().code(401).build())
        mockServer.enqueue(MockResponse.Builder().body("audio").build())

        load(AbsApi(client).fileUrl(kids, "item", "ino").forAccount(kids.serverId))

        assertEquals(listOf("kids" to "t2"), renewed)
        assertEquals("Bearer t2", mockServer.takeRequest().headers["Authorization"])
        val retried = mockServer.takeRequest()
        assertEquals("Bearer kids-new", retried.headers["Authorization"])
        assertNull(retried.url.queryParameter(ACCOUNT_PARAMETER))
    }

    @Test
    fun `two users of one share each load with their own password`() {
        val parent = WebDavServer("parent", mockServer.url("/dav/"), "papa", "pw1")
        val kids = WebDavServer("kids", parent.baseUrl, "kinder", "pw2")
        webDav.replaceAll(listOf(parent), WebDavServerRegistry.Group.MUSIC)
        webDav.replaceAll(listOf(kids), WebDavServerRegistry.Group.BOOKS)
        repeat(2) { mockServer.enqueue(MockResponse.Builder().body("audio").build()) }

        for ([share, user, password] in listOf(Triple(parent, "papa", "pw1"), Triple(kids, "kinder", "pw2"))) {
            load(share.loadUrl("Album/01 Song.flac"))
            val sent = mockServer.takeRequest()
            assertEquals(Credentials.basic(user, password, Charsets.UTF_8), sent.headers["Authorization"])
            assertEquals("/dav/Album/01%20Song.flac", sent.url.encodedPath)
            assertNull(sent.url.queryParameter(ACCOUNT_PARAMETER))
        }
    }

    @Test
    fun `an account of another server leaves the choice to the address`() {
        val share = WebDavServer("share", mockServer.url("/dav/"), "papa", "pw1")
        webDav.replaceAll(listOf(share))
        mockServer.enqueue(MockResponse.Builder().body("audio").build())

        load(share.fileUrl("01.flac").forAccount("someone-else"))

        val sent = mockServer.takeRequest()
        assertEquals(Credentials.basic("papa", "pw1", Charsets.UTF_8), sent.headers["Authorization"])
        assertNull(sent.url.queryParameter(ACCOUNT_PARAMETER))
    }

    @Test
    fun `the address without the account is the one the server knows`() {
        val url = mockServer.url("/dav/01.flac?x=1")

        assertEquals(url, url.forAccount("a").withoutAccount())
        assertEquals(url, url.withoutAccount())
    }
}
