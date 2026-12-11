package de.kleinabersmart.earloft.ui.spoken

import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.podcast.PodcastTranscripts
import de.kleinabersmart.earloft.core.data.podcast.TranscriptResult
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.SpokenEntry
import de.kleinabersmart.earloft.testing.FakePlaybackConnection
import de.kleinabersmart.earloft.testing.FakePlaybackConnection.Command
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject

/**
 * The transcript page of an episode (concept 12.5 "Transcripts"): it follows and seeks only while its episode is in the player;
 * otherwise a tap on a paragraph starts the episode there.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class EpisodeTranscriptViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var playback: FakePlaybackConnection
    @Inject lateinit var dao: BookDao
    @Inject lateinit var books: BookRepository
    @Inject lateinit var transcripts: PodcastTranscripts
    @Inject lateinit var launcher: BookLauncher
    @Inject lateinit var settings: SpokenSettings

    private var episodeId = 0L

    @Before
    fun setUp() = runTest {
        hilt.inject()
        // The store outlives other tests in the same JVM: a start must not wait for the mobile data question.
        settings.setAskBeforeMobileStreaming(false)
        episodeId = dao.upsertBook(
            BookEntity(
                serverId = "feed", kind = BookKind.EPISODE, remoteId = "guid", title = "Episode", normTitle = "episode",
                author = "Podcast", durationMs = 600_000, detailsLoaded = true,
            ),
        )
        dao.insertTracks(listOf(BookTrackEntity(episodeId, 0, "https://example.com/1.mp3", 0, 600_000)))
    }

    private fun viewModel() = EpisodeTranscriptViewModel(episodeId, books, transcripts, playback, launcher)

    private fun inPlayer(bookId: Long) {
        playback.state.value = PlayerState(spoken = SpokenEntry(bookId = bookId, trackIndex = 0, title = "Episode", author = "Podcast"))
    }

    @Test
    fun `while its episode is in the player the page follows and a tap seeks there`() = runTest {
        inPlayer(episodeId)
        playback.currentPositionMs = 42_000
        val model = viewModel()

        assertEquals(42_000L, model.positionMs())
        model.playFrom(90_000)

        assertEquals(listOf<Command>(Command.Simple("seekTo 90000")), playback.commands.value)
    }

    @Test
    fun `with another episode in the player nothing is current and a tap starts this episode there`() = runTest {
        inPlayer(episodeId + 1)
        playback.currentPositionMs = 42_000
        val model = viewModel()

        assertEquals(-1L, model.positionMs())
        model.playFrom(90_000)

        assertEquals(Command.PlayBook(episodeId, 90_000), playback.awaitCommands().single())
    }

    @Test
    fun `an episode without a transcript says so`() = runTest {
        val model = viewModel()

        assertEquals(TranscriptResult.None, awaitReal { model.transcript.first { it != null } })
        assertEquals("Episode", awaitReal { model.title.first { it != null } })
    }
}
