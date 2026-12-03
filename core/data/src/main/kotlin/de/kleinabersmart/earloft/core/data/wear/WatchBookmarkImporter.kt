package de.kleinabersmart.earloft.core.data.wear

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.spoken.Bookmarks
import de.kleinabersmart.earloft.core.database.dao.BookDao
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A bookmark set on the watch at [positionMs] in the whole book, at [createdAt]. Keys as on both devices: `feedId` and guid
 * of an episode or `serverId` and `remoteId` of a book.
 */
data class WatchBookmark(val packetId: String, val feedId: String, val guid: String, val positionMs: Long, val createdAt: Long)

/**
 * Adds bookmarks set on the watch (`books_improvements.md` M1) as if set in the phone's player: books of an Audiobookshelf
 * server report them there ([Bookmarks.add]). Each packet counts only once ([ImportedPackets]).
 */
@Singleton
class WatchBookmarkImporter @Inject constructor(
    @ApplicationContext context: Context,
    private val bookDao: BookDao,
    private val bookmarks: Bookmarks,
) {
    private val importedPackets = ImportedPackets(context, PREFERENCES)
    private val mutex = Mutex()

    /**
     * @param title names the bookmark like the player does (chapter and time) for the book's ID and the position.
     * @return `false` if [deferUnknown] and the episode or book is not known (yet): the packet may come again (after a restore,
     *   until its subscriptions and servers are synced, as with [WatchEpisodeImporter]). Otherwise `true`, also for an unknown one
     *   that is dropped.
     */
    suspend fun import(
        bookmark: WatchBookmark,
        deferUnknown: Boolean = false,
        title: suspend (bookId: Long, positionMs: Long) -> String,
    ): Boolean {
        val added = mutex.withLock {
            if (bookmark.packetId in importedPackets) return true
            val book = bookDao.bookByRemote(bookmark.feedId, bookmark.guid)
            if (book == null) {
                if (deferUnknown) return false
                Log.d(TAG, "${bookmark.feedId}/${bookmark.guid} unknown, bookmark dropped")
                return true
            }
            val position = bookmark.positionMs.coerceAtLeast(0)
            val id = bookmarks.add(book.bookId, position, title(book.bookId, position), createdAt = bookmark.createdAt, report = false)
            // Right after adding: a crash in between rather brings the bookmark twice than not at all. Reported to the server
            // only afterwards (like [WatchEpisodeImporter]): the process may die while it waits for the server, and the packet
            // read again then added the bookmark a second time (review6 9.19 R4).
            importedPackets.remember(bookmark.packetId)
            id
        }
        added?.let { bookmarks.push(it) }
        return true
    }

    private companion object {
        const val TAG = "WatchBookmarkImporter"
        const val PREFERENCES = "watch_bookmarks"
    }
}
