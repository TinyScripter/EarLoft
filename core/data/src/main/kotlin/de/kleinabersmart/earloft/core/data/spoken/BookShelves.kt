package de.kleinabersmart.earloft.core.data.spoken

import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.model.TrackDownload

// Shelves of the books' Start page besides "Continue listening", "Continue series" and "Recently added" (concept 12.5).

/**
 * Start shelf "Recently finished": the books listened to the end, the most recently finished first (without a known time by the
 * last change of their state), at most [limit].
 */
fun List<BookWithProgress>.recentlyFinished(limit: Int = RECENTLY_FINISHED_LIMIT): List<BookWithProgress> =
    filter { it.progress?.finished == true }
        .sortedByDescending { it.progress!!.let { progress -> progress.finishedAt ?: progress.updatedAt } }
        .take(limit)

/**
 * Start shelf "Downloaded": the books that play without a network, like Android Auto's "Downloaded" – fully downloaded ones and
 * partly downloaded ones whose rest failed. Books from the device are left out: they are always there and would repeat the
 * library. Unfinished books first, among them the most recently heard, then those never started by the time they were added;
 * finished ones last.
 */
fun List<BookWithProgress>.downloadedShelf(downloads: Map<Long, BookDownload>): List<BookWithProgress> =
    filter { item ->
        !item.book.isLocal && downloads[item.book.id]?.let { it.state == TrackDownload.DONE || it.partial } == true
    }.sortedWith(
        compareBy<BookWithProgress> { it.progress?.finished == true }
            .thenByDescending { it.progress?.updatedAt ?: 0L }
            .thenByDescending { it.book.addedAt },
    )

const val RECENTLY_FINISHED_LIMIT = 12
