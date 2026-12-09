package de.kleinabersmart.earloft.wear

import android.graphics.Bitmap
import androidx.core.graphics.scale
import de.kleinabersmart.earloft.core.data.repository.ArtworkRepository
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.data.wear.PhoneFileLocator
import de.kleinabersmart.earloft.core.wearsync.WearAlbumCoverFile
import de.kleinabersmart.earloft.core.wearsync.WearThumbnailFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thumbnails for the watch's lists in the "Phone" area (Wear concept 17): album cover, image of a subscription, cover of a
 * book or image of an episode, as a small JPEG over the file channel. The same images the app shows. Likewise the cover of an
 * album the watch has downloaded songs of ([albumCover]).
 */
@Singleton
class WearThumbnails @Inject constructor(
    private val artwork: ArtworkRepository,
    private val bookCovers: BookCovers,
    private val books: BookRepository,
    private val fileLocator: PhoneFileLocator,
) {
    /** `null` if the album, subscription or book doesn't exist or has no image. */
    suspend fun open(ref: WearThumbnailFile.Ref): ByteArray? {
        val size = WearThumbnailFile.SIZE_PX
        val bitmap = when (ref) {
            is WearThumbnailFile.Ref.Album -> artwork.albumCover(ref.albumId, size)
            is WearThumbnailFile.Ref.Feed -> bookCovers.feedThumbnail(ref.feedId, size)
            is WearThumbnailFile.Ref.Book -> books.idByRemote(ref.serverId, ref.remoteId)?.let { bookCovers.thumbnail(it, size, load = true) }
        } ?: return null
        return withContext(Dispatchers.Default) { bitmap.scaledTo(size).toJpeg() }
    }

    /**
     * Cover of the album the song [songSourceUid] belongs to, as a JPEG of at most [WearAlbumCoverFile.SIZE_PX] (the watch
     * keeps it as its cover file). `null` if the phone does not know the song or the album has no cover.
     */
    suspend fun albumCover(songSourceUid: String): ByteArray? {
        val size = WearAlbumCoverFile.SIZE_PX
        val albumId = fileLocator.albumIdOf(songSourceUid) ?: return null
        val bitmap = artwork.albumCover(albumId, size) ?: return null
        return withContext(Dispatchers.Default) { bitmap.scaledTo(size).toJpeg() }
    }

    private fun Bitmap.scaledTo(maxPx: Int): Bitmap {
        val longest = maxOf(width, height)
        if (longest <= maxPx) return this
        val factor = maxPx.toFloat() / longest
        return scale((width * factor).toInt().coerceAtLeast(1), (height * factor).toInt().coerceAtLeast(1))
    }

    private fun Bitmap.toJpeg(): ByteArray =
        ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()

    private companion object {
        const val JPEG_QUALITY = 80
    }
}
