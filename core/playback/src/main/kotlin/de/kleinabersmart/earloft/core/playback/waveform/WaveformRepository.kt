package de.kleinabersmart.earloft.core.playback.waveform

import android.content.Context
import android.media.MediaExtractor
import android.net.Uri
import android.os.SystemClock
import android.system.Os
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.SimpleCache
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.repository.PlaybackSourceResolver
import de.kleinabersmart.earloft.core.data.repository.ResolvedPlayback
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.playback.isFullyCached
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.IOException
import javax.inject.Inject

/**
 * Waveforms for the seek bar. A song is decoded once, when its whole audio is on the device: local, downloaded or completely in the
 * stream cache (the next titles of the queue are preloaded there). Afterwards the waveform is stored ([WaveformStore]).
 * Nothing is loaded from a server for it.
 */
@OptIn(UnstableApi::class)
class WaveformRepository internal constructor(
    private val context: Context,
    /** See [PlaybackSourceResolver.candidates]. */
    private val candidatesOf: suspend (songId: Long) -> List<ResolvedPlayback>,
    private val streamCache: () -> Cache,
    private val store: WaveformStore,
    private val decode: suspend (open: MediaExtractor.() -> Unit) -> Waveform?,
) {
    @Inject internal constructor(
        @ApplicationContext context: Context,
        sourceResolver: PlaybackSourceResolver,
        streamCache: Lazy<SimpleCache>,
        store: WaveformStore,
        decoder: WaveformDecoder,
    ) : this(context, sourceResolver::candidates, streamCache::get, store, decoder::decode)

    /** Ends with [WaveformState.Ready] or [WaveformState.Unavailable]; no longer collecting stops the decoding. */
    fun waveform(songId: Long): Flow<WaveformState> = flow {
        val waveform = try {
            val locations = candidatesOf(songId).mapNotNull { playback -> keyOf(playback.location)?.let { it to playback.location } }
            locations.firstNotNullOfOrNull { (key, _) -> store.read(key) }
                ?: locations.firstOrNull { (_, location) -> isOnDevice(location) }?.let { (key, location) ->
                    // Only announced now: a stream that isn't loaded would otherwise show the empty waveform for a moment.
                    emit(WaveformState.Loading)
                    compute(songId, location)?.also { store.write(key, it) }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Song $songId: no waveform", e)
            null
        }
        emit(waveform?.let(WaveformState::Ready) ?: WaveformState.Unavailable)
    }.flowOn(Dispatchers.IO)

    /** What identifies the audio at [location]; a file that was replaced is another one. `null` if the file can't be opened. */
    private fun keyOf(location: PlaybackLocation): String? = when (location) {
        is PlaybackLocation.LocalFile -> fileVersion(location.uri)?.let { "${location.uri}|$it" }
        is PlaybackLocation.Remote -> location.cacheKey
    }

    private fun fileVersion(uri: Uri): String? = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { file ->
            "${file.statSize}|${Os.fstat(file.fileDescriptor).st_mtime}"
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun isOnDevice(location: PlaybackLocation): Boolean = when (location) {
        is PlaybackLocation.LocalFile -> true
        is PlaybackLocation.Remote -> streamCache().isFullyCached(location.cacheKey)
    }

    private suspend fun compute(songId: Long, location: PlaybackLocation): Waveform? {
        val start = SystemClock.elapsedRealtime()
        val waveform = when (location) {
            is PlaybackLocation.LocalFile -> decode { setDataSource(context, location.uri, null) }
            is PlaybackLocation.Remote -> CachedStream(streamCache(), location.uri, location.cacheKey).use { stream ->
                decode { setDataSource(stream) }
            }
        }
        Log.d(TAG, "Song $songId decoded in ${SystemClock.elapsedRealtime() - start} ms")
        return waveform
    }

    private companion object {
        const val TAG = "WaveformRepository"
    }
}
