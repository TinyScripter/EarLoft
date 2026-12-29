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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.model.AppUris
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

    private val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext())
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(DataSource.Factory { FailingDataSource() })
                // Without ExoPlayer's own waits between the attempts.
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0)),
        )
        .build()

    init {
        player.addListener(
            SourceErrorRecovery(
                player,
                CoroutineScope(Dispatchers.Unconfined),
                dropUnreadableStream = { false },
                canStream = { canStream },
                isOnDevice = { it in onDevice },
                needsUser = { _, _ -> needsUser },
                onFailure = failures::add,
            ),
        )
    }

    @After
    fun release() = player.release()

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
            throw FileNotFoundException("gone")
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = null
        override fun close() = Unit
    }
}
