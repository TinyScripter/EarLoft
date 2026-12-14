package de.kleinabersmart.earloft.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.navigation3.ui.LocalNavAnimatedContentScope

/** Key of an album cover that flies between a tile and the album page; [origin] see [LocalAlbumCoverOrigin]. */
data class AlbumCoverKey(val albumId: Long, val origin: String)

/**
 * The row on a page an album tile belongs to: tells apart several tiles of the same album on one page (on Home an album can
 * be in "Recently added" and "Recently played" at once). Empty on pages that show each album once.
 */
val LocalAlbumCoverOrigin = staticCompositionLocalOf { "" }

/**
 * Remembers the tapped album tile so that the album page opened by it knows which cover to fly back into. `null` where covers
 * don't fly: with list and detail side by side the tile stays visible next to the page anyway.
 */
val LocalAlbumCoverTaps = staticCompositionLocalOf<AlbumCoverTaps?> { null }

class AlbumCoverTaps {
    private var last: AlbumCoverKey? = null

    fun tapped(key: AlbumCoverKey) {
        last = key
    }

    /** The origin of the tile last tapped for [albumId], once; `null` if the album is opened another way (player, notification). */
    fun takeOrigin(albumId: Long): String? = last?.takeIf { it.albumId == albumId }?.origin.also { last = null }
}

/** The cover of an album tile: [modifier] lets its image fly into the album page and back, [onClick] remembers the tap first. */
class AlbumTileCover(val modifier: Modifier, val onClick: () -> Unit)

/** [AlbumTileCover] for the tile of [albumId] that opens the album with [onClick]. */
@Composable
fun albumTileCover(albumId: Long, onClick: () -> Unit): AlbumTileCover {
    val taps = LocalAlbumCoverTaps.current ?: return AlbumTileCover(Modifier, onClick)
    val key = AlbumCoverKey(albumId, LocalAlbumCoverOrigin.current)
    return AlbumTileCover(Modifier.sharedAlbumCover(key)) {
        taps.tapped(key)
        onClick()
    }
}

/**
 * Lets the cover with [key] fly between the album page and the tile it was opened from during the page transition (and along
 * with the back gesture). Plain without [key], outside the `NavDisplay` and where covers don't fly ([LocalAlbumCoverTaps]).
 */
@Composable
fun Modifier.sharedAlbumCover(key: AlbumCoverKey?): Modifier {
    val shared = LocalSharedTransitionScope.current
    if (key == null || shared == null || LocalAlbumCoverTaps.current == null) return this
    val animated = LocalNavAnimatedContentScope.current
    return with(shared) { this@sharedAlbumCover.sharedElement(rememberSharedContentState(key), animated) }
}
