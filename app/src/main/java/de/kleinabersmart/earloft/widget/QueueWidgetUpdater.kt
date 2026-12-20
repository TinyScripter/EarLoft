package de.kleinabersmart.earloft.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import androidx.glance.appwidget.updateAll
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.flow.restartOnError
import de.kleinabersmart.earloft.core.data.podcast.ContinueListening
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import de.kleinabersmart.earloft.core.model.BookWithProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** One episode in the [QueueWidget]. */
internal data class QueueWidgetRow(
    val bookId: Long,
    val title: String,
    val podcast: String,
    /** Left to listen, rounded up to whole minutes (so the widget changes at most once a minute); `null` without a known duration. */
    val remainingMs: Long?,
    /** Started and not finished: the time reads "… left". */
    val started: Boolean,
    /** Playing right now: a tap pauses it. */
    val playing: Boolean,
)

/** The first [QueueWidgetUpdater.MAX_ROWS] episodes of the queue with their images, and how many there are in all. */
internal class QueueWidgetContent(val rows: List<QueueWidgetRow>, val total: Int, val images: Map<Long, Bitmap>)

/**
 * Feeds the [QueueWidget] with the podcast queue (the "Continue listening" row, [ContinueListening]) and draws the widgets anew when
 * it changes: order, titles, the playing episode or a remaining time by the minute. Followed only while a queue widget is placed.
 */
@Singleton
class QueueWidgetUpdater @Inject constructor(
    @param:ApplicationContext private val context: Context,
    continueListening: ContinueListening,
    nowPlaying: NowPlayingWidgetUpdater,
    private val bookCovers: BookCovers,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val placements = MutableStateFlow(0)

    internal val rows: Flow<QueueWidgetRows> =
        combine(continueListening.episodes, nowPlaying.playingBookId) { episodes, playing -> queueWidgetRows(episodes, playing) }
            .distinctUntilChanged()

    /** [rows] with the episodes' images, loaded once each (offline only: the widget never waits for the network). */
    internal val content: Flow<QueueWidgetContent> = rows.map { shown ->
        QueueWidgetContent(shown.rows, shown.total, images(shown.rows.map { it.bookId }))
    }

    private val imageLock = Mutex()
    private var images: Map<Long, Bitmap?> = emptyMap()

    private suspend fun images(ids: List<Long>): Map<Long, Bitmap> = imageLock.withLock {
        val known = images
        images = ids.associateWith { id -> if (id in known) known[id] else bookCovers.thumbnail(id, IMAGE_SIZE_PX)?.scaledDown(IMAGE_SIZE_PX) }
        buildMap { images.forEach { (id, image) -> if (image != null) put(id, image) } }
    }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    fun start() {
        placements
            .map { placedIds().isNotEmpty() }
            .distinctUntilChanged()
            // The widgets already show the state at the start (process start, or the one just placed draws itself).
            .flatMapLatest { placed -> if (placed) rows.drop(1).debounce(UPDATE_DEBOUNCE_MS) else emptyFlow() }
            .onEach { QueueWidget().updateAll(context) }
            .restartOnError(TAG, "Queue widget update")
            .launchIn(scope)
    }

    /** A queue widget was placed or removed: the queue starts or stops being followed. */
    fun placementsChanged() = placements.update { it + 1 }

    private fun placedIds(): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, QueueWidgetReceiver::class.java))

    internal companion object {
        const val TAG = "QueueWidgetUpdater"
        const val MAX_ROWS = 20

        /** The images are drawn 44 dp; with one bitmap per row the widget stays well below the launcher's bitmap limit. */
        const val IMAGE_SIZE_PX = 128
        const val UPDATE_DEBOUNCE_MS = 500L
    }
}

/** What the [QueueWidget] shows of the queue, without images. */
internal data class QueueWidgetRows(val rows: List<QueueWidgetRow>, val total: Int)

/** The first [QueueWidgetUpdater.MAX_ROWS] of [episodes]; [playingId] is the episode playing right now. */
internal fun queueWidgetRows(episodes: List<BookWithProgress>, playingId: Long?): QueueWidgetRows =
    QueueWidgetRows(
        rows = episodes.take(QueueWidgetUpdater.MAX_ROWS).map { (book, progress) ->
            val position = progress?.takeUnless { it.finished }?.positionMs ?: 0
            val duration = book.durationMs.takeIf { it > 0 } ?: progress?.durationMs?.takeIf { it > 0 }
            QueueWidgetRow(
                bookId = book.id,
                title = book.title,
                podcast = book.author,
                remainingMs = duration?.let { roundUpToMinute((it - position).coerceAtLeast(0)) },
                started = position > 0,
                playing = book.id == playingId,
            )
        },
        total = episodes.size,
    )

private fun roundUpToMinute(ms: Long): Long = (ms + MINUTE_MS - 1) / MINUTE_MS * MINUTE_MS

private const val MINUTE_MS = 60_000L
