package de.kleinabersmart.earloft.core.download

import android.net.Network
import android.util.Log
import de.kleinabersmart.earloft.core.data.podcast.FeedCredentials
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.model.DownloadFailure
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.IOException
import javax.inject.Inject

/**
 * Downloads the audio file of a podcast episode completely into app storage (concept 12). The transfer, including
 * resuming after an interruption, is done by [ResumableTransfer] as for books; the `.part` file is only renamed once
 * fully received. The URL is in the episode's track; it leads to arbitrary hosts, hence no server login.
 * Only the credentials of a protected subscription are sent along, if the file is on its host (concept 12.10).
 */
class EpisodeDownloader @Inject constructor(
    private val dao: PodcastDao,
    private val api: PodcastFeedApi,
    private val client: OkHttpClient,
    private val storage: EpisodeStorage,
    private val credentials: FeedCredentials,
) {
    private val transfer = ResumableTransfer(client, storage)

    /**
     * On [DownloadOutcome.Retry] the entry stays `RUNNING` and the partial file is kept, so the next attempt continues
     * there; the caller re-enqueues or marks it. With [network] the connection runs over exactly this
     * network (the watch downloads over Wi-Fi, as with the [Downloader]). [admit] is asked before the request without a size
     * and once the server has answered with the file's size; `false` ends the download as [DownloadOutcome.Cancelled]
     * (the phone's storage limit for episodes, [EpisodeStorageLimit], which also resets the episode's state). A download the limit
     * refused keeps its partial file, the next attempt continues there ([refusedByLimit]).
     */
    suspend fun download(
        track: BookTrackEntity,
        network: Network? = null,
        onProgress: suspend (bytesDone: Long, bytesTotal: Long?) -> Unit = { _, _ -> },
        admit: suspend (fileBytes: Long?) -> Boolean = { true },
    ): DownloadOutcome {
        val bookId = track.bookId
        // Without a request while nothing fits anyway.
        if (!admit(null)) {
            if (!refusedByLimit(bookId)) storage.deletePart(bookId, 0)
            return DownloadOutcome.Cancelled
        }
        if (dao.markDownloadRunning(bookId) == 0) return DownloadOutcome.Cancelled
        return try {
            fetch(track, network, onProgress, admit).also { outcome ->
                if (outcome is DownloadOutcome.Failed) dao.markDownloadFailed(bookId, outcome.failure)
                if (outcome is DownloadOutcome.Failed || (outcome is DownloadOutcome.Cancelled && !refusedByLimit(bookId))) {
                    storage.deletePart(bookId, 0)
                }
            }
        } catch (e: CancellationException) {
            // Aborted (e.g. network gone, worker stopped): the partial file stays for the next run.
            withContext(NonCancellable) { dao.requeueDownload(bookId) }
            throw e
        } catch (e: IOException) {
            if (e.isNoSpace()) {
                storage.deletePart(bookId, 0)
                DownloadOutcome.NoSpace(totalBytes = null)
            } else {
                DownloadOutcome.Retry(e)
            }
        }
    }

    private suspend fun fetch(
        track: BookTrackEntity,
        network: Network?,
        onProgress: suspend (Long, Long?) -> Unit,
        admit: suspend (Long?) -> Boolean,
    ): DownloadOutcome {
        // The process may have been started for the download before the credentials of all subscriptions are available.
        val auth = dao.feedIdOf(track.bookId)?.let { credentials.forFeed(it) }
        val request = api.audioRequest(track.remoteFileId, auth)
            ?: return DownloadOutcome.Failed("Invalid address", failure = DownloadFailure.INVALID_ADDRESS)
        val transfer = if (network == null) transfer else ResumableTransfer(clientFor(network), storage)
        // "Remove download" resets the state; without this check the transfer would keep running to the end.
        val result = transfer.run(request, track.bookId, 0, onProgress, { stillRunning(track.bookId) }, admit, resumeWithoutSize = true)
        return when (result) {
            is TransferResult.Failed -> DownloadOutcome.Failed(result.reason, failure = result.failure)
            TransferResult.Cancelled -> DownloadOutcome.Cancelled
            is TransferResult.NoSpace -> DownloadOutcome.NoSpace(result.totalBytes)
            is TransferResult.Completed -> finish(track.bookId, result.mimeType ?: track.mimeType)
        }
    }

    private fun clientFor(network: Network): OkHttpClient =
        client.newBuilder()
            .socketFactory(network.socketFactory)
            .dns { host -> network.getAllByName(host).toList() }
            .build()

    private suspend fun stillRunning(bookId: Long): Boolean = dao.trackOf(bookId)?.downloadState == TrackDownload.RUNNING

    /**
     * Stopped by the storage limit ([PodcastDao.unqueueAutomaticDownload]: never downloaded again, with the size it was refused
     * with), not removed by the user: its partial file stays (user, 2026-12-04).
     */
    private suspend fun refusedByLimit(bookId: Long): Boolean =
        dao.trackOf(bookId)?.let { it.downloadState == TrackDownload.NONE && it.autoDownload && it.fileSize > 0 } == true

    private suspend fun finish(bookId: Long, mimeType: String?): DownloadOutcome {
        val part = storage.partFileFor(bookId)
        val target = storage.fileFor(bookId, mimeType)
        if (!part.renameTo(target)) {
            // Removed shortly before the end: the partial file is already gone, no reason for a new attempt.
            if (!stillRunning(bookId)) return DownloadOutcome.Cancelled
            throw DeviceStorageException("Renaming to ${target.name} failed")
        }
        val size = target.length()
        if (dao.markDownloadDone(bookId, target.absolutePath, size) == 0) {
            // Removed or reset during the download.
            target.delete()
            return DownloadOutcome.Cancelled
        }
        Log.d(TAG, "Episode $bookId downloaded ($size bytes)")
        return DownloadOutcome.Done
    }

    private companion object {
        const val TAG = "EpisodeDownloader"
    }
}
