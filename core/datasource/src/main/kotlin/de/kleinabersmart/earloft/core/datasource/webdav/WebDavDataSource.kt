package de.kleinabersmart.earloft.core.datasource.webdav

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.datasource.LongScan
import de.kleinabersmart.earloft.core.datasource.LongScanNeededException
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.datasource.RawTrack
import de.kleinabersmart.earloft.core.datasource.RemoteLyrics
import de.kleinabersmart.earloft.core.datasource.SourceBatch
import de.kleinabersmart.earloft.core.datasource.decodeSampled
import de.kleinabersmart.earloft.core.datasource.local.FallbackNames
import de.kleinabersmart.earloft.core.datasource.tags.RemoteTagReader
import de.kleinabersmart.earloft.core.datasource.tags.TagRead
import de.kleinabersmart.earloft.core.model.LrcParser
import de.kleinabersmart.earloft.core.model.Lyrics
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.webdav.DavEntry
import de.kleinabersmart.earloft.core.network.webdav.WebDavClient
import de.kleinabersmart.earloft.core.network.webdav.WebDavServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A folder on a WebDAV server with music files (`datasource_webdav_plex.md` 3). The share has no library and no user data: the app
 * lists the folders with `PROPFIND` and reads the tags of each file itself ([RemoteTagReader]), but only of files that are new or
 * changed since the last sync ([WebDavTrackMapper.lastModified]); known ones are only marked as seen.
 */
