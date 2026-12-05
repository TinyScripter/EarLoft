package de.kleinabersmart.earloft.core.playback

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import kotlin.random.Random

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class ForwardShuffleOrderTest {

    private lateinit var player: ExoPlayer

    @Before
    fun setUp() {
        player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        // As in the PlaybackService.
        val order = ForwardShuffleOrder({ player.currentMediaItemIndex }, Random(7))
        player.setShuffleOrder(order)
        player.addListener(object : Player.Listener {
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                if (shuffleModeEnabled && player.mediaItemCount > 0) {
                    player.setShuffleOrder(order.startingAt(player.mediaItemCount, player.currentMediaItemIndex))
                }
            }
        })
    }

    @After
    fun tearDown() = player.release()

    private fun songs(range: IntRange) = range.map { MediaItem.Builder().setMediaId("song$it").setUri("https://example.org/$it.mp3").build() }

    /** Song ids from the current title on in playback order, as with "repeat off". */
    private fun playOrder(): List<String> {
        val timeline = player.currentTimeline
        val ids = mutableListOf<String>()
        var index = player.currentMediaItemIndex
        while (index != C.INDEX_UNSET) {
            ids += player.getMediaItemAt(index).mediaId
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, true)
        }
        return ids
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `shuffle with repeat off plays every title exactly once from the chosen start`() {
        player.shuffleModeEnabled = true
        repeat(20) { start ->
            player.setMediaItems(songs(0 until 12), start % 12, 0)
            idle()

            val order = playOrder()

            assertEquals("song${start % 12}", order.first())
            assertEquals((0 until 12).map { "song$it" }.toSet(), order.toSet())
            assertEquals(12, order.size)
        }
    }

    @Test
    fun `turning shuffle on in the middle of a queue keeps everything else ahead`() {
        player.setMediaItems(songs(0 until 12), 0, 0)
        player.seekTo(8, 0)
        player.shuffleModeEnabled = true
        idle()

        val order = playOrder()

        assertEquals("song8", order.first())
        assertEquals(12, order.toSet().size)
    }

    @Test
    fun `play next follows the current title and added titles still play`() {
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 12), 3, 0)
        idle()
        // Half of the queue played.
        repeat(6) { player.seekToNextMediaItem() }
        val played = playOrder().first()

        player.addMediaItems(player.currentMediaItemIndex + 1, songs(100..101))
        player.addMediaItems(songs(200..209))
        idle()
        val order = playOrder()

        assertEquals(listOf(played, "song100", "song101"), order.take(3))
        // The 6 titles not yet played, the 2 next and the 10 added at the end.
        assertEquals(1 + 5 + 2 + 10, order.size)
        // "Add to queue" comes after everything still to play, shuffled among itself.
        assertEquals((200..209).map { "song$it" }.toSet(), order.takeLast(10).toSet())
    }

    @Test
    fun `the room of the queue counts what is still to play in playback order`() {
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 12), 9, 0)
        idle()
        repeat(5) { player.seekToNextMediaItem() }
        val order = playOrder()

        // In list order the current title could sit anywhere; 5 of 12 are played (review7 O3).
        assertEquals(7, player.upcomingMusic())
        assertEquals(order.takeLast(2).toSet(), player.lastUpcoming(2).map { player.getMediaItemAt(it).mediaId }.toSet())
        assertEquals(player.lastUpcoming(2).sortedDescending(), player.lastUpcoming(2))

        player.repeatMode = Player.REPEAT_MODE_ALL
        assertEquals(12, player.upcomingMusic())
    }

    @Test
    fun `removing and moving keep the shuffled order of the others`() {
        val order = ForwardShuffleOrder({ C.INDEX_UNSET }, Random(1)).cloneAndSet(6, 2) as ForwardShuffleOrder
        val ids = order.order.map { "abcdef"[it] }

        val removed = order.cloneAndRemove(0, 1) as ForwardShuffleOrder
        assertEquals(ids - 'a', removed.order.map { "bcdef"[it] })

        // "e" moves to the front: a e b c d f
        val moved = order.cloneAndMove(4, 5, 1) as ForwardShuffleOrder
        assertEquals(ids, moved.order.map { "aebcdf"[it] })
    }
}
