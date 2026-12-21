package de.kleinabersmart.earloft.core.download

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import de.kleinabersmart.earloft.core.model.DownloadFailure
import de.kleinabersmart.earloft.core.network.HttpStatusException
import okhttp3.CacheControl
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/** Result of [ResumableTransfer.run]. */
internal sealed interface TransferResult {
    /** The file is complete as `.part`. [mimeType] only if the server reported an audio type. */
    data class Completed(val mimeType: String?) : TransferResult

    /**
     * Failed permanently; the partial file has been discarded. [forbidden]: the server denies access (403). [failure]: the
     * reason for the user.
     */
    data class Failed(val reason: String, val failure: DownloadFailure, val forbidden: Boolean = false) : TransferResult

    /** No longer wanted along the way (download removed); the caller discards the partial file. */
    data object Cancelled : TransferResult

    /** The file doesn't fit, before or during the transfer; the partial file has been discarded. [totalBytes] if known. */
    data class NoSpace(val totalBytes: Long?) : TransferResult
}

/**
 * Downloads a file into its `.part` file and continues where an earlier attempt stopped.
 *
 * Resuming only works with a **fingerprint** of the server file (strong ETag, otherwise Last-Modified) and its total size,
 * which are written next to the partial file on the first attempt. The request carries `Range` and `If-Range`: if the
 * file has changed on the server, it answers with 200 and the whole file, and the old partial file is overwritten.
 * A 206 response whose range doesn't match the partial file would corrupt it and is discarded.
 *
 * Network errors are passed on as [IOException]; the partial file is then kept.
 */
