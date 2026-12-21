package de.kleinabersmart.earloft.core.download

import de.kleinabersmart.earloft.core.database.dao.FinishedDownloadRow
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.database.dao.RefusedDownloadRow
import de.kleinabersmart.earloft.core.model.TrackDownload
import kotlinx.coroutines.flow.first

/**
 * The storage limit for episodes (Settings → Podcasts → Downloads): a [StorageLimit] over the episodes' single files. Played
 * episodes go first; unplayed, starred ones and the one in the player stay. A refused episode keeps its partial file, the next
 * attempt continues there (user, 2026-12-04).
 */
@Suppress("FunctionName") // Reads like the class it was before books got a limit too.
internal fun EpisodeStorageLimit(
    dao: PodcastDao,
    limitBytes: suspend () -> Long?,
    loadedBookId: suspend () -> Long?,
    remove: suspend (bookId: Long) -> Unit,
    partBytes: (bookId: Long) -> Long = { 0 },
    now: () -> Long = System::currentTimeMillis,
) = StorageLimit(EpisodeDownloadsUnderLimit(dao), limitBytes, loadedBookId, remove, partBytes, now)

private class EpisodeDownloadsUnderLimit(private val dao: PodcastDao) : LimitedDownloads {
    override suspend fun downloadedBytes(): Long = dao.episodeDownloadBytes()

    override suspend fun doneBytes(id: Long): Long = dao.trackOf(id)?.takeIf { it.downloadState == TrackDownload.DONE }?.fileSize ?: 0

    override suspend fun withPartialFiles(): List<Long> = dao.pendingEpisodeDownloadIds() + dao.refusedEpisodeDownloadIds()

    override suspend fun refusedBytes(id: Long): Long? =
        dao.trackOf(id)?.takeIf { it.downloadState == TrackDownload.QUEUED && it.autoDownload && it.fileSize > 0 }?.fileSize

    override suspend fun unqueue(id: Long, bytes: Long) {
        dao.unqueueAutomaticDownload(id, refusedBytes = bytes)
    }

    override suspend fun queuedRefused(): List<RefusedDownloadRow> = dao.queuedRefusedAutomaticDownloads()

    override suspend fun finished(): List<FinishedDownloadRow> = dao.observeFinishedDownloads().first()
}
