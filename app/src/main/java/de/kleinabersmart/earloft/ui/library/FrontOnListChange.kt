package de.kleinabersmart.earloft.ui.library

import de.kleinabersmart.earloft.core.model.Album

/** What a new album list does to the front album of the [AlbumCrate] and the [AlbumCarousel]. */
internal sealed interface FrontOnListChange {
    /** The front album after the change, noted so the next change keeps it in front. */
    val frontId: Long?

    /**
     * The view is moving (finger, slider, fling, random run): a jump would break the animation off, which happened on every batch of
     * cover colors or listening event (review4 T52, review5 P57). It moves on through the new list; the reset key stays as it was.
     */
    data class Carry(override val frontId: Long?) : FrontOnListChange

    /** The view goes to [index] (if it isn't there already) and the reset key is taken over. */
    data class JumpTo(val index: Int, override val frontId: Long?) : FrontOnListChange
}

/**
 * Shared by the crate and the carousel so they can't drift apart again (review5 P57 was the T52 fix missing in the carousel).
 *
 * A new sort or filter ([resetKey] differs from [lastResetKey]) starts at the first album, but only while nothing moves and not on the
 * way from `null` (filter still loading) to a value (review4 T57). Otherwise the album [frontId] stays in front; if it is gone, the
 * position [current] stays, at most the last album. A view [atStart] stays at the start, so new albums at the top show up.
 */
internal fun frontOnListChange(
    albums: List<Album>,
    current: Int,
    atStart: Boolean,
    frontId: Long?,
    lastResetKey: Any?,
    resetKey: Any?,
    moving: Boolean,
): FrontOnListChange {
    val last = (albums.size - 1).coerceAtLeast(0)
    if (moving && lastResetKey == resetKey) return FrontOnListChange.Carry(albums.getOrNull(current.coerceIn(0, last))?.id)
    val target = when {
        lastResetKey != null && lastResetKey != resetKey -> 0
        atStart -> 0
        else -> albums.indexOfFirst { it.id == frontId }.takeIf { it >= 0 } ?: current.coerceAtMost(last)
    }
    return FrontOnListChange.JumpTo(target, albums.getOrNull(target)?.id)
}
