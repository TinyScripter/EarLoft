package de.kleinabersmart.earloft

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * A start the session refuses (here: a song that doesn't exist) keeps the paused queue, and the `prepare` and `play` sent in the
 * same batch, as the app sends them, must not resume it (seen with a cast receiver, 2026-12-18). The next `play` of the same
 * controller works again. Needs a loaded queue; leaves it paused.
 */
@RunWith(AndroidJUnit4::class)
class RefusedStartTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val token = SessionToken(context, ComponentName(context.packageName, "de.kleinabersmart.earloft.core.playback.PlaybackService"))
    private lateinit var controller: MediaController

    @Before
    fun setUp() {
        controller = connect()
        // Wait until the service has restored its queue.
        repeat(50) {
            if (onMain { controller.currentMediaItem } != null) return@repeat
            Thread.sleep(200)
        }
    }

    @After
    fun tearDown() {
        onMain {
            controller.pause()
            controller.release()
        }
    }

    @Test
    fun theBatchOfARefusedStartDoesNotResumeThePausedQueue() {
        val current = onMain { controller.currentMediaItem?.mediaId }
        assumeTrue("No queue loaded", current != null)
        onMain { controller.pause() }
        Thread.sleep(1_000)

        onMain {
            controller.setMediaItems(listOf(MediaItem.Builder().setMediaId("song:$UNKNOWN_SONG").build()))
            controller.prepare()
            controller.play()
        }
        Thread.sleep(3_000)
        // Read by a new controller: the sending one masks its own commands and may never hear that nothing changed.
        val (item, playing) = sessionState()
        assertEquals("the queue stays", current, item)
        assertFalse("the paused queue stays paused", playing)

        onMain { controller.play() }
        Thread.sleep(2_000)
        assertTrue("a later play of the same controller goes through", sessionState().second)
    }

    private fun connect(): MediaController = MediaController.Builder(context, token).buildAsync().get(10, TimeUnit.SECONDS)

    /** The session's current media ID and `playWhenReady`. */
    private fun sessionState(): Pair<String?, Boolean> {
        val reader = connect()
        return try {
            onMain { reader.currentMediaItem?.mediaId to reader.playWhenReady }
        } finally {
            onMain { reader.release() }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private companion object {
        const val UNKNOWN_SONG = 987_654_321_987L
    }
}
