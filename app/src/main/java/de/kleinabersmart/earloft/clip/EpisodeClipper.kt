package de.kleinabersmart.earloft.clip

import android.content.Context
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.network.podcast.PODCAST_USER_AGENT
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cuts a part of an episode into an audio file (AAC in MP4, `.m4a`) with Media3's Transformer, from the downloaded file or straight
 * from the stream: only the part is read (the extractor seeks to its start). Episodes with video keep only the sound.
 */
@Singleton
@OptIn(UnstableApi::class)
class EpisodeClipper @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
) {
    /**
     * Sources for clips and their preview ([ClipPreviewPlayer]): files, `content://` and streams through the shared client (its
     * credentials for protected feeds; past its HTTP cache, which the audio would push the images out of). Seeking in MP3 files
     * without an index estimates the place from the bitrate instead of reading from the beginning.
     */
    val mediaSourceFactory: MediaSource.Factory
        get() = DefaultMediaSourceFactory(
            DefaultDataSource.Factory(
                context,
                OkHttpDataSource.Factory(okHttpClient)
                    .setUserAgent(PODCAST_USER_AGENT)
                    .setCacheControl(CacheControl.Builder().noStore().build()),
            ),
            DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true),
        )

    /**
     * Writes [range] of [sourceUri] to [target]; [onProgress] gets 0…1 while it runs. Cancelling the coroutine stops the export.
     * @throws IOException if the source can't be read or the export fails.
     */
    suspend fun cut(sourceUri: String, range: ClipRange, target: File, onProgress: (Float) -> Unit) = withContext(Dispatchers.Main) {
        val done = CompletableDeferred<Unit>()
        val transformer = Transformer.Builder(context)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setAssetLoaderFactory(
                DefaultAssetLoaderFactory(
                    context,
                    DefaultDecoderFactory.Builder(context).build(),
                    Clock.DEFAULT,
                    mediaSourceFactory,
                    DataSourceBitmapLoader.Builder(context).build(),
                ),
            )
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    done.complete(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    done.completeExceptionally(IOException("Clip export failed", exportException))
                }
            })
            .build()
        val item = MediaItem.Builder()
            .setUri(sourceUri.toUri())
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(range.startMs).setEndPositionMs(range.endMs).build(),
            )
            .build()
        target.parentFile?.mkdirs()
        transformer.start(EditedMediaItem.Builder(item).setRemoveVideo(true).build(), target.path)
        try {
            coroutineScope {
                val progress = launch {
                    val holder = ProgressHolder()
                    while (isActive) {
                        if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
                        delay(PROGRESS_INTERVAL_MS)
                    }
                }
                done.await()
                progress.cancel()
            }
        } finally {
            if (!done.isCompleted) {
                transformer.cancel()
                target.delete()
            }
        }
    }

    private companion object {
        const val PROGRESS_INTERVAL_MS = 200L
    }
}
