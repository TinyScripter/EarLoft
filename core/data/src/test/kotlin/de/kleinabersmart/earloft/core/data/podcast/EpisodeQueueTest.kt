package de.kleinabersmart.earloft.core.data.podcast

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.model.BookKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EpisodeQueueTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: EarLoftDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun episode(db: EarLoftDatabase, guid: String) = db.bookDao().upsertBook(
        BookEntity(serverId = "feed-1", kind = BookKind.EPISODE, remoteId = guid, title = guid, normTitle = guid, author = "", durationMs = 1_000),
    )

    private suspend fun finish(bookId: Long, finished: Boolean) = db.bookDao().upsertProgress(
        BookProgressEntity(bookId, positionMs = 1_000, durationMs = 1_000, finished = finished, updatedAt = 1),
    )

    @Test
    fun `finished episodes lose their place, so the list does not grow and appending puts them at the end`() = runTest {
        val a = episode(db, "done-a")
        val b = episode(db, "done-b")
        val c = episode(db, "done-c")
        val queue = EpisodeQueue(context, db.bookDao())
        queue.replaceStoredLists(QueueLists())
        queue.append(a)
        queue.append(b)
        queue.append(c)

        // Any change of the order drops what is finished.
        finish(a, finished = true)
        queue.moveToFront(c)
        assertEquals(2, queue.storedLists().order.size)
        assertEquals(listOf(c, b), queue.order.first())

        // "Add to queue" for a finished one that still has a place: to the end (review6 X48).
        finish(c, finished = true)
        queue.dropIfFinished(c)
        finish(c, finished = false)
        queue.append(c)
        assertEquals(listOf(b, c), queue.order.first())
    }

    @Test
    fun `order and hidden episodes survive new book ids`() = runTest {
        val a = episode(db, "a")
        val b = episode(db, "b,with comma")
        val c = episode(db, "c")
        val queue = EpisodeQueue(context, db.bookDao())
        // The store is one file for the whole test process.
        queue.replaceStoredLists(QueueLists())
        queue.append(a)
        queue.moveToFront(b)
        queue.remove(c)
        assertEquals(listOf(b, a), queue.order.first())
        assertEquals(setOf(c), queue.hidden.first())

        // New device: the same (backed-up) file, the episodes come with different ids and only gradually.
        val newDevice = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        try {
            val restored = EpisodeQueue(context, newDevice.bookDao())
            assertEquals(emptyList<Long>(), restored.order.first())
            episode(newDevice, "other")
            val newA = episode(newDevice, "a")
            assertEquals(listOf(newA), restored.order.first())
            val newC = episode(newDevice, "c")
            val newB = episode(newDevice, "b,with comma")
            assertEquals(listOf(newB, newA), restored.order.first())
            assertEquals(setOf(newC), restored.hidden.first())
        } finally {
            newDevice.close()
        }
    }
}
