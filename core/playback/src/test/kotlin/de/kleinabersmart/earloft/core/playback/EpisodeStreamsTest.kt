package de.kleinabersmart.earloft.core.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.UnknownHostException

/** A server that inserts advertising: the feed's address leads to one version of the file today and to another one tomorrow. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class EpisodeStreamsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var cache: SimpleCache
    private lateinit var streams: EpisodeStreams
    private val server = AdServer()

    @Before
    fun setUp() {
        cache = SimpleCache(tempFolder.newFolder("streams"), NoOpCacheEvictor(), StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext()))
        streams = EpisodeStreams(cache)
        server.offer("v1", "A".repeat(100))
    }

    @After
    fun tearDown() {
        cache.release()
    }

    private fun source(): DataSource = EpisodeStreamSource.Factory(
        streams,
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(PinnedStreamSource.Factory(streams) { server.Connection() }),
    ).createDataSource()

    private fun read(position: Long = 0, bytes: Int = C.LENGTH_UNSET, key: String = KEY): String {
        val source = source()
        try {
            val length = source.open(DataSpec.Builder().setUri(FEED).setKey(key).setPosition(position).build())
            val wanted = if (bytes == C.LENGTH_UNSET) length.toInt() else bytes
            val buffer = ByteArray(wanted)
            var read = 0
            while (read < wanted) {
                val count = source.read(buffer, read, wanted - read)
                if (count == C.RESULT_END_OF_INPUT) break
                read += count
            }
            return String(buffer, 0, read)
        } finally {
            source.close()
        }
    }

    /** The app was closed and opened again: only the cache on the disk remains. */
    private fun restartApp() {
        streams = EpisodeStreams(cache)
    }

    @Test
    fun `an episode stays with its version while the feed already offers another one`() {
        assertEquals("A".repeat(20), read(bytes = 20))
        server.offer("v2", "B".repeat(130))

        assertEquals("A".repeat(40), read(position = 60))

        assertEquals(listOf(FEED, "https://cdn.example.com/v1"), server.asked)
    }

    @Test
    fun `days later the cached start goes on in the same version`() {
        read(bytes = 20)
        server.offer("v2", "B".repeat(130))
        restartApp()

        assertEquals("A".repeat(100), read())
    }

    @Test
    fun `a gone address is found again through the feed if the file is the same`() {
        read(bytes = 20)
        // The signature in the address has expired.
        server.files["v1-new"] = server.files.remove("v1")!!
        server.offered = "v1-new"

        assertEquals("A".repeat(50), read(position = 50))
        // Not cached yet either: the new address is known now.
        assertEquals("A".repeat(10), read(position = 30, bytes = 10))

        assertEquals(listOf(FEED, "https://cdn.example.com/v1", FEED, "https://cdn.example.com/v1-new"), server.asked)
    }

    @Test
    fun `parts of two versions are never mixed`() {
        read(bytes = 20)
        server.files.remove("v1")
        server.offer("v2", "B".repeat(130))
        restartApp()

        // The start is cached, the rest belongs to a file that is gone: the player has to load anew.
        assertThrows(StreamVersionChangedException::class.java) { read() }

        assertEquals("B".repeat(130), read())
        assertEquals("B".repeat(10), read(position = 120))
        assertEquals("One version stays cached", 1, cache.keys.size)
    }

    @Test
    fun `a position beyond the end of the shorter new version is a change, too`() {
        read(bytes = 20)
        server.files.remove("v1")
        server.offer("v2", "B".repeat(60))

        assertThrows(StreamVersionChangedException::class.java) { read(position = 80) }
        assertEquals("B".repeat(60), read())
    }

    @Test
    fun `at the start the new version simply takes the place of the old one`() {
        read(bytes = 20)
        // The system cleared the content but the app still knows the version.
        cache.keys.toList().forEach(cache::removeResource)
        server.files.remove("v1")
        server.offer("v2", "B".repeat(130))

        assertEquals("B".repeat(130), read())
    }

    @Test
    fun `without a network the version is kept`() {
        read()
        server.reachable = false
        restartApp()

        assertEquals("A".repeat(100), read())

        cache.keys.toList().forEach(cache::removeResource)
        assertThrows(IOException::class.java) { read(position = 50) }
        server.reachable = true
        server.offer("v2", "B".repeat(130))
        assertEquals("A".repeat(50), read(position = 50))
    }

    @Test
    fun `a server without redirects is recognized by the length`() {
        server.redirects = false
        read(bytes = 20)
        server.offer("v2", "B".repeat(130))

        assertThrows(StreamVersionChangedException::class.java) { read(position = 50) }
        assertEquals("B".repeat(130), read())
    }

    @Test
    fun `what was cached without a version is not used`() {
        // The app's previous version cached episodes like books.
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory { server.Connection() }.createDataSource().apply {
            open(DataSpec.Builder().setUri(FEED).setKey(UNVERSIONED_KEY).build())
            read(ByteArray(20), 0, 20)
            close()
        }
        server.offer("v2", "B".repeat(130))

        assertEquals("B".repeat(130), read())
        assertTrue(UNVERSIONED_KEY !in cache.keys)
    }

    @Test
    fun `books keep their key and their address`() {
        read(bytes = 20, key = "book:server:1:file")
        read(position = 50, key = "book:server:1:file")

        assertEquals(setOf("book:server:1:file"), cache.keys)
        assertEquals(listOf(FEED, FEED), server.asked)
    }

    /** Leads [FEED] to the version [offered]; [files] by name on another host. */
    private class AdServer {
        val files = mutableMapOf<String, String>()
        var offered = ""
        var redirects = true
        var reachable = true
        val asked = mutableListOf<String>()

        fun offer(name: String, content: String) {
            files[name] = content
            offered = name
        }

        inner class Connection : DataSource {
            private var uri: Uri? = null
            private var rest = ""
            private var total = 0

            override fun addTransferListener(transferListener: TransferListener) = Unit

            override fun open(dataSpec: DataSpec): Long {
                fun refuse(status: Int): Nothing =
                    throw HttpDataSource.InvalidResponseCodeException(status, null, null, emptyMap(), dataSpec, ByteArray(0))
                if (!reachable) {
                    throw HttpDataSource.HttpDataSourceException(UnknownHostException(), dataSpec, 2001, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
                }
                asked += dataSpec.uri.toString()
                val name = if (dataSpec.uri.toString() == FEED) offered else dataSpec.uri.lastPathSegment!!
                val content = files[name] ?: refuse(403)
                if (dataSpec.position > content.length) refuse(416)
                uri = if (redirects) Uri.parse("https://cdn.example.com/$name") else dataSpec.uri
                total = content.length
                rest = content.drop(dataSpec.position.toInt())
                if (dataSpec.length != C.LENGTH_UNSET.toLong()) rest = rest.take(dataSpec.length.toInt())
                return rest.length.toLong()
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (rest.isEmpty()) return C.RESULT_END_OF_INPUT
                val part = rest.take(length)
                part.toByteArray().copyInto(buffer, offset)
                rest = rest.drop(part.length)
                return part.length
            }

            override fun getUri(): Uri? = uri

            override fun getResponseHeaders(): Map<String, List<String>> = mapOf("content-range" to listOf("bytes 0-0/$total"))

            override fun close() = Unit
        }
    }

    private companion object {
        const val FEED = "https://podcast.example.com/episode.mp3"
        const val KEY = "book:episode:feed:guid:https://podcast.example.com/episode.mp3"
        const val UNVERSIONED_KEY = "book:feed:guid:https://podcast.example.com/episode.mp3"
    }
}
