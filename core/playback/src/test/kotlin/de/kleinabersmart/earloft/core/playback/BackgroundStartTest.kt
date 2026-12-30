package de.kleinabersmart.earloft.core.playback

import android.app.Application
import android.content.Intent
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Starting playback from outside the app: which intents bring the service into the foreground first. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BackgroundStartTest {

    private val application: Application = ApplicationProvider.getApplicationContext()

    private fun mediaButton(keyCode: Int, action: Int = KeyEvent.ACTION_DOWN) =
        Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, keyCode))

    @Test
    fun `the start sends a play key to the playback service`() {
        startPlaybackFromBackground(application)
        val started = shadowOf(application).nextStartedService
        assertEquals(PlaybackService::class.java.name, started.component?.className)
        assertTrue(started.isPlayKey())
    }

    @Test
    fun `keys that can start playback count`() {
        assertTrue(mediaButton(KeyEvent.KEYCODE_MEDIA_PLAY).isPlayKey())
        assertTrue(mediaButton(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE).isPlayKey())
        assertTrue(mediaButton(KeyEvent.KEYCODE_HEADSETHOOK).isPlayKey())
    }

    @Test
    fun `other keys and starts don't count`() {
        assertFalse(mediaButton(KeyEvent.KEYCODE_MEDIA_PAUSE).isPlayKey())
        assertFalse(mediaButton(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.ACTION_UP).isPlayKey())
        assertFalse(Intent(Intent.ACTION_MEDIA_BUTTON).isPlayKey())
        assertFalse(Intent("androidx.media3.session.MediaLibraryService").isPlayKey())
    }
}
