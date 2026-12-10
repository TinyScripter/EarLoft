package de.kleinabersmart.earloft.cast

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList

/** Robolectric for `android.util.Log` in [HttpFileServer] and OkHttp. */
@RunWith(RobolectricTestRunner::class)
class RelayResourceTest {

    private val bytes = ByteArray(1000) { it.toByte() }
    private val client = OkHttpClient()
    private val share = MockWebServer()

    /** How the share answers a range: [RangeSupport.FULL] as most servers do. */
    @Volatile
    private var ranges = RangeSupport.FULL
    private val ranged = CopyOnWriteArrayList<String?>()

    private enum class RangeSupport { FULL, NONE, WRONG_START, ERROR }

    @Before
    fun setUp() {
        share.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.headers["Range"]
                ranged += range
                val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toLong() ?: 0
                val end = range?.substringAfter('-')?.toLongOrNull() ?: (bytes.size - 1L)
                return when (ranges) {
                    RangeSupport.ERROR -> MockResponse.Builder().code(503).build()
                    RangeSupport.NONE -> MockResponse.Builder().body(Buffer().write(bytes)).build()
                    RangeSupport.FULL, RangeSupport.WRONG_START -> {
                        val from = if (ranges == RangeSupport.WRONG_START) 0 else start
                        MockResponse.Builder()
                            .code(206)
                            .addHeader("Content-Range", "bytes $from-$end/${bytes.size}")
                            .body(Buffer().write(bytes.copyOfRange(from.toInt(), end.toInt() + 1)))
                            .build()
                    }
                }
            }
        }
        share.start()
    }

    @After
    fun tearDown() = share.close()

    private val url get() = share.url("/Musik/a.flac").toString()

    @Test
    fun `the file is fetched from the offset with a range`() {
        val resource = RelayResource(client, url, "audio/flac", bytes.size.toLong())

        assertArrayEquals(bytes.copyOfRange(300, 1000), resource.open(300).use { it.readBytes() })
        assertEquals("bytes=300-", ranged.single())
    }

    @Test
    fun `a share without ranges sends everything, the part before the offset is skipped`() {
        ranges = RangeSupport.NONE

        assertArrayEquals(bytes.copyOfRange(700, 1000), RelayResource(client, url, "audio/flac", 1000).open(700).use { it.readBytes() })
    }

    @Test
    fun `a range from the wrong place or an error is not relayed`() {
        ranges = RangeSupport.WRONG_START
        assertThrows(IOException::class.java) { RelayResource(client, url, "audio/flac", 1000).open(300) }

        ranges = RangeSupport.ERROR
        assertThrows(IOException::class.java) { RelayResource(client, url, "audio/flac", 1000).open(0) }
    }

    @Test
    fun `the length comes from a one byte range or the whole answer`() {
        assertEquals(1000L, RelayResource.probeLength(client, url))
        assertEquals("bytes=0-0", ranged.single())

        ranges = RangeSupport.NONE
        assertEquals(1000L, RelayResource.probeLength(client, url))

        ranges = RangeSupport.ERROR
        assertNull(RelayResource.probeLength(client, url))
    }

    @Test
    fun `the phone's server answers 502 when the share fails, and relays the file otherwise`() {
        val resource = RelayResource(client, url, "audio/flac", 1000)
        val server = HttpFileServer { path -> if (path == "/secret/f/1") resource else null }
        val port = server.start(0)
        try {
            fun get() = (URL("http://127.0.0.1:$port/secret/f/1").openConnection() as HttpURLConnection)
                .apply { setRequestProperty("Range", "bytes=100-") }

            val relayed = get()
            assertEquals(206, relayed.responseCode)
            assertEquals("bytes 100-999/1000", relayed.getHeaderField("Content-Range"))
            assertArrayEquals(bytes.copyOfRange(100, 1000), relayed.inputStream.readBytes())

            ranges = RangeSupport.ERROR
            assertEquals(502, get().responseCode)
        } finally {
            server.stop()
        }
    }
}