class WebDavDataSource internal constructor(
    val server: WebDavServer,
    override val displayName: String,
    private val client: WebDavClient,
    private val tagReader: RemoteTagReader,
    private val names: FallbackNames,
) : MusicDataSource, RemoteLyrics {

    override val sourceId: String get() = server.sourceId
    override val type: SourceType = SourceType.WEBDAV

    override fun fullScan(): Flow<SourceBatch> = fullScan { _, _ -> false }

    /**
     * First the whole tree (folder by folder, a few at a time) and which folders changed, then the folders in groups of about
     * [BATCH_FILES] files: unchanged folders cost nothing, the others have their files' tags read in parallel. Errors abort the
     * scan, so the sync deletes nothing. More than [LongScan.MAX_READS_ELSEWHERE] files to read outside the scan worker stop the
     * scan before the first batch ([LongScanNeededException]); a scan that was stopped in between (app killed, Wi-Fi gone) only
     * reads what its committed batches did not cover.
     *
     * A folder with a file whose way failed ([TagRead.Failed]: timeout, server error, connection lost) is left out of its batch,
     * which then counts as incomplete: its files keep what the library has (nothing is removed, nothing is stored as untagged), and
     * as their `lastModified` was not stored, the next sync reads the folder again. A batch in which not one of at least
     * [ABORT_AFTER_FAILED] reads got through aborts the scan: the share is gone, reading the rest would only wait for timeouts.
     */
    override fun fullScan(isUnchanged: suspend (remoteId: String, lastModified: Long) -> Boolean): Flow<SourceBatch> = flow {
        val started = SystemClock.elapsedRealtime()
        val folders = crawl()
        val listed = SystemClock.elapsedRealtime()
        val covers = folders.associate { it.path to WebDavTrackMapper.coverImage(it.entries) }
        val plans = folders.filter { it.audio.isNotEmpty() }.map { plan(it, covers, isUnchanged) }
        val toRead = plans.filter { !it.unchanged }.sumOf { it.folder.audio.size }
        val longScan = currentCoroutineContext()[LongScan]
        if (longScan == null && toRead > LongScan.MAX_READS_ELSEWHERE) throw LongScanNeededException(sourceId, toRead)
        longScan?.onPlanned(toRead)
        val stats = ScanStats()
        val pending = mutableListOf<FolderPlan>()
        var pendingFiles = 0
        suspend fun flush() {
            if (pending.isEmpty()) return
            val group = scanFolders(pending, covers, stats, longScan)
            pending.clear()
            pendingFiles = 0
            emit(SourceBatch(group.tracks, complete = group.complete))
        }
        for (plan in plans) {
            pending += plan
            pendingFiles += plan.folder.audio.size
            if (pendingFiles >= BATCH_FILES) flush()
        }
        flush()
        // The measure of a scan (`datasource_webdav_plex.md` 3.3): a later sync of an unchanged share reads no file.
        Log.i(
            TAG,
            "Scan of $sourceId: ${folders.size} folders, ${folders.sumOf { it.audio.size }} audio files, ${stats.read} read " +
                "(${stats.unreadable} unreadable, ${stats.failed} failed, ${stats.skippedFolders} folders left for the next sync); " +
                "listing ${listed - started} ms, total ${SystemClock.elapsedRealtime() - started} ms",
        )
    }

    /** Whether every audio file of [folder] is known with the state it has now; then nothing in it needs reading. */
    private suspend fun plan(folder: Folder, covers: Map<String, DavEntry?>, isUnchanged: suspend (String, Long) -> Boolean): FolderPlan {
        val parentCover = covers[parentOf(folder.path)]
        val images = folder.entries.filter { !it.isFolder && WebDavTrackMapper.isImage(it.path) } + listOfNotNull(parentCover)
        val lastModified = WebDavTrackMapper.lastModified(folder.audio, images)
        val unchanged = folder.audio.all { isUnchanged(it.path, lastModified.getValue(it.path)) }
        return FolderPlan(folder, parentCover, lastModified, unchanged)
    }

    private suspend fun scanFolders(
        plans: List<FolderPlan>,
        covers: Map<String, DavEntry?>,
        stats: ScanStats,
        longScan: LongScan?,
    ): ScannedGroup = coroutineScope {
        // The tags of all changed folders in this group, [PARALLEL_READS] files at a time.
        val gate = Semaphore(PARALLEL_READS)
        val reads = plans.filter { !it.unchanged }.flatMap { it.folder.audio }.associate { entry ->
            entry.path to async {
                gate.withPermit { tagReader.readForScan(server.fileUrl(entry.path)) }.also { read ->
                    stats.read.incrementAndGet()
                    if (read == TagRead.Unreadable) stats.unreadable.incrementAndGet()
                    if (read == TagRead.Failed) stats.failed.incrementAndGet()
                    longScan?.onRead()
                }
            }
        }
        val results: Map<String, TagRead> = reads.keys.zip(reads.values.awaitAll()).toMap()
        if (results.size >= ABORT_AFTER_FAILED && results.values.all { it == TagRead.Failed }) {
            throw IOException("No file of $sourceId readable (${results.size} tried), scan aborted")
        }
        val (complete, failed) = plans.partition { plan -> plan.unchanged || plan.folder.audio.none { results[it.path] == TagRead.Failed } }
        stats.skippedFolders.addAndGet(failed.size)
        val tracks = complete.flatMap { plan ->
            if (plan.unchanged) {
                plan.folder.audio.map { WebDavTrackMapper.unchanged(it, plan.lastModified.getValue(it.path), names) }
            } else {
                WebDavTrackMapper.map(
                    folderPath = plan.folder.path,
                    files = plan.folder.audio.map { it to (results[it.path] as? TagRead.Read)?.result },
                    folderCover = covers[plan.folder.path]?.path,
                    parentCover = plan.parentCover?.path,
                    lastModified = plan.lastModified,
                    names = names,
                )
            }
        }
        ScannedGroup(tracks, complete = failed.isEmpty())
    }

    /**
     * All folders below the share's one, sorted by path. A subfolder that is gone or refused (404, 403) counts as empty: its songs
     * leave the library like deleted ones; the share's folder itself must answer.
     */
    private suspend fun crawl(): List<Folder> = coroutineScope {
        val found = ConcurrentLinkedQueue<Folder>()
        val gate = Semaphore(PARALLEL_LISTINGS)
        fun visit(path: String, depth: Int) {
            launch {
                val entries = gate.withPermit {
                    try {
                        client.list(server, path)
                    } catch (e: HttpStatusException) {
                        if (path.isEmpty() || e.status !in SKIPPED_FOLDER_CODES) throw e
                        Log.w(TAG, "Folder of $sourceId skipped (${e.status})")
                        emptyList()
                    }
                }
                found += Folder(path, entries)
                if (depth < MAX_DEPTH) {
                    entries.filter { it.isFolder && !WebDavTrackMapper.isSkippedFolder(it.name) }.forEach { visit(it.path, depth + 1) }
                }
            }
        }
        visit("", 0)
        found
    }.sortedBy { it.path }

    override suspend fun resolvePlayback(remoteId: String): PlaybackLocation =
        PlaybackLocation.Remote(uri = server.fileUrl(remoteId).toString().toUri(), cacheKey = "$sourceId:$remoteId")

    /** A picture file of the album's folder, or the picture embedded in a song; nothing for a song's own path (no cover). */
    override suspend fun loadArtwork(remoteId: String, sizePx: Int): Bitmap? {
        val embedded = WebDavTrackMapper.embeddedPictureFile(remoteId)
        val bytes = when {
            embedded != null -> tagReader.readPicture(server.fileUrl(embedded))
            WebDavTrackMapper.isImage(remoteId) -> client.bytes(server, remoteId)
            else -> null
        } ?: return null
        return withContext(Dispatchers.Default) { decodeSampled(bytes, sizePx) }
    }

    /**
     * Embedded in the file (`.lrc` files stay excluded, concept 6.2). An unreadable file counts as a failure (`IOException`), not
     * as "no lyrics": a share that was briefly offline would otherwise hide them for a week.
     */
    override suspend fun lyrics(remoteId: String, artist: String, title: String): Lyrics {
        val read = tagReader.read(server.fileUrl(remoteId)) ?: throw IOException("Tags of a file on $sourceId not readable")
        return read.tags.lyrics?.let(LrcParser::parse) ?: Lyrics.None
    }

    private class Folder(val path: String, val entries: List<DavEntry>) {
        val audio: List<DavEntry> = entries.filter(WebDavTrackMapper::isAudio).sortedBy { it.path }
    }

    private class ScanStats {
        val read = AtomicInteger()
        val unreadable = AtomicInteger()
        val failed = AtomicInteger()
        val skippedFolders = AtomicInteger()
    }

    /** [complete] `false`: folders were left out because reading one of their files failed on the way ([TagRead.Failed]). */
    private class ScannedGroup(val tracks: List<RawTrack>, val complete: Boolean)

    private class FolderPlan(val folder: Folder, val parentCover: DavEntry?, val lastModified: Map<String, Long>, val unchanged: Boolean)

    private fun parentOf(path: String): String? = if (path.isEmpty()) null else path.substringBeforeLast('/', "")

    internal companion object {
        private const val TAG = "WebDavDataSource"

        /** Files per batch: one Room transaction each, and the progress the sync can show. */
        const val BATCH_FILES = 200

        /** Media3 opens a connection per file; more would make a NAS (and the phone's battery) suffer more than they gain. */
        const val PARALLEL_READS = 4
        const val PARALLEL_LISTINGS = 4

        /** Fewer failed reads may be one stubborn file or album, which must not hold up the rest of the share. */
        const val ABORT_AFTER_FAILED = 2 * PARALLEL_READS

        /** Deeper folders are left out (symlink loops on some servers). */
        const val MAX_DEPTH = 20

        private val SKIPPED_FOLDER_CODES = setOf(403, 404)
    }
}

@Singleton
class WebDavDataSourceFactory @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val client: WebDavClient,
    private val tagReader: RemoteTagReader,
) {
    fun create(server: WebDavServer, displayName: String): WebDavDataSource =
        WebDavDataSource(server, displayName, client, tagReader, FallbackNames.from(context))
}
