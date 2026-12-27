package de.kleinabersmart.earloft.ui.recap

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import de.kleinabersmart.earloft.core.model.SpokenMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

class YearRecapSettingsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun settings(scope: CoroutineScope) =
        YearRecapSettings(PreferenceDataStoreFactory.create(scope = scope) { folder.root.resolve("year_recap.preferences_pb") })

    private fun test(block: suspend TestScope.(YearRecapSettings) -> Unit) =
        runTest(UnconfinedTestDispatcher()) { block(settings(backgroundScope)) }

    @Test
    fun `the review is offered in the last seven days of the year and until January 6`() {
        assertNull(recapYear(LocalDate.of(2026, 12, 24)))
        assertEquals(2026, recapYear(LocalDate.of(2026, 12, 25)))
        assertEquals(2026, recapYear(LocalDate.of(2026, 12, 31)))
        assertEquals(2026, recapYear(LocalDate.of(2027, 1, 1)))
        assertEquals(2026, recapYear(LocalDate.of(2027, 1, 6)))
        assertNull(recapYear(LocalDate.of(2027, 1, 7)))
        assertNull(recapYear(LocalDate.of(2026, 6, 28)))
    }

    @Test
    fun `hiding one area leaves the others and can be undone`() = test { settings ->
        assertEquals(emptySet<SpokenMode>(), settings.hiddenAreas.first())

        settings.setShown(SpokenMode.PODCASTS, false)
        settings.setShown(SpokenMode.BOOKS, false)
        assertEquals(setOf(SpokenMode.PODCASTS, SpokenMode.BOOKS), settings.hiddenAreas.first())

        settings.setShown(SpokenMode.PODCASTS, true)
        assertEquals(setOf(SpokenMode.BOOKS), settings.hiddenAreas.first())
    }

    @Test
    fun `watched counts for one area and one year`() = test { settings ->
        settings.markWatched(SpokenMode.MUSIC, 2026)
        settings.markWatched(SpokenMode.BOOKS, 2026)

        assertTrue(settings.isWatched(SpokenMode.MUSIC, 2026).first())
        assertTrue(settings.isWatched(SpokenMode.BOOKS, 2026).first())
        assertFalse(settings.isWatched(SpokenMode.PODCASTS, 2026).first())
        assertFalse(settings.isWatched(SpokenMode.MUSIC, 2027).first())
    }

    @Test
    fun `hidden stays hidden in the next year`() = test { settings ->
        settings.setShown(SpokenMode.MUSIC, false)
        settings.markWatched(SpokenMode.BOOKS, 2027)

        assertEquals(setOf(SpokenMode.MUSIC), settings.hiddenAreas.first())
        assertTrue(settings.isHidden(SpokenMode.MUSIC, 2026).first())
        assertTrue(settings.isHidden(SpokenMode.MUSIC, 2027).first())
    }

    @Test
    fun `hidden once comes back with the next year and leaves the setting on`() = test { settings ->
        settings.hideOnce(SpokenMode.MUSIC, 2026)

        assertTrue(settings.isHidden(SpokenMode.MUSIC, 2026).first())
        assertFalse(settings.isHidden(SpokenMode.MUSIC, 2027).first())
        assertFalse(settings.isHidden(SpokenMode.BOOKS, 2026).first())
        assertEquals(emptySet<SpokenMode>(), settings.hiddenAreas.first())
    }

    @Test
    fun `undo brings back a review hidden once, only in its area`() = test { settings ->
        settings.hideOnce(SpokenMode.MUSIC, 2026)
        settings.hideOnce(SpokenMode.BOOKS, 2026)

        settings.setShown(SpokenMode.MUSIC, true)

        assertFalse(settings.isHidden(SpokenMode.MUSIC, 2026).first())
        assertTrue(settings.isHidden(SpokenMode.BOOKS, 2026).first())
    }
}
