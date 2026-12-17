package de.kleinabersmart.earloft.widget

import android.content.Context
import android.graphics.Bitmap
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.notification.NewContentTarget
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Widget of a single podcast subscription: its image, title and author. A tap opens the subscription's episodes and syncs it
 * ([NewContentTarget.refreshFeed]).
 */
class PodcastWidget : ItemWidget(ItemWidgetKind.PODCAST) {

    /** As in the choice: neither trial subscriptions (one remains after unsubscribing) nor archived ones, which are listed nowhere. */
    override fun item(context: Context, entry: ItemWidgetEntryPoint, id: String): Flow<WidgetItem?> =
        entry.podcasts().feed(id).map { feed ->
            feed?.takeIf { it.subscribed && !it.archived }?.let { WidgetItem(it.title, it.author, it.imageUrl) }
        }

    override suspend fun image(entry: ItemWidgetEntryPoint, id: String, item: WidgetItem): Bitmap? =
        entry.bookCovers().feedThumbnail(id, IMAGE_SIZE_PX)

    override fun target(id: String) = NewContentTarget(SpokenMode.PODCASTS, feedId = id, refreshFeed = true)
}

class PodcastWidgetReceiver : ItemWidgetReceiver() {
    override val glanceAppWidget = PodcastWidget()
}
