package de.kleinabersmart.earloft.cast

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class DeferredRemotePlayPlayerTest {

    /** A player whose device and state the test sets; remembers whether it should play. */
    private class FakePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var remote = false
        var receiverState = Player.STATE_IDLE
        var wantsPlay = false

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setDeviceInfo(DeviceInfo.Builder(if (remote) DeviceInfo.PLAYBACK_TYPE_REMOTE else DeviceInfo.PLAYBACK_TYPE_LOCAL).build())
            .setPlaybackState(receiverState)
            .setPlayWhenReady(wantsPlay, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaylist(
                ImmutableList.of(MediaItemData.Builder("book").setMediaItem(MediaItem.Builder().setMediaId("book").build()).build()),
            )
            .build()

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            wantsPlay = playWhenReady
            return Futures.immediateVoidFuture()
        }

        override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> = Futures.immediateVoidFuture()

        /** Changes the state and delivers the events (they go through the looper). */
        fun update(block: FakePlayer.() -> Unit) {
            // The state is only read on first access; without this there would be no difference to report.
            deviceInfo
            block()
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `play while the receiver still loads the handed over queue waits until it is ready`() {
        val fake = FakePlayer()
        val player = DeferredRemotePlayPlayer(fake)

        fake.update { remote = true }
        player.play()
        assertFalse("No play goes out while loading", fake.wantsPlay)

        fake.update { receiverState = Player.STATE_READY }
        assertTrue(fake.wantsPlay)
    }

    @Test
    fun `removing everything up to the end while casting drops the reserve as well`() {
        val fake = FakePlayer()
        var cleared = 0
        val player = DeferredRemotePlayPlayer(fake, onClearedToEnd = { cleared++ })

        player.removeMediaItems(0, 1)
        assertEquals("Locally there is no reserve", 0, cleared)

        fake.update { remote = true }
        player.removeMediaItems(0, 1)
        assertEquals(1, cleared)
    }

    @Test
    fun `a receiver that is already ready plays at once`() {
        val fake = FakePlayer()
        val player = DeferredRemotePlayPlayer(fake)

        fake.update {
            remote = true
            receiverState = Player.STATE_READY
        }
        player.play()
        assertTrue(fake.wantsPlay)
    }

    @Test
    fun `play goes out after the time limit even without a ready receiver`() {
        val fake = FakePlayer()
        val player = DeferredRemotePlayPlayer(fake)

        fake.update { remote = true }
        player.play()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(21))
        assertTrue(fake.wantsPlay)
    }

    @Test
    fun `a play from before rejoining goes to the receiver once it is ready`() {
        val fake = FakePlayer()
        val player = DeferredRemotePlayPlayer(fake)

        player.playOnceSwitched()
        fake.update { remote = true }
        assertFalse("Not before the receiver has reported its state", fake.wantsPlay)

        fake.update { receiverState = Player.STATE_READY }
        assertTrue(fake.wantsPlay)
    }

    @Test
    fun `a play from before rejoining plays a receiver that is already ready at once`() {
        val fake = FakePlayer()
        val player = DeferredRemotePlayPlayer(fake)

        player.playOnceSwitched()
        fake.update {
            remote = true
            receiverState = Player.STATE_READY
        }
        assertTrue(fake.wantsPlay)
    }

    @Test
    fun `a play from before rejoining is dropped when the session is not the previous one`() {
        val fake = FakePlayer()
        val player = DeferredRemotePlayPlayer(fake)

        player.playOnceSwitched()
        fake.update { remote = true }
        player.cancelPlayOnceSwitched()
        fake.update { receiverState = Player.STATE_READY }

        assertFalse(fake.wantsPlay)
    }

    @Test
    fun `a rejoined receiver stays paused without a play from before`() {
        val fake = FakePlayer()
        DeferredRemotePlayPlayer(fake)

        fake.update {
            remote = true
            receiverState = Player.STATE_READY
        }
        assertFalse(fake.wantsPlay)
    }

    @Test
    fun `a play from before rejoining applies to that switch only`() {
        val fake = FakePlayer()
        val player = DeferredRemotePlayPlayer(fake)

        player.playOnceSwitched()
        fake.update {
            remote = true
            receiverState = Player.STATE_READY
        }
        fake.update {
            remote = false
            wantsPlay = false
        }
        fake.update { remote = true }
        assertFalse(fake.wantsPlay)
    }

    @Test
    fun `while casting music the shuffle shown is the music's and its listeners hear when it changes`() {
        val fake = FakePlayer()
        var musicShuffle: Boolean? = null
        val player = DeferredRemotePlayPlayer(fake, remoteShuffle = { musicShuffle.takeIf { fake.remote } })
        val heard = mutableListOf<Boolean>()
        var shuffleEvents = 0
        val listener = object : Player.Listener {
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                heard += shuffleModeEnabled
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) shuffleEvents++
            }
        }
        player.addListener(listener)
        assertFalse(player.shuffleModeEnabled)

        // Connected with shuffle on: the cast player reports none, the music's applies.
        musicShuffle = true
        fake.update { remote = true }
        assertTrue(player.shuffleModeEnabled)
        assertEquals(listOf(true), heard)

        // Switched while casting.
        musicShuffle = false
        player.reportShuffleChanged()
        player.reportShuffleChanged()
        assertFalse(player.shuffleModeEnabled)
        assertEquals("Only changes are reported", listOf(true, false), heard)
        assertEquals(2, shuffleEvents)

        player.removeListener(listener)
        musicShuffle = true
        player.reportShuffleChanged()
        assertEquals(listOf(true, false), heard)
    }

    @Test
    fun `on the phone nothing is held back`() {
        val fake = FakePlayer()
        val player = DeferredRemotePlayPlayer(fake)

        player.play()
        assertTrue(fake.wantsPlay)
    }

    /** Five tracks a–e, the fourth is playing; remembers skips and can be trimmed at the front. */
    private class PlaylistPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var ids = listOf("a", "b", "c", "d", "e")
        var current = 3
        var receiverState = Player.STATE_READY
        val seeks = mutableListOf<Int>()
        val seekPositions = mutableListOf<Long>()
        val loads = mutableListOf<List<String>>()

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setDeviceInfo(DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build())
            .setPlaylist(ImmutableList.copyOf(ids.map { MediaItemData.Builder(it).setMediaItem(MediaItem.Builder().setMediaId(it).build()).build() }))
            .setCurrentMediaItemIndex(current)
            .setPlaybackState(receiverState)
            .build()

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            seeks += mediaItemIndex
            seekPositions += positionMs
            current = mediaItemIndex
            return Futures.immediateVoidFuture()
        }

        override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
            loads += mediaItems.map { it.mediaId }
            return Futures.immediateVoidFuture()
        }

        override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> = Futures.immediateVoidFuture()

        fun dropFirst(count: Int) {
            ids = ids.drop(count)
            current -= count
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `seeks wait while items before the current one are removed and then hit the item they meant`() {
        val fake = PlaylistPlayer()
        val player = DeferredRemotePlayPlayer(fake)
        player.currentMediaItemIndex

        player.holdSeeks()
        player.seekTo(4, 0)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Held back", emptyList<Int>(), fake.seeks)

        fake.dropFirst(2)
        player.releaseSeeks()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("\"e\" is now at index 2", listOf(2), fake.seeks)
    }

    @Test
    fun `a held seek counts as the last seek once it goes out`() {
        val fake = PlaylistPlayer()
        val player = DeferredRemotePlayPlayer(fake)
        player.currentMediaItemIndex
        player.holdSeeks()
        player.seekTo(4, 0)
        val heldAt = player.lastSeekAtMs

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        player.releaseSeeks()

        assertEquals(heldAt + 3_000, player.lastSeekAtMs)
    }

    @Test
    fun `releasing without held seeks leaves the last seek alone`() {
        val fake = PlaylistPlayer()
        val player = DeferredRemotePlayPlayer(fake)
        player.currentMediaItemIndex
        player.seekTo(4, 0)
        val seekAt = player.lastSeekAtMs
        player.holdSeeks()

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        player.releaseSeeks()

        assertEquals(seekAt, player.lastSeekAtMs)
    }

    @Test
    fun `removing everything before the current item while casting drops what lay before the window`() {
        val fake = PlaylistPlayer()
        var clearedBefore = 0
        var clearedToEnd = 0
        val player = DeferredRemotePlayPlayer(fake, onClearedToEnd = { clearedToEnd++ }, onClearedBefore = { clearedBefore++ })
        player.currentMediaItemIndex

        player.removeMediaItems(0, 1)
        assertEquals("A single item at the front is no clearing", 0, clearedBefore)

        player.removeMediaItems(0, 3)
        assertEquals(1, clearedBefore)
        assertEquals(0, clearedToEnd)
    }

    @Test
    fun `removing missing songs while casting is no clearing`() {
        val fake = PlaylistPlayer()
        var clearedBefore = 0
        var clearedToEnd = 0
        val player = DeferredRemotePlayPlayer(fake, onClearedToEnd = { clearedToEnd++ }, onClearedBefore = { clearedBefore++ })
        player.currentMediaItemIndex

        // Exactly the songs after the current one ("d") and those before it are gone.
        player.withoutClearing {
            player.removeMediaItems(4, 5)
            player.removeMediaItems(0, 3)
        }
        assertEquals(0, clearedBefore)
        assertEquals(0, clearedToEnd)

        // Afterwards it is the user's clearing again.
        shadowOf(Looper.getMainLooper()).idle()
        player.removeMediaItems(0, 3)
        assertEquals(1, clearedBefore)
    }

    private fun items(vararg ids: String) = ids.map { MediaItem.Builder().setMediaId(it).build() }

    @Test
    fun `resuming with the receiver's own queue does not reload it`() {
        val fake = PlaylistPlayer()
        val player = DeferredRemotePlayPlayer(fake)
        player.currentMediaItemIndex

        player.setMediaItems(items("a", "b", "c", "d", "e"), 3, 0)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(emptyList<List<String>>(), fake.loads)
        assertEquals("Already there", emptyList<Int>(), fake.seeks)
    }

    @Test
    fun `the receiver's own queue from another item only seeks there`() {
        val fake = PlaylistPlayer()
        val player = DeferredRemotePlayPlayer(fake)
        player.currentMediaItemIndex

        player.setMediaItems(items("a", "b", "c", "d", "e"), 1, 5_000)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(emptyList<List<String>>(), fake.loads)
        assertEquals(listOf(1), fake.seeks)
        assertEquals(listOf(5_000L), fake.seekPositions)
    }

    @Test
    fun `the receiver's own queue at a clearly different position seeks there`() {
        val fake = PlaylistPlayer()
        val player = DeferredRemotePlayPlayer(fake)
        player.currentMediaItemIndex

        player.setMediaItems(items("a", "b", "c", "d", "e"), 3, 30_000)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(emptyList<List<String>>(), fake.loads)
        assertEquals(listOf(30_000L), fake.seekPositions)
    }

    @Test
    fun `the receiver's own queue without a position starts anew`() {
        val fake = PlaylistPlayer()
        val player = DeferredRemotePlayPlayer(fake)
        player.currentMediaItemIndex

        // review5 8.16 C1: the album tapped again, or a voice search for what is playing.
        player.setMediaItems(items("a", "b", "c", "d", "e"), 0, C.TIME_UNSET)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(listOf("a", "b", "c", "d", "e")), fake.loads)
    }

    @Test
    fun `a receiver left idle after an error loads its own queue again`() {
        val fake = PlaylistPlayer().apply { receiverState = Player.STATE_IDLE }
        val player = DeferredRemotePlayPlayer(fake)
        player.currentMediaItemIndex

        player.setMediaItems(items("a", "b", "c", "d", "e"), 3, 0)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(listOf("a", "b", "c", "d", "e")), fake.loads)
    }

    @Test
    fun `a different queue is loaded`() {
        val fake = PlaylistPlayer()
        val player = DeferredRemotePlayPlayer(fake)
        player.currentMediaItemIndex

        player.setMediaItems(items("a", "b", "x", "d", "e"), 3, 0)
        player.setMediaItems(items("a", "b", "c", "d"), 3, 0)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(listOf("a", "b", "x", "d", "e"), listOf("a", "b", "c", "d")), fake.loads)
    }

    @Test
    fun `without holding seeks go out at once`() {
        val fake = PlaylistPlayer()
        val player = DeferredRemotePlayPlayer(fake)

        player.seekToNextMediaItem()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(4), fake.seeks)
    }
}
