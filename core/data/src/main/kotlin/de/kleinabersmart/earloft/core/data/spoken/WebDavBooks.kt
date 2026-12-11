package de.kleinabersmart.earloft.core.data.spoken

import android.util.Log
import de.kleinabersmart.earloft.core.data.refresh.NewBook
import de.kleinabersmart.earloft.core.data.sync.LongScanScheduler
import de.kleinabersmart.earloft.core.data.sync.SweepGuard
import de.kleinabersmart.earloft.core.data.sync.SyncFailure
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.datasource.LongScan
import de.kleinabersmart.earloft.core.datasource.LongScanNeededException
import de.kleinabersmart.earloft.core.datasource.webdav.DavBookUnit
import de.kleinabersmart.earloft.core.datasource.webdav.WebDavBookScanner
import de.kleinabersmart.earloft.core.datasource.webdav.WebDavBookScannerFactory
import de.kleinabersmart.earloft.core.network.webdav.WebDavServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** How a share's sync went: [complete] if it saw the whole share (the scan worker retries otherwise). */
internal data class WebDavBookSync(val result: BookSyncResult, val complete: Boolean)

/**
 * Keeps the books of the WebDAV shares ([WebDavBookServers]) in `books` (`datasource_webdav_plex.md` 5.3): `serverId` = the share's,
 * `remoteId` = the book's path below its folder, `remoteUpdatedAt` = the fingerprint of its unit ([WebDavBookScanner.unitOf]), the
 * files with their addresses in `book_tracks.remoteFileId`. Like the books on the device: what is unchanged is only marked as seen,
 * what disappeared goes with a complete scan (mark-and-sweep, [SweepGuard]), progress and bookmarks stay here.
 *
 * A first scan of a large share (more than [LongScan.MAX_READS_ELSEWHERE] files to read) is the scan worker's (Wi-Fi only, with a
 * notification, decision E6); every other sync of the share is skipped while the worker waits for or runs it.
 */
