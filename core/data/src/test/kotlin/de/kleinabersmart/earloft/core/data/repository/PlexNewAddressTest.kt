package de.kleinabersmart.earloft.core.data.repository

import de.kleinabersmart.earloft.core.network.plex.PlexApi
import de.kleinabersmart.earloft.core.network.plex.PlexClientInfo
import de.kleinabersmart.earloft.core.network.plex.PlexServer
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Dns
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
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

/** Choosing another address of a set-up Plex server when its own doesn't answer (away from home, concept 16). */
@RunWith(RobolectricTestRunner::class)
class PlexNewAddressTest {

    private lateinit var mockServer: MockWebServer
    private lateinit var signIn: PlexSignIn
    private val requests = mutableListOf<String>()

    /** An address where nothing listens (the home network seen from outside). */
    private val deadAddress: HttpUrl = ServerSocket(0).use { "http://127.0.0.1:${it.localPort}/".toHttpUrl() }

    /** What plex.tv lists for the server; the mock server is its address "from outside". */
    private var connections = ""

    @Before
    fun setUp() {
        mockServer = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    synchronized(requests) { requests += request.url.encodedPath }
                    return when (request.url.encodedPath) {
                        "/identity" -> json("""{"MediaContainer":{"machineIdentifier":"m1"}}""")
                        // Slow addresses: the server itself, and another one at the same place.
                        "/slow/identity" -> json("""{"MediaContainer":{"machineIdentifier":"m1"}}""", SLOW_MS)
                        "/slow-other/identity" -> json("""{"MediaContainer":{"machineIdentifier":"m2"}}""", SLOW_MS)
                        // Like plex.tv: a shared server's own token isn't an account token.
                        "/plextv/api/v2/resources" -> if (request.headers["X-Plex-Token"] != "account") {
                            MockResponse.Builder().code(401).build()
                        } else json(
                            """[{"name":"plex","provides":"server","clientIdentifier":"m1","owned":true,"connections":[$connections]}]""",
                        )
                        else -> MockResponse.Builder().code(404).build()
                    }
                }
            }
            start()
        }
        // plex.tv is the mock server too.
        val client = OkHttpClient.Builder()
            // `…plex.direct` names point here, like the real ones point to the IP they contain; so does a name on the internet.
            .dns { host ->
                if (host.endsWith(".plex.direct") || host == OUTSIDE_NAME) listOf(InetAddress.getLoopbackAddress()) else Dns.SYSTEM.lookup(host)
            }
            .addInterceptor { chain ->
                val request = chain.request()
                if (request.url.host != "clients.plex.tv") return@addInterceptor chain.proceed(request)
                val url = mockServer.url("/plextv" + request.url.encodedPath).newBuilder().encodedQuery(request.url.encodedQuery).build()
                chain.proceed(request.newBuilder().url(url).build())
            }
            .build()
        signIn = PlexSignIn(PlexApi(client, PlexClientInfo("Pixel", "1.0")))
    }

    @After
    fun tearDown() {
        mockServer.close()
    }

    private fun json(body: String, delayMs: Long = 0) = MockResponse.Builder()
        .addHeader("Content-Type", "application/json")
        .headersDelay(delayMs, TimeUnit.MILLISECONDS)
        .body(body)
        .build()

    private fun connection(url: HttpUrl, local: Boolean) =
        """{"protocol":"http","address":"${url.host}","port":${url.port},"uri":"${url.toString().trimEnd('/')}","local":$local,"relay":false}"""

    private fun server(baseUrl: HttpUrl, token: String = "account") =
        PlexServer("px", baseUrl, token = token, machineId = "m1", clientId = "earloft-c1")

    @Test
    fun `an address that no longer answers is replaced by one plex_tv lists for the server`() = runTest {
        val outside = mockServer.url("/")
        connections = listOf(connection(deadAddress, local = true), connection(outside, local = false)).joinToString(",")

        assertEquals(PlexAddress(outside), signIn.newAddress(server(deadAddress)))
    }

    @Test
    fun `the relay is marked as such`() = runTest {
        val relay = mockServer.url("/")
        connections = listOf(
            connection(deadAddress, local = true),
            """{"protocol":"https","address":"${relay.host}","port":${relay.port},"uri":"${relay.toString().trimEnd('/')}","local":false,"relay":true}""",
        ).joinToString(",")

        assertEquals(PlexAddress(relay, relay = true), signIn.newAddress(server(deadAddress)))
    }

    @Test
    fun `a shared server asks plex_tv with the account's token`() = runTest {
        val outside = mockServer.url("/")
        connections = listOf(connection(deadAddress, local = true), connection(outside, local = false)).joinToString(",")
        val shared = server(deadAddress, token = "shared")

        assertNull(signIn.newAddress(shared))
        assertEquals(PlexAddress(outside), signIn.newAddress(shared, accountToken = "account"))
    }

    @Test
    fun `an address typed in by hand stays even if it doesn't answer`() = runTest {
        connections = connection(mockServer.url("/"), local = false)

        assertNull(signIn.newAddress(server(deadAddress)))
    }

    @Test
    fun `a plex_direct address plex_tv no longer lists is replaced too (new public IP away from home)`() = runTest {
        val outside = mockServer.url("/")
        connections = connection(outside, local = false)
        val stale = deadAddress.newBuilder().host("1-2-3-4.abc.plex.direct").build()

        assertEquals(PlexAddress(outside), signIn.newAddress(server(stale)))
    }

    @Test
    fun `an unencrypted address only with the user's consent`() = runTest {
        val outside = mockServer.url("/")
        connections = listOf(connection(deadAddress, local = true), connection(outside, local = false)).joinToString(",")

        assertNull(signIn.newAddress(server(deadAddress), allowPlain = false))
        assertEquals(PlexAddress(outside), signIn.newAddress(server(deadAddress), allowPlain = true))
    }

    @Test
    fun `the consent to an unencrypted address only holds on the home network`() = runTest {
        // The server answers from outside under a public name, unencrypted.
        val outside = mockServer.url("/").newBuilder().host(OUTSIDE_NAME).build()
        connections = listOf(connection(deadAddress, local = true), connection(outside, local = false)).joinToString(",")

        assertNull(signIn.newAddress(server(deadAddress), allowPlain = true))

        // At home (a private address) the consent holds.
        val home = mockServer.url("/")
        connections = listOf(connection(deadAddress, local = true), connection(home, local = true), connection(outside, local = false))
            .joinToString(",")
        assertEquals(PlexAddress(home), signIn.newAddress(server(deadAddress), allowPlain = true))
    }

    @Test
    fun `an address that answers after all stays`() = runTest {
        val home = mockServer.url("/")
        connections = listOf(connection(home, local = true), connection(mockServer.url("/outside/"), local = false)).joinToString(",")

        assertNull(signIn.newAddress(server(home)))
    }

    @Test
    fun `the order decides, not who answers first, and the addresses are probed at once`() = runTest {
        val stranger = mockServer.url("/slow-other/")
        val outside = mockServer.url("/slow/")
        // The plain local address derived from the first one is the fast mock root, but comes after the one from outside.
        connections = listOf(
            connection(deadAddress, local = true),
            connection(stranger, local = true),
            connection(outside, local = false),
        ).joinToString(",")

        val started = System.nanoTime()
        val address = signIn.newAddress(server(deadAddress))
        val tookMs = (System.nanoTime() - started) / 1_000_000

        assertEquals(PlexAddress(outside), address)
        // One after the other it would take two delays.
        assertTrue("took $tookMs ms", tookMs < 2 * SLOW_MS - 300)
    }

    private companion object {
        const val SLOW_MS = 1_500L
        const val OUTSIDE_NAME = "plex.example.org"
    }
}
