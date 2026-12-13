package de.kleinabersmart.earloft.core.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import java.util.Locale

/**
 * Whether a stream answer with this `Content-Type` may be audio. Not the answer of a server API: Subsonic reports errors (song
 * not found, wrong account) with status 200 as JSON or XML. Such an answer would otherwise land in the stream cache as the
 * song and fail on every later try; rejected, [SongDataSource] tries the next source instead.
 */
internal fun isPlayableContentType(contentType: String?): Boolean {
    val type = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    return type !in API_ANSWER_TYPES
}

private val API_ANSWER_TYPES = setOf("application/json", "text/xml", "application/xml")

/**
 * Removes the cached stream the song was last opened from ([SourceHealth.openedFrom]) when it can't be read as audio, e.g. a
 * server's error answer cached before [isPlayableContentType] rejected those. Whether there was one; only then does loading
 * the song again make sense. Blocks on file access.
 */
@OptIn(UnstableApi::class)
internal fun Cache.dropUnreadableStream(songId: Long, health: SourceHealth): Boolean {
    val opened = health.openedFrom(songId)?.takeIf { it.location is PlaybackLocation.Remote } ?: return false
    if (getCachedSpans(opened.key).isEmpty()) return false
    removeResource(opened.key)
    return true
}