@Singleton
class WebDavBooks @Inject constructor(
    private val dao: BookDao,
    private val servers: WebDavBookServers,
    private val scanners: WebDavBookScannerFactory,
    private val covers: BookCovers,
    private val sweepGuard: SweepGuard,
    private val longScans: LongScanScheduler,
) {
    private val failedSyncs = MutableStateFlow<Map<String, SyncFailure>>(emptyMap())

    /** Error of the last sync per share, for its row; a successful sync removes the entry. */
    val failures: StateFlow<Map<String, SyncFailure>> = failedSyncs.asStateFlow()

    /**
     * All enabled shares; `ok` if each could be synced (or was handed to the scan worker). [background]: the periodic worker, which
     * doesn't confirm a drop to nothing ([SweepGuard]).
     */
    suspend fun syncAll(background: Boolean = false): BookSyncResult {
        val results = servers.all().map { syncSafely(it.sourceId, background).result }
        return BookSyncResult(results.all { it.ok }, results.flatMap { it.newBooks })
    }

    /**
     * The shares whose last complete scan is older than [maxAgeMs] (opening the app), and those with a drop waiting for its second
     * opinion: only a scan while the app is used confirms a drop to nothing, and it has to come within [SweepGuard.SERVER_MAX_GAP_MS].
     */
    suspend fun syncStale(maxAgeMs: Long, nowMs: Long = System.currentTimeMillis()): BookSyncResult {
        val due = dao.webDavServers().filter {
            it.enabled && (nowMs - it.lastFullSyncAt > maxAgeMs || sweepGuard.isPending(SweepGuard.serverArea(it.serverId)))
        }.map { it.serverId }.toSet()
        val results = servers.all().filter { it.sourceId in due }.map { syncSafely(it.sourceId).result }
        return BookSyncResult(results.all { it.ok }, results.flatMap { it.newBooks })
    }

    /**
     * Syncs the share [serverId]. [background]: a scan nobody started (the worker), which doesn't confirm a drop to nothing. Errors
     * end up in [failures], not as an exception.
     */
    internal suspend fun syncSafely(serverId: String, background: Boolean = false): WebDavBookSync {
        val server = servers.server(serverId)
        if (server == null || dao.webDavServer(serverId)?.enabled != true) {
            return WebDavBookSync(BookSyncResult(ok = false, newBooks = emptyList()), complete = false)
        }
        val inWorker = currentCoroutineContext()[LongScan] != null
        // The worker has it: listing the share again here would only wait for its lock (or read over mobile data).
        if (!inWorker && longScans.isPending(serverId)) {
            Log.i(TAG, "Sync of $serverId skipped, the scan worker has it")
            return WebDavBookSync(BookSyncResult(ok = true, newBooks = emptyList()), complete = false)
        }
        return try {
            // Read again under the lock: a sync that waited for a change of the share syncs what it is now.
            val synced = servers.withShare(serverId) {
                val current = servers.server(serverId)?.takeIf { dao.webDavServer(serverId)?.enabled == true }
                if (current == null) {
                    WebDavBookSync(BookSyncResult(ok = false, newBooks = emptyList()), complete = false)
                } else {
                    sync(current, background)
                }
            }
            failedSyncs.update { it - serverId }
            synced
        } catch (e: CancellationException) {
            throw e
        } catch (e: ShareChangedException) {
            // Removed or changed meanwhile: the change goes first, the next sync reads the share as it is then.
            Log.i(TAG, "Book sync of $serverId stopped, the share is being changed")
            WebDavBookSync(BookSyncResult(ok = true, newBooks = emptyList()), complete = false)
        } catch (e: LongScanNeededException) {
            Log.i(TAG, "Book scan of $serverId would read ${e.files} files, handed to the scan worker")
            longScans.schedule(serverId)
            failedSyncs.update { it - serverId }
            WebDavBookSync(BookSyncResult(ok = true, newBooks = emptyList()), complete = false)
        } catch (e: IOException) {
            Log.w(TAG, "Book sync of $serverId failed", e)
            failedSyncs.update { it + (serverId to SyncFailure.of(e)) }
            WebDavBookSync(BookSyncResult(ok = false, newBooks = emptyList()), complete = false)
        }
    }

    private suspend fun sync(server: WebDavServer, background: Boolean): WebDavBookSync {
        val serverId = server.sourceId
        val entity = dao.webDavServer(serverId) ?: return WebDavBookSync(BookSyncResult(ok = false, newBooks = emptyList()), complete = false)
        val firstSync = entity.lastFullSyncAt == 0L
        val generation = dao.nextGeneration()
        val stored = dao.booksOf(serverId)
        val known = stored.size
        val knownKeys = stored.mapTo(HashSet()) { it.remoteId }
        val byUnit = stored.groupBy { WebDavBookScanner.unitOf(it.remoteId) }
        var seen = 0
        var adopted = 0
        val fresh = mutableListOf<NewBook>()
        val result = scanners.create(server).scan(
            isUnchanged = { unit, fingerprint ->
                servers.checkNotStopping(serverId)
                byUnit[unit].orEmpty().let { books -> books.isNotEmpty() && books.all { it.remoteUpdatedAt == fingerprint && it.detailsLoaded } }
            },
            onUnit = { unit: DavBookUnit ->
                servers.checkNotStopping(serverId)
                val books = unit.books
                val before = byUnit[unit.key].orEmpty()
                // A file given up on is missing from what was read: a book known before stays as it was (a single-file one would
                // go, a longer one lose the file for good), and its old fingerprint has the unit read again next time.
                if (books == null || (unit.givenUp && before.isNotEmpty())) {
                    if (books != null) Log.w(TAG, "A book of $serverId kept as it was: one of its files keeps failing")
                    before.forEach { dao.markSeen(serverId, it.remoteId, generation) }
                    seen += before.size
                } else {
                    // New: stored without the file, but marked as not yet read in full, so the next sync tries it again.
                    val fingerprint = if (unit.givenUp) UNREAD else unit.fingerprint
                    for (book in books) {
                        val details = book.details ?: continue
                        adopted += dao.storeScannedBook(serverId, book.key, fingerprint, book.addedAtMs, details, generation, covers, TAG)
                        seen++
                        if (!firstSync && book.key !in knownKeys) {
                            dao.bookByRemote(serverId, book.key)?.let { fresh += NewBook(it.bookId, it.title, it.author) }
                        }
                    }
                }
            },
        )
        // An aborted scan never gets this far; an incomplete one (a unit unreachable) or a suspicious drop removes nothing. Disc books
        // a merged book took over are no drop (as on the device). As for a music server: the confirming scan has to follow within
        // the gap, and one in the background never confirms a drop to nothing (an empty mount point, a sleeping NAS).
        val area = SweepGuard.serverArea(serverId)
        var moved = emptySet<Long>()
        if (result.complete && sweepGuard.allows(area, known - adopted, seen, maxGapMs = SweepGuard.SERVER_MAX_GAP_MS, background = background)) {
            // A book that moved on the share keeps what the user did with it instead of going with the sweep (review8 I4).
            moved = dao.adoptMovedBooks(serverId, generation)
            if (moved.isNotEmpty()) Log.i(TAG, "${moved.size} books of $serverId moved on the share and keep their progress")
            dao.deleteUnseen(serverId, generation)
        } else {
            Log.w(TAG, "Removal of books of $serverId postponed (${if (result.complete) "$seen of $known seen" else "scan incomplete"})")
        }
        if (result.complete) dao.finishWebDavSync(serverId, System.currentTimeMillis())
        return WebDavBookSync(BookSyncResult(ok = true, newBooks = fresh.filter { it.bookId !in moved }), result.complete)
    }

    private companion object {
        const val TAG = "WebDavBooks"

        /** The fingerprint of a unit stored without a file given up on: matches none, so the unit is read again. */
        const val UNREAD = 0L
    }
}
