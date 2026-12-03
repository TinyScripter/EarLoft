package de.kleinabersmart.earloft.ui.spoken

import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.podcast.PodcastRefresher
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.podcast.PodcastSettings
import de.kleinabersmart.earloft.core.data.podcast.TrialPodcastPages
import de.kleinabersmart.earloft.core.data.spoken.SpokenEffectsRepository
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.download.EpisodeDownloadProgress
import de.kleinabersmart.earloft.core.download.EpisodeDownloads
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import de.kleinabersmart.earloft.ui.valueOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject

/** The page of a subscription and its settings. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class PodcastFeedViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var podcasts: PodcastRepository
    @Inject lateinit var rows: EpisodeRowActions
    @Inject lateinit var downloads: EpisodeDownloads
    @Inject lateinit var downloadProgress: EpisodeDownloadProgress
    @Inject lateinit var refresher: PodcastRefresher
    @Inject lateinit var trialPages: TrialPodcastPages
    @Inject lateinit var effects: SpokenEffectsRepository
    @Inject lateinit var spokenSettings: SpokenSettings
    @Inject lateinit var podcastSettings: PodcastSettings
    @Inject lateinit var bookDao: BookDao
    @Inject lateinit var podcastDao: PodcastDao

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private val viewModel by lazy {
        PodcastFeedViewModel(
            FEED, podcasts, rows, downloads, downloadProgress, refresher, trialPages, effects, spokenSettings, podcastSettings, applicationScope,
        )
    }

    @Before
    fun setUp() {
        hilt.inject()
    }

    private suspend fun episode(guid: String, downloaded: Boolean, heard: Boolean): Long {
        val id = bookDao.upsertBook(
            BookEntity(serverId = FEED, kind = BookKind.EPISODE, remoteId = guid, title = guid, normTitle = guid, author = "", durationMs = 60_000),
        )
        bookDao.insertTracks(
            listOf(
                BookTrackEntity(
                    id, 0, "https://example.org/$guid.mp3", 0, 60_000, "audio/mpeg",
                    downloadState = if (downloaded) TrackDownload.DONE else TrackDownload.NONE,
                    filePath = if (downloaded) "/data/$guid.mp3" else null,
                ),
            ),
        )
        if (heard) bookDao.upsertProgress(BookProgressEntity(id, positionMs = 60_000, durationMs = 60_000, finished = true, updatedAt = 1))
        return id
    }

    @Test
    fun `deleting played downloads is offered only when a played episode is downloaded`() = runTest {
        // review5 P48: any finished download showed it, and confirming deleted nothing.
        podcastDao.upsertFeed(PodcastFeedEntity(feedId = FEED, url = "https://example.org/feed.xml", title = "Podcast"))
        val downloadedUnheard = episode("downloaded", downloaded = true, heard = false)
        episode("heard", downloaded = false, heard = true)
        backgroundScope.launch { viewModel.hasHeardDownloads.collect {} }
        backgroundScope.launch { viewModel.episodes.collect {} }
        backgroundScope.launch { viewModel.downloadStates.collect {} }
        awaitReal { viewModel.downloadStates.first { it[downloadedUnheard] == TrackDownload.DONE } }
        awaitReal { viewModel.episodes.first { it.valueOrNull?.size == 2 } }

        assertFalse(viewModel.hasHeardDownloads.value)

        bookDao.upsertProgress(BookProgressEntity(downloadedUnheard, positionMs = 60_000, durationMs = 60_000, finished = true, updatedAt = 2))
        awaitReal { viewModel.hasHeardDownloads.first { it } }
    }

    private companion object {
        const val FEED = "feed-of-the-test"
    }
}
