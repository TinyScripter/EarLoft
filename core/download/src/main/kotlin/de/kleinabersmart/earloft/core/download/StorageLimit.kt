package de.kleinabersmart.earloft.core.download

import de.kleinabersmart.earloft.core.data.podcast.HeardDownload
import de.kleinabersmart.earloft.core.data.podcast.heardDownloadsOverLimit
import de.kleinabersmart.earloft.core.database.dao.FinishedDownloadRow
import de.kleinabersmart.earloft.core.database.dao.RefusedDownloadRow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The downloads one [StorageLimit] keeps under its limit, by entry (`bookId`): episodes ([EpisodeStorageLimit]) or books
 * ([BookStorageLimit]). A refused automatic download is "never downloaded" again and keeps the size it was refused with.
 */
internal interface LimitedDownloads {
    /** Size of all finished downloads. */
    suspend fun downloadedBytes(): Long

    /** Bytes of [id]'s download that are recorded as finished now; part of [downloadedBytes]. */
    suspend fun doneBytes(id: Long): Long

    /** Entries whose partial files take room: waiting and running downloads, and refused ones that keep theirs. */
    suspend fun withPartialFiles(): List<Long>

    /** The size the automatic download of [id] was refused with before, if it was and is waiting again. */
    suspend fun refusedBytes(id: Long): Long?

    /** The automatic download of [id] doesn't fit: back to "never downloaded", with [bytes] as the refused size if > 0. */
    suspend fun unqueue(id: Long, bytes: Long)

    /** Waiting automatic downloads that were refused before with a known size, in the order they would download. */
    suspend fun queuedRefused(): List<RefusedDownloadRow>

    /** Files of finished (played) entries whose downloads may go to make room; an entry can have several. */
    suspend fun finished(): List<FinishedDownloadRow>
}

/**
 * A storage limit (Settings → Podcasts → Downloads for episodes, Books → Downloads for books). Above it the finished entries go
 * first, the one finished longest ago first ([heardDownloadsOverLimit]); unfinished, starred ones and the one in the player stay.
 *
 * An automatic download starts only if it fits next to the finished downloads and what the running downloads still need;
 * otherwise it goes back to "never downloaded" and the automation queues it again later (after the next sync, a larger limit or
 * once finished entries went). A manual download always loads (the user asked for it); it only claims its room, so a parallel
 * automatic one doesn't take it too.
 *
 * Counted are the finished downloads, the partial files of waiting ones and the claim of the running ones. A download whose size
 * the server doesn't say claims what it has written so far ([progress]); an automatic one stops once that no longer fits
 * (review6 9.19 R16).
 */
