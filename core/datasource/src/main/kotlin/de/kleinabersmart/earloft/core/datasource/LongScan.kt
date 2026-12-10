package de.kleinabersmart.earloft.core.datasource

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * A scan that has to read many files to learn their tags (a file share, `datasource_webdav_plex.md` 2.3) runs only in the scan
 * worker: on Wi-Fi, with a notification showing its progress. The worker puts this element into the coroutine context in which
 * the sync collects [MusicDataSource.fullScan]. Without it, a source that would read more than [MAX_READS_ELSEWHERE] files stops
 * once it has listed them, before reading or delivering anything ([LongScanNeededException]).
 */
class LongScan(
    /** The number of files the scan is going to read, once the listing is done. */
    val onPlanned: (files: Int) -> Unit = {},
    /** After each file read, readable or not. */
    val onRead: () -> Unit = {},
) : AbstractCoroutineContextElement(Key) {

    companion object Key : CoroutineContext.Key<LongScan> {
        /**
         * Files a scan reads without the worker: at about 0.3 s per file and four at a time well under a minute, so a new album or
         * a small share needs no notification (`datasource_webdav_plex.md` 2.3, "more than about 200 new files").
         */
        const val MAX_READS_ELSEWHERE = 200
    }
}

/**
 * The full scan of [sourceId] would read [files] files and was stopped before it read or delivered any ([LongScan]). Not an
 * `IOException`: the server answered, and the sync hands the scan to the worker instead of reporting a failure.
 */
class LongScanNeededException(val sourceId: String, val files: Int) :
    Exception("Scan of $sourceId would read $files files, left to the scan worker")
