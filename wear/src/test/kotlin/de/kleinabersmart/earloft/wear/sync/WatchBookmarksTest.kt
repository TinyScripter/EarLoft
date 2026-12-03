package de.kleinabersmart.earloft.wear.sync

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.wearsync.WearBookmarkDto
import de.kleinabersmart.earloft.core.wearsync.WearCodec
import de.kleinabersmart.earloft.core.wearsync.WearPaths
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A bookmark set on the watch goes to the phone as its own DataItem, keyed like the progress reports. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WatchBookmarksTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: EarLoftDatabase
    private val phoneData = FakePhoneData()
    private lateinit var bookmarks: WatchBookmarks

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        bookmarks = WatchBookmarks(phoneData, db.bookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `a bookmark goes out under its own path with the item's key and the book time`() = runTest {
        val bookId = db.bookDao().upsertBook(
            BookEntity(serverId = "srv", kind = BookKind.BOOK, remoteId = "item-1", title = "Book", normTitle = "book", author = "", durationMs = 36_000_000),
        )
        val before = System.currentTimeMillis()

        assertTrue(bookmarks.add(bookId, 754_321))

        val (path, dto) = phoneData.written.single()
        assertEquals(WearPaths.bookmark(dto.packetId), path)
        assertEquals(listOf("srv", "item-1", 754_321L), listOf(dto.feedId, dto.guid, dto.positionMs))
        assertTrue(dto.createdAt >= before)
    }

    @Test
    fun `nothing goes out for a removed item, and a failed write is reported`() = runTest {
        assertFalse(bookmarks.add(42, 1_000))
        assertTrue(phoneData.written.isEmpty())

        val episodeId = db.bookDao().upsertBook(
            BookEntity(serverId = "feed", kind = BookKind.EPISODE, remoteId = "guid", title = "Episode", normTitle = "episode", author = "", durationMs = 600_000),
        )
        phoneData.accepts = false
        assertFalse(bookmarks.add(episodeId, 1_000))
    }

    private class FakePhoneData : PhoneData {
        var accepts = true
        val written = mutableListOf<Pair<String, WearBookmarkDto>>()

        override suspend fun payloads(path: String): Map<String, ByteArray> = emptyMap()
        override suspend fun hashes(path: String): Map<String, String> = emptyMap()
        override suspend fun assetPayloads(path: String): Map<String, ByteArray> = emptyMap()

        override suspend fun put(path: String, payload: ByteArray): Boolean {
            if (!accepts) return false
            written += path to WearCodec.decode<WearBookmarkDto>(payload)
            return true
        }
    }
}
