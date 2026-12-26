package de.kleinabersmart.earloft.core.playback

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.SimpleCache
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import de.kleinabersmart.earloft.core.data.sync.LibraryChangeListener
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Tells the running [PlaybackService] that songs may have disappeared from the library. */
@Singleton
internal class LibraryRemovals @Inject constructor() {
    private val events = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val removals: SharedFlow<Unit> = events.asSharedFlow()

    fun notifyRemoved() {
        events.tryEmit(Unit)
    }
}

/**
 * Whenever another source is switched off (from the IDs of those that are); the first set is only the starting point. Its songs stay in
 * the library, just hidden, so [LibraryRemovals] doesn't report them, but the queue can't play them any more.
 */
internal fun Flow<Set<String>>.switchedOff(): Flow<Unit> = flow {
    var known: Set<String>? = null
    collect { disabled ->
        val before = known
        known = disabled
        if (before != null && (disabled - before).isNotEmpty()) emit(Unit)
    }
}

/**
 * If song sources are gone (server removed, file deleted on the server), the service removes their
 * songs from the queue, and the stream cache frees their space.
 */
@OptIn(UnstableApi::class)
internal class PlaybackLibraryCleaner @Inject constructor(
    private val libraryRepository: LibraryRepository,
    // Lazy: listeners are injected on the main thread (e.g. into the watch's listener service), and creating the cache reads
    // `cacheDir` (StrictMode); it is only needed here, on IO.
    private val streamCache: Lazy<SimpleCache>,
    private val removals: LibraryRemovals,
) : LibraryChangeListener {

    override suspend fun onSongSourcesRemoved() {
        // The queue first, so that the player has ideally already released the cache files.
        removals.notifyRemoved()
        val keys = withContext(Dispatchers.IO) { streamCache.get().keys.toList() }
        val stale = staleStreamCacheKeys(keys) { libraryRepository.existingSourceUids(it) }
        withContext(Dispatchers.IO) {
            stale.forEach { key ->
                runCatching { streamCache.get().removeResource(key) }
                    .onFailure { Log.w(TAG, "Cache for $key not deleted", it) }
            }
        }
        if (stale.isNotEmpty()) Log.i(TAG, "Deleted stream cache of ${stale.size} removed sources")
    }

    private companion object {
        const val TAG = "PlaybackLibraryCleaner"
    }
}

/**
 * The stream cache keys among [keys] whose song source is gone. Only song keys count: books and episodes
 * (`book:…`, [BookMediaItems]) are not songs and stay, and a transcoded stream (`<uid>:<codec>-<kbps>`) stays as long as
 * its source does. Before, one song gone during a sync deleted the cached part of the audiobook just being streamed
 * (review2 J34).
 */
internal suspend fun staleStreamCacheKeys(
    keys: Collection<String>,
    existingSourceUids: suspend (Collection<String>) -> Set<String>,
): List<String> {
    val songKeys = keys.filterNot { it.startsWith(BOOK_CACHE_KEY_PREFIX) }
    if (songKeys.isEmpty()) return emptyList()
    val sources = songKeys.associateWith { key -> listOfNotNull(key, transcodedSource(key)) }
    val existing = existingSourceUids(sources.values.flatten().toSet())
    return songKeys.filterNot { key -> sources.getValue(key).any { it in existing } }
}

internal const val BOOK_CACHE_KEY_PREFIX = "book:"

/** `<uid>:<codec>-<kbps>` (see the data sources' `transcodedPlayback`) → `<uid>`; `null` for any other key. */
private fun transcodedSource(key: String): String? =
    if (TRANSCODE_SUFFIX.containsMatchIn(key)) key.substringBeforeLast(':') else null

private val TRANSCODE_SUFFIX = Regex(":[A-Za-z0-9]+-\\d+$")

@Module
@InstallIn(SingletonComponent::class)
internal interface PlaybackCleanupBindings {
    @Binds
    @IntoSet
    fun bindCleaner(cleaner: PlaybackLibraryCleaner): LibraryChangeListener
}
