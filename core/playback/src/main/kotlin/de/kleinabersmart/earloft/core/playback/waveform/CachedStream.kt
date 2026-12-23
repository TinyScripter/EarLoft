package de.kleinabersmart.earloft.core.playback.waveform

import android.media.MediaDataSource
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata

/**
 * A stream that is completely in the stream cache, for the platform's extractor. Only reads the cache and never loads anything; if a
 * part has been evicted in the meantime, reading fails with an `IOException`.
 */
@OptIn(UnstableApi::class)
internal class CachedStream(cache: Cache, private val uri: Uri, private val cacheKey: String) : MediaDataSource() {
    private val length = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
    private val factory = CacheDataSource.Factory().setCache(cache).setCacheWriteDataSinkFactory(null)

    /** Open at [position]; reading on from there needs no new file access. */
    private var source: DataSource? = null
    private var position = 0L

    override fun getSize(): Long = length

    /** Always fills [buffer] as far as the stream goes: extractors take a short read for the end. */
    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position >= length) return -1
        val source = sourceAt(position)
        var read = 0
        while (read < size) {
            val count = source.read(buffer, offset + read, size - read)
            if (count == C.RESULT_END_OF_INPUT) break
            read += count
            this.position += count
        }
        return if (read == 0) -1 else read
    }

    private fun sourceAt(position: Long): DataSource {
        source?.let { if (this.position == position) return it }
        close()
        val opened = factory.createDataSource()
        // Before opening: a failed one has to be closed too.
        source = opened
        opened.open(DataSpec.Builder().setUri(uri).setKey(cacheKey).setPosition(position).setLength(length - position).build())
        this.position = position
        return opened
    }

    @Synchronized
    override fun close() {
        val opened = source ?: return
        source = null
        opened.close()
    }
}
