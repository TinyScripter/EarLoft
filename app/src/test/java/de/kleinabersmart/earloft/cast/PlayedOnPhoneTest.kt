package de.kleinabersmart.earloft.cast

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PlayedOnPhoneTest {

    /** A player that plays as soon as the test says so. */
    private class FakePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var playing = false

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(ImmutableList.of(MediaItemData.Builder("song").setMediaItem(MediaItem.Builder().setMediaId("song").build()).build()))
            .setPlaybackState(STATE_READY)
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .build()

        override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

        fun startPlaying() {
            // The state is only read on first access; without this there would be no difference to report.
            isPlaying
            playing = true
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `a play on the player of a new service ends the rejoin's wait from the first one`() = runTest {
        // review6 X16: the service restarted in the background, the rejoin waits for the app to be opened. The service ends while the
        // process lives on; "Play" on the headset starts a new service with a new player.
        val played = PlayedOnPhone()
        val first = FakePlayer()
        val following = played.follow(backgroundScope, first)
        val waiting = async { awaitOpened(opened = MutableStateFlow(false), phonePlaying = played.changes, timeoutMs = 60 * 60_000L) }
        runCurrent()

        following.cancel()
        first.release()
        val second = FakePlayer()
        played.follow(backgroundScope, second)
        runCurrent()
        assertFalse("Nothing played yet", waiting.isCompleted)

        second.startPlaying()
        runCurrent()
        assertTrue("The wait ends at once, not after its timeout", waiting.isCompleted)
        assertFalse("The phone plays itself: no rejoin", waiting.await())
    }

    @Test
    fun `a play stays counted after its player is released`() = runTest {
        val played = PlayedOnPhone()
        val player = FakePlayer()
        played.follow(backgroundScope, player)
        runCurrent()
        player.startPlaying()
        runCurrent()
        player.release()

        assertFalse(awaitOpened(opened = MutableStateFlow(false), phonePlaying = played.changes, timeoutMs = 60 * 60_000L))
        assertTrue("Ended without waiting for the timeout", testScheduler.currentTime < 60 * 60_000L)
    }
}
