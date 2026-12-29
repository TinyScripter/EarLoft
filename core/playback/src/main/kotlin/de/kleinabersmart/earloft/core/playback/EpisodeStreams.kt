package de.kleinabersmart.earloft.core.playback

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import java.io.FileNotFoundException
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The versions of streamed podcast episodes (concept 12.4 "one version per stream"). Some servers put advertising into the file for
 * each request: the address in the feed then leads to another file after a few days or in another network. Byte positions of two
 * versions don't match, so parts of both must not be mixed, neither while playing nor in the stream cache.
 *
 * Each version has its own cache key, and an episode stays with its version: later requests go to the address the feed's one led to.
 * Both survive the app, because [CacheDataSource] stores address and length with the cached content.
 */
@OptIn(UnstableApi::class)
internal class EpisodeStreams(private val cache: Cache) {

    /** [address]: where the feed's address led to (`null`: not asked yet, or it is the feed's); [totalBytes]: `null` if unknown. */
    data class Version(val episodeKey: String, val key: String, val address: Uri? = null, val totalBytes: Long? = null)

    private val current = ConcurrentHashMap<String, Version>()

    /** The version [episodeKey] stays with; the cached one after an app start, otherwise a new one. */
    @Synchronized
    fun versionOf(episodeKey: String): Version = current[episodeKey]
        ?: (cached(episodeKey) ?: startNew(episodeKey)).also { current[episodeKey] = it }

    /** The version with the cache key [key]; `null` for everything that isn't an episode or no longer applies. */
    fun byKey(key: String): Version? = current[key.substringBeforeLast(VERSION_MARK)]?.takeIf { it.key == key }

    @Synchronized
    fun update(version: Version) {
        if (byKey(version.key) != null) current[version.episodeKey] = version
    }

    /** The server no longer offers [version]: the next [versionOf] starts a new one, without its cached parts. */
    @Synchronized
    fun drop(version: Version) {
        if (byKey(version.key) != null) current[version.episodeKey] = startNew(version.episodeKey)
    }

    private fun cached(episodeKey: String): Version? = cache.keys
        .filter { it.startsWith(episodeKey + VERSION_MARK) }
        .maxByOrNull { cache.getCachedBytes(it, 0, C.LENGTH_UNSET.toLong()) }
        ?.let { key ->
            val stored = cache.getContentMetadata(key)
            Version(
                episodeKey, key, ContentMetadata.getRedirectedUri(stored),
                ContentMetadata.getContentLength(stored).takeIf { it != C.LENGTH_UNSET.toLong() },
            )
        }

    /** Also removes what was cached before the versions were told apart (under the key of a book). */
    private fun startNew(episodeKey: String): Version {
        val unversioned = BOOK_CACHE_KEY_PREFIX + episodeKey.removePrefix(EPISODE_CACHE_KEY_PREFIX)
        cache.keys.filter { it == unversioned || it.startsWith(episodeKey + VERSION_MARK) }.forEach { key ->
            runCatching { cache.removeResource(key) }.onFailure { Log.w(TAG, "Cache of an old version not deleted", it) }
        }
        return Version(episodeKey, episodeKey + VERSION_MARK + UUID.randomUUID())
    }

    private companion object {
        const val VERSION_MARK = "#version="
        const val TAG = "EpisodeStreams"
    }
}

/**
 * Opens episodes (by the prefix [EPISODE_CACHE_KEY_PREFIX] of their cache key) through the cache under the key of their version, see
 * [EpisodeStreams]; everything else unchanged. [cached] reads the network through a [PinnedStreamSource].
 */
@OptIn(UnstableApi::class)
internal class EpisodeStreamSource(private val streams: EpisodeStreams, private val cached: DataSource) : DataSource by cached {

    override fun open(dataSpec: DataSpec): Long {
        val episodeKey = dataSpec.key?.takeIf { it.startsWith(EPISODE_CACHE_KEY_PREFIX) } ?: return cached.open(dataSpec)
        return try {
            cached.open(dataSpec.withKey(streams.versionOf(episodeKey).key))
        } catch (e: StreamVersionChangedException) {
            // At the start nothing of the old version has been used yet, so the new one can simply take its place.
            if (dataSpec.position != 0L) throw e
            val _ = runCatching { cached.close() }
            cached.open(dataSpec.withKey(streams.versionOf(episodeKey).key))
        }
    }