internal class StorageLimit(
    private val downloads: LimitedDownloads,
    /** `null` without a limit. */
    private val limitBytes: suspend () -> Long?,
    /** The entry loaded in the player; it keeps its files. */
    private val loadedBookId: suspend () -> Long?,
    private val remove: suspend (bookId: Long) -> Unit,
    /** Size of the partial files an earlier attempt left for the entry; `0` without any. */
    private val partBytes: (bookId: Long) -> Long = { 0 },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()

    /**
     * What a running download still needs, by entry: [bytes] from the time the entry had [doneBase] finished bytes. A book's
     * claim covers the files still to come; each file it finishes counts as downloaded from then on and leaves the claim.
     */
    private class Claim(val bytes: Long, val doneBase: Long)

    private val claims = HashMap<Long, Claim>()

    /** Running downloads whose size is unknown; their claim grows with [progress]. Read without the lock on every progress tick. */
    private val unsized: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /**
     * Whether the entry may download [bytes] (`null`: size not known yet, the download may start while there is room left).
     * Makes room by deleting finished entries first, but only if the download fits afterwards and only once the server has said
     * its size: a refused one costs no files. A refused automatic download is no longer queued and keeps the size it was refused
     * with ([dropStillRefused]).
     */
    suspend fun admit(bookId: Long, automatic: Boolean, bytes: Long?): Boolean = lock.withLock {
        // Before the request: the size it was refused with, if it was (queued again before [dropStillRefused] saw it); a resumed
        // download already has its partial file, the whole file counts, not only what is missing.
        val refused = if (bytes == null && automatic) downloads.refusedBytes(bookId) else null
        val needed = bytes ?: refused ?: partBytes(bookId)
        if (bytes == null) unsized += bookId else unsized -= bookId
        val limit = limitBytes()
        if (limit == null || !automatic) {
            claim(bookId, needed)
            return@withLock true
        }
        val removable = roomFor(bookId, limit, needed, sizeKnown = bytes != null || refused != null)
        if (removable != null) {
            // Without the server's size only an estimate (the refused size is a lower bound for a download without a size, the
            // partial file one for any): deleting for it could still end in a refusal once the size is known. The finished
            // entries go with that answer, or while an unsized download grows ([progress]).
            if (bytes != null) removable.forEach { remove(it.bookId) }
            claim(bookId, needed)
        } else {
            claims -= bookId
            unsized -= bookId
            downloads.unqueue(bookId, needed)
        }
        removable != null
    }

    private suspend fun claim(bookId: Long, bytes: Long) {
        claims[bookId] = Claim(bytes, downloads.doneBytes(bookId))
    }

    /**
     * [bytesDone] of a running download written so far. Only matters while its size is unknown (a server without
     * `Content-Length`): its claim grows with it, so a parallel automatic download sees the room taken, and an automatic one that
     * no longer fits goes back to "never downloaded" (deleting finished entries first, as [admit]); the download notices the
     * changed state and stops.
     */
    suspend fun progress(bookId: Long, automatic: Boolean, bytesDone: Long) {
        // Most downloads know their size: no lock on every tick for them.
        if (bookId !in unsized) return
        lock.withLock { grow(bookId, automatic, bytesDone) }
    }

    private suspend fun grow(bookId: Long, automatic: Boolean, bytesDone: Long) {
        if (bookId !in unsized) return
        claims[bookId] = Claim(bytesDone, claims[bookId]?.doneBase ?: downloads.doneBytes(bookId))
        val limit = limitBytes() ?: return
        if (!automatic) return
        val removable = roomFor(bookId, limit, bytesDone, sizeKnown = true)
        if (removable != null) {
            removable.forEach { remove(it.bookId) }
        } else {
            claims -= bookId
            unsized -= bookId
            downloads.unqueue(bookId, bytesDone)
        }
    }

    /**
     * Automatic downloads the automation queued again although they were refused with a known size and still don't fit: back
     * to "never downloaded" right away, so the worker doesn't start and no request goes out for them (a refused episode was
     * otherwise asked for again after every sync and app start). They come back once finished entries go or the limit grows.
     * @return count.
     */
    suspend fun dropStillRefused(): Int = lock.withLock {
        val limit = limitBytes() ?: return@withLock 0
        // One after the other: two that each fit alone may not fit together.
        var kept = 0L
        downloads.queuedRefused().count { row ->
            val fits = roomFor(row.bookId, limit - kept, row.fileSize, sizeKnown = true) != null
            if (fits) kept += row.fileSize else downloads.unqueue(row.bookId, row.fileSize)
            !fits
        }
    }

    /**
     * The finished entries to delete so [needed] bytes fit next to the finished downloads and the other running downloads;
     * `null` if it doesn't fit even then. Deletes nothing.
     */
    private suspend fun roomFor(bookId: Long, limit: Long, needed: Long, sizeKnown: Boolean): List<HeardDownload>? {
        val others = claimed(except = bookId)
        val used = used(except = bookId)
        val removable = heardOverLimit(used, target = limit - others - needed)
        val after = used - removable.sumOf { it.sizeBytes }
        val fits = if (sizeKnown) after + others + needed <= limit else after + others + needed < limit
        return removable.takeIf { fits }
    }

    /**
     * The finished downloads and the partial files of waiting ones but [except]; a running download counts with its claim
     * instead. An interrupted download keeps its partial file for the next attempt, which took room without counting before; so
     * does a refused episode ([LimitedDownloads.withPartialFiles]).
     */
    private suspend fun used(except: Long? = null): Long =
        downloads.downloadedBytes() + downloads.withPartialFiles().distinct().filter { it != except && it !in claims }.sumOf(partBytes)

    /**
     * The claims of the running downloads but [except], without what they finished since: that counts as downloaded already
     * (a claim ends only after its file is recorded, and it was counted twice in between).
     */
    private suspend fun claimed(except: Long? = null): Long =
        claims.entries.filter { it.key != except }.sumOf { (bookId, claim) ->
            (claim.bytes - (downloads.doneBytes(bookId) - claim.doneBase)).coerceAtLeast(0)
        }

    /** After a download ended, whatever the outcome; a finished file now counts as downloaded. */
    suspend fun release(bookId: Long) = lock.withLock {
        claims -= bookId
        unsized -= bookId
    }

    /** Deletes finished entries while the downloads take more than the limit. @return count. */
    suspend fun enforce(): Int = lock.withLock {
        val limit = limitBytes() ?: return@withLock 0
        val before = used()
        val target = limit - claimed()
        heardOverLimit(before, target).onEach { remove(it.bookId) }.size
    }

    /** The finished entries whose downloads would go to get from [used] down to [target] bytes; nothing is deleted yet. */
    private suspend fun heardOverLimit(used: Long, target: Long): List<HeardDownload> {
        if (used <= target) return emptyList()
        val loaded = loadedBookId()
        // As with the cleanup of finished books: what counts is when the files were finished, whoever downloads again keeps them.
        val heard = downloads.finished().filter { it.bookId != loaded }.groupBy { it.bookId }.map { (bookId, files) ->
            HeardDownload(
                bookId,
                files.first().finishedAt,
                files.maxOf { file -> file.filePath?.let(::File)?.lastModified() ?: 0L },
                files.sumOf { it.fileSize },
            )
        }
        val ids = heardDownloadsOverLimit(heard, used, target, now()).toSet()
        return heard.filter { it.bookId in ids }
    }
}
