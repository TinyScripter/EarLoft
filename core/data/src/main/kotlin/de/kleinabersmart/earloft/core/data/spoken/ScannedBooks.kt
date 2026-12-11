package de.kleinabersmart.earloft.core.data.spoken

import android.util.Log
import de.kleinabersmart.earloft.core.common.normalizeForMerge
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.entity.BookChapterEntity
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.datasource.local.LocalBookDetails
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.parseGenres

/**
 * Stores a book read from its files (the "Audiobooks" folder on the device, [LocalBooks], or a WebDAV share, [WebDavBooks]) under
 * [serverId] and [key]: the book with [fingerprint] as `remoteUpdatedAt`, its files and chapters. The cover is in a file or a folder;
 * the cached one is loaded again. @return how many disc books it took over ([adoptDiscBooks]).
 */
internal suspend fun BookDao.storeScannedBook(
    serverId: String,
    key: String,
    fingerprint: Long,
    addedAtMs: Long,
    details: LocalBookDetails,
    generation: Long,
    covers: BookCovers,
    logTag: String,
): Int {
    val bookId = upsertBook(
        BookEntity(
            serverId = serverId,
            kind = BookKind.BOOK,
            remoteId = key,
            title = details.title,
            normTitle = details.title.normalizeForMerge(),
            author = details.author,
            narrator = details.narrator,
            durationMs = details.durationMs,
            remoteUpdatedAt = fingerprint,
            addedAt = addedAtMs,
            seenInGeneration = generation,
            subtitle = details.subtitle,
            publishedYear = details.year?.toString(),
            description = details.description.orEmpty(),
            series = details.series.orEmpty(),
            publisher = details.publisher,
            language = details.language,
            isbn = details.isbn,
            genres = parseGenres(details.genres).joinToString(", ").ifEmpty { null },
            // Cover from the book folder, otherwise the embedded one of the first file (`BookCovers`).
            coverUrl = details.coverUri,
        ),
    )
    val tracks = details.tracks.mapIndexed { index, track ->
        BookTrackEntity(bookId, index, track.uri, track.startMs, track.durationMs, track.mimeType)
    }
    val chapters = details.chapters.mapIndexed { index, chapter ->
        BookChapterEntity(bookId, index, chapter.title, chapter.startMs, chapter.endMs)
    }
    replaceDetails(bookId, tracks, chapters)
    // The cover is in the file or the folder; if something changed, the cached one is no longer valid.
    covers.invalidate(bookId)
    val adopted = adoptDiscBooks(bookId, key, tracks, details.durationMs, serverId)
    if (adopted > 0) Log.i(logTag, "Book $key took over $adopted disc books")
    return adopted
}
