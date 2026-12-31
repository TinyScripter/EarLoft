package de.kleinabersmart.earloft.ui.layout

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import de.kleinabersmart.earloft.core.model.SpokenMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LayoutSettingsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun test(block: suspend TestScope.(LayoutSettings) -> Unit) = runTest(UnconfinedTestDispatcher()) {
        block(LayoutSettings(PreferenceDataStoreFactory.create(scope = backgroundScope) { folder.root.resolve("layout.preferences_pb") }))
    }

    private suspend fun <T : LayoutEntry> LayoutSettings.read(list: LayoutList<T>): Layout<T> = layouts.first()[list]

    @Test
    fun `without a setting everything is shown in the default order`() = test { settings ->
        assertEquals(MusicTab.entries, settings.read(LayoutList.MusicLibrary).visible)
        assertEquals(PodcastShelf.entries, settings.read(LayoutList.PodcastHome).visible)
    }

    @Test
    fun `a stored order applies to its list only`() = test { settings ->
        settings.setOrder(LayoutList.BookLibrary, listOf("SERIES", "ALL", "STATS", "AUTHORS"))

        assertEquals(listOf(BookTab.SERIES, BookTab.ALL, BookTab.STATS, BookTab.AUTHORS), settings.read(LayoutList.BookLibrary).visible)
        assertEquals(BookShelf.entries, settings.read(LayoutList.BookHome).visible)
        assertEquals(PodcastTab.entries, settings.read(LayoutList.PodcastLibrary).visible)
    }

    @Test
    fun `a hidden entry keeps its place`() = test { settings ->
        settings.setOrder(LayoutList.PodcastLibrary, listOf("STATS", "FEEDS", "NEW", "STARRED"))
        settings.setShown(LayoutList.PodcastLibrary, "FEEDS", false)
        assertEquals(listOf(PodcastTab.STATS, PodcastTab.NEW, PodcastTab.STARRED), settings.read(LayoutList.PodcastLibrary).visible)

        settings.setShown(LayoutList.PodcastLibrary, "FEEDS", true)
        assertEquals(
            listOf(PodcastTab.STATS, PodcastTab.FEEDS, PodcastTab.NEW, PodcastTab.STARRED),
            settings.read(LayoutList.PodcastLibrary).visible,
        )
    }

    @Test
    fun `the last visible entry stays`() = test { settings ->
        PodcastShelf.entries.forEach { settings.setShown(LayoutList.PodcastHome, it.name, false) }

        assertEquals(listOf(PodcastShelf.SUBSCRIPTIONS), settings.read(LayoutList.PodcastHome).visible)
    }

    @Test
    fun `reset brings back order and hidden entries`() = test { settings ->
        settings.setOrder(LayoutList.MusicHome, MusicShelf.entries.reversed().map { it.name })
        settings.setShown(LayoutList.MusicHome, "QUEUE", false)

        settings.reset(LayoutList.MusicHome)

        assertEquals(MusicShelf.entries, settings.read(LayoutList.MusicHome).visible)
    }

    @Test
    fun `an entry new in this version comes after the one before it in the default order`() {
        assertEquals(
            listOf(BookTab.STATS, BookTab.ALL, BookTab.SERIES, BookTab.AUTHORS),
            mergedOrder(listOf("STATS", "ALL", "AUTHORS"), BookTab.entries),
        )
        // The first one of the default order has none before it.
        assertEquals(
            listOf(BookTab.ALL, BookTab.STATS, BookTab.AUTHORS, BookTab.SERIES),
            mergedOrder(listOf("STATS", "AUTHORS", "SERIES"), BookTab.entries),
        )
    }

    @Test
    fun `unknown and repeated names are dropped`() {
        assertEquals(
            listOf(BookTab.SERIES, BookTab.ALL, BookTab.AUTHORS, BookTab.STATS),
            mergedOrder(listOf("SERIES", "GONE", "ALL", "SERIES", "AUTHORS", "STATS"), BookTab.entries),
        )
    }

    @Test
    fun `if only an entry that no longer exists was visible, everything is back`() {
        val layouts = AreaLayouts(mapOf("book_library" to StoredLayout(hidden = BookTab.entries.map { it.name }.toSet())))

        assertEquals(BookTab.entries, layouts[LayoutList.BookLibrary].visible)
    }

    @Test
    fun `a hidden tab can be shown for once at its place`() {
        val layout = Layout(MusicTab.entries, setOf(MusicTab.ARTISTS, MusicTab.GENRES))

        assertEquals(
            listOf(MusicTab.ALBUMS, MusicTab.SONGS, MusicTab.GENRES, MusicTab.PLAYLISTS, MusicTab.STATS),
            layout.visibleWith(MusicTab.GENRES),
        )
        assertEquals(layout.visible, layout.visibleWith(null))
    }

    @Test
    fun `every area has its own lists and no two share a key`() {
        val lists = SpokenMode.entries.flatMap { area -> LayoutPage.entries.map { LayoutList.of(area, it) } }

        assertEquals(LayoutList.all, lists)
        assertEquals(lists.size, lists.map { it.key }.toSet().size)
        assertTrue(lists.all { list -> list.defaults.map { it.name }.toSet().size == list.defaults.size })
    }
}
