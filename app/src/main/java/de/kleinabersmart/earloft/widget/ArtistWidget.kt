package de.kleinabersmart.earloft.widget

import android.content.Context
import android.graphics.Bitmap
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.notification.NewContentTarget
import de.kleinabersmart.earloft.ui.components.artistLabel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Widget of a single artist of the music library: their image, name and number of albums. A tap opens the artist's page. Without an
 * artist image (from the internet, only with the option on) the cover of one of their albums, as the authors' tiles do with a book.
 */
class ArtistWidget : ItemWidget(ItemWidgetKind.ARTIST) {

    override fun item(context: Context, entry: ItemWidgetEntryPoint, id: String): Flow<WidgetItem?> {
        val artistId = id.toLongOrNull() ?: return flowOf(null)
        return entry.library().artist(artistId).map { details ->
            details?.let {
                val albums = it.artist.albumCount
                WidgetItem(
                    title = context.artistLabel(it.artist.name),
                    subtitle = if (albums > 0) context.resources.getQuantityString(R.plurals.album_count, albums, albums) else "",
                    imageKey = it.albums.firstOrNull()?.id,
                )
            }
        }
    }

    override suspend fun image(entry: ItemWidgetEntryPoint, id: String, item: WidgetItem): Bitmap? {
        val artwork = entry.artwork()
        return id.toLongOrNull()?.let { artwork.artistImage(it) }
            ?: (item.imageKey as? Long)?.let { artwork.albumCover(it, IMAGE_SIZE_PX) }
    }

    override fun target(id: String) = NewContentTarget(SpokenMode.MUSIC, artistId = id.toLongOrNull())
}

class ArtistWidgetReceiver : ItemWidgetReceiver() {
    override val glanceAppWidget = ArtistWidget()
}
