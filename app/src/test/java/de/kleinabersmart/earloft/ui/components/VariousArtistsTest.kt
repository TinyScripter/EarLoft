package de.kleinabersmart.earloft.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VariousArtistsTest {

    @Test
    fun `the stored name is recognised in every language the app has or had`() {
        val files = File("src/main/res").listFiles { dir -> dir.name.startsWith("values") }.orEmpty()
            .map { File(it, "strings.xml") }.filter { it.exists() }
        val names = files.associate { file ->
            file.parentFile!!.name to Regex("""name="various_artists">(.*?)</string>""").find(file.readText())?.groupValues?.get(1)
        }

        assertEquals(14, names.size)
        assertEquals(emptyMap<String, String?>(), names.filterValues { it == null || !isVariousArtists(it) })
    }

    @Test
    fun `as servers write it, but not as part of another name`() {
        assertTrue(isVariousArtists(" Various Artists "))
        assertFalse(isVariousArtists("Various Artists Orchestra"))
        assertFalse(isVariousArtists("The Buffer Underruns"))
    }
}
