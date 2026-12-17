package de.kleinabersmart.earloft.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.flow.restartOnError
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Draws the [PodcastWidget]s anew when what they show changes: a subscription's title, author or image, or a subscription ends or is
 * archived (then the widget offers the choice again). Not on a mere sync, which only changes the time of the last sync; without a
 * placed widget [updateAll] does nothing.
 */
@Singleton
class PodcastWidgetUpdater @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val podcasts: PodcastRepository,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private data class Shown(val id: String, val title: String, val author: String, val imageUrl: String?)

    fun start() {
        podcasts.feeds
            .map { feeds -> feeds.map { Shown(it.id, it.title, it.author, it.imageUrl) } }
            .distinctUntilChanged()
            // The widgets already show the state at process start.
            .drop(1)
            .onEach { PodcastWidget().updateAll(context) }
            .restartOnError(TAG, "Podcast widget update")
            .launchIn(scope)
    }

    private companion object {
        const val TAG = "PodcastWidgetUpdater"
    }
}
