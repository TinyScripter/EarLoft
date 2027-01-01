package de.kleinabersmart.earloft.ui.settings

import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.PodcastFeed
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.network.podcast.directory.PodcastDirectory
import de.kleinabersmart.earloft.navigation.AboutRoute
import de.kleinabersmart.earloft.navigation.SettingsAreaRoute
import de.kleinabersmart.earloft.navigation.SettingsTopicRoute
import de.kleinabersmart.earloft.navigation.SleepTimerSettingsRoute
import de.kleinabersmart.earloft.ui.spoken.settingOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What the settings search knows and finds. */
class SettingsSearchTest {

    /** Everything switched on, so that every conditional row exists. */
    private val everything = SettingsAvailability(
        state = SettingsUiState(
            useLocalBooks = true,
            ardSoundsBooks = true,
            podcastDirectories = PodcastDirectory.entries,
            enabledPodcastDirectories = PodcastDirectory.entries.toSet(),
        ),
        mobileData = true,
        watch = true,
        sdk = 36,
    )

    private val sources = File("src/main/java/de/kleinabersmart/earloft/ui/settings").listFiles().orEmpty()
        .filter { it.name.endsWith("SettingsPages.kt") || it.name == "AreaSettingsScreen.kt" }
        .joinToString("\n") { it.readText() }

    /** Keys of the rows on the pages, without those made from data such as the directories. */
    private val rowKeys = Regex("""\brow\("([^"$]+)"\)""").findAll(sources).map { it.groupValues[1] }.toSet()

    @Test
    fun `every hit leads to a row that exists`() {
        val fromData = listOf("directory-", "area-")
        val unknown = settingsEntries(everything).mapNotNull { it.key }
            .filter { key -> key !in rowKeys && fromData.none { key.startsWith(it) } }

        assertEquals(emptyList<String>(), unknown)
    }

    @Test
    fun `every row of the pages can be found`() {
        // Hints in place of a list, and rows that only lead to a page with entries of its own.
        val withoutEntry = setOf("archived", "servers-failed", "no-servers", "abs-failed", "abs-none", "sleep-timer", "device-sync-open")
        val known = settingsEntries(everything).mapNotNull { it.key }.toSet()

        assertEquals(emptySet<String>(), rowKeys - known - withoutEntry)
    }

    @Test
    fun `no setting is listed twice`() {
        val entries = settingsEntries(everything)

        assertEquals(entries.size, entries.distinctBy { Triple(it.route, it.key, it.title) }.size)
    }

    @Test
    fun `settings of a hidden area are left out, its switch is not`() {
        val entries = settingsEntries(everything.copy(state = everything.state.copy(areas = listOf(SpokenMode.BOOKS))))

        assertTrue(entries.none { (it.route as? SettingsTopicRoute)?.area in setOf(SpokenMode.MUSIC, SpokenMode.PODCASTS) })
        assertTrue(entries.any { it.route == SettingsAreaRoute(SpokenMode.BOOKS) })
        assertTrue(entries.any { it.key == areaRowKey(SpokenMode.MUSIC) })
        // The sleep timer belongs to both spoken areas and stays with one of them.
        assertTrue(entries.any { it.route == SleepTimerSettingsRoute })
    }

    @Test
    fun `rows that don't exist here are not found`() {
        val keys = settingsEntries(SettingsAvailability(SettingsUiState(), mobileData = false, watch = false, sdk = 30)).map { it.key }

        listOf("music-mobile", "ask-mobile-stream", "system-colors", "local-books-folder", "book-load-expiring", "apple-country")
            .forEach { assertFalse(it, it in keys) }
    }

    @Test
    fun `an archived subscription makes the section findable`() {
        val feed = PodcastFeed(
            id = "a", url = "https://example.org/a", title = "A", author = "", description = "", imageUrl = null, autoDownload = false, lastRefreshAt = 0,
        )

        val entries = settingsEntries(everything.copy(state = everything.state.copy(archivedPodcasts = listOf(feed))))

        assertTrue(entries.any { it.key == "archived" })
    }

    @Test
    fun `titles come before descriptions`() {
        val items = listOf(
            item("Sicherung erstellen", "Server, Abos und Tempo", "Sicherung"),
            item("Standard-Tempo", null, "Podcasts"),
            item("Tempo", null, "Hörbücher"),
        )

        assertEquals(listOf("Tempo", "Standard-Tempo", "Sicherung erstellen"), items.search("tempo").map { it.title })
    }

    @Test
    fun `case, accents and soft hyphens don't matter`() {
        val item = item("Hör\u00ADbücher auto\u00ADmatisch laden", null, "Downloads")

        assertEquals(listOf(item), listOf(item).search("HORBUCHER"))
        assertEquals(listOf(item), listOf(item).search("automatisch"))
    }

    @Test
    fun `words may be spread over title and path`() {
        val podcasts = item("Tempo", null, "Podcasts · Wiedergabe")
        val books = item("Tempo", null, "Hörbücher · Wiedergabe")

        assertEquals(listOf(podcasts), listOf(podcasts, books).search("podcasts tempo"))
    }

    @Test
    fun `a setting is found by the words of its choice`() {
        val theme = item("App-Darstellung", null, "").copy(words = "Hell Dunkel")

        assertEquals(listOf(theme), listOf(item("Tempo", null, ""), theme).search("dunkel"))
    }

    @Test
    fun `common words lead somewhere in both languages`() {
        listOf("values", "values-de").forEach { folder ->
            val items = items(folder)
            mapOf(
                "faq" to R.string.settings_help, "widget" to R.string.settings_help, "equalizer" to R.string.settings_help,
                "language" to R.string.settings_language, "sprache" to R.string.settings_language,
                "theme" to R.string.settings_theme, "dark" to R.string.settings_theme,
            ).forEach { (word, title) ->
                assertTrue("$folder: $word", items.search(word).any { it.entry.title == title })
            }
        }
        assertEquals(R.string.settings_help, items("values-de").search("hilfe").first().entry.title)
    }

    @Test
    fun `a message about a setting leads to its row`() {
        listOf(R.string.podcast_download_waiting_wifi, R.string.book_download_waiting_wifi).forEach { message ->
            val (page, row) = checkNotNull(settingOf(message))

            assertTrue(row, settingsEntries(everything).any { it.route == page && it.key == row })
        }
        assertNull(settingOf(R.string.podcast_download_offline))
    }

    @Test
    fun `nothing is found without a word`() {
        assertEquals(emptyList<SettingsSearchItem>(), listOf(item("Tempo", null, "")).search("  - "))
    }

    /** All settings with their texts from the resource folder [folder], as the search page builds them. */
    private fun items(folder: String): List<SettingsSearchItem> {
        val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }
        val texts = listOf("values", folder).flatMap { dir ->
            listOf("src/main/res", "../core/ui/src/main/res").map { File("$it/$dir/strings.xml").readText() }
        }.flatMap { file -> Regex("""<string name="(\w+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(file) }
            .associate { it.groupValues[1] to it.groupValues[2] }
        fun text(id: Int) = names[id]?.let(texts::get).orEmpty()
        return settingsEntries(everything).map { entry ->
            SettingsSearchItem(entry, text(entry.title), entry.summary?.let(::text), "", entry.words.joinToString(" ", transform = ::text))
        }
    }

    private fun item(title: String, summary: String?, path: String) =
        SettingsSearchItem(SettingsEntry(R.string.settings_about, null, emptyList(), AboutRoute, null), title, summary, path)
}
