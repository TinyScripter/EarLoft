package de.kleinabersmart.earloft.core.playback

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.media3.common.MediaItem
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.repository.PlaybackStateRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/** "Smart shuffle" (Music → Playback): shuffle with [SmartShuffle] instead of plain random. On by default; the watch has no switch. */
@Singleton
class SmartShuffleSettings @Inject constructor(@param:ApplicationContext private val context: Context) {
    val enabled: Flow<Boolean> = context.playbackSettingsDataStore.data.map { it[KEY_ENABLED] ?: true }

    suspend fun setEnabled(enabled: Boolean) {
        context.playbackSettingsDataStore.edit { it[KEY_ENABLED] = enabled }
    }

    private companion object {
        val KEY_ENABLED = booleanPreferencesKey("smart_shuffle")
    }
}

/**
 * Smart shuffle for music queues, answered at once: the player asks on its application thread right after a new queue is set
 * or shuffle is turned on, before anything after the start title loads. That's why the setting and the last plays of the past
 * [SmartShuffle.RECENT_WINDOW_MS] are kept in memory (one row per song played then) and follow every new play.
 */
@Singleton
class SmartShuffler @Inject constructor(
    settings: SmartShuffleSettings,
    playbackStateRepository: PlaybackStateRepository,
    @ApplicationScope scope: CoroutineScope,
) {
    private val enabled: StateFlow<Boolean?> = settings.enabled.stateIn(scope, SharingStarted.Eagerly, null)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val lastPlayed: StateFlow<Map<Long, Long>?> = settings.enabled.distinctUntilChanged()
        .flatMapLatest { on ->
            if (on) playbackStateRepository.observeLastPlayedSince(System.currentTimeMillis() - SmartShuffle.RECENT_WINDOW_MS) else flowOf(null)
        }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** Whether the setting and, if on, the listening history are loaded; before that [order] may give `null` or ignore the history. */
    val isReady: Boolean get() = ready(enabled.value, lastPlayed.value)

    suspend fun awaitReady() {
        combine(enabled, lastPlayed, ::ready).first { it }
    }

    /**
     * The playback order of the music queue [items] as indices, [startIndex] first; `null` with smart shuffle off (or while its
     * setting is not loaded yet): then plain random applies.
     */
    fun order(items: List<MediaItem>, startIndex: Int): IntArray? {
        if (enabled.value != true) return null
        return SmartShuffle.order(candidates(items), startIndex, System.currentTimeMillis())
    }

    /**
     * [limitQueue] for a new music queue of [items]; with [shuffle] and smart shuffle on, recently played titles of a list too long
     * for the queue are less likely chosen. [songId] gives a title's song.
     */
    fun <T> limitedQueue(items: List<T>, startIndex: Int, shuffle: Boolean, songId: (T) -> Long?): LimitedQueue<T> {
        val penalty = songPenalty()?.takeIf { shuffle && items.size > MAX_MUSIC_QUEUE }
        return limitQueue(items, startIndex, shuffle, penalty = penalty?.let { songPenalty -> { item -> songId(item)?.let(songPenalty) ?: 0.0 } })
    }

    /**
     * The start title of "Shuffle" over [items] (not empty): with smart shuffle a recently played one rarely starts
     * ([SmartShuffle.pickStart]), otherwise any. [songId] gives a title's song.
     */
    fun <T> shuffleStart(items: List<T>, songId: (T) -> Long?): Int {
        val penalty = songPenalty() ?: return items.indices.random()
        return SmartShuffle.pickStart(items.size) { index -> songId(items[index])?.let(penalty) ?: 0.0 }
    }

    private fun songPenalty(): ((Long) -> Double)? {
        if (enabled.value != true) return null
        val plays = lastPlayed.value ?: return null
        val now = System.currentTimeMillis()
        return { songId -> SmartShuffle.recencyPenalty(plays[songId], now) }
    }

    /** A line for the log: how the recently played titles of [items] ended up in [order]. */
    fun describe(items: List<MediaItem>, order: IntArray): String =
        SmartShuffle.describe(candidates(items), order, System.currentTimeMillis())

    private fun candidates(items: List<MediaItem>): List<ShuffleCandidate> {
        val plays = lastPlayed.value.orEmpty()
        return items.map { it.toShuffleCandidate(plays) }
    }

    private fun ready(enabled: Boolean?, lastPlayed: Map<Long, Long>?) = enabled == false || (enabled == true && lastPlayed != null)
}

/**
 * The artist is compared by its display name: the queue's items don't carry an artist ID, and the name is what the listener notices.
 * Songs with several artists only count as the same if all of them are.
 */
internal fun MediaItem.toShuffleCandidate(lastPlayed: Map<Long, Long>) = ShuffleCandidate(
    artist = mediaMetadata.artist?.toString()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
    album = mediaMetadata.albumIdExtra,
    lastPlayedAt = songId?.let(lastPlayed::get),
)
