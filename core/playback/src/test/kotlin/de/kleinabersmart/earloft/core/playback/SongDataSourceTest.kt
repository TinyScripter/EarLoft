package de.kleinabersmart.earloft.core.playback

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import de.kleinabersmart.earloft.core.data.repository.ResolvedPlayback
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.model.AppUris
import de.kleinabersmart.earloft.core.model.ReplayGain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException

@RunWith(RobolectricTestRunner::class)
class SongDataSourceTest {

    private var now = 0L
    private val health = SourceHealth(clock = { now })
    private val upstream = FakeUpstream()
    private val resolved = mutableListOf<Pair<Long, ReplayGain?>>()
    private val playing = PlayingSources()

    private val home = stream("home", "home:1", ReplayGain(trackGainDb = -3f))
    private val office = stream("office", "office:1", ReplayGain(trackGainDb = -4f))

    private fun dataSource(vararg candidates: ResolvedPlayback) =
        SongDataSource(
            upstream,
            { candidates.toList() },
            health,
            onResolved = { songId, rg -> resolved += songId to rg },
            onOpened = playing::record,
        )

    @Test
    fun `songs open through the song source, everything else through the pass-through`() {
        val others = FakeUpstream()
        val source = SongDataSource(upstream, { listOf(home) }, health, onResolved = { _, _ -> }, passThrough = others)

        source.open(spec(songId = 1))
        source.close()
        source.open(DataSpec(Uri.parse("https://feeds.example.com/episode.mp3")))

        assertEquals(listOf("home"), upstream.opened)
        assertEquals(listOf("feeds.example.com"), others.opened)
    }

    @Test
    fun `unreachable server falls back to the next source`() {
        upstream.unreachable += "home"

        val length = dataSource(home, office).open(spec(songId = 1))

        assertEquals(100L, length)
        assertEquals(listOf("home", "office"), upstream.opened)
        assertEquals(listOf(1L to office.replayGain), resolved)
        assertEquals(PlayedFrom(PlayedFrom.Kind.STREAM, "office"), playing.bySong.value[1L])
    }

    @Test
    fun `recently failed server is tried last, later first again`() {
        upstream.unreachable += "home"
        dataSource(home, office).open(spec(songId = 1))
        upstream.unreachable.clear()
        upstream.opened.clear()

        dataSource(home, office).open(spec(songId = 2))
        assertEquals(listOf("office"), upstream.opened)

        now += 3 * 60 * 1000L
        upstream.opened.clear()
        dataSource(home, office).open(spec(songId = 3))
        assertEquals(listOf("home"), upstream.opened)
    }

    @Test
    fun `seeking stays on the source that delivered the start`() {
        upstream.unreachable += "home"
        dataSource(home, office).open(spec(songId = 1))
        upstream.unreachable.clear()
        now += 3 * 60 * 1000L
        upstream.opened.clear()

        dataSource(home, office).open(spec(songId = 1, position = 5000))
        assertEquals(listOf("office"), upstream.opened)

        // No switching in the middle of the file, even if the source fails.
        upstream.unreachable += "office"
        upstream.opened.clear()
        assertThrows(IOException::class.java) { dataSource(home, office).open(spec(songId = 1, position = 5000)) }
        assertEquals(listOf("office"), upstream.opened)
    }

    @Test
    fun `download is never marked unreachable, all failing throws`() {
        val download = ResolvedPlayback(PlaybackLocation.LocalFile(Uri.parse("file:///dl/1.flac")), null, sourceId = null)
        upstream.unreachable += listOf("home", "1.flac")

        assertThrows(IOException::class.java) { dataSource(download, home).open(spec(songId = 1)) }
        upstream.unreachable.clear()
        upstream.opened.clear()

        dataSource(download, home).open(spec(songId = 2))
        assertEquals(listOf("1.flac"), upstream.opened)
        assertEquals(PlayedFrom(PlayedFrom.Kind.DOWNLOAD, null), playing.bySong.value[2L])
    }

