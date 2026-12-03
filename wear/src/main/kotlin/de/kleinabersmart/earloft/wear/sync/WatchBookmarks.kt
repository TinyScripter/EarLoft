package de.kleinabersmart.earloft.wear.sync

import android.util.Log
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.wearsync.WearBookmarkDto
import de.kleinabersmart.earloft.core.wearsync.WearCodec
import de.kleinabersmart.earloft.core.wearsync.WearPaths
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bookmarks set on the watch (`books_improvements.md` M1): each goes to the phone as its own DataItem
 * `/earloft/bookmarks/<uuid>` (arrives even if the phone is currently missing), which adds it like one set in its player and
 * reports it to Audiobookshelf. The watch keeps no list of its own; the bookmarks are on the phone.
 */
@Singleton
class WatchBookmarks @Inject internal constructor(
    private val phoneData: PhoneData,
    private val bookDao: BookDao,
) {
    /** At [positionMs] in the whole book or episode [bookId]; `false` if it is gone or the DataItem could not be written. */
    suspend fun add(bookId: Long, positionMs: Long): Boolean {
        val book = bookDao.book(bookId) ?: return false
        // The watch only has mirrored items: the key is the same as on the phone (feedId/guid or serverId/remoteId).
        val packet = WearBookmarkDto(
            packetId = UUID.randomUUID().toString(),
            feedId = book.serverId,
            guid = book.remoteId,
            positionMs = positionMs.coerceAtLeast(0),
            createdAt = System.currentTimeMillis(),
        )
        val written = phoneData.put(WearPaths.bookmark(packet.packetId), WearCodec.encode(packet))
        if (!written) Log.w(TAG, "Bookmark in ${book.title} not written")
        return written
    }

    private companion object {
        const val TAG = "WatchBookmarks"
    }
}
