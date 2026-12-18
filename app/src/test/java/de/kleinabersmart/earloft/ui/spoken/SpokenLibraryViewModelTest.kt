package de.kleinabersmart.earloft.ui.spoken

import androidx.lifecycle.viewModelScope
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import de.kleinabersmart.earloft.core.data.spoken.ArdBooks
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.data.spoken.BookGroup
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.data.spoken.SpokenRefresher
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.data.spoken.WebDavBookServers
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.LOCAL_BOOK_SERVER_ID
import de.kleinabersmart.earloft.navigation.BookGroupKind
import de.kleinabersmart.earloft.testing.FakePlaybackConnection
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.valueOrNull

/** Whether the books area has a source at all, or only offers to set one up. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class SpokenLibraryViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var playback: FakePlaybackConnection
    @Inject lateinit var books: BookRepository
    @Inject lateinit var servers: AudiobookshelfServers
    @Inject lateinit var launcher: BookLauncher
    @Inject lateinit var queue: EpisodeQueue
    @Inject lateinit var refresher: SpokenRefresher
    @Inject lateinit var settings: SpokenSettings
    @Inject lateinit var ardBooks: ArdBooks
    @Inject lateinit var bookDao: BookDao
    @Inject lateinit var webDavServers: WebDavBookServers

    private val viewModel by lazy {
        SpokenLibraryViewModel(books, servers, launcher, playback, queue, refresher, settings, ardBooks, webDavServers)
    }

    @Before
    fun setUp() {
        hilt.inject()
    }

    @Test
    fun `without any book source the area offers the setup`() = runTest {
        settings.setUseLocalBooks(false)

        assertEquals(false, awaitReal { viewModel.hasServer.first { it != null } })
    }

    @Test
    fun `books on this device are a source of their own`() = runTest {
        settings.setUseLocalBooks(true)

        assertEquals(true, awaitReal { viewModel.hasServer.first { it != null } })
    }

    @Test
    fun `an author's page only gets something new when its own books change, not with every saved position of another book`() = runTest {
        // review5 P47: the page grouped the whole library anew every 15 s while any book played.
        settings.setUseLocalBooks(true)
        val first = book("First", "Anna Author")
        book("Second", "Anna Author")
        val other = book("Elsewhere", "Bert Writer")
        val pages = CopyOnWriteArrayList<LoadState<BookGroup?>>()
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.bookGroup(BookGroupKind.AUTHOR, "Anna Author").collect { pages += it } }
        awaitReal { while (pages.none { (it as? LoadState.Ready)?.value?.books?.size == 2 }) delay(10) }
        val before = pages.size

        // Another author's book plays and saves its position.
        bookDao.upsertProgress(BookProgressEntity(other, positionMs = 15_000, durationMs = 60_000, updatedAt = 1))
        awaitReal { viewModel.allBooks.first { state -> state.valueOrNull?.any { it.book.id == other && it.progress != null } == true } }
        // Real time: the page is grouped on another thread.
        Thread.sleep(300)
        assertEquals("nothing new for this page", before, pages.size)

        // One of its own books: it does.
        bookDao.upsertProgress(BookProgressEntity(first, positionMs = 15_000, durationMs = 60_000, updatedAt = 2))
        awaitReal { while (pages.size == before) delay(10) }
        // The grouping still running on another thread would hand its result to Dispatchers.Main while the rule resets it.
        awaitReal { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
    }

    private suspend fun book(title: String, author: String): Long = bookDao.upsertBook(
        BookEntity(
            serverId = LOCAL_BOOK_SERVER_ID, kind = BookKind.BOOK, remoteId = title, title = title, normTitle = title.lowercase(),
            author = author, durationMs = 60_000, detailsLoaded = true,
        ),
    )
}
