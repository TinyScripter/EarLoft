package de.kleinabersmart.earloft.core.data.spoken

import de.kleinabersmart.earloft.core.common.normalizeForMerge
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.TrackDownload
import kotlin.math.abs

/**
 * Books of the WebDAV share [serverId] that moved on it (review8 I4). A book's `remoteId` is its path below the share's folder: a
 * book or author folder renamed or moved on the NAS, or the share's address set to a parent or child folder, makes the scan store it
 * again under another path. Before the sweep would take the old row with its progress, bookmarks, speed and downloads, the old row
 * takes over the new one's path, files and chapters ([BookDao.takeOverMovedBook]).
 *
 * A book not seen in [generation] counts as moved if exactly one book seen in it matches it, and that one matches no other unseen
 * book. Matching means:
 * - stored after it (a larger `bookId`) and not started yet: no progress, bookmarks or downloads of its own,
 * - as many files, each as long as the old one's (± [DURATION_TOLERANCE_MS]),
 * - and the same file names or (only if no book has them) the same title and author.
 * @return the IDs of the new rows that went: they are no new books.
 */
internal suspend fun BookDao.adoptMovedBooks(serverId: String, generation: Long): Set<Long> {
    val books = booksOf(serverId).filter { it.kind == BookKind.BOOK }
    val gone = books.filter { it.seenInGeneration < generation }
    if (gone.isEmpty()) return emptySet()
    val oldest = gone.minOf { it.bookId }
    val arrived = books.filter { it.seenInGeneration >= generation && it.bookId > oldest }
    if (arrived.isEmpty()) return emptySet()
    val files = keyedPartsOf(serverId).groupBy({ it.remoteId }) { MovedFile(it.remoteFileId.substringAfterLast('/'), it.durationMs) }
    val pairs = gone.associateWith { old ->
        val matches = arrived.groupBy { match(old, it, files) }
        matches[Match.SAME_FILES] ?: matches[Match.SAME_BOOK].orEmpty()
    }
    // Unambiguous on both sides; an unclear case stays as before (the old book goes with the sweep).
    val claims = pairs.values.flatten().groupingBy { it.bookId }.eachCount()
    val taken = HashSet<Long>()
    for ((old, candidates) in pairs) {
        val moved = candidates.singleOrNull()?.takeIf { claims[it.bookId] == 1 } ?: continue
        if (!untouched(moved.bookId)) continue
        takeOverMovedBook(old.bookId, moved.bookId)
        taken += moved.bookId
    }
    return taken
}

/** A file of a book for the comparison: its name and length. */
private data class MovedFile(val name: String, val durationMs: Long)

private enum class Match { NONE, SAME_BOOK, SAME_FILES }

private fun match(old: BookEntity, new: BookEntity, files: Map<String, List<MovedFile>>): Match {
    if (new.bookId <= old.bookId) return Match.NONE
    val before = files[old.remoteId].orEmpty()
    val after = files[new.remoteId].orEmpty()
    if (before.isEmpty() || before.size != after.size) return Match.NONE
    if (before.zip(after).any { (a, b) -> abs(a.durationMs - b.durationMs) > DURATION_TOLERANCE_MS }) return Match.NONE
    if (before.zip(after).all { (a, b) -> a.name == b.name }) return Match.SAME_FILES
    val sameBook = old.normTitle.isNotEmpty() && old.normTitle == new.normTitle &&
        old.author.normalizeForMerge() == new.author.normalizeForMerge()
    return if (sameBook) Match.SAME_BOOK else Match.NONE
}

/** Not started on its own: taking it over loses nothing of the user's. */
private suspend fun BookDao.untouched(bookId: Long): Boolean =
    progress(bookId) == null && bookmarksOf(listOf(bookId)).isEmpty() && tracks(bookId).all { it.downloadState == TrackDownload.NONE }

/** Tags read from the same file agree to the millisecond; a reader that estimates from the bit rate may differ slightly. */
private const val DURATION_TOLERANCE_MS = 1_000L
