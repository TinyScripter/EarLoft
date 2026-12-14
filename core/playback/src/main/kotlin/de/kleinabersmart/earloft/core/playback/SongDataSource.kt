package de.kleinabersmart.earloft.core.playback

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import de.kleinabersmart.earloft.core.data.repository.PlaybackSourceResolver
import de.kleinabersmart.earloft.core.data.repository.ResolvedPlayback
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.model.AppUris
import de.kleinabersmart.earloft.core.model.ReplayGain
import kotlinx.coroutines.runBlocking
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Opens `earloft://song/<id>` at the best reachable source (concept 6.5/7.2). If opening fails at the
 * start of the file, the next source is tried. In the middle of the file (seek, retry
 * after an abort) it stays with the source that delivered the start – byte positions
 * of different files don't match. If that server moved to an address that doesn't offer the file, the title is loaded anew
 * ([LocationGoneException]).
 *
 * If every try failed and a server didn't answer at all, it may have another address (Plex away from home, concept 16):
 * [recoverAddress] looks for it once and the songs of that server are tried again at the new one.
 *
 * Runs on ExoPlayer's loader thread, so blocking is allowed here.
 */
@OptIn(UnstableApi::class)
internal class SongDataSource(
    private val upstream: DataSource,
    /** See [PlaybackSourceResolver.candidates]. */
    private val candidatesOf: suspend (songId: Long) -> List<ResolvedPlayback>,
    private val health: SourceHealth,
    /** Text of the error message if no source is reachable; Android Auto shows it to the driver. */
    private val unavailableMessage: String = "No playable source",
    /** ReplayGain of the chosen source; reported before the samples are played. */
    private val onResolved: (songId: Long, replayGain: ReplayGain?) -> Unit,
    /** The location that delivered the start (title info). */
    private val onOpened: (songId: Long, playback: ResolvedPlayback) -> Unit = { _, _ -> },
    /** Whether a stream with this cache key is completely in the stream cache, see [preferCachedOriginals]. */
    private val isFullyCached: (cacheKey: String) -> Boolean = { false },
    /** Whether the server [sourceId] now has another address (stored), see `ServerAddressRecovery`. */
    private val recoverAddress: suspend (sourceId: String) -> Boolean = { false },
    /** Opens everything that isn't a song (books, episodes), e.g. without the checks only song streams need. */
    private val passThrough: DataSource = upstream,
) : DataSource {

    /** The source of the current [open]: [upstream] for a song, otherwise [passThrough]. */
    private var current: DataSource = upstream

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
        if (passThrough !== upstream) passThrough.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val songId = AppUris.parseSongId(dataSpec.uri.toString())
        current = if (songId == null) passThrough else upstream
        if (songId == null) return passThrough.open(dataSpec)
        val firstTries = tries(songId, dataSpec)
        if (firstTries.isEmpty()) throw IOException(unavailableMessage)

        val silent = mutableSetOf<String>()
        var lastError: IOException? = null
        for (candidate in firstTries) {
            try {
                return open(songId, candidate, dataSpec)
            } catch (e: IOException) {
                lastError = e
                if (e.isSilentServer() && candidate.location is PlaybackLocation.Remote) candidate.sourceId?.let(silent::add)
            }
        }
        val moved = silent.filter { health.mayRecover(it) && runBlocking { recoverAddress(it) } }
        if (moved.isNotEmpty()) {
            for (candidate in tries(songId, dataSpec).filter { it.sourceId in moved }) {
                try {
                    return open(songId, candidate, dataSpec)
                } catch (e: IOException) {
                    lastError = e
                }
            }
        }
        throw lastError ?: IOException(unavailableMessage)
    }

    /** Locations to try, in order; asked anew after an address changed (the stream URLs contain it). */
    private fun tries(songId: Long, dataSpec: DataSpec): List<ResolvedPlayback> {
        val candidates = health.reachableFirst(runBlocking { candidatesOf(songId) }.preferCachedOriginals(isFullyCached))
        if (candidates.isEmpty() || dataSpec.position == 0L) return candidates
        // Even if the location is no longer among the candidates (e.g. the transcode after switching to Wi-Fi):
        // byte positions of another version don't match.
        val openedFrom = health.openedFrom(songId)
        candidates.firstOrNull { it.key == openedFrom?.key }?.let { return listOf(it) }
        if (openedFrom != null && openedFrom.serverMovedAway(candidates)) {
            Log.i(TAG, "Song $songId: ${openedFrom.key} is not offered at the server's new address, loading the title anew")
            throw LocationGoneException(songId)
        }
        return listOf(openedFrom ?: candidates.first())
    }

    private fun open(songId: Long, candidate: ResolvedPlayback, dataSpec: DataSpec): Long {
        try {
            val length = upstream.open(candidate.applyTo(dataSpec))
            health.succeeded(candidate.sourceId)
            health.rememberOpened(songId, candidate)
            onResolved(songId, candidate.replayGain)
            if (dataSpec.position == 0L) onOpened(songId, candidate)
            return length
        } catch (e: IOException) {
            Log.w(TAG, "Song $songId: ${candidate.key} unreachable", e)
            val _ = runCatching { upstream.close() }
            health.failed(candidate.sourceId)
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current.read(buffer, offset, length)

    override fun getUri(): Uri? = current.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current.responseHeaders

    override fun close() = current.close()

    /** [upstream] opens songs, [passThrough] everything else (`null`: [upstream] as well). */
    class Factory(
        private val upstream: DataSource.Factory,
        private val sourceResolver: PlaybackSourceResolver,
        private val health: SourceHealth,
        private val unavailableMessage: String,
        private val onResolved: (songId: Long, replayGain: ReplayGain?) -> Unit,
        private val onOpened: (songId: Long, playback: ResolvedPlayback) -> Unit = { _, _ -> },
        private val isFullyCached: (cacheKey: String) -> Boolean = { false },
        private val recoverAddress: suspend (sourceId: String) -> Boolean = { false },
        private val passThrough: DataSource.Factory? = null,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            val songs = upstream.createDataSource()
            return SongDataSource(
                songs,
                sourceResolver::candidates,
                health,
                unavailableMessage,
                onResolved,
                onOpened,
                isFullyCached,
                recoverAddress,
                passThrough?.createDataSource() ?: songs,
            )
        }
    }

    private companion object {
        const val TAG = "SongDataSource"
    }
}

