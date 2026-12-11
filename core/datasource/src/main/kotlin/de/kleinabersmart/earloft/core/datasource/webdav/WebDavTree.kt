package de.kleinabersmart.earloft.core.datasource.webdav

import android.util.Log
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.webdav.DavEntry
import de.kleinabersmart.earloft.core.network.webdav.WebDavServer
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentLinkedQueue

/** One folder of a share with what it holds directly. [path] as in [DavEntry.path], `""` for the share's folder. */
internal class DavFolder(val path: String, val entries: List<DavEntry>)

/**
 * The folder tree of a share, listed folder by folder ([PARALLEL_LISTINGS] at a time): for the music
 * ([WebDavDataSource]) and the audiobooks ([WebDavBookScanner]) of a share alike.
 */
internal object WebDavTree {
    const val PARALLEL_LISTINGS = 4

    /** Deeper folders are left out (symlink loops on some servers). */
    const val MAX_DEPTH = 20

    private const val TAG = "WebDavTree"
    private val SKIPPED_FOLDER_CODES = setOf(401, 403, 404)

    /**
     * All folders below the share's one, sorted by path; recycle bins, thumbnails and hidden folders are left out. A subfolder that
     * is gone or refused (404, 403, and 401: Apache and some NAS answer a folder the account may not read that way, while the share's
     * folder took the same credentials) counts as empty: what was in it leaves the library like deleted files. The share's folder
     * itself must answer.
     */
    suspend fun crawl(list: suspend (path: String) -> List<DavEntry>, server: WebDavServer): List<DavFolder> = coroutineScope {
        val found = ConcurrentLinkedQueue<DavFolder>()
        val gate = Semaphore(PARALLEL_LISTINGS)
        fun visit(path: String, depth: Int) {
            launch {
                val entries = gate.withPermit {
                    try {
                        list(path)
                    } catch (e: HttpStatusException) {
                        if (path.isEmpty() || e.status !in SKIPPED_FOLDER_CODES) throw e
                        Log.w(TAG, "Folder of ${server.sourceId} skipped (${e.status})")
                        emptyList()
                    }
                }
                found += DavFolder(path, entries)
                if (depth < MAX_DEPTH) {
                    entries.filter { it.isFolder && !WebDavTrackMapper.isSkippedFolder(it.name) }.forEach { visit(it.path, depth + 1) }
                }
            }
        }
        visit("", 0)
        found
    }.sortedBy { it.path }
}
