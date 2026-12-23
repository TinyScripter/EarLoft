package de.kleinabersmart.earloft.core.data.podcast

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.repository.PART_SUFFIX
import de.kleinabersmart.earloft.core.data.repository.decodeScaled
import de.kleinabersmart.earloft.core.data.repository.hashedName
import de.kleinabersmart.earloft.core.data.repository.isImage
import de.kleinabersmart.earloft.core.data.repository.shrinkImage
import de.kleinabersmart.earloft.core.data.repository.writeAtomically
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.model.AppUris
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Images of an episode's chapters (concept 12.5 "chapter image"): those embedded in the audio file, stored once each however many
 * chapters show them, and for notification, lock screen and Android Auto also those the feed gives an address for. They live in the
 * device cache, at most [maxBytes]; if one is gone, the episode's image is shown until the file is played again.
 */
@Singleton
class ChapterImages internal constructor(
    private val context: Context,
    private val bookDao: BookDao,
    private val api: PodcastFeedApi,
    private val maxBytes: Long,
) {
    @Inject constructor(@ApplicationContext context: Context, bookDao: BookDao, api: PodcastFeedApi) : this(context, bookDao, api, MAX_BYTES)

    // Lazy: `cacheDir` reads the disk (StrictMode).
    private val directory by lazy { File(context.cacheDir, DIRECTORY) }

    /** Stores an embedded image. @return its address for [load]; `null` if the bytes are no image or can't be written. */
    suspend fun store(bytes: ByteArray): String? = withContext(Dispatchers.IO) {
        val key = hashedName(bytes)
        AppUris.chapterImage(key).takeIf { write(file(key), bytes) }
    }

    /** The image under [imageUrl], an address from [store] or http(s), at most [maxPx] in size; `null` if it isn't available. */
    suspend fun load(imageUrl: String, maxPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        val embedded = AppUris.parseChapterImageKey(imageUrl)
        val file = file(embedded ?: hashedName(imageUrl))
        if (!file.isFile && (embedded != null || !fetch(imageUrl, file))) return@withContext null
        decodeScaled(file, maxPx)
    }

    /**
     * The image of the chapter of [bookId] that [keyOf] names [key]: whoever asks from outside the app names no address, so nothing
     * but the images of known chapters is ever loaded.
     */
    suspend fun chapterImage(bookId: Long, key: String, maxPx: Int): Bitmap? =
        bookDao.chapters(bookId).firstNotNullOfOrNull { chapter -> chapter.imageUrl?.takeIf { keyOf(it) == key } }?.let { load(it, maxPx) }

    private suspend fun fetch(imageUrl: String, file: File): Boolean = try {
        api.image(imageUrl)?.let { write(file, it) } ?: false
    } catch (e: IOException) {
        Log.i(TAG, "Chapter image not available: ${e.message}")
        false
    }

    private fun file(key: String) = File(directory, key)

    private fun write(file: File, bytes: ByteArray): Boolean {
        if (file.isFile) {
            // Used again: it is the last to go in [trim].
            file.setLastModified(System.currentTimeMillis())
            return true
        }
        if (!isImage(bytes)) return false
        return try {
            writeAtomically(file, shrinkImage(bytes, MAX_STORED_PX))
            trim(keep = file)
            file.isFile
        } catch (e: IOException) {
            Log.w(TAG, "Chapter image not stored", e)
            false
        }
    }

    /** Deletes the images not used for the longest time until the rest fits into [maxBytes]. */
    private fun trim(keep: File) {
        val files = directory.listFiles()?.filter { !it.name.endsWith(PART_SUFFIX) }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= maxBytes) return
            if (file == keep) continue
            val length = file.length()
            if (file.delete()) total -= length
        }
    }

    companion object {
        private const val TAG = "ChapterImages"
        private const val DIRECTORY = "chapter_images"
        private const val MAX_BYTES = 50L * 1024 * 1024

        /** As for covers: the player shows images at most this large. */
        private const val MAX_STORED_PX = 800

        /** Short name of a chapter image for addresses other apps see ([chapterImage]). */
        fun keyOf(imageUrl: String): String = hashedName(imageUrl)
    }
}
