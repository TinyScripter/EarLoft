package de.kleinabersmart.earloft.core.playback

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** "Resume music" with the saved queue: its modes, its title and position, and shuffle while casting (review5 P14, C3). */
@RunWith(RobolectricTestRunner::class)
class MusicQueueStartTest {

    private val songs = (1L..20L).map { MediaItem.Builder().setMediaId(MediaIds.song(it)).build() }
    private val saved = RestoredQueue(songs, startIndex = 7, startPositionMs = 42_000, shuffle = true, repeatMode = Player.REPEAT_MODE_ALL)

    @Test
    fun `resuming a shuffled queue while casting hands it over in list order and the shuffle to the session`() {
        val player = RecordingPlayer(casting = true)
        val remoteShuffle = mutableListOf<Boolean>()

        player.setSavedMusicQueue(saved, index = null, remoteShuffle::add)
        shadowOf(Looper.getMainLooper()).idle()

        // The session shuffles it for the receiver ([SessionQueues.windowed]) and keeps the list order for the phone (C3).
        assertEquals(songs, player.items)
        assertEquals(7, player.startIndex)
        assertEquals(42_000L, player.startPositionMs)
        assertEquals(listOf(true), remoteShuffle)
        assertFalse("the receiver knows no shuffle", player.shuffle)
        assertEquals(Player.REPEAT_MODE_ALL, player.repeat)
    }

    @Test
    fun `resuming on the phone keeps the list order and shuffles in the player`() {
        val player = RecordingPlayer(casting = false)
        val remoteShuffle = mutableListOf<Boolean>()

        player.setSavedMusicQueue(saved, index = null, remoteShuffle::add)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(songs, player.items)
        assertEquals(7, player.startIndex)
        assertEquals(42_000L, player.startPositionMs)
        assertTrue(player.shuffle)
        assertEquals(emptyList<Boolean>(), remoteShuffle)
    }

    @Test
    fun `another title of the saved queue starts from its beginning, the saved one at its position`() {
        val other = RecordingPlayer(casting = false)
        other.setSavedMusicQueue(saved.copy(shuffle = false), index = 3) {}
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, other.startIndex)
        assertEquals(0L, other.startPositionMs)

        val same = RecordingPlayer(casting = false)
        same.setSavedMusicQueue(saved.copy(shuffle = false), index = 7) {}
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(7, same.startIndex)
        assertEquals(42_000L, same.startPositionMs)

        val outside = RecordingPlayer(casting = false)
        outside.setSavedMusicQueue(saved.copy(shuffle = false), index = 99) {}
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(7, outside.startIndex)
        assertEquals(42_000L, outside.startPositionMs)
    }

    /** Records the queue, start and modes it is given; [casting] like Media3's cast player. */
    private class RecordingPlayer(casting: Boolean) : SimpleBasePlayer(Looper.getMainLooper()) {
        private val deviceInfo = DeviceInfo.Builder(if (casting) DeviceInfo.PLAYBACK_TYPE_REMOTE else DeviceInfo.PLAYBACK_TYPE_LOCAL).build()
        var items: List<MediaItem> = emptyList()
        var startIndex = C.INDEX_UNSET
        var startPositionMs = C.TIME_UNSET
        var shuffle = false
        var repeat = Player.REPEAT_MODE_OFF

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setDeviceInfo(deviceInfo)
            .setPlaylist(items.map { MediaItemData.Builder(it.mediaId).setMediaItem(it).build() })
            .setCurrentMediaItemIndex(if (items.isEmpty()) C.INDEX_UNSET else startIndex.coerceAtLeast(0))
            .setShuffleModeEnabled(shuffle)
            .setRepeatMode(repeat)
            .build()

        override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
            items = mediaItems.toList()
            this.startIndex = startIndex
            this.startPositionMs = startPositionMs
            return Futures.immediateVoidFuture()
        }

        override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
            shuffle = shuffleModeEnabled
            return Futures.immediateVoidFuture()
        }

        override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
            repeat = repeatMode
            return Futures.immediateVoidFuture()
        }
    }
}
