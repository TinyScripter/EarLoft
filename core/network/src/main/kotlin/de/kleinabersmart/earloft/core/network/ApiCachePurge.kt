package de.kleinabersmart.earloft.core.network

import androidx.core.content.edit
import android.content.Context
import android.util.Log
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Removes the server API answers that earlier versions wrote to the shared HTTP cache, once (review5 8.16 N1). Since P6 they are
 * no longer stored ([notStored]), but that removes nothing: OkHttp kept reading the old entries, and the Audiobookshelf token of
 * `GET /api/me` stayed on disk in plain text. Covers stay: they are kept there for offline use.
 */
@Singleton
class ApiCachePurge @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: Lazy<OkHttpClient>,
) {
    suspend fun runOnce() = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_DONE, 0) >= VERSION) return@withContext
        val cache = client.get().cache ?: return@withContext
        try {
            val removed = purge(cache)
            if (removed > 0) Log.i(TAG, "Removed $removed API answers from the HTTP cache")
            prefs.edit { putInt(KEY_DONE, VERSION) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Tried again at the next start.
            Log.w(TAG, "HTTP cache not cleaned up", e)
        }
    }

    private companion object {
        const val TAG = "ApiCachePurge"
        const val PREFS = "http_cache"
        const val KEY_DONE = "api_purged"
        const val VERSION = 1
    }
}

/** Removes the entries of [cache] that are API answers ([isApiAnswer]); @return how many. */
internal fun purge(cache: Cache): Int {
    var removed = 0
    val urls = cache.urls()
    while (urls.hasNext()) {
        if (isApiAnswer(urls.next())) {
            urls.remove()
            removed++
        }
    }
    return removed
}

/**
 * Whether [url] is an API call of Subsonic (`/rest/`), Audiobookshelf (`/api/`) or Jellyfin, not a cover or image. An image of
 * some other site matched by mistake only loads again.
 */
internal fun isApiAnswer(url: String): Boolean {
    val path = url.toHttpUrlOrNull()?.encodedPath ?: return false
    if (path.endsWith("/rest/getCoverArt") || "/Images/" in path || path.endsWith("/cover") || path.endsWith("/image")) return false
    return "/rest/" in path || "/api/" in path || JELLYFIN_API.any { it in path }
}

/** Path parts of the Jellyfin calls the app makes (`JellyfinApi`). */
private val JELLYFIN_API = listOf("/Items", "/Users/", "/UserViews", "/UserFavoriteItems", "/UserPlayedItems", "/Playlists", "/Audio/", "/Sessions/", "/System/")
