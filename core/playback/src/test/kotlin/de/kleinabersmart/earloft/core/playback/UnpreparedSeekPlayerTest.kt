package de.kleinabersmart.earloft.core.playback

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class UnpreparedSeekPlayerTest {

    @Test
    fun `a restored queue can be sought before the first play`() = withRestored(item("song:1"), item("song:2")) { exoPlayer, castCapable ->
        // What controllers go by; the cast-capable player drops the seek as well.
        assertFalse(castCapable.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        castCapable.seekTo(174_000)
        assertEquals(RESTORED_MS, exoPlayer.currentPosition)

        val player = UnpreparedSeekPlayer(castCapable)
        for (command in SEEK_COMMANDS) {
            assertTrue("command $command", player.isCommandAvailable(command))
            assertTrue("command $command", player.availableCommands.contains(command))
        }

        player.seekTo(174_000)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(174_000L, exoPlayer.currentPosition)
        assertEquals(0, exoPlayer.currentMediaItemIndex)
    }

    @Test
    fun `the skip buttons of a restored book work before the first play and stop at the end of the file`() =
        withRestored(item("book:1/0", durationMs = 125_000)) { exoPlayer, castCapable ->
            val player = SpokenAwarePlayer(UnpreparedSeekPlayer(castCapable))

            player.seekBack()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(RESTORED_MS - 10_000, exoPlayer.currentPosition)

            player.seekForward()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(RESTORED_MS + 20_000, exoPlayer.currentPosition)

            player.seekForward()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(125_000L, exoPlayer.currentPosition)
        }

    @Test
    fun `listeners such as the session learn the commands with the queue and lose them if the item is not seekable`() {
        val fake = FakePlayer()
        val player = UnpreparedSeekPlayer(fake)
        val reported = mutableListOf<Boolean>()
        player.addListener(object : Player.Listener {
            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                reported += availableCommands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            }
        })

        fake.show(placeholder = true)
        assertEquals(listOf(true), reported)

        // The wrapped player never offered the command and reports no change.
        fake.show(placeholder = false)
        assertEquals(listOf(true, false), reported)
        assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
    }

    @Test
    fun `an empty queue and a cast receiver keep their commands`() {
        val fake = FakePlayer()
        val player = UnpreparedSeekPlayer(fake)
        assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))

        fake.remote = true
        fake.show(placeholder = true)
        assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
    }

    /** The app's players: ExoPlayer inside one that, like Media3's `CastPlayer`, is a [ForwardingSimpleBasePlayer]. */
    private fun withRestored(vararg items: MediaItem, test: (exoPlayer: Player, castCapable: Player) -> Unit) {
        val exoPlayer = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
        try {
            val castCapable = object : ForwardingSimpleBasePlayer(exoPlayer) {}
            // As `PlaybackService.restoreQueue` does it: no `prepare`.
            castCapable.setMediaItems(items.toList(), 0, RESTORED_MS)
            shadowOf(Looper.getMainLooper()).idle()
            test(exoPlayer, castCapable)
        } finally {
            exoPlayer.release()
        }
    }

    private fun item(id: String, durationMs: Long? = null) = MediaItem.Builder()
        .setMediaId(id)
        .setUri("earloft://$id")
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setMediaType(if (id.startsWith("book:")) MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER else MediaMetadata.MEDIA_TYPE_MUSIC)
                .setDurationMs(durationMs)
                .build(),
        )
        .build()

    /** Holds one item that can't be sought. */
    private class FakePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var remote = false
        private var items = emptyList<MediaItemData>()

        fun show(placeholder: Boolean) {
            items = listOf(MediaItemData.Builder("uid").setIsPlaceholder(placeholder).build())
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().removeAll(*SEEK_COMMANDS).build())
            .setDeviceInfo(DeviceInfo.Builder(if (remote) DeviceInfo.PLAYBACK_TYPE_REMOTE else DeviceInfo.PLAYBACK_TYPE_LOCAL).build())
            .setPlaylist(items)
            .build()

        override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()
    }

    private companion object {
        const val RESTORED_MS = 100_000L
        val SEEK_COMMANDS = intArrayOf(
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
        )
    }
}
