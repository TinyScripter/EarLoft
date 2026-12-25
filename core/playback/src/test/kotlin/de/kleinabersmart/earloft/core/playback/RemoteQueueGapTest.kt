package de.kleinabersmart.earloft.core.playback

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RemoteQueueGapTest {

    // The player reads its first state only when asked for it; without this, the first change would go unreported.
    private val player = QueuePlayer().apply { show(queue = 1) }
    private var updates = 0

    private fun gap(scope: CoroutineScope) = RemoteQueueGap(player, scope) { updates++ }.also(player::addListener)

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `the notification stays until the next episode has settled`() = runTest {
        val gap = gap(backgroundScope)
        assertFalse(gap.holdsNotification)

        player.show(queue = 0)
        assertTrue(gap.holdsNotification)
        pass(5_000)
        assertTrue(gap.holdsNotification)

        // Media3 may still be about to act on the empty queue.
        player.show(queue = 1)
        assertTrue(gap.holdsNotification)
        assertEquals(0, updates)

        pass(RemoteQueueGap.SETTLE_MS)
        assertFalse(gap.holdsNotification)
        assertEquals("updated to the next episode", 1, updates)
        pass(RemoteQueueGap.MAX_GAP_MS)
        assertEquals(1, updates)
    }

    @Test
    fun `without a next episode the notification goes after the limit`() = runTest {
        val gap = gap(backgroundScope)
        player.show(queue = 0)
        pass(RemoteQueueGap.MAX_GAP_MS - 1)
        assertTrue(gap.holdsNotification)
        assertEquals(0, updates)

        pass(1)
        assertFalse(gap.holdsNotification)
        assertEquals(1, updates)

        // Something started later is shown at once, and the next gap gets the full time again.
        player.show(queue = 1)
        assertFalse(gap.holdsNotification)
        player.show(queue = 0)
        pass(RemoteQueueGap.MAX_GAP_MS - 1)
        assertTrue(gap.holdsNotification)
    }

    @Test
    fun `an empty queue on the phone is no gap`() = runTest {
        player.show(queue = 1, remote = false)
        val gap = gap(backgroundScope)
        player.show(queue = 0, remote = false)
        assertFalse(gap.holdsNotification)
    }

    @Test
    fun `the end of the cast session ends the gap`() = runTest {
        val gap = gap(backgroundScope)
        player.show(queue = 0)
        player.show(queue = 0, remote = false)
        pass(RemoteQueueGap.SETTLE_MS)
        assertFalse(gap.holdsNotification)
        assertEquals(1, updates)
    }

    @Test
    fun `nothing is held once the service is destroyed`() = runTest {
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job())
        val gap = gap(scope)
        player.show(queue = 0)
        assertTrue(gap.holdsNotification)
        scope.cancel()
        assertFalse(gap.holdsNotification)
    }

    /** Plays on a cast receiver whose queue comes and goes. */
    private class QueuePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        private var queue = 1
        private var remote = true

        fun show(queue: Int, remote: Boolean = true) {
            this.queue = queue
            this.remote = remote
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setDeviceInfo(
                DeviceInfo.Builder(if (remote) DeviceInfo.PLAYBACK_TYPE_REMOTE else DeviceInfo.PLAYBACK_TYPE_LOCAL).build(),
            )
            .setPlaylist(List(queue) { MediaItemData.Builder("$it").setMediaItem(MediaItem.Builder().setMediaId("$it").build()).build() })
            .setPlaybackState(if (queue == 0) Player.STATE_IDLE else Player.STATE_READY)
            .build()
    }
}
