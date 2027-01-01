package de.kleinabersmart.earloft.ui.setup

import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.ui.settings.SettingsUiState
import de.kleinabersmart.earloft.ui.settings.isSqliteFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupSourcesTest {

    @Test
    fun `every kind of source counts for its area`() {
        assertEquals(emptySet<SpokenMode>(), SettingsUiState().areasWithSource)
        assertEquals(setOf(SpokenMode.MUSIC), SettingsUiState(useLocalMedia = true).areasWithSource)
        assertEquals(setOf(SpokenMode.PODCASTS), SettingsUiState(podcastTitles = mapOf("1" to "A Podcast")).areasWithSource)
        assertEquals(setOf(SpokenMode.PODCASTS), SettingsUiState(useLocalPodcasts = true).areasWithSource)
        assertEquals(setOf(SpokenMode.BOOKS), SettingsUiState(audiobookServerCount = 1).areasWithSource)
        assertEquals(setOf(SpokenMode.BOOKS), SettingsUiState(useLocalBooks = true).areasWithSource)
        assertEquals(setOf(SpokenMode.BOOKS), SettingsUiState(ardSoundsBooks = true).areasWithSource)
    }

    @Test
    fun `a database is recognized by its first bytes, anything else is read as OPML`() {
        assertTrue(isSqliteFile(("SQLite format 3\u0000" + "pages").byteInputStream()))
        assertFalse(isSqliteFile("<?xml version=\"1.0\"?><opml/>".byteInputStream()))
        assertFalse(isSqliteFile("SQLite".byteInputStream()))
        assertFalse(isSqliteFile("".byteInputStream()))
    }
}
