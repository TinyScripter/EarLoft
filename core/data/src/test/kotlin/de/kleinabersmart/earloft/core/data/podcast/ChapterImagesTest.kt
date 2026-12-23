package de.kleinabersmart.earloft.core.data.podcast

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookChapterEntity
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.model.AppUris
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChapterImagesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val directory = File(context.cacheDir, "chapter_images")
    private lateinit var db: EarLoftDatabase

    @Before
    fun setUp() {
        directory.deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun images(maxBytes: Long = 1_000_000) = ChapterImages(context, db.bookDao(), PodcastFeedApi(OkHttpClient()), maxBytes)

    private fun png(color: Int, sizePx: Int = 20): ByteArray {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Test
    fun `the same image is stored once and comes back scaled`() = runTest {
        val images = images()
        val first = images.store(png(RED, sizePx = 1_200))!!

        assertEquals(first, images.store(png(RED, sizePx = 1_200)))
        assertEquals(1, directory.listFiles()!!.size)
        assertEquals(800, images.load(first, 2_000)!!.width)
        assertEquals(100, images.load(first, 100)!!.width)
    }

    @Test
    fun `what is no image is not stored`() = runTest {
        assertNull(images().store("<html>".toByteArray()))
        assertNull(images().load(AppUris.chapterImage("00ff"), 100))
    }

    @Test
    fun `the oldest images go when the space is used up`() = runTest {
        val images = images(maxBytes = png(RED).size * 2L)
        val old = images.store(png(RED))!!
        File(directory, AppUris.parseChapterImageKey(old)!!).setLastModified(1_000)
        val kept = images.store(png(GREEN))!!
        val newest = images.store(png(BLUE))!!

        assertNull(images.load(old, 100))
        assertNotNull(images.load(kept, 100))
        assertNotNull(images.load(newest, 100))
    }

    @Test
    fun `from outside only images of the book's chapters can be reached`() = runTest {
        val images = images()
        val url = images.store(png(RED))!!
        val bookId = db.bookDao().upsertBook(
            BookEntity(serverId = "feed", kind = BookKind.EPISODE, remoteId = "a", title = "A", normTitle = "a", author = "", durationMs = 1),
        )
        assertNull(images.chapterImage(bookId, ChapterImages.keyOf(url), 100))

        db.bookDao().insertChapters(listOf(BookChapterEntity(bookId, 0, "Intro", 0, 1, imageUrl = url)))

        assertNotNull(images.chapterImage(bookId, ChapterImages.keyOf(url), 100))
        assertNull(images.chapterImage(bookId, "00ff", 100))
    }

    private companion object {
        const val RED = 0xFFFF0000.toInt()
        const val GREEN = 0xFF00FF00.toInt()
        const val BLUE = 0xFF0000FF.toInt()
    }
}