/**
 * Over mobile data (transcoded candidates present): an original that is already completely in the stream cache costs nothing and
 * sounds better – it moves ahead of the transcodes. Local files and downloads before it stay where they are.
 */
internal fun List<ResolvedPlayback>.preferCachedOriginals(isFullyCached: (cacheKey: String) -> Boolean): List<ResolvedPlayback> {
    val firstTranscoded = indexOfFirst { it.transcodedTo != null }
    if (firstTranscoded < 0) return this
    val rest = drop(firstTranscoded)
    val cached = rest.filter { it.transcodedTo == null && (it.location as? PlaybackLocation.Remote)?.cacheKey?.let(isFullyCached) == true }
    if (cached.isEmpty()) return this
    return take(firstTranscoded) + cached + rest.filterNot { it in cached }
}

/**
 * The server didn't answer at all (no connection, unknown host, timeout) – unlike an HTTP error, which comes from a server that
 * answered. Only then may it have moved to another address.
 */
@OptIn(UnstableApi::class)
internal fun IOException.isSilentServer(): Boolean = when (this) {
    is HttpDataSource.InvalidResponseCodeException,
    is HttpDataSource.InvalidContentTypeException,
    is HttpDataSource.CleartextNotPermittedException,
    -> false
    is HttpDataSource.HttpDataSourceException -> true
    else -> false
}

/**
 * Whether the server of this stream now answers at another address and offers it there no more (Plex: home address → relay, which
 * passes only transcoded streams, concept 16): its other candidates point to another host. The location that delivered the start
 * doesn't answer anymore, and the byte positions of another version don't match. Not for two versions on the same host (the transcode
 * after switching to Wi-Fi): there the old one still answers.
 */
internal fun ResolvedPlayback.serverMovedAway(candidates: List<ResolvedPlayback>): Boolean {
    val authority = (location as? PlaybackLocation.Remote)?.uri?.authority ?: return false
    return candidates.any { other ->
        other.sourceId == sourceId && (other.location as? PlaybackLocation.Remote)?.uri?.authority?.let { it != authority } == true
    }
}

/**
 * The title can't go on from the location that delivered its start ([serverMovedAway]). A [FileNotFoundException] so that ExoPlayer
 * doesn't retry the dead address (each try waits for the timeout) but reports the error at once: `SourceErrorRecovery` loads the title
 * anew from the current position – a version with a known length continues there, a transcode without one (Plex) from the start.
 */
internal class LocationGoneException(songId: Long) :
    FileNotFoundException("Song $songId: the server moved and no longer offers the version that delivered the start")

/** Identifier of a location – for streams the cache key (`sourceUid`), otherwise the URI. */
internal val ResolvedPlayback.key: String
    get() = when (val location = location) {
        is PlaybackLocation.LocalFile -> location.uri.toString()
        is PlaybackLocation.Remote -> location.cacheKey
    }

@OptIn(UnstableApi::class)
private fun ResolvedPlayback.applyTo(dataSpec: DataSpec): DataSpec = when (val location = location) {
    is PlaybackLocation.LocalFile -> dataSpec.withUri(location.uri)
    is PlaybackLocation.Remote -> dataSpec.buildUpon().setUri(location.uri).setKey(location.cacheKey).build()
}

/**
 * Remembers which sources were just unreachable, so that not every following title first
 * runs into the same timeout, and from which location a song was last opened.
 */
internal class SourceHealth(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val openedFrom = ConcurrentHashMap<Long, ResolvedPlayback>()
    private val recoveredAt = ConcurrentHashMap<String, Long>()

    fun failed(sourceId: String?) {
        if (sourceId != null) failedAt[sourceId] = clock()
    }

    fun succeeded(sourceId: String?) {
        if (sourceId != null) failedAt.remove(sourceId)
    }

    /** Stable: the order stays, only recently failed sources move to the back. */
    fun reachableFirst(candidates: List<ResolvedPlayback>): List<ResolvedPlayback> {
        val now = clock()
        return candidates.sortedBy { candidate ->
            candidate.sourceId?.let { failedAt[it] }?.let { now - it < RETRY_AFTER_MS } == true
        }
    }

    fun rememberOpened(songId: Long, playback: ResolvedPlayback) {
        openedFrom[songId] = playback
    }

    fun openedFrom(songId: Long): ResolvedPlayback? = openedFrom[songId]

    /**
     * Whether a new address may be looked for: at most once per [RETRY_AFTER_MS] and server, so that not every following title
     * waits for plex.tv again while the server stays unreachable.
     */
    fun mayRecover(sourceId: String): Boolean {
        val now = clock()
        var allowed = false
        recoveredAt.compute(sourceId) { _, last ->
            if (last == null || now - last >= RETRY_AFTER_MS) {
                allowed = true
                now
            } else {
                last
            }
        }
        return allowed
    }

    private companion object {
        const val RETRY_AFTER_MS = 2 * 60 * 1000L
    }
}
