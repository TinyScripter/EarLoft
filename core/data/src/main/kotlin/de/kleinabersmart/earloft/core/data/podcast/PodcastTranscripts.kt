package de.kleinabersmart.earloft.core.data.podcast

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.model.Transcript
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import de.kleinabersmart.earloft.core.network.podcast.TranscriptFormat
import de.kleinabersmart.earloft.core.network.podcast.parseTranscript
import de.kleinabersmart.earloft.core.network.podcast.transcriptFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Result of [PodcastTranscripts.transcript]. */
sealed interface TranscriptResult {
    /** The episode has no (readable) transcript. */
    data object None : TranscriptResult

    /** There is one, but it could not be loaded (offline, server error, unreadable). */
    data object Unavailable : TranscriptResult

    data class Ready(val transcript: Transcript) : TranscriptResult
}

/**
 * Episode transcripts (`podcast:transcript`, concept 12.5 "Transcripts"). They are loaded on first display and right
 * after an episode is downloaded; the text then lives in the device cache (one file per URL), so it is available offline
 * too. Publishers correct transcripts after the release (speaker names instead of "Track 1"), and the URL stays the same,
 * so the cached copy of a recent episode is checked again once it is a day old. Nothing is generated (no speech recognition).
 */
@Singleton
class PodcastTranscripts @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bookDao: BookDao,
    private val api: PodcastFeedApi,
) {
    /**
     * The transcript of an episode. A cached copy comes at once; if it is stale ([isStale]), it is fetched again afterwards
     * and, if it changed, follows as a second result. Without a connection the cached copy stays.
     */
    fun transcript(bookId: Long): Flow<TranscriptResult> = flow {
        val book = bookDao.book(bookId) ?: return@flow emit(TranscriptResult.None)
        val url = book.transcriptUrl ?: return@flow emit(TranscriptResult.None)
        val declared = transcriptFormat(book.transcriptType, url)
        cached(url)?.let { cached ->
            val result = parse(cached.text, declared)
            if (result is TranscriptResult.Ready) {
                emit(result)
                if (isStale(book, cached)) refresh(book, url, declared, cached.text)?.let { emit(it) }
                return@flow
            }
            // The cache only holds readable content; whatever can't be read (anymore) is dropped and loaded again.
            drop(url)
        }
        emit(fetch(book, url, declared))
    }

    private suspend fun fetch(book: BookEntity, url: String, declared: TranscriptFormat?): TranscriptResult {
        val text = try {
            api.transcript(url).text
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Transcript of ${book.title} not available", e)
            return TranscriptResult.Unavailable
        }
        // Parse first, then store: otherwise a broken transcript would stay in the cache, and "Try again" would read it again.
        return parse(text, declared).also { if (it is TranscriptResult.Ready) store(url, text) }
    }

    /**
     * After an episode is downloaded: fetch the transcript too, so it is available offline; a stale cached copy
     * ([isStale]) is checked again. Errors are non-critical.
     */
    suspend fun prefetch(bookId: Long) {
        val book = bookDao.book(bookId) ?: return
        val url = book.transcriptUrl ?: return
        val declared = transcriptFormat(book.transcriptType, url)
        val cached = cached(url)
        if (cached != null) {
            if (isStale(book, cached)) refresh(book, url, declared, cached.text)
            return
        }
        try {
            val text = api.transcript(url).text
            if (parse(text, declared) is TranscriptResult.Ready) store(url, text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.i(TAG, "Transcript not prefetched: ${e.message}")
        }
    }

    /**
     * A cached copy is checked again once it is [REFRESH_AFTER_MS] old, as long as the episode was published within the
     * last [RECENT_EPISODE_MS]: corrections come in the days after the release. The server can't be asked whether the file
     * changed (no `ETag` or `Last-Modified` at Podlove), so the whole file is loaded again.
     */
    private fun isStale(book: BookEntity, cached: Cached): Boolean {
        val now = System.currentTimeMillis()
        return now - cached.storedAt >= REFRESH_AFTER_MS && now - book.addedAt <= RECENT_EPISODE_MS
    }

    /**
     * Loads a stale transcript again. Returns the new one if it changed and is readable; otherwise `null`, and the cached
     * copy counts as checked for another [REFRESH_AFTER_MS] (also when the new one is unreadable, so it isn't loaded on
     * every display). Without a connection or with a server error (5xx) the copy stays stale and is checked at the next display;
     * a client error (4xx: file removed, access denied) won't go away by itself, so it counts as checked as well.
     */
    private suspend fun refresh(book: BookEntity, url: String, declared: TranscriptFormat?, old: String): TranscriptResult? {
        val text = try {
            api.transcript(url).text
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpStatusException) {
            Log.i(TAG, "Transcript of ${book.title} not checked: ${e.message}")
            if (e.status in 400..499) touch(url)
            return null
        } catch (e: IOException) {
            Log.i(TAG, "Transcript of ${book.title} not checked: ${e.message}")
            return null
        }
        if (text != old) {
            val result = parse(text, declared)
            if (result is TranscriptResult.Ready) {
                Log.i(TAG, "Transcript of ${book.title} changed on the server")
                store(url, text)
                return result
            }
        }
        touch(url)
        return null
    }

    private suspend fun parse(text: String, declared: TranscriptFormat?): TranscriptResult = withContext(Dispatchers.Default) {
        try {
            val transcript = parseTranscript(text, declared)
            if (transcript.segments.isEmpty()) TranscriptResult.None else TranscriptResult.Ready(transcript)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Transcript unreadable", e)
            TranscriptResult.Unavailable
        } catch (e: RuntimeException) {
            // Content of a stranger must never crash the app (review6 X11: a time of "NaN:NaN").
            Log.w(TAG, "Transcript unreadable", e)
            TranscriptResult.Unavailable
        }
    }

    /** Text of a cached transcript and when it was stored or last checked. */
    private class Cached(val text: String, val storedAt: Long)

    private suspend fun cached(url: String): Cached? = withContext(Dispatchers.IO) {
        fileFor(url).takeIf { it.isFile }?.let { Cached(it.readText(), it.lastModified()) }
    }

    private suspend fun touch(url: String) = withContext(Dispatchers.IO) {
        fileFor(url).setLastModified(System.currentTimeMillis())
    }

    /** A full storage only costs the offline copy: the transcript is shown anyway (review6 X11). */
    private suspend fun store(url: String, text: String) = withContext(Dispatchers.IO) {
        val file = fileFor(url)
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            file.parentFile?.mkdirs()
            // Write completely first, then rename: an aborted write doesn't leave a half transcript behind.
            temp.writeText(text)
            if (!temp.renameTo(file)) temp.delete()
        } catch (e: IOException) {
            Log.w(TAG, "Transcript not stored: ${e.message}")
            temp.delete()
        }
    }

    private suspend fun drop(url: String) = withContext(Dispatchers.IO) { fileFor(url).delete() }

    private fun fileFor(url: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, DIR), hash.take(32))
    }

    private companion object {
        const val TAG = "PodcastTranscripts"
        const val DIR = "transcripts"
        const val REFRESH_AFTER_MS = 24 * 60 * 60 * 1000L
        const val RECENT_EPISODE_MS = 30 * 24 * 60 * 60 * 1000L
    }
}
