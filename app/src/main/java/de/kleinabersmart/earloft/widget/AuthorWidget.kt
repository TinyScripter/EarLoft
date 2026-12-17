package de.kleinabersmart.earloft.widget

import android.content.Context
import android.graphics.Bitmap
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.notification.NewContentTarget
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Widget of a single author of the audiobooks: their image, name and number of books. A tap opens the author's page. Without an
 * author image the cover of their first book, as on the authors' tiles.
 */
class AuthorWidget : ItemWidget(ItemWidgetKind.AUTHOR) {

    override fun item(context: Context, entry: ItemWidgetEntryPoint, id: String): Flow<WidgetItem?> =
        entry.books().authors().map { authors ->
            authors.firstOrNull { it.name == id }?.let { author ->
                val count = author.books.size
                WidgetItem(
                    title = author.name,
                    subtitle = context.resources.getQuantityString(R.plurals.book_count, count, count),
                    imageKey = author.books.first().book.id,
                )
            }
        }

    override suspend fun image(entry: ItemWidgetEntryPoint, id: String, item: WidgetItem): Bitmap? =
        entry.authorImages().image(id)
            ?: (item.imageKey as? Long)?.let { entry.bookCovers().thumbnail(it, IMAGE_SIZE_PX, load = true) }

    override fun target(id: String) = NewContentTarget(SpokenMode.BOOKS, authorName = id)
}

class AuthorWidgetReceiver : ItemWidgetReceiver() {
    override val glanceAppWidget = AuthorWidget()
}
