package de.kleinabersmart.earloft.core.download

import de.kleinabersmart.earloft.core.model.DownloadFailure
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.isAuthRejection
import kotlinx.coroutines.test.runTest
import kotlin.system.measureTimeMillis
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class ResumableTransferTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var storage: BookStorage
    private lateinit var transfer: ResumableTransfer

    private val audio = ByteArray(300_000) { (it * 31).toByte() }
    private val progress: suspend (Long, Long?) -> Unit = { _, _ -> }

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        storage = BookStorage(tempFolder.newFolder("books"))
        transfer = ResumableTransfer(OkHttpClient(), storage)
    }

    @After
    fun tearDown() = server.close()

    private suspend fun run(onProgress: suspend (Long, Long?) -> Unit = progress) =
        transfer.run(server.url("/file"), bookId = 7, trackIndex = 0, onProgress = onProgress)

    private fun full(bytes: ByteArray = audio, etag: String? = "\"v1\"") = MockResponse.Builder()
        .addHeader("Content-Type", "audio/mp4")
        .apply { if (etag != null) addHeader("ETag", etag) }
        .body(Buffer().write(bytes))
        .build()

    /** The server aborts in the middle of the body although it announced the full length. */
    private fun cutOff() = MockResponse.Builder()
        .addHeader("Content-Type", "audio/mp4")
        .addHeader("ETag", "\"v1\"")
        .body(Buffer().write(audio))
        .onResponseBody(SocketEffect.CloseSocket())
        .build()

    private fun rest(from: Long, etag: String = "\"v1\"") = MockResponse.Builder()
        .code(206)
        .addHeader("Content-Type", "audio/mp4")
        .addHeader("ETag", etag)
        .addHeader("Content-Range", "bytes $from-${audio.size - 1}/${audio.size}")
        .body(Buffer().write(audio.copyOfRange(from.toInt(), audio.size)))
        .build()

    private suspend fun interrupt(): Long {
        server.enqueue(cutOff())
        try {
            run()
            fail("The abort should have thrown an exception")
        } catch (_: IOException) {
            // expected
        }
        return storage.partFileFor(7, 0).length()
    }

    @Test
    fun `a complete download needs no range and leaves no marker behind`() = runTest {
        server.enqueue(full())

        val result = run()

        assertEquals(TransferResult.Completed("audio/mp4"), result)
        assertNull(server.takeRequest().headers["Range"])
        assertArrayEquals(audio, storage.partFileFor(7, 0).readBytes())
        assertFalse(storage.metaFileFor(7, 0).exists())
    }

    @Test
    fun `a download removed on the way stops instead of loading to the end`() = runTest {
        server.enqueue(full())

        val result = transfer.run(server.url("/file"), bookId = 7, trackIndex = 0, onProgress = progress, stillWanted = { false })

        assertEquals(TransferResult.Cancelled, result)
    }

    @Test
    fun `the very first download creates the folder before writing the marker`() = runTest {
        // As on a freshly set up watch: the folder for books doesn't exist yet.
        val fresh = BookStorage(java.io.File(tempFolder.root, "new/books"))
        server.enqueue(full())

        val result = ResumableTransfer(OkHttpClient(), fresh).run(server.url("/file"), bookId = 7, trackIndex = 0, onProgress = progress)

        assertEquals(TransferResult.Completed("audio/mp4"), result)
        assertArrayEquals(audio, fresh.partFileFor(7, 0).readBytes())
    }

    @Test
    fun `an interrupted download continues where the part file ends`() = runTest {
        val have = interrupt()
        assertTrue("Part file must remain and be shorter", have in 1 until audio.size)
        server.takeRequest()
        server.enqueue(rest(have))

        val result = run()

        assertEquals(TransferResult.Completed("audio/mp4"), result)
        server.takeRequest().also {
            assertEquals("bytes=$have-", it.headers["Range"])
            assertEquals("\"v1\"", it.headers["If-Range"])
        }
        assertArrayEquals(audio, storage.partFileFor(7, 0).readBytes())
        assertFalse(storage.metaFileFor(7, 0).exists())
    }

    @Test
    fun `an episode continues with the headers of its request`() = runTest {
        val episodes = EpisodeStorage(tempFolder.newFolder("episodes"))
        val episodeTransfer = ResumableTransfer(OkHttpClient(), episodes)
        val request = okhttp3.Request.Builder().url(server.url("/episode.mp3")).header("User-Agent", "EarLoft").build()
        server.enqueue(cutOff())
        try {
            episodeTransfer.run(request, bookId = 9, trackIndex = 0, onProgress = progress)
            fail("The abort should have thrown an exception")
        } catch (_: IOException) {
            // expected
        }
        val have = episodes.partFileFor(9).length()
        assertTrue(episodes.metaFileFor(9).exists())
        // The partial file of a waiting episode survives the cleanup.
        episodes.deleteOrphans(emptyList(), listOf(9L))
        assertEquals(have, episodes.partFileFor(9).length())
        server.takeRequest()
        server.enqueue(rest(have))

        val result = episodeTransfer.run(request, bookId = 9, trackIndex = 0, onProgress = progress)

        assertEquals(TransferResult.Completed("audio/mp4"), result)
        server.takeRequest().also {
            assertEquals("bytes=$have-", it.headers["Range"])
            assertEquals("EarLoft", it.headers["User-Agent"])
        }
        assertArrayEquals(audio, episodes.partFileFor(9).readBytes())
    }

    @Test
    fun `progress of a resumed download includes what was already loaded`() = runTest {
        val have = interrupt()
        server.enqueue(rest(have))
        var first: Long? = null

        run { done, total ->
            if (first == null) first = done
            assertEquals(audio.size.toLong(), total)
        }

        assertTrue("Progress does not start at 0", first.let { it == null || it >= have })
    }

    @Test
    fun `a changed server file replaces the part file instead of being appended`() = runTest {
        interrupt()
        val changed = ByteArray(250_000) { (it * 7).toByte() }
        // The server doesn't honor If-Range and delivers the new file in full (200).
        server.enqueue(full(changed, etag = "\"v2\""))

        val result = run()

        assertEquals(TransferResult.Completed("audio/mp4"), result)
        assertArrayEquals(changed, storage.partFileFor(7, 0).readBytes())
    }

    @Test
    fun `without a validator an interrupted download starts from scratch`() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "audio/mp4")
                .body(Buffer().write(audio))
                .onResponseBody(SocketEffect.CloseSocket())
                .build(),
        )
        try {
            run()
        } catch (_: IOException) {
        }
        server.takeRequest()
        server.enqueue(full(etag = null))

        run()

        assertNull(server.takeRequest().headers["Range"])
        assertArrayEquals(audio, storage.partFileFor(7, 0).readBytes())
    }

    @Test
    fun `a weak etag is not used to resume`() = runTest {
        server.enqueue(full(etag = "W/\"weak\""))
        run()
        assertFalse(storage.metaFileFor(7, 0).exists())
    }

    @Test
    fun `range not satisfiable discards the part file and the next attempt starts over`() = runTest {
        interrupt()
        server.enqueue(MockResponse.Builder().code(416).build())

        try {
            run()
            fail("416 must trigger a new attempt")
        } catch (_: IOException) {
        }
        assertFalse(storage.partFileFor(7, 0).exists())
        assertFalse(storage.metaFileFor(7, 0).exists())

        server.enqueue(full())
        assertEquals(TransferResult.Completed("audio/mp4"), run())
        assertArrayEquals(audio, storage.partFileFor(7, 0).readBytes())
    }

    @Test
    fun `a 206 for the wrong range is rejected rather than corrupting the file`() = runTest {
        val have = interrupt()
        server.enqueue(rest(have + 1000))

        try {
            run()
            fail("Wrong range must be rejected")
        } catch (_: IOException) {
        }
        assertFalse(storage.partFileFor(7, 0).exists())
    }

    @Test
    fun `a 206 of a replaced file is rejected even when the host ignores If-Range`() = runTest {
        val have = interrupt()
        server.takeRequest()
        // Same start, but a different fingerprint.
        server.enqueue(rest(have, etag = "\"v2\""))
        try {
            run()
            fail("A different file must not be glued to the part file")
        } catch (_: IOException) {
        }
        assertFalse(storage.partFileFor(7, 0).exists())

        // No fingerprint in the answer, but a different total size.
        val again = interrupt()
        server.takeRequest()
        server.enqueue(
            MockResponse.Builder().code(206).addHeader("Content-Type", "audio/mp4")
                .addHeader("Content-Range", "bytes $again-${audio.size}/${audio.size + 1}")
                .body(Buffer().write(ByteArray(audio.size + 1 - again.toInt()))).build(),
        )
        try {
            run()
            fail("A different size must not be glued to the part file")
        } catch (_: IOException) {
        }
        assertFalse(storage.partFileFor(7, 0).exists())
    }

    @Test
    fun `rate limits and timeouts are temporary`() = runTest {
        listOf(408, 425, 429).forEach { code ->
            server.enqueue(MockResponse.Builder().code(code).build())
            try {
                run()
                fail("HTTP $code must be retried later")
            } catch (e: IOException) {
                // Temporary, never a rejected login.
                assertFalse(e.isAuthRejection)
            }
        }
    }

    @Test
    fun `every permanent failure carries its reason`() = runTest {
        listOf(404 to DownloadFailure.NOT_FOUND, 410 to DownloadFailure.NOT_FOUND, 400 to DownloadFailure.SERVER).forEach { (code, failure) ->
            server.enqueue(MockResponse.Builder().code(code).build())
            assertEquals("HTTP $code", failure, (run() as TransferResult.Failed).failure)
        }
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html>").build())
        assertEquals(DownloadFailure.NOT_AUDIO, (run() as TransferResult.Failed).failure)
    }

    @Test
    fun `a server error is retried and reported as one when the retries are used up`() = runTest {
        listOf(503, 429).forEach { code ->
            server.enqueue(MockResponse.Builder().code(code).build())
            try {
                run()
                fail("HTTP $code must be retried later")
            } catch (e: HttpStatusException) {
                assertEquals(code, e.status)
                assertFalse(e.isAuthRejection)
                assertEquals(DownloadFailure.SERVER, DownloadOutcome.Retry(e).failure)
            }
        }
        // Without any answer it is the network; a rejected login stays a login problem.
        assertEquals(DownloadFailure.NETWORK, DownloadOutcome.Retry(IOException("timeout")).failure)
        assertEquals(DownloadFailure.DENIED, DownloadOutcome.Retry(HttpStatusException(401)).failure)
    }

    @Test
    fun `a partial file that cannot be written is a problem of the device, not of the network`() = runTest {
        // A folder where the partial file belongs (not empty, so clearing the old partial file cannot remove it): opening it for
        // writing fails, as on removed or read-only storage.
        storage.partFileFor(7, 0).apply { mkdirs() }.resolve("inside").writeText("x")
        server.enqueue(full())
        try {
            run()
            fail("An unwritable partial file must end the attempt")
        } catch (e: IOException) {
            assertTrue(e is DeviceStorageException)
            assertEquals(DownloadFailure.OTHER, DownloadOutcome.Retry(e).failure)
        }
    }

    @Test
    fun `a connection cut off during the body stays a network problem`() = runTest {
        server.enqueue(cutOff())
        try {
            run()
            fail("A cut-off body must be retried")
        } catch (e: IOException) {
            assertFalse(e is DeviceStorageException)
            assertEquals(DownloadFailure.NETWORK, DownloadOutcome.Retry(e).failure)
        }
    }

    @Test
    fun `a full storage behind a device error is still recognized`() {
        val wrapped = try {
            onDevice { throw IOException("write failed: ENOSPC (No space left on device)") }
        } catch (e: IOException) {
            e
        }
        assertTrue(wrapped is DeviceStorageException)
        assertTrue(wrapped.isNoSpace())
    }

    @Test
    fun `a rejected login is reported as an auth error and a forbidden one fails permanently`() = runTest {
        server.enqueue(MockResponse.Builder().code(401).build())
        try {
            run()
            fail("401 must be reported as an error so the caller can fetch new credentials")
        } catch (e: HttpStatusException) {
            assertTrue(e.isAuthError)
        }

        server.enqueue(MockResponse.Builder().code(403).build())
        assertEquals(TransferResult.Failed("Not signed in", DownloadFailure.DENIED, forbidden = true), run())
    }

    @Test
    fun `non audio answers fail permanently`() = runTest {

        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html>").build())
        assertTrue(run() is TransferResult.Failed)
        assertFalse(storage.partFileFor(7, 0).exists())
    }

    @Test
    fun `the file bypasses the http cache`() = runTest {
        server.enqueue(full())

        run()

        assertEquals("no-store", server.takeRequest().headers["Cache-Control"])
    }

    @Test
    fun `a file that does not fit reports its size instead of failing`() = runTest {
        val tight = TightStorage(storage, free = 1)
        server.enqueue(full())

        val result = ResumableTransfer(OkHttpClient(), tight).run(server.url("/file"), bookId = 7, trackIndex = 0, onProgress = progress)

        assertEquals(TransferResult.NoSpace(audio.size.toLong()), result)
        assertFalse(storage.partFileFor(7, 0).exists())
    }

    @Test
    fun `a refused admission ends the transfer with the whole size and leaves the partial file to the caller`() = runTest {
        val kept = interrupt()
        server.enqueue(rest(kept))
        var asked: Long? = null

        val request = okhttp3.Request.Builder().url(server.url("/file")).build()
        val result = transfer.run(request, bookId = 7, trackIndex = 0, onProgress = progress, admit = { asked = it; false })

        assertEquals(TransferResult.Cancelled, result)
        // The partial file takes room as well (review6 9.19 R16).
        assertEquals(audio.size.toLong(), asked)
        // Episodes keep it when the storage limit refused them, otherwise the downloader deletes it (user, 2026-12-04).
        assertEquals(kept, storage.partFileFor(7, 0).length())
    }

    @Test
    fun `a refused admission of a changed file does not leave the old partial file behind its new fingerprint`() = runTest {
        interrupt()
        server.takeRequest()
        val changed = ByteArray(400_000) { (it * 7).toByte() }
        // The file has changed on the server and has grown beyond what the storage limit lets in.
        server.enqueue(full(changed, etag = "\"v2\""))
        val request = okhttp3.Request.Builder().url(server.url("/file")).build()

        val refused = transfer.run(request, bookId = 7, trackIndex = 0, onProgress = progress, admit = { it == null })

        assertEquals(TransferResult.Cancelled, refused)
        server.takeRequest()
        // The next attempt must not ask for the rest of version 2 behind the start of version 1 (review O9).
        server.enqueue(full(changed, etag = "\"v2\""))
        val result = transfer.run(request, bookId = 7, trackIndex = 0, onProgress = progress)

        assertEquals(TransferResult.Completed("audio/mp4"), result)
        assertNull(server.takeRequest().headers["Range"])
        assertArrayEquals(changed, storage.partFileFor(7, 0).readBytes())
    }

    @Test
    fun `without a size to compare a resumed answer must name the fingerprint of the partial file`() = runTest {
        // A partial episode whose size the server never said: only the fingerprint is known.
        val have = 100_000
        fun startPart() {
            storage.ensureDirectory()
            storage.partFileFor(7, 0).writeBytes(audio.copyOfRange(0, have))
            storage.metaFileFor(7, 0).writeText("\"v1\"\n\netag\n")
        }
        fun restWithout(size: Boolean, etag: String?) = MockResponse.Builder()
            .code(206)
            .addHeader("Content-Type", "audio/mp4")
            .apply { if (etag != null) addHeader("ETag", etag) }
            .addHeader("Content-Range", "bytes $have-${audio.size - 1}/${if (size) audio.size else "*"}")
            .body(Buffer().write(audio.copyOfRange(have, audio.size)))
            .build()
        val request = okhttp3.Request.Builder().url(server.url("/file")).build()
        suspend fun resume() = transfer.run(request, bookId = 7, trackIndex = 0, onProgress = progress, resumeWithoutSize = true)

        // A host that ignores If-Range and sends no fingerprint could be sending the rest of a changed file (review7 O10).
        startPart()
        server.enqueue(restWithout(size = false, etag = null))
        try {
            resume()
            fail("A rest that names no fingerprint must not be appended")
        } catch (_: IOException) {
            // expected
        }
        assertEquals("bytes=$have-", server.takeRequest().headers["Range"])
        assertFalse(storage.partFileFor(7, 0).exists())
        assertFalse(storage.metaFileFor(7, 0).exists())

        // Naming the fingerprint, the rest is appended.
        startPart()
        server.enqueue(restWithout(size = false, etag = "\"v1\""))
        assertEquals(TransferResult.Completed("audio/mp4"), resume())
        server.takeRequest()
        assertArrayEquals(audio, storage.partFileFor(7, 0).readBytes())
    }

    @Test
    fun `a partial file that can no longer be completed is discarded`() = runTest {
        val kept = interrupt()
        assertTrue(kept > 0)
        server.enqueue(rest(kept))

        val tight = TightStorage(storage, free = 1)
        val result = ResumableTransfer(OkHttpClient(), tight).run(server.url("/file"), bookId = 7, trackIndex = 0, onProgress = progress)

        assertEquals(TransferResult.NoSpace(audio.size.toLong()), result)
        assertFalse(storage.partFileFor(7, 0).exists())
        assertFalse(storage.metaFileFor(7, 0).exists())
    }

    /** The real folder, with as little free space as the test wants. */
    private class TightStorage(inner: BookStorage, private val free: Long) : PartFiles by inner {
        override fun freeBytes(): Long = free
        override fun allocatableBytes(): Long = free
    }

    @Test
    fun `a download only starts if it fits after the ones still running`() = runTest {
        val roomy = TightStorage(storage, free = audio.size + 150L * 1024 * 1024)
        // Another download still has to write 100 MB: together with the reserve this one no longer fits.
        assertTrue(RunningDownloads.claim("other", 100L * 1024 * 1024, available = Long.MAX_VALUE, reserve = 0))
        try {
            server.enqueue(full())
            val result = ResumableTransfer(OkHttpClient(), roomy).run(server.url("/file"), bookId = 7, trackIndex = 0, onProgress = progress)
            assertEquals(TransferResult.NoSpace(audio.size.toLong()), result)
        } finally {
            RunningDownloads.release("other")
        }

        server.enqueue(full())
        val result = ResumableTransfer(OkHttpClient(), roomy).run(server.url("/file"), bookId = 7, trackIndex = 0, onProgress = progress)
        assertEquals(TransferResult.Completed("audio/mp4"), result)
    }

    @Test
    fun `content range is parsed`() {
        val range = ResumableTransfer.parseContentRange("bytes 100-999/1000")!!
        assertEquals(100L, range.start)
        assertEquals(1000L, range.total)
        assertNull(ResumableTransfer.parseContentRange("bytes 100-999/*")!!.total)
        assertNull(ResumableTransfer.parseContentRange("nonsense"))
        assertNull(ResumableTransfer.parseContentRange(null))
    }

    @Test
    fun `orphan cleanup keeps part files and their markers`() {
        val keep = storage.fileFor(7, 1, "audio/mp4").apply { writeText("x") }
        storage.ensureDirectory()
        storage.partFileFor(7, 0).writeText("part")
        storage.metaFileFor(7, 0).writeText("\"v1\"\n10\n")
        val orphan = storage.fileFor(9, 0, "audio/mp4").apply { writeText("y") }

        storage.deleteOrphans(listOf(keep.absolutePath))

        assertTrue(keep.exists())
        assertFalse(orphan.exists())
        assertTrue(storage.partFileFor(7, 0).exists())
        assertTrue(storage.metaFileFor(7, 0).exists())
        assertEquals(2, storage.deleteParts())
    }

    @Test
    fun `cancelling ends a transfer that hangs in a read at once and writes nothing more`() = runBlocking {
        // 64 KB, then nothing for a minute: the read blocks.
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "audio/mp4")
                .body(Buffer().write(audio))
                .throttleBody(65_536, 60, TimeUnit.SECONDS)
                .build(),
        )
        var reported = 0L
        val job = launch(Dispatchers.Default) { run(onProgress = { done, _ -> reported = done }) }
        withTimeout(10_000) { while (!storage.partFileFor(7, 0).exists()) delay(20) }
        delay(500)
        val sizeAtCancel = storage.partFileFor(7, 0).length()

        val tookMs = measureTimeMillis { job.cancelAndJoin() }

        assertTrue("took $tookMs ms", tookMs < 5_000)
        assertEquals(sizeAtCancel, storage.partFileFor(7, 0).length())
        assertTrue(reported <= sizeAtCancel)
    }
}