internal class ResumableTransfer(
    private val client: OkHttpClient,
    private val storage: PartFiles,
) {
    suspend fun run(
        url: HttpUrl,
        bookId: Long,
        trackIndex: Int,
        onProgress: suspend (bytesDone: Long, bytesTotal: Long?) -> Unit,
        /** Asked at the pace of the progress; `false` aborts (download removed along the way). */
        stillWanted: suspend () -> Boolean = { true },
        admit: suspend (fileBytes: Long?) -> Boolean = { true },
    ): TransferResult = run(Request.Builder().url(url).build(), bookId, trackIndex, onProgress, stillWanted, admit)

    /**
     * As above; [base] carries its own headers (podcast feeds: User-Agent). [admit] is asked once the server has answered, with
     * the size of the whole file (`null` if unknown; a resumed file's partial part takes room too); `false` ends the transfer as
     * [TransferResult.Cancelled], the partial file stays and the caller decides about it (episodes: the storage limit keeps it).
     * [resumeWithoutSize]: a file whose size the server doesn't say can be resumed too, by its fingerprint alone (episodes: a
     * download the limit stopped along the way continues there).
     */
    suspend fun run(
        base: Request,
        bookId: Long,
        trackIndex: Int,
        onProgress: suspend (bytesDone: Long, bytesTotal: Long?) -> Unit,
        stillWanted: suspend () -> Boolean = { true },
        admit: suspend (fileBytes: Long?) -> Boolean = { true },
        resumeWithoutSize: Boolean = false,
    ): TransferResult {
        // Before the fingerprint: for the very first book on the device (e.g. on the watch) the folder doesn't exist yet.
        onDevice { storage.ensureDirectory() }
        val part = storage.partFileFor(bookId, trackIndex)
        val meta = storage.metaFileFor(bookId, trackIndex)
        val resume = readResume(part, meta, resumeWithoutSize)
        if (resume == null) storage.deletePart(bookId, trackIndex)

        val request = base.newBuilder().apply {
            // Not through the HTTP cache: it wrote a second copy of the whole file next to the partial file while downloading,
            // so a 1 GB book briefly needed 2 GB (found while checking review H4 on the watch).
            cacheControl(NO_STORE)
            if (resume != null) {
                header("Range", "bytes=${resume.offset}-")
                header("If-Range", resume.validator)
            }
        }.build()
        val call = client.newCall(request)
        return call.cancelledWithCoroutine {
            withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    when {
                        response.code == 416 -> {
                            // The partial file no longer matches the server file: start from scratch.
                            storage.deletePart(bookId, trackIndex)
                            throw IOException("Range not satisfiable, starting over")
                        }
                        // Overloaded or rate-limited (a proxy with "everything from one server") is temporary, not a broken file
                        // (review G25); the worker's backoff pauses.
                        // As HttpStatusException, so that a file that gives up after the retries says "server error".
                        response.code in 500..599 || response.code in TRANSIENT_CODES -> throw HttpStatusException(response.code)
                        // 401 is a network error from the caller's point of view: on the watch a new key may come from the phone.
                        response.code == 401 -> throw HttpStatusException(response.code)
                        response.code == 403 -> return@withContext TransferResult.Failed("Not signed in", DownloadFailure.DENIED, forbidden = true)
                        response.code == 404 || response.code == 410 ->
                            return@withContext TransferResult.Failed("HTTP ${response.code}", DownloadFailure.NOT_FOUND)
                        !response.isSuccessful -> return@withContext TransferResult.Failed("HTTP ${response.code}", DownloadFailure.SERVER)
                    }
                    val contentType = response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                    if (contentType.startsWith("text/") || contentType.contains("json") || contentType.contains("xml")) {
                        storage.deletePart(bookId, trackIndex)
                        return@withContext TransferResult.Failed("Not an audio file ($contentType)", DownloadFailure.NOT_AUDIO)
                    }

                    val length = response.body.contentLength().takeIf { it > 0 }
                    val offset: Long
                    val total: Long?
                    if (response.code == 206) {
                        val range = parseContentRange(response.header("Content-Range"))
                        // A host that ignores If-Range would otherwise glue the old start to the end of a replaced file
                        // (review G18): the size and the fingerprint must still be those of the partial file. Without both sizes
                        // to compare, the answer must name the fingerprint itself; one without any says nothing (review7 O10).
                        val sizeChecked = range?.total != null && resume?.total != null
                        if (resume == null || range == null || range.start != resume.offset ||
                            (sizeChecked && range.total != resume.total) || response.contradicts(resume) ||
                            (!sizeChecked && !response.confirms(resume))
                        ) {
                            storage.deletePart(bookId, trackIndex)
                            throw IOException("Unexpected range: ${response.header("Content-Range")}")
                        }
                        offset = resume.offset
                        total = range.total ?: length?.let { offset + it }
                        Log.i(TAG, "Entry $bookId file $trackIndex: resuming at $offset of ${total ?: "?"} bytes")
                    } else {
                        // 200: whole file, either a fresh start or the server has changed the file.
                        // The old partial part belongs to the earlier version: gone before the new fingerprint is noted, or an
                        // [admit] refusal below would leave it next to that fingerprint and the next attempt would append the new
                        // version to the start of the old one (review O9).
                        if (resume != null) storage.deletePart(bookId, trackIndex)
                        offset = 0
                        total = length
                        rememberValidator(response.header("ETag"), response.header("Last-Modified"), total, meta, resumeWithoutSize)
                    }

                    // What Android lets the download use and what the parallel downloads still need (review H7).
                    val missing = total?.let { it - offset }
                    if (!admit(total)) return@withContext TransferResult.Cancelled
                    val key = "${storage.javaClass.simpleName}:$bookId:$trackIndex"
                    if (missing != null && !RunningDownloads.claim(key, missing, storage.allocatableBytes(), FREE_SPACE_RESERVE_BYTES)) {
                        storage.deletePart(bookId, trackIndex)
                        return@withContext TransferResult.NoSpace(total)
                    }
                    val claimingProgress: suspend (Long, Long?) -> Unit = { done, size ->
                        if (size != null) RunningDownloads.update(key, size - done)
                        onProgress(done, size)
                    }
                    val written = try {
                        write(part, response.body.byteStream(), append = offset > 0, offset, total, claimingProgress, stillWanted)
                    } catch (e: IOException) {
                        if (!e.isNoSpace()) throw e
                        // A partial file that can't grow only blocks the storage the next attempt needs (review H26).
                        storage.deletePart(bookId, trackIndex)
                        return@withContext TransferResult.NoSpace(total)
                    } finally {
                        RunningDownloads.release(key)
                    }
                    if (!written) return@withContext TransferResult.Cancelled
                    meta.delete()
                    TransferResult.Completed(contentType.takeIf { it.startsWith("audio/") })
                }
            }
        }
    }

    /** Offset and fingerprint of a usable partial file; `null` if there is none or it can't be resumed. */
    private fun readResume(part: File, meta: File, withoutSize: Boolean): Resume? {
        if (!part.isFile || !meta.isFile) return null
        val lines = runCatching { meta.readLines() }.getOrNull() ?: return null
        val validator = lines.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
        val total = lines.getOrNull(1)?.toLongOrNull()
        if (total == null && !withoutSize) return null
        val offset = part.length()
        // Empty or already as long as the file: nothing to resume from.
        if (offset < 1 || (total != null && offset >= total)) return null
        return Resume(offset, validator, total, isEtag = lines.getOrNull(2)?.let { it == KIND_ETAG })
    }

    /** The 206 response names a different fingerprint than the one the partial file was started with. */
    private fun okhttp3.Response.contradicts(resume: Resume): Boolean {
        val current = fingerprint(resume)
        return current != null && current != resume.validator
    }

    /** The 206 response names the fingerprint the partial file was started with. */
    private fun okhttp3.Response.confirms(resume: Resume): Boolean = fingerprint(resume) == resume.validator

    /** The response's fingerprint of the kind stored for [resume]; `null` if it sends none. */
    private fun okhttp3.Response.fingerprint(resume: Resume): String? {
        // Meta files from before the kind was noted: ETags are quoted.
        val storedIsEtag = resume.isEtag ?: resume.validator.startsWith("\"")
        return if (storedIsEtag) header("ETag")?.takeIf { !it.startsWith("W/") } else header("Last-Modified")
    }

    /**
     * Remembers fingerprint and size; without both the attempt can't be safely resumed later, with [withoutSize] the fingerprint
     * is enough (the size line stays empty).
     */
    private fun rememberValidator(etag: String?, lastModified: String?, total: Long?, meta: File, withoutSize: Boolean) {
        val strongEtag = etag?.takeIf { !it.startsWith("W/") }
        val validator = strongEtag ?: lastModified
        if (validator == null || (total == null && !withoutSize)) {
            meta.delete()
            return
        }
        onDevice { meta.writeText("$validator\n${total ?: ""}\n${if (strongEtag != null) KIND_ETAG else KIND_MODIFIED}\n") }
    }

    private suspend fun write(
        part: File,
        input: InputStream,
        append: Boolean,
        offset: Long,
        total: Long?,
        onProgress: suspend (Long, Long?) -> Unit,
        stillWanted: suspend () -> Boolean,
    ): Boolean {
        onDevice { storage.ensureDirectory() }
        var written = offset
        var lastReport = 0L
        onDevice { FileOutputStream(part, append) }.use { output ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                // After the read, which may have waited long: a cancelled download writes nothing more (review H31).
                currentCoroutineContext().ensureActive()
                onDevice { output.write(buffer, 0, read) }
                written += read
                val now = System.nanoTime()
                if (now - lastReport >= PROGRESS_INTERVAL_NANOS) {
                    lastReport = now
                    if (!stillWanted()) return false
                    onProgress(written, total)
                }
            }
        }
        if (total != null && written != total) throw IOException("Incomplete: $written of $total bytes")
        return true
    }

    /**
     * [isEtag]: whether [validator] is an ETag or a Last-Modified date; `null` in meta files from before it was noted. [total]
     * `null`: the server didn't say the size ([run]'s `resumeWithoutSize`).
     */
    private class Resume(val offset: Long, val validator: String, val total: Long?, val isEtag: Boolean?)

    internal class ContentRange(val start: Long, val total: Long?)

    companion object {
        private const val TAG = "ResumableTransfer"
        private const val BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_INTERVAL_NANOS = 500_000_000L
        private const val FREE_SPACE_RESERVE_BYTES = 100L * 1024 * 1024
        private const val KIND_ETAG = "etag"
        private const val KIND_MODIFIED = "modified"

        /** Request Timeout, Too Early, Too Many Requests: worth another try later. */
        private val TRANSIENT_CODES = setOf(408, 425, 429)

        private val NO_STORE = CacheControl.Builder().noStore().build()

        private val CONTENT_RANGE = Regex("""bytes (\d+)-\d+/(\d+|\*)""")

        /** `bytes 100-999/1000` → start 100, total size 1000 (`*` = unknown). */
        internal fun parseContentRange(header: String?): ContentRange? {
            val match = header?.let { CONTENT_RANGE.matchEntire(it.trim()) } ?: return null
            return ContentRange(match.groupValues[1].toLong(), match.groupValues[2].toLongOrNull())
        }
    }
}
