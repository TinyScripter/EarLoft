package de.kleinabersmart.earloft.core.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.SimpleCache
import dagger.Lazy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Creates the stream cache ([SimpleCache], a singleton) in the background at app start. The [PlaybackService] needs it right
 * away when building the player on the main thread, and creating it reads `cacheDir` from the disk (StrictMode). If the service
 * comes first, it simply creates the cache itself as before.
 */
@OptIn(UnstableApi::class)
class StreamCacheWarmUp @Inject internal constructor(private val streamCache: Lazy<SimpleCache>) {
    suspend fun run() {
        withContext(Dispatchers.IO) { streamCache.get() }
    }
}
