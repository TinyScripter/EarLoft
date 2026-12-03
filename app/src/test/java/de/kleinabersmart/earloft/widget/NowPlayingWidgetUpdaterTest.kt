package de.kleinabersmart.earloft.widget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.repository.AlbumColorRepository
import de.kleinabersmart.earloft.core.data.repository.ArtworkRepository
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.playback.NowPlaying
import de.kleinabersmart.earloft.core.playback.ServicePlayer
import de.kleinabersmart.earloft.testing.awaitReal
import de.kleinabersmart.earloft.ui.theme.ThemeSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

/** The widget keeps saving its state for the next process when the remembered one can't be read (review6 X44). */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class NowPlayingWidgetUpdaterTest {

    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Inject lateinit var artwork: ArtworkRepository
    @Inject lateinit var albumColors: AlbumColorRepository
    @Inject lateinit var bookCovers: BookCovers
    @Inject lateinit var books: BookRepository
    @Inject lateinit var servicePlayer: ServicePlayer
    @Inject lateinit var spokenSettings: SpokenSettings
    @Inject lateinit var themeSettings: ThemeSettings

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before
    fun setUp() {
        hilt.inject()
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `an unreadable remembered state doesn't keep the widget from saving the next one`() = runBlocking {
        var reads = 0
        // The first access (restoring) fails, like a broken store; saving afterwards works.
        val store = WidgetStateStore(context) { if (reads++ == 0) throw IllegalStateException("unreadable") else DATABASE }
        val updater = NowPlayingWidgetUpdater(
            context, artwork, albumColors, bookCovers, books, servicePlayer, store, spokenSettings, themeSettings, scope,
            redraw = {},
        )

        updater.onNowPlayingChanged(NowPlaying(songId = 1, title = TITLE, artist = "Artist", albumId = null, isPlaying = true))

        val reader = WidgetStateStore(context) { DATABASE }
        awaitReal { while (reader.load()[SpokenMode.MUSIC]?.nowPlaying?.title != TITLE) delay(20.milliseconds) }
    }

    private companion object {
        const val DATABASE = "database-of-the-test"
        const val TITLE = "Saved after the failure"
    }
}
