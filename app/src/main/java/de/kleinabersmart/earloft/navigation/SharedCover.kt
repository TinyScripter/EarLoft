package de.kleinabersmart.earloft.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.navigation3.ui.LocalNavAnimatedContentScope

/** The page a cover belongs to: album, book or episode (both [BookRoute]), podcast. */
enum class CoverKind { ALBUM, BOOK, PODCAST }

/**
 * Key of a cover that flies between a tile and its page; [id] is that of the album, book or podcast, [origin] the page and row of
 * the tile ([LocalCoverPage], [LocalCoverOrigin]). Compose pairs equal keys in *every* page transition, so tiles on different
 * pages must never share one: otherwise the covers of a search result would fly into the artist page opened from it.
 */
data class CoverKey(val kind: CoverKind, val id: String, val origin: String)

/** The page (`NavDisplay` entry) tiles are on; provided per entry ([coverPageId]), empty outside of one. */
val LocalCoverPage = staticCompositionLocalOf { "" }

/** A short ID of the page with the [contentKey] (unique across tabs and instances), for [LocalCoverPage]. */
internal fun coverPageId(contentKey: Any): String = contentKey.toString().hashCode().toUInt().toString(36)

/**
 * The row on a page a tile belongs to: tells apart several tiles of the same item on one page (on *Start* an album can be in
 * "Recently added" and "Recently played" at once). Each [de.kleinabersmart.earloft.ui.components.Shelf] provides its title;
 * empty on pages that show each item once.
 */
val LocalCoverOrigin = staticCompositionLocalOf { "" }

/** The cover of the page being shown, if it was opened from a tile ([sharedPageCover]); provided by its `NavDisplay` entry. */
val LocalPageCover = staticCompositionLocalOf<CoverKey?> { null }

/**
 * Remembers the tapped tile so that the page opened by it knows which cover to fly back into. `null` where covers don't fly:
 * with list and detail side by side the tile stays visible next to the page anyway.
 */
val LocalCoverTaps = staticCompositionLocalOf<CoverTaps?> { null }

class CoverTaps {
    private var last: CoverKey? = null

    fun tapped(key: CoverKey) {
        last = key
    }

    /** The origin of the tile last tapped for this page, once; `null` if the page is opened another way (player, notification). */
    fun takeOrigin(kind: CoverKind, id: String): String? =
        last?.takeIf { it.kind == kind && it.id == id }?.origin.also { last = null }
}

/** The cover of a tile: [modifier] lets its image fly into the page and back, [onClick] remembers the tap first. */
class TileCover(val modifier: Modifier, val onClick: () -> Unit)

/** [TileCover] for the tile of the album, book or podcast [id] that opens its page with [onClick]. */
@Composable
fun tileCover(kind: CoverKind, id: Any, onClick: () -> Unit): TileCover {
    val taps = LocalCoverTaps.current ?: return TileCover(Modifier, onClick)
    val key = CoverKey(kind, id.toString(), "${LocalCoverPage.current}/${LocalCoverOrigin.current}")
    return TileCover(Modifier.sharedCover(key)) {
        taps.tapped(key)
        onClick()
    }
}

/** For the cover in the page's header: flies back into the tile the page was opened from ([LocalPageCover]). */
@Composable
fun Modifier.sharedPageCover(): Modifier = sharedCover(LocalPageCover.current)

/**
 * Lets the cover with [key] fly between a page and the tile it was opened from during the page transition (and along with the
 * back gesture). Plain without [key], outside the `NavDisplay` and where covers don't fly ([LocalCoverTaps]).
 */
@Composable
private fun Modifier.sharedCover(key: CoverKey?): Modifier {
    val shared = LocalSharedTransitionScope.current
    if (key == null || shared == null || LocalCoverTaps.current == null) return this
    val animated = LocalNavAnimatedContentScope.current
    return with(shared) { this@sharedCover.sharedElement(rememberSharedContentState(key), animated) }
}

/** The page cover of a route opened from a tile ([LocalPageCover]). */
val AlbumRoute.pageCover: CoverKey? get() = coverOrigin?.let { CoverKey(CoverKind.ALBUM, albumId.toString(), it) }
val BookRoute.pageCover: CoverKey? get() = coverOrigin?.let { CoverKey(CoverKind.BOOK, bookId.toString(), it) }
val PodcastRoute.pageCover: CoverKey? get() = coverOrigin?.let { CoverKey(CoverKind.PODCAST, feedId, it) }
