package de.kleinabersmart.earloft.core.data.spoken

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.data.sync.SweepGuard
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.database.entity.WearBookEntity
import de.kleinabersmart.earloft.core.datasource.local.LocalBook
import de.kleinabersmart.earloft.core.datasource.local.LocalBookDetails
import de.kleinabersmart.earloft.core.datasource.local.LocalBookScanner
import de.kleinabersmart.earloft.core.datasource.local.LocalBookTrack
import de.kleinabersmart.earloft.core.datasource.local.LocalScan
import de.kleinabersmart.earloft.core.datasource.tags.RemoteTagReader
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.LOCAL_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsApi
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Books on the device against a real database; only the MediaStore scan is replaced by a list of books. */
@RunWith(RobolectricTestRunner::class)
class LocalBooksTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: EarLoftDatabase
    private lateinit var books: LocalBooks

    /** What the next scan sees. */
    private var scanned: List<LocalBook> = emptyList()

    @Before
    fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient()
        val api = AbsApi(client)
        val secrets = object : SecretStore {
            override suspend fun get(key: String): String? = null
            override suspend fun put(key: String, value: String) = Unit
            override suspend fun remove(key: String) = Unit
        }
        val dao = db.bookDao()
        val scanner = LocalBookScanner(context)
        val covers = BookCovers(context, dao, db.podcastDao(), testAudiobookshelfServers(dao, secrets, api), api, PodcastFeedApi(client), scanner, testWebDavBookServers(context, dao), RemoteTagReader(context, OkHttpClient()))
        val settings = SpokenSettings(context)
        settings.setUseLocalBooks(true)
        books = LocalBooks(dao, scanner, settings, covers, SweepGuard(context)) { LocalScan(scanned) }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun track(name: String) = LocalBookTrack("content://media/$name", 0, 60_000, "audio/mpeg")

    private fun details(title: String, vararg names: String): LocalBookDetails {
        var start = 0L
        val tracks = names.map { track(it).copy(startMs = start).also { start += 60_000 } }
        return LocalBookDetails(title, author = "", narrator = "", durationMs = start, tracks = tracks, chapters = emptyList())
    }

    /** A disc folder stored as a book of its own, as before review5 P35. */
    private suspend fun disc(number: Int): Long {
        val dao = db.bookDao()
        val bookId = dao.upsertBook(
            BookEntity(
                serverId = LOCAL_BOOK_SERVER_ID, kind = BookKind.BOOK, remoteId = "Audiobooks/Novel/CD $number/", title = "CD $number",
                normTitle = "cd $number", author = "", durationMs = 60_000,
            ),
        )
        dao.replaceDetails(bookId, listOf(BookTrackEntity(bookId, 0, "content://media/cd$number", 0, 60_000, "audio/mpeg")), emptyList())
        return bookId
    }

    @Test
    fun `disc books taken over by their merged book leave at once and hand it their place on the watch`() = runTest {
        val discs = (1..3).map { disc(it) }
        db.wearDao().insertBook(WearBookEntity(discs[1], addedAt = 5))
        scanned = listOf(LocalBook("Audiobooks/Novel/", fingerprint = 1, addedAtMs = 0, details = details("Novel", "cd1", "cd2", "cd3")))

        books.sync()

        // review5 8.16 D3: three disc books becoming one is no drop that waits for a confirmation.
        val left = db.bookDao().booksOf(LOCAL_BOOK_SERVER_ID)
        assertEquals(listOf("Audiobooks/Novel/"), left.map { it.remoteId })
        // D1: the disc on the watch put the merged book there, instead of its row going with the disc.
        assertEquals(listOf(left.single().bookId), db.wearDao().observeBookIds().first())
    }

    @Test
    fun `books gone from the scan still wait for a confirmation`() = runTest {
        (1..3).forEach { disc(it) }
        scanned = listOf(LocalBook("Audiobooks/Other/", fingerprint = 1, addedAtMs = 0, details = details("Other", "x1")))

        books.sync()

        assertEquals(4, db.bookDao().booksOf(LOCAL_BOOK_SERVER_ID).size)
    }
}
