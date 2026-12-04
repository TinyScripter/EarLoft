package de.kleinabersmart.earloft.core.download

import de.kleinabersmart.earloft.core.data.podcast.HeardDownload
import de.kleinabersmart.earloft.core.data.podcast.heardDownloadsOverLimit
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.model.TrackDownload
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The storage limit for episodes (Settings → Podcasts → Downloads). Above it the played episodes go first, the one played
 * longest ago first ([heardDownloadsOverLimit]); unplayed, starred ones and the one in the player stay.
 *
 * An automatic download starts only if it fits next to the downloaded episodes and what the running downloads still need;
 * otherwise it goes back to "never downloaded" and the automation queues it again after the next sync or a larger limit.
 * A manual download always loads (the user asked for it); it only claims its room, so a parallel automatic one doesn't take it too.
 *
 * Counted are the downloaded episodes, the partial files of waiting ones and the full size of the running ones. A download whose
 * size the server doesn't say claims what it has written so far ([progress]); an automatic one stops once that no longer fits
 * (review6 9.19 R16).
 */
internal class EpisodeStorageLimit(
    private val dao: PodcastDao,
    /** `null` without a limit. */
    private val limitBytes: suspend () -> Long?,
    /** The episode loaded in the player; it keeps its file. */
    private val loadedBookId: suspend () -> Long?,
    private val remove: suspend (bookId: Long) -> Unit,
    /** Size of the partial file an earlier attempt left for the episode; `0` without one. */
    private val partBytes: (bookId: Long) -> Long = { 0 },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()

    /** Size of the running downloads by episode: the whole file, or what was written so far if its size is unknown. */
    private val claims = HashMap<Long, Long>()

    /** Running downloads whose size is unknown; their claim grows with [progress]. Read without the lock on every progress tick. */
    private val unsized: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /**
     * Whether the episode may download its file of [bytes] (`null`: size not known yet, the download may start while there is
     * room left). Makes room by deleting played episodes first, but only if the download fits afterwards and only once the server
     * has said its size: a refused one costs no files. A refused automatic download is no longer queued and keeps the size it was refused with
     * ([dropStillRefused]).
     */
    suspend fun admit(bookId: Long, automatic: Boolean, bytes: Long?): Boolean = lock.withLock {
        // Before the request: the size it was refused with, if it was (queued again before [dropStillRefused] saw it); a resumed
        // download already has its partial file, the whole file counts, not only what is missing.
        val refused = if (bytes == null && automatic) refusedBytes(bookId) else null
        val needed = bytes ?: refused ?: partBytes(bookId)
        if (bytes == null) unsized += bookId else unsized -= bookId
        val limit = limitBytes()
        if (limit == null || !automatic) {
            claims[bookId] = needed
            return@withLock true
        }
        val removable = roomFor(bookId, limit, needed, sizeKnown = bytes != null || refused != null)
        if (removable != null) {
            // Without the server's size only an estimate (the refused size is a lower bound for a download without a size, the
            // partial file one for any): deleting for it could still end in a refusal once the size is known. The played
            // episodes go with that answer, or while an unsized download grows ([progress]).
            if (bytes != null) removable.forEach { remove(it.bookId) }
            claims[bookId] = needed
        } else {
            claims -= bookId
            unsized -= bookId
            dao.unqueueAutomaticDownload(bookId, refusedBytes = needed)
        }
        removable != null
    }

    /**
     * [bytesDone] of a running download written so far. Only matters while its size is unknown (a server without
     * `Content-Length`): its claim grows with it, so a parallel automatic download sees the room taken, and an automatic one that
     * no longer fits goes back to "never downloaded" (deleting played episodes first, as [admit]); the download notices the
     * changed state and stops.
     */
    suspend fun progress(bookId: Long, automatic: Boolean, bytesDone: Long) {
        // Most downloads know their size: no lock on every tick for them.
        if (bookId !in unsized) return
        lock.withLock { grow(bookId, automatic, bytesDone) }
    }

    private suspend fun grow(bookId: Long, automatic: Boolean, bytesDone: Long) {
        if (bookId !in unsized) return
        claims[bookId] = bytesDone
        val limit = limitBytes() ?: return
        if (!automatic) return
        val removable = roomFor(bookId, limit, bytesDone, sizeKnown = true)
        if (removable != null) {
            removable.forEach { remove(it.bookId) }
        } else {
            claims -= bookId
            unsized -= bookId
            dao.unqueueAutomaticDownload(bookId, refusedBytes = bytesDone)
        }
    }

    /**
     * Automatic downloads the automation queued again although they were refused with a known size and still don't fit: back
     * to "never downloaded" right away, so the worker doesn't start and no request goes out for them (a refused episode was
     * otherwise asked for again after every sync and app start). They come back once played episodes go or the limit grows.
     * @return count.
     */
    suspend fun dropStillRefused(): Int = lock.withLock {
        val limit = limitBytes() ?: return@withLock 0
        // One after the other: two that each fit alone may not fit together.
        var kept = 0L
        dao.queuedRefusedAutomaticDownloads().count { row ->
            val fits = roomFor(row.bookId, limit - kept, row.fileSize, sizeKnown = true) != null
            if (fits) kept += row.fileSize else dao.unqueueAutomaticDownload(row.bookId, refusedBytes = row.fileSize)
            !fits
        }
    }

    /** The size the automatic download was refused with before, if it was and is waiting again. */
    private suspend fun refusedBytes(bookId: Long): Long? =
        dao.trackOf(bookId)?.takeIf { it.downloadState == TrackDownload.QUEUED && it.autoDownload && it.fileSize > 0 }?.fileSize

    /**
     * The played episodes to delete so [needed] bytes fit next to the downloaded episodes and the other running downloads;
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
     * The downloaded episodes and the partial files of waiting ones but [except]; a running download counts with its claim
     * instead. An interrupted download keeps its partial file for the next attempt, which took room without counting before; so
     * does a refused one ([PodcastDao.refusedEpisodeDownloadIds]).
     */
    private suspend fun used(except: Long? = null): Long =
        dao.episodeDownloadBytes() +
            (dao.pendingEpisodeDownloadIds() + dao.refusedEpisodeDownloadIds()).distinct().filter { it != except && it !in claims }.sumOf(partBytes)

    /**
     * The claims of the running downloads but [except]; one that is already recorded as downloaded counts there instead (its
     * claim ends only after the file is recorded, and it was counted twice in between).
     */
    private suspend fun claimed(except: Long? = null): Long =
        claims.entries.filter { it.key != except && dao.trackOf(it.key)?.downloadState != TrackDownload.DONE }.sumOf { it.value }

    /** After a download ended, whatever the outcome; a finished file now counts as downloaded. */
    suspend fun release(bookId: Long) = lock.withLock {
        claims -= bookId
        unsized -= bookId
    }

    /** Deletes played episodes while the episodes take more than the limit. @return count. */
    suspend fun enforce(): Int = lock.withLock {
        val limit = limitBytes() ?: return@withLock 0
        val before = used()
        val target = limit - claimed()
        heardOverLimit(before, target).onEach { remove(it.bookId) }.size
    }

    /** The played episodes whose downloads would go to get from [used] down to [target] bytes; nothing is deleted yet. */
    private suspend fun heardOverLimit(used: Long, target: Long): List<HeardDownload> {
        if (used <= target) return emptyList()
        val loaded = loadedBookId()
        val heard = dao.observeFinishedDownloads().first()
            .filter { it.bookId != loaded }
            .map { HeardDownload(it.bookId, it.finishedAt, it.filePath?.let(::File)?.lastModified() ?: 0L, it.fileSize) }
        val ids = heardDownloadsOverLimit(heard, used, target, now()).toSet()
        return heard.filter { it.bookId in ids }
    }
}
