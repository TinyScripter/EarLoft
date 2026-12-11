package de.kleinabersmart.earloft.core.datasource.tags

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.metadata.flac.PictureFrame
import androidx.media3.extractor.metadata.id3.ApicFrame
import androidx.media3.inspector.MetadataRetriever
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.datasource.local.SpokenTags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** [FileTags] and the length of a file on the network; [spoken]: what an audiobook file says about itself (chapters, series …). */
data class RemoteFileTags(val tags: FileTags, val durationMs: Long?, val spoken: SpokenTags = SpokenTags())

/** What reading a file's tags during a scan gave ([RemoteTagReader.readForScan]). */
sealed interface TagRead {
    data class Read(val result: RemoteFileTags) : TagRead

    /** No audio the extractors understand, or the file is gone or refused (404, 403, 410): its name has to do. */
    data object Unreadable : TagRead

    /**
     * The way to the file failed, not the file: no connection, a timeout, a server error, credentials refused. Trying again later may
     * work, so the scan must not store the file as if it had no tags.
     */
    data object Failed : TagRead
}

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
    suspend fun read(url: HttpUrl): RemoteFileTags? = (readForScan(url) as? TagRead.Read)?.result

    /** Like [read], but tells a file that can't be read from a way to it that failed ([TagRead.Failed]). */
    suspend fun readForScan(url: HttpUrl): TagRead = when (
        val attempt = retrieve(url) { retriever, metadata ->
            val durationUs = retriever.retrieveDurationUs().await()
            RemoteFileTags(
                FileTags.from(metadata),
                durationUs.takeIf { it != C.TIME_UNSET && it > 0 }?.let { it / 1000 },
                SpokenTags.from(metadata),
            )
        }
    ) {
        is Attempt.Done -> TagRead.Read(attempt.value)
        is Attempt.Error -> if (attempt.transient) TagRead.Failed else TagRead.Unreadable
    }

    /** The embedded picture (front cover first), for a file share's album without a picture file next to it. */
    suspend fun readPicture(url: HttpUrl): ByteArray? = when (val attempt = retrieve(url) { _, metadata -> picture(metadata) }) {
        is Attempt.Done -> attempt.value
        is Attempt.Error -> null
    }

    private fun picture(metadata: List<Metadata>): ByteArray? {
        val pictures = metadata.flatMap { block -> (0 until block.length()).map { block[it] } }
        return pictures.filterIsInstance<ApicFrame>().let { frames ->
            (frames.firstOrNull { it.pictureType == FRONT_COVER } ?: frames.firstOrNull())?.pictureData
        } ?: pictures.filterIsInstance<PictureFrame>().let { frames ->
            (frames.firstOrNull { it.pictureType == FRONT_COVER } ?: frames.firstOrNull())?.pictureData
        }
    }

    private sealed interface Attempt<out T> {
        class Done<T>(val value: T) : Attempt<T>
        class Error(val transient: Boolean) : Attempt<Nothing>
    }

    private suspend fun <T> retrieve(url: HttpUrl, parse: suspend (MetadataRetriever, List<Metadata>) -> T): Attempt<T> = try {
        withTimeout(TIMEOUT_MS) {
            MetadataRetriever.Builder(context, MediaItem.fromUri(url.toString()))
                .setMediaSourceFactory(mediaSourceFactory)
                .build()
                .use { retriever ->
                    val groups = retriever.retrieveTrackGroups().await()
                    val metadata = (0 until groups.length).mapNotNull { groups[it].takeIf { g -> g.length > 0 }?.getFormat(0)?.metadata }
                    Attempt.Done(parse(retriever, metadata))
                }
        }
    } catch (e: TimeoutCancellationException) {
        // A NAS waking its disks up answers late; that says nothing about the file.
        Log.w(TAG, "Tags of ${url.redact()} not read within $TIMEOUT_MS ms")
        Attempt.Error(transient = true)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val transient = isTransient(e)
        Log.w(TAG, "Tags of ${url.redact()} ${if (transient) "not reachable" else "unreadable"}: ${e.javaClass.simpleName} ${e.message}")
        Attempt.Error(transient)
    }

    private companion object {
        const val TAG = "RemoteTagReader"

        /** Answers that say something about the file itself: it is gone or may not be read. */
        val FILE_CODES = setOf(403, 404, 410, 416)

        /**
         * Content the extractors don't understand and answers about the file count as the file's fault; any other I/O error (no
         * connection, reset, 401, 5xx) as the way's. Media3 may wrap the cause, so the whole chain is looked at.
         */
        fun isTransient(e: Throwable): Boolean {
            val chain = generateSequence(e) { it.cause }.take(MAX_CAUSES).toList()
            chain.firstOrNull { it is ParserException || it is HttpDataSource.InvalidResponseCodeException }?.let { cause ->
                return cause is HttpDataSource.InvalidResponseCodeException && cause.responseCode !in FILE_CODES
            }
            return chain.any { it is IOException }
        }

        const val MAX_CAUSES = 10

        /** Per file (`datasource_webdav_plex.md` 3.3): a slow share must not hold up the scan of the others for long. */
        const val TIMEOUT_MS = 20_000L

        /** ID3 `APIC` and FLAC picture type 3. */
        const val FRONT_COVER = 3
    }
}
