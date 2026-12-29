package de.kleinabersmart.earloft.core.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class OnlineImageFilesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val marker = File(context.noBackupFilesDir, EarLoftDatabase.CREATED_MARKER)

    private fun databaseCreatedAt(time: Long) {
        marker.createNewFile()
        marker.setLastModified(time)
    }

    private fun images(kind: OnlineImageKind) =
        File(context.noBackupFilesDir, "online/${kind.directory}").list().orEmpty().filterNot { it.startsWith(".") }.toSet()

    @Test
    fun `a main database created anew takes the images named after its old ids along`() {
        databaseCreatedAt(1_000_000)
        OnlineImageFiles(context).run {
            write(OnlineImageKind.ARTIST, 1, byteArrayOf(1))
            markNotFound(OnlineImageKind.ARTIST, 2)
        }
        assertEquals("next process, same database", setOf("1.jpg", "2.none"), OnlineImageFiles(context).let { files ->
            assertTrue(files.isRecentlyNotFound(OnlineImageKind.ARTIST, 2))
            images(OnlineImageKind.ARTIST)
        })

        databaseCreatedAt(2_000_000)
        assertFalse(OnlineImageFiles(context).isRecentlyNotFound(OnlineImageKind.ARTIST, 2))
        assertEquals(emptySet<String>(), images(OnlineImageKind.ARTIST))
    }

    @Test
    fun `images of artists and albums that are gone are removed`() {
        val files = OnlineImageFiles(context)
        files.write(OnlineImageKind.ALBUM, 1, byteArrayOf(1))
        files.write(OnlineImageKind.ALBUM, 2, byteArrayOf(1))
        files.markNotFound(OnlineImageKind.ALBUM, 3)
        files.write(OnlineImageKind.ARTIST, 2, byteArrayOf(1))

        assertEquals(2, files.retainOnly(OnlineImageKind.ALBUM, setOf(1)))
        assertEquals(setOf("1.jpg"), images(OnlineImageKind.ALBUM))
        assertEquals("the other kind stays", setOf("2.jpg"), images(OnlineImageKind.ARTIST))

        files.clear(OnlineImageKind.ALBUM)
        assertEquals(emptySet<String>(), images(OnlineImageKind.ALBUM))
        files.write(OnlineImageKind.ALBUM, 4, byteArrayOf(1))
        assertEquals(setOf("4.jpg"), images(OnlineImageKind.ALBUM))
    }
}
