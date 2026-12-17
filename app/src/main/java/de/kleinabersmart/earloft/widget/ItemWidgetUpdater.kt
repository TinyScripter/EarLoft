package de.kleinabersmart.earloft.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.flow.restartOnError
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Draws the [ItemWidget]s anew when what they show changes: an item's title, subtitle or image, or the item is gone (then the widget
 * offers the choice again). Not on a mere sync that changes nothing of it. Each kind's list is only followed while a widget of that
 * kind is placed: the artists are read again with every sync, the authors with every changed book.
 */
@Singleton
class ItemWidgetUpdater @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val podcasts: PodcastRepository,
    private val library: LibraryRepository,
    private val books: BookRepository,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val placements = MutableStateFlow(0)

    fun start() {
        follow(ItemWidgetKind.PODCAST, podcasts.feeds.map { feeds -> feeds.map { listOf(it.id, it.title, it.author, it.imageUrl) } })
        follow(ItemWidgetKind.ARTIST, library.artists().map { artists -> artists.map { listOf(it.id, it.name, it.albumCount) } })
        follow(
            ItemWidgetKind.AUTHOR,
            books.authors().map { authors -> authors.map { listOf(it.name, it.books.size, it.books.first().book.id) } },
        )
    }

    /** A widget was placed, chosen or removed: [start]'s lists start or stop being followed. */
    fun placementsChanged() = placements.update { it + 1 }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun follow(kind: ItemWidgetKind, shown: Flow<Any>) {
        placements
            .map { kind.placedIds(context).isNotEmpty() }
            .distinctUntilChanged()
            // The widgets already show the state at the start (process start, or the choice that placed the first one).
            .flatMapLatest { placed -> if (placed) shown.distinctUntilChanged().drop(1) else emptyFlow() }
            .onEach { kind.widget().updateAll(context) }
            .restartOnError(TAG, "${kind.name} widget update")
            .launchIn(scope)
    }

    private companion object {
        const val TAG = "ItemWidgetUpdater"
    }
}