    @Test
    fun `local file counts as device, opening in the middle records nothing`() {
        val local = ResolvedPlayback(PlaybackLocation.LocalFile(Uri.parse("content://media/7")), null, sourceId = "local")
        dataSource(local, home).open(spec(songId = 3))
        assertEquals(PlayedFrom(PlayedFrom.Kind.DEVICE, "local"), playing.bySong.value[3L])

        // Only the start is reported: a jump into the middle of the file says nothing about where the title plays from.
        dataSource(home).open(spec(songId = 4, position = 5000))
        assertEquals(null, playing.bySong.value[4L])
    }

    @Test
    fun `over mobile data a cached original beats the conversion, seeking keeps the version`() {
        // On the same server as the original, like every transcode; the fake upstream names it after its path.
        val opus = ResolvedPlayback(
            PlaybackLocation.Remote(Uri.parse("http://home/home-opus"), "home:1:opus-128"), null, sourceId = "home", transcodedTo = "opus" to 128,
        )
        fun open(songId: Long, position: Long, cached: Set<String>, vararg candidates: ResolvedPlayback) =
            SongDataSource(upstream, { candidates.toList() }, health, onResolved = { _, _ -> }, onOpened = playing::record, isFullyCached = { it in cached })
                .open(spec(songId, position))

        // The original is already completely in the cache: costs nothing, so that one.
        open(1, 0, setOf("home:1"), opus, home)
        assertEquals(listOf("home"), upstream.opened)
        assertEquals(PlayedFrom(PlayedFrom.Kind.STREAM, "home"), playing.bySong.value[1L])

        upstream.opened.clear()
        open(2, 0, emptySet(), opus, home)
        assertEquals(listOf("home-opus"), upstream.opened)
        assertEquals(PlayedFrom(PlayedFrom.Kind.STREAM, "home", "opus" to 128), playing.bySong.value[2L])

        // Switched to Wi-Fi, the transcode is no longer a candidate: seeking still stays with it.
        upstream.opened.clear()
        open(2, 5000, emptySet(), home)
        assertEquals(listOf("home-opus"), upstream.opened)
    }

    @Test
    fun `cached originals move only ahead of conversions`() {
        val download = ResolvedPlayback(PlaybackLocation.LocalFile(Uri.parse("file:///dl/1.flac")), null, sourceId = null)
        val opus = home.copy(location = PlaybackLocation.Remote(Uri.parse("http://home-opus/stream"), "home:1:opus-128"), transcodedTo = "opus" to 128)
        assertEquals(listOf(download, office, opus, home), listOf(download, opus, home, office).preferCachedOriginals { it == "office:1" })
        // Without a transcode everything stays as it is.
        assertEquals(listOf(home, office), listOf(home, office).preferCachedOriginals { it == "office:1" })
    }

    /** The server "home" answers only at "home2" now; [recover] finds that once (like `PlexAddresses`). */
    private inner class MovingServer {
        var address = "home"
        val recovered = mutableListOf<String>()

        fun dataSource(vararg others: ResolvedPlayback) = SongDataSource(
            upstream,
            { listOf(stream(address, "home:1", home.replayGain!!).copy(sourceId = "home")) + others },
            health,
            onResolved = { songId, rg -> resolved += songId to rg },
            recoverAddress = { sourceId ->
                recovered += sourceId
                (sourceId == "home" && address == "home").also { if (it) address = "home2" }
            },
        )
    }

    @Test
    fun `a server that doesn't answer is tried again at its new address`() {
        upstream.silent += "home"
        val server = MovingServer()

        assertEquals(100L, server.dataSource().open(spec(songId = 1)))
        assertEquals(listOf("home", "home2"), upstream.opened)
        assertEquals(listOf("home"), server.recovered)

        // Also in the middle of the file: same cache key, so the same file at the new address.
        upstream.opened.clear()
        server.dataSource().open(spec(songId = 1, position = 5000))
        assertEquals(listOf("home2"), upstream.opened)
    }

