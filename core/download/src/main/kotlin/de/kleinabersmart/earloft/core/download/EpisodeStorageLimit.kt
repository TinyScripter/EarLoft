package de.kleinabersmart.earloft.core.download

import de.kleinabersmart.earloft.core.data.podcast.HeardDownload
import de.kleinabersmart.earloft.core.data.podcast.heardDownloadsOverLimit
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * The storage limit for episodes (Settings → Podcasts → Downloads). Above it the played episodes go first, the one played
 * longest ago first ([heardDownloadsOverLimit]); unplayed, starred ones and the one in the player stay.
 *
 * An automatic download starts only if it fits next to the downloaded episodes and what the running downloads still need;
 * otherwise it goes back to "never downloaded" and the automation queues it again after the next sync or a larger limit.
 * A manual download always loads (the user asked for it); it only claims its room, so a parallel automatic one doesn't take it too.
 */
internal class EpisodeStorageLimit(
    private val dao: PodcastDao,
    /** `null` without a limit. */
    private val limitBytes: suspend () -> Long?,
    /** The episode loaded in the player; it keeps its file. */
    private val loadedBookId: suspend () -> Long?,
    private val remove: suspend (bookId: Long) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()

    /** Size of the running downloads by episode, as far as known. */
    private val claims = HashMap<Long, Long>()

    /**
     * Whether the episode may download [bytes] more (`null`: size not known yet, the download may start while there is
     * room left). Makes room by deleting played episodes first, but only if the download fits afterwards: a refused one
     * costs no files. A refused automatic download is no longer queued.
     */
    suspend fun admit(bookId: Long, automatic: Boolean, bytes: Long?): Boolean = lock.withLock {
        val limit = limitBytes()
        if (limit == null || !automatic) {
            claims[bookId] = bytes ?: 0
            return@withLock true
        }
        val others = claims.filterKeys { it != bookId }.values.sum()
        val needed = bytes ?: 0
        val used = dao.episodeDownloadBytes()
        val removable = heardOverLimit(used, target = limit - others - needed)
        val after = used - removable.sumOf { it.sizeBytes }
        val fits = if (bytes == null) after + others < limit else after + others + needed <= limit
        if (fits) {
            removable.forEach { remove(it.bookId) }
            claims[bookId] = needed
        } else {
            claims -= bookId
            dao.unqueueAutomaticDownload(bookId)
        }
        fits
    }

    /** After a download ended, whatever the outcome; a finished file now counts as downloaded. */
    suspend fun release(bookId: Long) = lock.withLock { claims -= bookId }

    /** Deletes played episodes while the episodes take more than the limit. @return count. */
    suspend fun enforce(): Int = lock.withLock {
        val limit = limitBytes() ?: return@withLock 0
        val before = dao.episodeDownloadBytes()
        val target = limit - claims.values.sum()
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
