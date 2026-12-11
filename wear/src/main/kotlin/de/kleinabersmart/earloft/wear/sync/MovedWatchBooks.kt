package de.kleinabersmart.earloft.wear.sync

import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.isWebDavBook
import de.kleinabersmart.earloft.core.wearsync.WearBookDto
import kotlin.math.abs

/**
 * WebDAV books on the watch that the phone now lists under another path (review8 I4): a folder renamed or moved on the share, or the
 * share set to a parent or child folder. The phone keeps such a book with its progress (`adoptMovedBooks`); the watch keeps its row
 * too, with the downloaded files, the progress not yet reported and the bookmarks, instead of dropping it and downloading anew.
 *
 * A book of the watch that is not in [books] counts as moved to a book of the same share that is new to the watch if both have as many
 * files, with the same names and each as long (± [DURATION_TOLERANCE_MS]), and the match is unambiguous on both sides. The phone
 * already decided that it is the same book; the watch only needs to find it, and it knows the files by their addresses and lengths.
 * @return the watch's book ID → the book in the manifest.
 */
internal suspend fun BookDao.movedWebDavBooks(books: List<WearBookDto>): Map<Long, WearBookDto> {
    val incoming = books.mapTo(HashSet()) { it.serverId to it.remoteId }
    val arrived = books.filter { isWebDavBook(it.serverId) && it.tracks.isNotEmpty() && bookByRemote(it.serverId, it.remoteId) == null }
    if (arrived.isEmpty()) return emptyMap()
    val candidates = arrived.map { it.serverId }.distinct().flatMap { serverId ->
        booksOf(serverId).filter { it.kind == BookKind.BOOK && (it.serverId to it.remoteId) !in incoming }
    }
    if (candidates.isEmpty()) return emptyMap()
    val filesOf = candidates.associate { book -> book.bookId to tracks(book.bookId).sortedBy { it.trackIndex }.map(::fileOf) }
    val pairs = candidates.associate { old ->
        old.bookId to arrived.filter { it.serverId == old.serverId && sameFiles(filesOf.getValue(old.bookId), it.files()) }
    }
    val claims = pairs.values.flatten().groupingBy { it.serverId to it.remoteId }.eachCount()
    return pairs.mapNotNull { (bookId, matches) ->
        matches.singleOrNull()?.takeIf { claims[it.serverId to it.remoteId] == 1 }?.let { bookId to it }
    }.toMap()
}

/**
 * Whether the files [new] are those of the watch's [old] (a moved book, [movedWebDavBooks]): then the downloads stay and only the
 * addresses change.
 */
internal fun sameMovedFiles(old: List<BookTrackEntity>, new: WearBookDto): Boolean =
    sameFiles(old.sortedBy { it.trackIndex }.map(::fileOf), new.files())

/** A file of a book for the comparison: its name (the end of its address) and length. */
private data class MovedFile(val name: String, val durationMs: Long)

private fun fileOf(track: BookTrackEntity) = MovedFile(track.remoteFileId.substringAfterLast('/'), track.durationMs)

private fun WearBookDto.files(): List<MovedFile> =
    tracks.sortedBy { it.index }.map { MovedFile(it.fileId.orEmpty().substringAfterLast('/'), it.durationMs) }

private fun sameFiles(old: List<MovedFile>, new: List<MovedFile>): Boolean =
    old.isNotEmpty() && old.size == new.size &&
        old.zip(new).all { (a, b) -> a.name.isNotEmpty() && a.name == b.name && abs(a.durationMs - b.durationMs) <= DURATION_TOLERANCE_MS }

/** As on the phone: the lengths come from the tags of the same files. */
private const val DURATION_TOLERANCE_MS = 1_000L
