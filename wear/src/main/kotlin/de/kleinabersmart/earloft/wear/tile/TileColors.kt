package de.kleinabersmart.earloft.wear.tile

import android.os.SystemClock
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.repository.AlbumColorRepository
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject
import javax.inject.Singleton

/** The accent color of the cover for the tile's buttons; the last one is kept, because every play or pause draws the tile anew. */
@Singleton
internal class TileColors @Inject constructor(
    private val albumColors: AlbumColorRepository,
    private val bookCovers: BookCovers,
    @ApplicationScope scope: CoroutineScope,
) {
    private data class Key(val albumId: Long?, val bookId: Long?)

    private val colors = PatientLoader(scope, SystemClock::elapsedRealtime, ::load)

    /** `null` without a cover, or if it isn't there in time; [onLate] is called if it still comes. */
    suspend fun of(playback: TilePlayback, onLate: () -> Unit): Int? =
        colors.get(Key(playback.albumId.takeIf { playback.bookId == null }, playback.bookId), onLate)

    private suspend fun load(key: Key): Int? = when {
        key.bookId != null -> bookCovers.seedColor(key.bookId)
        key.albumId != null -> albumColors.seedColorNow(key.albumId)
        else -> null
    }
}
