package de.kleinabersmart.earloft.core.playback

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The `prepare` and `play` sent together with a refused start must not resume the paused queue. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class RefusedStartPlayerTest {

    private val fake = FakePlayer()
    private var nowMs = 1_000L
    private val player = RefusedStartPlayer(fake) { nowMs }
    private val app = Any()
    private val car = Any()
    private var requester: Any? = null

    init {
        player.currentRequester = { requester }
    }

    @Test
    fun `the play of a refused start's batch is dropped, the next batch plays again`() {
        player.refused(app)
        requester = app
        player.prepare()
        player.playWhenReady = true
        player.play()
        assertEquals(0, fake.prepares)
        assertFalse("the paused queue stays paused", fake.playing)

        player.finished(app)
        player.play()
        assertTrue(fake.playing)
    }

    @Test
    fun `other controllers and the service itself still play, pausing always goes through`() {
        fake.startPlaying()
        player.refused(app)
        requester = app
        player.pause()
        assertFalse("pause is never held", fake.playing)

        requester = car
        player.play()
        assertTrue("another controller's play", fake.playing)

        fake.stopPlaying()
        requester = null
        player.playWhenReady = true
        assertTrue("the service's own play (sleep timer, next episode)", fake.playing)
    }

    @Test
    fun `a refusal whose batch end is never reported holds only briefly`() {
        player.refused(car)
        requester = car
        nowMs += RefusedStartPlayer.MAX_HOLD_MS + 1
        player.play()
        assertTrue("a legacy controller's later play goes through", fake.playing)
    }

    @Test
    fun `a new start of the same controller ends the hold`() {
        player.refused(app)
        player.finished(app)
        requester = app
        player.play()
        assertTrue(fake.playing)
    }

    private class FakePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var prepares = 0
        var playing = false
            private set

        fun startPlaying() = setPlaying(true)

        fun stopPlaying() = setPlaying(false)

        private fun setPlaying(value: Boolean) {
            playing = value
            invalidateState()
        }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(listOf(MediaItemData.Builder("song:1").setMediaItem(MediaItem.Builder().setMediaId("song:1").build()).build()))
            .setPlaybackState(STATE_READY)
            .setPlayWhenReady(playing, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .build()

        override fun handlePrepare(): ListenableFuture<*> {
            prepares++
            return Futures.immediateVoidFuture()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            playing = playWhenReady
            return Futures.immediateVoidFuture()
        }
    }
}
