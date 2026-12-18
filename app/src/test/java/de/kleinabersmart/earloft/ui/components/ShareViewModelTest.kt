package de.kleinabersmart.earloft.ui.components

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.share.ShareRepository
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.core.download.EpisodeDownloads
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.core.ui.snackbar.SnackbarMessage
import de.kleinabersmart.earloft.core.ui.snackbar.Snackbars
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject

/** Sharing a downloaded episode as a file (review5 P62). */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class ShareViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var repository: ShareRepository
    @Inject lateinit var downloads: EpisodeDownloads
    @Inject lateinit var snackbars: Snackbars
    @Inject lateinit var bookDao: BookDao

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val viewModel by lazy { ShareViewModel(repository, downloads, snackbars, context) }

    @Before
    fun setUp() {
        hilt.inject()
    }

    @Test
    fun `the hint that a large episode is being prepared is taken back once the copy is there`() = runTest {
        val file = File(context.filesDir, "episode.mp3").apply {
            RandomAccessFile(this, "rw").use { it.setLength(21L * 1024 * 1024) }
        }
        val bookId = bookDao.upsertBook(
            BookEntity(serverId = "feed", kind = BookKind.EPISODE, remoteId = "guid", title = "Episode", normTitle = "episode", author = "", durationMs = 1_000),
        )
        bookDao.insertTracks(
            listOf(
                BookTrackEntity(
                    bookId, 0, "https://example.org/episode.mp3", 0, 1_000, "audio/mpeg",
                    downloadState = TrackDownload.DONE, filePath = file.absolutePath, fileSize = file.length(),
                ),
            ),
        )
        val shown = CopyOnWriteArrayList<SnackbarMessage>()
        val withdrawn = CopyOnWriteArrayList<SnackbarMessage>()
        backgroundScope.launch(Dispatchers.Unconfined) { snackbars.messages.collect { shown += it } }
        backgroundScope.launch(Dispatchers.Unconfined) { snackbars.withdrawn.collect { withdrawn += it } }

        assertNotNull(viewModel.media(bookId, "Episode"))

        val preparing = shown.single { it.text == context.getString(R.string.share_media_preparing) }
        assertTrue("the share sheet opens under the hint", withdrawn.any { it === preparing })
        file.delete()
    }
}
