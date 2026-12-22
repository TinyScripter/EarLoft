package de.kleinabersmart.earloft.core.download

import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.FinishedDownloadRow
import de.kleinabersmart.earloft.core.database.dao.RefusedDownloadRow
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.model.TrackDownload

/**
 * The storage limit for books (Books → Downloads): a [StorageLimit] over whole books. Finished books go first, the one finished
 * longest ago first; unfinished, starred ones and the one in the player stay.
 *
 * A book has several files and the server only says the size of the one being requested. The automation must not start a book
 * that won't fit, or it would end up partially downloaded: each file therefore claims its own size plus an estimate for the book's
 * files still to come ([neededFor]). A refused book drops its partial file like any cancelled book file.
 */
@Suppress("FunctionName") // Reads like a class, as [EpisodeStorageLimit].
internal fun BookStorageLimit(
    dao: BookDao,
    limitBytes: suspend () -> Long?,
    loadedBookId: suspend () -> Long?,
    remove: suspend (bookId: Long) -> Unit,
    partBytes: (bookId: Long) -> Long = { 0 },
    now: () -> Long = System::currentTimeMillis,
) = StorageLimit(BookDownloadsUnderLimit(dao), limitBytes, loadedBookId, remove, partBytes, now)

/**
 * What a book still needs when its file [track] has [fileBytes]: the file itself plus the other waiting files of the book, at the
 * same bytes per second as this one ([files]: all of the book's files). Audiobooks keep one bitrate throughout, so this is close;
 * without a duration only the file. A short file (often a book's first, an intro) is mostly its cover art and tags: its rate
 * counts at most as [SHORT_FILE_MAX_BYTES_PER_MS], else a 30-second intro made the book look several times its size.
 */
internal fun neededFor(track: BookTrackEntity, fileBytes: Long, files: List<BookTrackEntity>): Long {
    if (track.durationMs <= 0) return fileBytes
    val restMs = files
        .filter { it.trackIndex != track.trackIndex && it.downloadState in WAITING && it.unavailableSince == null }
        .sumOf { it.durationMs.coerceAtLeast(0) }
    val rate = (fileBytes.toDouble() / track.durationMs)
        .let { if (track.durationMs < SHORT_FILE_MS) it.coerceAtMost(SHORT_FILE_MAX_BYTES_PER_MS) else it }
    return fileBytes + (rate * restMs).toLong()
}

/** Below this a file's own rate isn't trusted for the rest of the book ([neededFor]). */
private const val SHORT_FILE_MS = 5 * 60_000L

/** 128 kbit/s, the top of the usual audiobook encodings. */
private const val SHORT_FILE_MAX_BYTES_PER_MS = 16.0

private val WAITING = setOf(TrackDownload.QUEUED, TrackDownload.RUNNING)

private class BookDownloadsUnderLimit(private val dao: BookDao) : LimitedDownloads {
    override suspend fun downloadedBytes(): Long = dao.bookDownloadBytes()

    override suspend fun doneBytes(id: Long): Long = dao.doneBytes(id)

    override suspend fun withPartialFiles(): List<Long> = dao.pendingBookDownloadIds()

    override suspend fun refusedBytes(id: Long): Long? = dao.refusedBookBytes(id)

    override suspend fun unqueue(id: Long, bytes: Long) {
        dao.unqueueAutomaticBook(id, refusedBytes = bytes)
    }

    override suspend fun queuedRefused(): List<RefusedDownloadRow> = dao.queuedRefusedAutomaticBooks()

    override suspend fun finished(): List<FinishedDownloadRow> = dao.finishedUnstarredBookDownloads()
}
