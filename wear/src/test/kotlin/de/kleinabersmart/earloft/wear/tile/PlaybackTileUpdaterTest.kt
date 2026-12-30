package de.kleinabersmart.earloft.wear.tile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.playback.NowPlaying
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PlaybackTileUpdaterTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = TilePlaybackStore(context) { "a" }
    private val updates = MutableStateFlow(0)
    private val song = NowPlaying(songId = 1, title = "Low Orbit", artist = "Orbit & Oak", albumId = 7, isPlaying = true)

    private fun TestScope.updater() = PlaybackTileUpdater(store, backgroundScope) { updates.update { it + 1 } }

    @Test
    fun `reports in quick succession draw the tile once`() = runTest {
        val updater = updater()
        updater.onNowPlayingChanged(song.copy(isPlaying = false))
        updater.onNowPlayingChanged(song)
        updates.first { it > 0 }
        assertEquals(1, updates.value)
        assertEquals(song.toTilePlayback(), updater.current())
    }

    @Test
    fun `after the service has ended the last item stays, paused`() = runTest {
        val updater = updater()
        updater.onNowPlayingChanged(song)
        updater.onNowPlayingChanged(null)
        assertEquals(song.toTilePlayback().copy(isPlaying = false), updater.current())
    }

    @Test
    fun `a new process shows the saved item`() = runTest {
        store.save(song.toTilePlayback())
        assertEquals(song.toTilePlayback().copy(isPlaying = false), updater().current())
    }

    @Test
    fun `the headphones hint stays until something plays`() = runTest {
        val updater = updater()
        updater.onNowPlayingChanged(song.copy(isPlaying = false))
        updater.onOutputMissing()
        updater.onNowPlayingChanged(song.copy(isPlaying = false))
        assertEquals(true, updater.current()?.needsOutput)
        updater.onNowPlayingChanged(song)
        assertEquals(false, updater.current()?.needsOutput)
    }

    @Test
    fun `the headphones hint doesn't move on to the next song`() = runTest {
        val updater = updater()
        updater.onNowPlayingChanged(song.copy(isPlaying = false))
        updater.onOutputMissing()
        updater.onNowPlayingChanged(song.copy(songId = 2, title = "Moss Protocol", isPlaying = false))
        assertEquals(false, updater.current()?.needsOutput)
    }

    @Test
    fun `with nothing to resume the tile is empty, also in the next process`() = runTest {
        store.save(song.toTilePlayback())
        val updater = updater()
        updater.onNothingToResume()
        updates.first { it > 0 }
        assertNull(updater.current())
        assertNull(store.load())
    }
}
