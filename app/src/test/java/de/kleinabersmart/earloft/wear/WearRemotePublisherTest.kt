package de.kleinabersmart.earloft.wear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.repository.AlbumColorRepository
import de.kleinabersmart.earloft.core.data.repository.ArtworkRepository
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.repository.PlaylistRepository
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.wearsync.WearPaths
import de.kleinabersmart.earloft.testing.FakeDataClient
import de.kleinabersmart.earloft.testing.FakePlaybackConnection
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject

/** The remote control on the watch keeps getting the phone's state after a failure (review6 X44). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class WearRemotePublisherTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var playback: FakePlaybackConnection
    @Inject lateinit var artwork: ArtworkRepository
    @Inject lateinit var albumColors: AlbumColorRepository
    @Inject lateinit var library: LibraryRepository
    @Inject lateinit var playlists: PlaylistRepository
    @Inject lateinit var favorites: FavoritesRepository
    @Inject lateinit var books: BookRepository
    @Inject lateinit var bookCovers: BookCovers
    @Inject lateinit var podcasts: PodcastRepository

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dataClient by lazy { FakeDataClient(context) }
    private val publisher by lazy {
        WearRemotePublisher(context, dataClient, playback, artwork, albumColors, library, playlists, favorites, books, bookCovers, podcasts)
    }

    @Before
    fun setUp() {
        hilt.inject()
    }

    private fun stateWrites() = dataClient.written.count { it == WearPaths.REMOTE_STATE }

    @Test
    fun `a failed write of the state doesn't end the publishing, it starts again`() = runTest {
        dataClient.failNextWrite(WearPaths.REMOTE_STATE)
        publisher.subscribe(backgroundScope)
        publisher.start(backgroundScope)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("the first write failed", 0, stateWrites())

        // Collected again after the pause of restartOnError: the watch gets the state without a new change.
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(1, stateWrites())

        // And keeps getting changes.
        playback.state.value = PlayerState(isPlaying = true)
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(stateWrites() >= 2)
    }

    @Test
    fun `a failed write of the library doesn't end the publishing, it starts again`() = runTest {
        dataClient.failNextWrite(WearPaths.REMOTE_LIBRARY)
        publisher.subscribe(backgroundScope)
        publisher.start(backgroundScope)

        // The library comes from the database on its own threads: let virtual and real time pass together.
        var waited = 0
        while (WearPaths.REMOTE_LIBRARY !in dataClient.written && waited < 600) {
            advanceTimeBy(100)
            runCurrent()
            Thread.sleep(5)
            waited++
        }

        assertTrue("written after the pause of restartOnError", WearPaths.REMOTE_LIBRARY in dataClient.written)
    }
}
