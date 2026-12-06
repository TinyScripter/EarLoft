package de.kleinabersmart.earloft.core.playback

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import de.kleinabersmart.earloft.core.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class EndlessMixTest {

    private val player = QueuePlayer()
    private var enabled = true
    private val seeds = mutableListOf<Long>()

    private fun endlessMix(mix: List<Long> = listOf(1, 2, 7, 8)) = EndlessMix(
        player,
        isEnabled = { enabled },
        mix = { seed -> seeds += seed; mix.map(::song) },
        factory = null,
        scope = CoroutineScope(Dispatchers.Unconfined),
    ).also(player::addListener)

    @Test
    fun `the last song brings a mix without the songs already queued`() {
        endlessMix()
        player.update(listOf(1, 2, 3), current = 1)
        assertEquals(emptyList<Long>(), seeds)

        player.update(current = 2)

        assertEquals(listOf(3L), seeds)
        assertEquals(listOf(1L, 2, 3, 7, 8), player.songIds())
        // What was appended doesn't trigger another mix.
        assertEquals(listOf(3L), seeds)
    }

    @Test
    fun `nothing is added while switched off or with repeat`() {
        endlessMix()
        enabled = false
        player.update(listOf(1, 2), current = 1)
        player.update(listOf(1, 2), current = 1, shuffle = true)
        enabled = true
        player.update(listOf(1, 2), current = 0, repeatMode = Player.REPEAT_MODE_ALL)
        player.update(listOf(1, 2), current = 1, repeatMode = Player.REPEAT_MODE_ALL)
        player.update(listOf(1, 2), current = 1, repeatMode = Player.REPEAT_MODE_ONE, shuffle = true)

        assertEquals(emptyList<Long>(), seeds)
        assertEquals(listOf(1L, 2), player.songIds())
    }

    @Test
    fun `shuffle on doesn't keep the mix from coming`() {
        endlessMix()
        // This fake player's shuffled order is the list's; the real one is checked below.
        player.update(listOf(1, 2, 3), current = 0, shuffle = true)
        player.update(current = 1, shuffle = true)
        assertEquals(emptyList<Long>(), seeds)

        player.update(current = 2, shuffle = true)

        assertEquals(listOf(3L), seeds)
        assertEquals(listOf(1L, 2, 3, 7, 8), player.songIds())
    }

    @Test
    fun `with shuffle the mix comes at the last song of the shuffled order, also in the middle of the list`() {
        val exo = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        try {
            EndlessMix(
                exo,
                isEnabled = { enabled },
                mix = { seed -> seeds += seed; listOf(1L, 2, 7, 8).map(::song) },
                factory = null,
                scope = CoroutineScope(Dispatchers.Unconfined),
            ).also(exo::addListener)
            exo.setMediaItems(listOf(1L, 2, 3).map { it.toItem() }, 2, 0)
            exo.shuffleModeEnabled = true
            // Played as 3, 1, 2: the last of the list comes first, the middle one last.
            exo.setShuffleOrder(ForwardShuffleOrder({ exo.currentMediaItemIndex }).withOrder(intArrayOf(2, 0, 1)))
            idle()

            exo.seekTo(0, 0)
            idle()
            assertEquals(emptyList<Long>(), seeds)

            exo.seekTo(1, 0)
            idle()
            assertEquals(listOf(2L), seeds)
            assertEquals(listOf(1L, 2, 3, 7, 8), (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).songId })
            // The mix plays after the current song, not before it.
            assertTrue(exo.nextMediaItemIndex in 3..4)
        } finally {
            exo.release()
        }
    }

    private fun Long.toItem() = MediaItem.Builder().setMediaId(MediaIds.song(this)).setUri("https://example.org/$this.mp3").build()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `switching it on at the last song adds the mix right away`() {
        val endlessMix = endlessMix()
        enabled = false
        player.update(listOf(1, 2), current = 1)

        enabled = true
        endlessMix.check()

        assertEquals(listOf(1L, 2, 7, 8), player.songIds())
    }

    @Test
    fun `an empty mix is not looked for again until the song changes`() {
        endlessMix(mix = emptyList())
        player.update(listOf(1, 2), current = 0)
        player.update(current = 1)
        // Repeat on and off again: no second attempt for the same song.
        player.update(current = 1, repeatMode = Player.REPEAT_MODE_ALL)
        player.update(current = 1)

        assertEquals(listOf(2L), seeds)
    }

    @Test
    fun `clearing the queue behind the current song pauses the mix until the next song`() {
        endlessMix()
        player.update(listOf(3, 4, 5), current = 1)
        player.update(current = 0)

        // "Clear queue": only the current song stays.
        player.update(listOf(3), current = 0)
        assertEquals(emptyList<Long>(), seeds)
        assertEquals(listOf(3L), player.songIds())

        // The next song (newly appended and jumped to here) gets its mix again.
        player.update(listOf(3, 6), current = 1)
        assertEquals(listOf(6L), seeds)
        assertEquals(listOf(3L, 6, 1, 2, 7, 8), player.songIds())
    }

    @Test
    fun `a slow mix for an earlier song does not keep the new last song from its mix`() {
        val slow = CompletableDeferred<Unit>()
        EndlessMix(
            player,
            isEnabled = { enabled },
            mix = { seed ->
                seeds += seed
                if (seed == 3L) slow.await()
                listOf(7L, 8).map(::song)
            },
            factory = null,
            scope = CoroutineScope(Dispatchers.Unconfined),
        ).also(player::addListener)
        player.update(listOf(1, 2, 3), current = 0)
        player.update(current = 2)

        // While the mix for 3 is still searching, a new queue with only one song arrives.
        player.update(listOf(5), current = 0)
        slow.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(3L, 5), seeds)
        assertEquals(listOf(5L, 7, 8), player.songIds())
    }

    private fun song(id: Long) = Song(id, "Song $id", "Artist", albumId = 1, albumTitle = "Album", durationMs = 1000, discNumber = 1, trackNumber = id.toInt(), isFavorite = false)

    /**
     * Plays a list of songs (`song:<id>`) and records appended titles. [SimpleBasePlayer] only reads the first state on the
     * first [update], without events: tests therefore start before the state that matters.
     */
    private class QueuePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        private var items: List<MediaItem> = emptyList()
        private var current = 0
        private var repeatMode = Player.REPEAT_MODE_OFF
        private var shuffle = false

        fun update(songIds: List<Long>? = null, current: Int, repeatMode: Int = Player.REPEAT_MODE_OFF, shuffle: Boolean = false) {
            songIds?.let { ids -> items = ids.map { MediaItem.Builder().setMediaId(MediaIds.song(it)).build() } }
            this.current = current
            this.repeatMode = repeatMode
            this.shuffle = shuffle
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun songIds(): List<Long> = (0 until mediaItemCount).mapNotNull { getMediaItemAt(it).songId }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(items.map { MediaItemData.Builder(it.mediaId).setMediaItem(it).build() })
            .setCurrentMediaItemIndex(if (items.isEmpty()) C.INDEX_UNSET else current)
            .setRepeatMode(repeatMode)
            .setShuffleModeEnabled(shuffle)
            .setPlaybackState(if (items.isEmpty()) Player.STATE_IDLE else Player.STATE_READY)
            .build()

        override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
            items = items.take(index) + mediaItems + items.drop(index)
            return Futures.immediateVoidFuture()
        }
    }
}
