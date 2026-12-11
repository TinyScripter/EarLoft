package de.kleinabersmart.earloft.core.download

import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import de.kleinabersmart.earloft.core.model.DownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadStorageNameTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `server IDs keep their names`() {
        assertEquals("0ea220c6-2668-4d33_tr-123", DownloadStorage.safeName("0ea220c6-2668-4d33:tr-123"))
        assertEquals("plex_4711.815", DownloadStorage.safeName("plex:4711.815"))
    }

    @Test
    fun `paths that differ only in replaced characters get different names`() {
        val a = DownloadStorage.safeName("dav:Musik/Bär.mp3")
        val b = DownloadStorage.safeName("dav:Musik/Bör.mp3")

        assertNotEquals(a, b)
        assertTrue(a, a.startsWith("dav_Musik_B_r.mp3-"))
    }

    @Test
    fun `long paths stay within the file system's limit`() {
        val name = DownloadStorage.safeName("dav:" + "Ordner mit langem Namen/".repeat(20) + "01 Titel.flac")

        assertTrue(name.length + DownloadStorage.PHONE_LENGTH_SUFFIX.length + ".flac".length < 255)
    }

    @Test
    fun `a transfer from the phone under the name of 1_0_0 goes on under the new one instead of being swept away`() {
        val directory = tempFolder.newFolder("downloads")
        val storage = DownloadStorage(directory)
        val uid = "phone:local:39"
        // As 1.0.0 left it: half the file and its length; old enough for the janitor.
        val oldPart = File(directory, "phone_local_39${DownloadStorage.PHONE_PART_SUFFIX}").apply { writeBytes(ByteArray(500)) }
        val oldLength = File(directory, "phone_local_39${DownloadStorage.PHONE_LENGTH_SUFFIX}").apply { writeText("1000") }
        listOf(oldPart, oldLength).forEach { it.setLastModified(System.currentTimeMillis() - 10 * 60_000) }

        assertEquals(0, storage.deleteOrphans(listOf(DownloadEntity(uid, 1, DownloadState.QUEUED))))

        assertFalse(oldPart.exists())
        assertEquals(500, storage.phonePartFileFor(uid).length())
        assertEquals("1000", storage.phoneLengthFileFor(uid).readText())
        assertNotEquals(oldPart.name, storage.phonePartFileFor(uid).name)
    }

    @Test
    fun `a part file under the new name is not replaced by an old one`() {
        val directory = tempFolder.newFolder("downloads")
        val storage = DownloadStorage(directory)
        val uid = "phone:local:39"
        val current = storage.phonePartFileFor(uid).apply { writeBytes(ByteArray(700)) }
        val old = File(directory, "phone_local_39${DownloadStorage.PHONE_PART_SUFFIX}").apply { writeBytes(ByteArray(500)) }

        assertEquals(700, storage.phonePartFileFor(uid).length())
        assertEquals(current, storage.phonePartFileFor(uid))
        assertTrue(old.exists())
    }
}
