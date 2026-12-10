package de.kleinabersmart.earloft.core.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadStorageNameTest {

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
}