    @Test
    fun `in the middle of the file a server that moved to an address without that version gives the title up at once`() {
        dataSource(home).open(spec(songId = 1))
        upstream.opened.clear()
        // Now only the relay, which passes a transcode: the original at the home address doesn't answer anymore.
        val relay = ResolvedPlayback(
            PlaybackLocation.Remote(Uri.parse("https://relay/start.ogg"), "home:1:opus-192"), null, sourceId = "home", transcodedTo = "opus" to 192,
        )

        assertThrows(FileNotFoundException::class.java) { dataSource(relay, office).open(spec(songId = 1, position = 5000)) }
        assertEquals(emptyList<String>(), upstream.opened)
        // Loaded anew from the start of the file: the relay.
        dataSource(relay, office).open(spec(songId = 1))
        assertEquals(listOf("relay"), upstream.opened)
    }

    @Test
    fun `another server's other address doesn't count as a move`() {
        dataSource(home).open(spec(songId = 1))
        upstream.opened.clear()

        dataSource(office).open(spec(songId = 1, position = 5000))
        assertEquals(listOf("home"), upstream.opened)
    }

    @Test
    fun `another source that plays comes first, an HTTP error or a recent search finds no new address`() {
        upstream.silent += "home"
        val server = MovingServer()
        server.dataSource(office).open(spec(songId = 1))
        assertEquals(emptyList<String>(), server.recovered)

        // The server answered with an error: it didn't move.
        upstream.silent.clear()
        upstream.httpErrors += "home"
        assertThrows(IOException::class.java) { server.dataSource().open(spec(songId = 2)) }
        assertEquals(emptyList<String>(), server.recovered)

        // Not found: the next titles don't ask again for a while.
        upstream.httpErrors.clear()
        upstream.silent += "home"
        server.address = "elsewhere"
        upstream.silent += "elsewhere"
        assertThrows(IOException::class.java) { server.dataSource().open(spec(songId = 3)) }
        assertThrows(IOException::class.java) { server.dataSource().open(spec(songId = 4)) }
        assertEquals(listOf("home"), server.recovered)
        now += 3 * 60 * 1000L
        assertThrows(IOException::class.java) { server.dataSource().open(spec(songId = 5)) }
        assertEquals(listOf("home", "home"), server.recovered)
    }

    private fun spec(songId: Long, position: Long = 0) =
        DataSpec.Builder().setUri(AppUris.song(songId)).setPosition(position).build()

    private fun stream(host: String, key: String, replayGain: ReplayGain) =
        ResolvedPlayback(PlaybackLocation.Remote(Uri.parse("http://$host/stream"), key), replayGain, sourceId = host)

    /**
     * Opens everything except the hosts or file names in [unreachable] (plain error), [silent] (no connection, like
     * `OkHttpDataSource`) and [httpErrors] (the server answers 503).
     */
    private class FakeUpstream : DataSource {
        val unreachable = mutableSetOf<String>()
        val silent = mutableSetOf<String>()
        val httpErrors = mutableSetOf<String>()
        val opened = mutableListOf<String>()

        override fun open(dataSpec: DataSpec): Long {
            val name = dataSpec.uri.lastPathSegment?.takeIf { it.startsWith("home-") }
                ?: dataSpec.uri.host?.takeIf { it.isNotEmpty() }
                ?: dataSpec.uri.lastPathSegment.orEmpty()
            opened += name
            if (name in unreachable) throw IOException("$name unreachable")
            if (name in silent) {
                throw HttpDataSource.HttpDataSourceException(
                    ConnectException("$name doesn't answer"),
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            if (name in httpErrors) {
                throw HttpDataSource.InvalidResponseCodeException(503, "Unavailable", null, emptyMap(), dataSpec, ByteArray(0))
            }
            return 100
        }

        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun read(buffer: ByteArray, offset: Int, length: Int) = -1
        override fun getUri(): Uri? = null
        override fun close() = Unit
    }
}
