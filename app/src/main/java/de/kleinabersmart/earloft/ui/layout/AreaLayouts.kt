package de.kleinabersmart.earloft.ui.layout

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.SpokenMode

/** The two pages of an area whose content the user arranges: the shelves of Home and the tabs of the library. */
enum class LayoutPage { HOME, LIBRARY }

/** A shelf or a tab. The [name] is stored: renaming an entry loses its place and brings it back if it was hidden. */
interface LayoutEntry {
    val name: String

    @get:StringRes
    val label: Int

    /** What else is only reachable here, shown on the page for customizing. */
    @get:StringRes
    val note: Int?
}

/** Shelves of Home in the *Music* area, in the default order. */
enum class MusicShelf(override val label: Int, override val note: Int? = null) : LayoutEntry {
    QUEUE(R.string.player_queue),
    ADDED(R.string.home_recently_added),
    REDISCOVER(R.string.home_rediscover),
    PLAYED(R.string.home_recently_played),
    MOST_PLAYED(R.string.home_most_played),
    RANDOM_ARTISTS(R.string.home_random_artists),
    RANDOM_ALBUMS(R.string.home_random_albums),
}

/** Tabs of the library in the *Music* area, in the default order. */
enum class MusicTab(override val label: Int, override val note: Int? = null) : LayoutEntry {
    ALBUMS(R.string.library_albums),
    ARTISTS(R.string.library_artists),
    SONGS(R.string.library_songs),
    GENRES(R.string.library_genres),
    PLAYLISTS(R.string.library_playlists, R.string.customize_note_favorites),
    STATS(R.string.library_stats),
}

/** Shelves of Home in the *Podcasts* area, in the default order. */
enum class PodcastShelf(override val label: Int, override val note: Int? = null) : LayoutEntry {
    CONTINUE(R.string.spoken_continue, R.string.customize_note_queue),
    RECENT(R.string.spoken_recent),
    SUBSCRIPTIONS(R.string.podcast_subscriptions),
}

/** Tabs of the library in the *Podcasts* area, in the default order. */
enum class PodcastTab(override val label: Int, override val note: Int? = null) : LayoutEntry {
    NEW(R.string.podcast_tab_new),
    FEEDS(R.string.podcast_tab_feeds),
    STARRED(R.string.podcast_tab_starred),
    STATS(R.string.podcast_tab_stats, R.string.customize_note_history),
}

/** Shelves of Home in the *Books* area, in the default order. */
enum class BookShelf(override val label: Int, override val note: Int? = null) : LayoutEntry {
    CONTINUE(R.string.spoken_continue, R.string.customize_note_queue),
    SERIES(R.string.spoken_continue_series),
    RECENT(R.string.spoken_recent),
    DOWNLOADED(R.string.spoken_downloaded),
    FINISHED(R.string.spoken_recently_finished),
}

/** Tabs of the library in the *Books* area, in the default order. */
enum class BookTab(override val label: Int, override val note: Int? = null) : LayoutEntry {
    ALL(R.string.spoken_tab_all),
    SERIES(R.string.spoken_tab_series),
    AUTHORS(R.string.spoken_tab_authors),
    STATS(R.string.spoken_tab_stats),
}

/** A list the user arranges: [key] in the storage, [defaults] all its entries in the default order. */
class LayoutList<T : LayoutEntry> private constructor(val key: String, val defaults: List<T>) {
    companion object {
        val MusicHome = LayoutList("music_home", MusicShelf.entries)
        val MusicLibrary = LayoutList("music_library", MusicTab.entries)
        val PodcastHome = LayoutList("podcast_home", PodcastShelf.entries)
        val PodcastLibrary = LayoutList("podcast_library", PodcastTab.entries)
        val BookHome = LayoutList("book_home", BookShelf.entries)
        val BookLibrary = LayoutList("book_library", BookTab.entries)

        val all: List<LayoutList<*>> = listOf(MusicHome, MusicLibrary, PodcastHome, PodcastLibrary, BookHome, BookLibrary)

        fun of(area: SpokenMode, page: LayoutPage): LayoutList<*> = when (area) {
            SpokenMode.MUSIC -> if (page == LayoutPage.HOME) MusicHome else MusicLibrary
            SpokenMode.PODCASTS -> if (page == LayoutPage.HOME) PodcastHome else PodcastLibrary
            SpokenMode.BOOKS -> if (page == LayoutPage.HOME) BookHome else BookLibrary
        }
    }
}

/** What is stored for a list: the names in the user's order (empty: never reordered) and the hidden ones. */
@Immutable
data class StoredLayout(val order: List<String> = emptyList(), val hidden: Set<String> = emptySet())

/** All entries of a list in the user's order, hidden ones included; at least one is always [visible]. */
@Immutable
data class Layout<T : LayoutEntry>(val order: List<T>, val hidden: Set<T>) {
    val visible: List<T> get() = order.filter { it !in hidden }

    /** The visible entries and [extra] at its place, even if it is hidden. */
    fun visibleWith(extra: T?): List<T> = order.filter { it !in hidden || it == extra }
}

/** The arrangement of all [LayoutList]s; without a stored one the defaults apply. */
@Immutable
data class AreaLayouts(private val stored: Map<String, StoredLayout> = emptyMap()) {
    operator fun <T : LayoutEntry> get(list: LayoutList<T>): Layout<T> {
        val layout = stored[list.key] ?: StoredLayout()
        val hidden = list.defaults.filterTo(LinkedHashSet()) { it.name in layout.hidden }
        // Nothing left to show (its last visible entry no longer exists in this version): everything is back.
        return Layout(mergedOrder(layout.order, list.defaults), if (hidden.size == list.defaults.size) emptySet() else hidden)
    }
}

/**
 * [defaults] in the [stored] order. Names that no longer exist are dropped; an entry that isn't stored yet (new in this version)
 * comes right after the one before it in the default order, or to the start if it is the first there.
 */
internal fun <T : LayoutEntry> mergedOrder(stored: List<String>, defaults: List<T>): List<T> {
    val byName = defaults.associateBy { it.name }
    val order = stored.distinct().mapNotNullTo(ArrayList()) { byName[it] }
    defaults.forEachIndexed { index, entry ->
        if (entry !in order) order.add(if (index == 0) 0 else order.indexOf(defaults[index - 1]) + 1, entry)
    }
    return order
}

/** The user's arrangement for the screens of Home and Library; read before they are drawn (`SpokenModeHost`). */
val LocalAreaLayouts = staticCompositionLocalOf { AreaLayouts() }

/** Opens the page for customizing the shown area's Home or Library; `null` outside of them. */
val LocalCustomizeLayout = staticCompositionLocalOf<(() -> Unit)?> { null }
