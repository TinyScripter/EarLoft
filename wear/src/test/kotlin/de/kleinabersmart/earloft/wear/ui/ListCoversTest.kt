package de.kleinabersmart.earloft.wear.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.repository.CoverFiles
import de.kleinabersmart.earloft.core.wearsync.WearThumbnailFile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/** Thumbnails from the phone in the watch's lists (review5 P68). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ListCoversTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val ref = WearThumbnailFile.Ref.Album(albumId = 7)
    private val fetched = CopyOnWriteArrayList<WearThumbnailFile.Ref>()
    private val newCover = jpeg(Color.RED)

    private fun covers(phoneThere: Boolean) = ListCovers(
        context, CoverFiles(context), bookThumbnail = { _, _ -> null },
        fetchThumbnail = { fetched += it; newCover },
        phoneNodeId = { if (phoneThere) "phone" else null },
        currentPhoneDatabase = { "database-1" },
    )

    private fun jpeg(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    /** The file the watch keeps the image in, [ageDays] old. */
    private fun stored(ageDays: Int): File {
        val name = MessageDigest.getInstance("SHA-256").digest(WearThumbnailFile.uid(ref).toByteArray()).joinToString("") { "%02x".format(it) }
        return File(context.cacheDir, "$PHONE_THUMBNAIL_DIRECTORY/$name.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes(jpeg(Color.BLUE))
            setLastModified(System.currentTimeMillis() - ageDays * DAY_MS)
        }
    }

    @Test
    fun `an image from the phone older than a week is fetched again`() = runTest {
        val file = stored(ageDays = 8)

        assertNotNull(covers(phoneThere = true).load(CoverRef.Phone(ref)))

        assertEquals(listOf(ref), fetched.toList())
        assertArrayEquals(newCover, file.readBytes())
    }

    @Test
    fun `a recent image from the phone is not asked for again`() = runTest {
        stored(ageDays = 1)

        assertNotNull(covers(phoneThere = true).load(CoverRef.Phone(ref)))

        assertEquals(emptyList<WearThumbnailFile.Ref>(), fetched.toList())
    }

    @Test
    fun `without the phone the old image stays`() = runTest {
        val file = stored(ageDays = 30)
        val before = file.readBytes()

        assertNotNull(covers(phoneThere = false).load(CoverRef.Phone(ref)))

        assertEquals(emptyList<WearThumbnailFile.Ref>(), fetched.toList())
        assertArrayEquals(before, file.readBytes())
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60_000L
    }
}
