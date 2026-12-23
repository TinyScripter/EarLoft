package de.kleinabersmart.earloft.ui.image

import coil3.ImageLoader
import coil3.Uri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.size.pxOrElse
import de.kleinabersmart.earloft.core.data.podcast.ChapterImages
import de.kleinabersmart.earloft.core.model.AppUris
import java.io.IOException

/** Loads `earloft://cover/chapter/<key>` via [ChapterImages]; without an image, whatever is underneath stays (the episode's cover). */
class ChapterImageFetcher(
    private val url: String,
    private val options: Options,
    private val chapterImages: ChapterImages,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val sizePx = maxOf(
            options.size.width.pxOrElse { DEFAULT_SIZE_PX },
            options.size.height.pxOrElse { DEFAULT_SIZE_PX },
        )
        val bitmap = chapterImages.load(url, sizePx) ?: throw IOException("No chapter image $url")
        return ImageFetchResult(image = bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    class Factory(private val chapterImages: ChapterImages) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != AppUris.SCHEME) return null
            val url = data.toString()
            return if (AppUris.parseChapterImageKey(url) != null) ChapterImageFetcher(url, options, chapterImages) else null
        }
    }

    private companion object {
        const val DEFAULT_SIZE_PX = 512
    }
}
