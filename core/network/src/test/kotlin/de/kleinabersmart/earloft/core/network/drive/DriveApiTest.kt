package de.kleinabersmart.earloft.core.network.drive

import de.kleinabersmart.earloft.core.network.HttpStatusException
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class DriveApiTest {

    private lateinit var server: MockWebServer
    private lateinit var api: DriveApi

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        api = DriveApi(OkHttpClient(), server.url("/"))
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").addHeader("Date", "Mon, 30 Nov 2026 12:00:00 GMT").body(body).build()

    @Test
    fun `listing pages through the app folder with the token`() = runTest {
        server.enqueue(json("""{"files":[{"id":"a","name":"device-1.json.gz","md5Checksum":"m1","modifiedTime":"2026-11-30T12:00:00.000Z","appProperties":{"deviceName":"Pixel"}}],"nextPageToken":"p2"}"""))
        server.enqueue(json("""{"files":[{"id":"b","name":"device-2.json.gz"}]}"""))
        val times = mutableListOf<Long>()

        val files = api.list("tok") { serverMs, _ -> times += serverMs }

        assertEquals(listOf("a", "b"), files.map { it.id })
        assertEquals("Pixel", files[0].appProperties["deviceName"])
        assertEquals(1796040000000, files[0].modifiedAtMs)
        val first = server.takeRequest()
        assertEquals("Bearer tok", first.headers["Authorization"])
        assertEquals("appDataFolder", first.url.queryParameter("spaces"))
        assertEquals("p2", server.takeRequest().url.queryParameter("pageToken"))
        assertEquals(2, times.size)
    }

    @Test
    fun `the account comes from the about call`() = runTest {
        server.enqueue(json("""{"user":{"displayName":"Ann","emailAddress":"ann@example.org"}}"""))
        server.enqueue(json("""{"user":{}}"""))

        assertEquals("ann@example.org", api.accountEmail("tok"))
        assertNull(api.accountEmail("tok"))

        val request = server.takeRequest()
        assertEquals("/drive/v3/about", request.url.encodedPath)
        assertEquals("user(emailAddress)", request.url.queryParameter("fields"))
        assertEquals("Bearer tok", request.headers["Authorization"])
    }

    @Test
    fun `creating sends metadata and contents in one multipart request`() = runTest {
        server.enqueue(json("""{"id":"new","name":"device-1.json.gz","md5Checksum":"x"}"""))

        val file = api.create("tok", "device-1.json.gz", mapOf("format" to "1"), byteArrayOf(1, 2, 3))

        assertEquals("new", file.id)
        val request = server.takeRequest()
        assertEquals("/upload/drive/v3/files", request.url.encodedPath)
        assertEquals("multipart", request.url.queryParameter("uploadType"))
        assertTrue(request.headers["Content-Type"]!!.startsWith("multipart/related"))
        val body = request.body!!.utf8()
        assertTrue(body.contains(""""parents":["appDataFolder"]"""))
        assertTrue(body.contains(""""appProperties":{"format":"1"}"""))
    }

    @Test
    fun `updating replaces the contents, downloading reads them`() = runTest {
        server.enqueue(json("""{"id":"a","md5Checksum":"m2"}"""))
        server.enqueue(MockResponse.Builder().body(okio.Buffer().write(byteArrayOf(9, 8, 7))).build())

        val updated = api.update("tok", "a", byteArrayOf(4, 5))
        val bytes = api.download("tok", "a")

        assertEquals("m2", updated.md5Checksum)
        assertArrayEquals(byteArrayOf(9, 8, 7), bytes)
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("media", patch.url.queryParameter("uploadType"))
        assertEquals("media", server.takeRequest().url.queryParameter("alt"))
    }

    @Test
    fun `an expired token is an auth error, a missing file counts as deleted`() = runTest {
        server.enqueue(json("{}", code = 401))
        server.enqueue(json("{}", code = 404))
        try {
            api.list("old")
            fail()
        } catch (e: HttpStatusException) {
            assertTrue(e.isAuthError)
        }
        api.delete("tok", "gone")
        assertEquals("DELETE", server.takeRequest().let { server.takeRequest() }.method)
    }
}
