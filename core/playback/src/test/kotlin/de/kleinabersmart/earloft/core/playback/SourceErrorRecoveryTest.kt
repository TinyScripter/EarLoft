package de.kleinabersmart.earloft.core.playback

import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.model.AppUris
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.FileNotFoundException
import java.io.IOException
import java.net.UnknownHostException
import java.time.Duration
import java.util.Collections

/** With a real ExoPlayer whose titles all fail to load: what it keeps (error, position, play state) decides what the recovery may do. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class SourceErrorRecoveryTest {

    /** Every attempt to open a title, in order. */
    private val opened = Collections.synchronizedList(mutableListOf<Uri>())
    private val failures = mutableListOf<PlaybackFailure>()
    private var canStream = true
    private var onDevice = emptySet<Long>()
    private var needsUser = false
    private var audioFree = true

    /** What every attempt to open a title fails with. */
    @Volatile private var failure: () -> IOException = { FileNotFoundException("gone") }
    private val connectionReturns = MutableSharedFlow<Unit>()
    private val scope = MainScope()

    private val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext())
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(DataSource.Factory { FailingDataSource() })
                // Without ExoPlayer's own attempts: each one counted here is a `prepare()`.
                .setLoadErrorHandlingPolicy(
                    object : DefaultLoadErrorHandlingPolicy(0) {
                        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long = C.TIME_UNSET
                    },
                ),
        )
        .build()

    init {
        player.addListener(
            SourceErrorRecovery(
                player,
                scope,
                dropUnreadableStream = { false },
                canStream = { canStream },
                isOnDevice = { it in onDevice },
                needsUser = { _, _ -> needsUser },
                connectionReturns = { connectionReturns },
                isAudioFree = { audioFree },
                onFailure = failures::add,
            ),
        )
    }

    @After
    fun release() {
        scope.cancel()
        player.release()
    }

    @Test
    fun `music tries three titles and stops at the first one`() {
        play(songs(1, 2, 3, 4, 5), start = 1)

        assertEquals(listOf("Song 2" to false, "Song 3" to false, "Song 2" to true), failures.map { it.title to it.stopped })
        assertEquals("each title once more", listOf(2L, 2, 3, 3, 4, 4), openedSongs())
        assertEquals(1, player.currentMediaItemIndex)
        assertNotNull("the error stays, so \"Try again\" knows what to do", player.playerError)
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `trying again starts over`() {
        play(songs(1, 2, 3, 4))
        failures.clear()
        opened.clear()

        player.prepare()
        settle()

        assertEquals(listOf(1L, 1, 2, 2, 3, 3), openedSongs())
        assertEquals("Song 1" to true, failures.last().let { it.title to it.stopped })
    }

    @Test
    fun `the last title of the queue ends it`() {
        play(songs(1, 2), start = 1)

        assertEquals(listOf("Song 2" to true), failures.map { it.title to it.stopped })
        assertEquals(1, player.currentMediaItemIndex)
    }

    @Test
    fun `without a network only titles on the device are tried`() {
        canStream = false
        onDevice = setOf(4)
        play(songs(1, 2, 3, 4, 5))

        assertEquals(listOf(1L, 1, 4, 4), openedSongs())
        assertEquals(listOf("Song 1" to false, "Song 1" to true), failures.map { it.title to it.stopped })
        assertEquals(0, player.currentMediaItemIndex)
    }

    @Test
    fun `repeating all doesn't go round and round`() {
        player.repeatMode = Player.REPEAT_MODE_ALL
        play(songs(1, 2))

        assertEquals(listOf(1L, 1, 2, 2), openedSongs())
        assertEquals("Song 1" to true, failures.last().let { it.title to it.stopped })
    }

    @Test
    fun `repeat one, spoken content and a missing permission stop at once`() {
        player.repeatMode = Player.REPEAT_MODE_ONE
        play(songs(1, 2))
        assertEquals(listOf("Song 1" to true), failures.map { it.title to it.stopped })

        failures.clear()
        player.repeatMode = Player.REPEAT_MODE_OFF
        play(listOf(item("https://example.org/part1.mp3", "Book"), item("https://example.org/part2.mp3", "Book")))
        assertEquals(listOf("Book" to true), failures.map { it.title to it.stopped })
        assertEquals(0, player.currentMediaItemIndex)

        failures.clear()
        needsUser = true
        play(songs(1, 2))
        assertEquals(listOf("Song 1" to true), failures.map { it.title to it.stopped })
        assertEquals(0, player.currentMediaItemIndex)
    }

    @Test
    fun `a paused queue that fails to load says nothing`() {
        player.setMediaItems(songs(1, 2))
        player.prepare()
        settle()

        assertEquals(emptyList<PlaybackFailure>(), failures)
        assertEquals(0, player.currentMediaItemIndex)
    }

    @Test
    fun `failures wait for the screen until something plays`() {
        val bus = PlaybackFailures()
        val first = PlaybackFailure("A", unreachable = false, stopped = false)
        val second = PlaybackFailure("B", unreachable = true, stopped = true)
        bus.post(first)
        bus.post(second)
        bus.onShown(first)
        assertEquals("a newer one stays", second, bus.latest.value)
        bus.onShown(second)
        assertNull(bus.latest.value)
        bus.post(first)
        bus.clear()
        assertNull(bus.latest.value)
    }

    @Test
    fun `a book plays on when the connection is back`() {
        loseConnection()
        play(book(), start = 1)
        assertEquals(listOf(PlaybackFailure("Book", unreachable = true, stopped = true)), failures)
        pass(Duration.ofMinutes(5))
        assertEquals("nothing is tried without a network", 2, opened.size)

        returnConnection()
        pass(Duration.ofSeconds(10))

        assertEquals("tried again, and once more", 4, opened.size)
        assertEquals("said only once", 1, failures.size)
        assertEquals(1, player.currentMediaItemIndex)
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `a silent server is asked again in growing intervals, but not forever`() {
        failure = ::unreachable
        play(book())
        pass(Duration.ofSeconds(20))
        assertEquals(4, opened.size)
        pass(Duration.ofSeconds(20))
        assertEquals("the next one takes longer", 4, opened.size)

        pass(Duration.ofMinutes(10))
        val tried = opened.size
        assertTrue("$tried", tried in 10..16)
        returnConnection()
        pass(Duration.ofMinutes(10))

        assertEquals(tried, opened.size)
        assertEquals(1, failures.size)
    }

    @Test
    fun `music plays on at the title that failed first`() {
        failure = ::unreachable
        play(songs(1, 2, 3, 4, 5), start = 1)
        assertEquals(1, player.currentMediaItemIndex)
        opened.clear()
        failures.clear()

        returnConnection()
        pass(Duration.ofSeconds(10))

        assertEquals("the others aren't tried again", listOf(2L, 2), openedSongs())
        assertEquals(emptyList<PlaybackFailure>(), failures)
    }

    @Test
    fun `nothing starts by itself after a pause, another choice, or while another app plays`() {
        loseConnection()
        play(book())
        player.pause()
        assertStaysSilent()
        player.play()
        assertStaysSilent()

        loseConnection()
        play(book())
        player.seekToDefaultPosition(1)
        assertStaysSilent()

        loseConnection()
        play(book())
        audioFree = false
        assertStaysSilent()
        audioFree = true
        assertStaysSilent()
    }

    @Test
    fun `a missing file or permission isn't tried again by itself`() {
        play(book())
        assertStaysSilent()

        needsUser = true
        loseConnection()
        play(book())
        assertStaysSilent()
    }

    @Test
    fun `trying again by hand reports the failure again`() {
        loseConnection()
        play(book())
        player.prepare()
        settle()

        assertEquals(2, failures.size)
    }

    private fun unreachable() = HttpDataSource.HttpDataSourceException(
        UnknownHostException("no network"),
        DataSpec(Uri.EMPTY),
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
    )

    private fun loseConnection() {
        canStream = false
        failure = ::unreachable
    }

    private fun returnConnection() {
        canStream = true
        scope.launch { connectionReturns.emit(Unit) }
    }

    private fun assertStaysSilent() {
        settle()
        val before = opened.size
        returnConnection()
        pass(Duration.ofMinutes(10))
        assertEquals(before, opened.size)
    }

    /** Lets [time] go by in small steps, so that the loads on their own threads keep up. */
    private fun pass(time: Duration) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(time.seconds.toInt()) {
            main.idleFor(Duration.ofSeconds(1))
            Thread.sleep(1)
        }
        settle()
    }

    private fun book() = listOf(item("https://example.org/part1.mp3", "Book"), item("https://example.org/part2.mp3", "Book"))

    private fun songs(vararg ids: Long) = ids.map { item(AppUris.song(it), "Song $it", mediaId = MediaIds.song(it)) }

    private fun item(uri: String, title: String, mediaId: String = uri) = MediaItem.Builder()
        .setMediaId(mediaId)
        .setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
        .build()

    private fun openedSongs() = opened.map { AppUris.parseSongId(it.toString()) }

    private fun play(items: List<MediaItem>, start: Int = 0) {
        opened.clear()
        player.setMediaItems(items, start, C.TIME_UNSET)
        player.playWhenReady = true
        player.prepare()
        settle()
    }

    /**
     * Until the player has stood still with its error for a while; the loads run on threads of their own. Robolectric's clock only moves
     * when told to, and the player looks for a failed load in delayed steps: without moving it, that depended on which thread was faster.
     */
    private fun settle() {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + 30_000
        var quietSince = System.currentTimeMillis()
        while (System.currentTimeMillis() - quietSince < 300) {
            check(System.currentTimeMillis() < deadline) { "The player did not come to rest" }
            main.idleFor(Duration.ofMillis(10))
            if (player.playbackState != Player.STATE_IDLE || player.playerError == null) quietSince = System.currentTimeMillis()
            Thread.sleep(5)
        }
    }

    private inner class FailingDataSource : BaseDataSource(/* isNetwork = */ false) {
        override fun open(dataSpec: DataSpec): Long {
            opened += dataSpec.uri
            throw failure()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = null
        override fun close() = Unit
    }
}