    // Default methods of the Java interface are not delegated.
    override fun getResponseHeaders(): Map<String, List<String>> = cached.responseHeaders

    private fun DataSpec.withKey(key: String) = buildUpon().setKey(key).build()

    class Factory(private val streams: EpisodeStreams, private val cached: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = EpisodeStreamSource(streams, cached.createDataSource())
    }
}

/**
 * The network below the cache: asks for an episode's version where it was found the first time. If that address is gone, the feed's one
 * may still lead to the same file; its length tells. Two versions of the same length can't be told apart, but then the inserted
 * advertising is as long as before, and the positions match.
 *
 * @throws StreamVersionChangedException if the server now offers another version
 */
@OptIn(UnstableApi::class)
internal class PinnedStreamSource(private val streams: EpisodeStreams, private val network: DataSource) : DataSource by network {

    override fun open(dataSpec: DataSpec): Long {
        val version = dataSpec.key?.let(streams::byKey) ?: return network.open(dataSpec)
        val pinned = version.address?.takeIf { it != dataSpec.uri }
        val length = if (pinned == null) {
            openFromFeed(version, dataSpec)
        } else {
            try {
                network.open(dataSpec.withUri(pinned))
            } catch (e: HttpDataSource.HttpDataSourceException) {
                if (!e.isAddressGone()) throw e
                Log.i(TAG, "The address of the stream is gone, asking the feed's one: ${e.message}")
                val _ = runCatching { network.close() }
                openFromFeed(version, dataSpec)
            }
        }
        val total = totalBytes(dataSpec, length)
        if (version.totalBytes != null && total != null && total != version.totalBytes) changed(version, null)
        streams.update(version.copy(address = network.uri, totalBytes = total ?: version.totalBytes))
        return length
    }

    private fun openFromFeed(version: EpisodeStreams.Version, dataSpec: DataSpec): Long = try {
        network.open(dataSpec)
    } catch (e: HttpDataSource.InvalidResponseCodeException) {
        // The position lies beyond the end of the file offered now.
        if (e.responseCode == HTTP_RANGE_NOT_SATISFIABLE && version.totalBytes != null && dataSpec.position < version.totalBytes) changed(version, e)
        throw e
    }

    private fun changed(version: EpisodeStreams.Version, cause: Throwable?): Nothing {
        val _ = runCatching { network.close() }
        streams.drop(version)
        throw StreamVersionChangedException(cause)
    }

    /** Length of the whole file, `null` if the server doesn't tell. */
    private fun totalBytes(dataSpec: DataSpec, length: Long): Long? =
        network.responseHeaders.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
            ?.value?.firstOrNull()?.substringAfterLast('/')?.trim()?.toLongOrNull()
            ?: (dataSpec.position + length).takeIf { dataSpec.length == C.LENGTH_UNSET.toLong() && length != C.LENGTH_UNSET.toLong() }

    // Default methods of the Java interface are not delegated.
    override fun getResponseHeaders(): Map<String, List<String>> = network.responseHeaders

    class Factory(private val streams: EpisodeStreams, private val network: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = PinnedStreamSource(streams, network.createDataSource())
    }

    private companion object {
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        const val TAG = "PinnedStreamSource"
    }
}

/**
 * The server offers another version of the episode than the one playing. A [FileNotFoundException] so that ExoPlayer doesn't retry in the
 * middle of the file but reports the error once its buffer is used up: `SourceErrorRecovery` then loads the episode anew from the
 * current position, and with the chapters of the new version the position is corrected (`BookPlaybackListener.onTracksChanged`).
 */
internal class StreamVersionChangedException(cause: Throwable?) : FileNotFoundException("The server offers another version of the episode") {
    init {
        if (cause != null) initCause(cause)
    }
}

/** Refused (expired signature, deleted) or the host no longer exists; a server that fails otherwise may be back with the next try. */
@OptIn(UnstableApi::class)
private fun HttpDataSource.HttpDataSourceException.isAddressGone(): Boolean =
    if (this is HttpDataSource.InvalidResponseCodeException) responseCode in 400..499 else cause is UnknownHostException

/** Cache keys of episodes; books keep one file under one address. Within [BOOK_CACHE_KEY_PREFIX] because of [staleStreamCacheKeys]. */
internal const val EPISODE_CACHE_KEY_PREFIX = "${BOOK_CACHE_KEY_PREFIX}episode:"
