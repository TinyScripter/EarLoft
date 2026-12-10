package de.kleinabersmart.earloft.core.datasource.tags

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.metadata.flac.PictureFrame
import androidx.media3.extractor.metadata.id3.ApicFrame
import androidx.media3.inspector.MetadataRetriever
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

/** [FileTags] and the length of a file on the network. */
data class RemoteFileTags(val tags: FileTags, val durationMs: Long?)

/**
 * Reads the tags of a file on a server without downloading it (`datasource_webdav_plex.md` 2.4): Media3's extractors fetch the tag
 * block and the first audio frame (and the end of an MP4 whose `moov` is at the back) with range requests. The requests go through
 * the shared [OkHttpClient] and with it through the servers' auth interceptors; Media3's own HTTP stack would sign in nowhere. No
 * stream cache: the beginnings of a whole library would push the songs being played out of it.
 */
@OptIn(UnstableApi::class)
@Singleton
class RemoteTagReader @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val client: OkHttpClient,
) {
    private val mediaSourceFactory by lazy { ProgressiveMediaSource.Factory(OkHttpDataSource.Factory(client)) }

    /** `null` if the file can't be read (no audio, broken, gone, refused, or slower than [TIMEOUT_MS]). */
    suspend fun read(url: HttpUrl): RemoteFileTags? = retrieve(url) { retriever, metadata ->
        val durationUs = retriever.retrieveDurationUs().await()
        RemoteFileTags(FileTags.from(metadata), durationUs.takeIf { it != C.TIME_UNSET && it > 0 }?.let { it / 1000 })
    }

    /** The embedded picture (front cover first), for a file share's album without a picture file next to it. */
    suspend fun readPicture(url: HttpUrl): ByteArray? = retrieve(url) { _, metadata ->
        val pictures = metadata.flatMap { block -> (0 until block.length()).map { block[it] } }
        pictures.filterIsInstance<ApicFrame>().let { frames ->
            (frames.firstOrNull { it.pictureType == FRONT_COVER } ?: frames.firstOrNull())?.pictureData
        } ?: pictures.filterIsInstance<PictureFrame>().let { frames ->
            (frames.firstOrNull { it.pictureType == FRONT_COVER } ?: frames.firstOrNull())?.pictureData
        }
    }

    private suspend fun <T> retrieve(url: HttpUrl, parse: suspend (MetadataRetriever, List<Metadata>) -> T): T? = try {
        withTimeout(TIMEOUT_MS) {
            MetadataRetriever.Builder(context, MediaItem.fromUri(url.toString()))
                .setMediaSourceFactory(mediaSourceFactory)
                .build()
                .use { retriever ->
                    val groups = retriever.retrieveTrackGroups().await()
                    val metadata = (0 until groups.length).mapNotNull { groups[it].takeIf { g -> g.length > 0 }?.getFormat(0)?.metadata }
                    parse(retriever, metadata)
                }
        }
    } catch (e: TimeoutCancellationException) {
        Log.w(TAG, "Tags of ${url.redact()} not read within $TIMEOUT_MS ms")
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Tags of ${url.redact()} unreadable: ${e.message}")
        null
    }

    private companion object {
        const val TAG = "RemoteTagReader"

        /** Per file (`datasource_webdav_plex.md` 3.3): a slow share must not hold up the scan of the others for long. */
        const val TIMEOUT_MS = 20_000L

        /** ID3 `APIC` and FLAC picture type 3. */
        const val FRONT_COVER = 3
    }
}
