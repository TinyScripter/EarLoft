package de.kleinabersmart.earloft.wear.tile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.playback.NowPlaying
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the tile takes from the player and what is left of it after the process has ended. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TilePlaybackStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var databaseId = "a"
    private val store = TilePlaybackStore(context) { databaseId }
    private val song = TilePlayback(title = "Low Orbit", artist = "Orbit & Oak", albumId = 7, isPlaying = true, needsOutput = true)

    @Test
    fun `the last item comes back paused`() = runTest {
        store.save(song)
        assertEquals(song.copy(isPlaying = false, needsOutput = false), store.load())
    }

    @Test
    fun `an item of another database is not shown`() = runTest {
        store.save(song)
        databaseId = "b"
        assertNull(store.load())
    }

    @Test
    fun `without an item nothing is kept`() = runTest {
        store.save(song)
        store.save(null)
        assertNull(store.load())
    }

    @Test
    fun `loading between two songs counts as playing`() {
        val nowPlaying = NowPlaying(songId = 1, title = "Low Orbit", artist = "Orbit & Oak", albumId = 7, isPlaying = false)
        assertFalse(nowPlaying.toTilePlayback().isPlaying)
        assertTrue(nowPlaying.copy(isLoading = true).toTilePlayback().isPlaying)
    }
}
