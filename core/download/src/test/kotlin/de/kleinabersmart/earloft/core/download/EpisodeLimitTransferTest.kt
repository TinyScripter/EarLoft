package de.kleinabersmart.earloft.core.download

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.TrackDownload
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The storage limit together with a real transfer, wired as the episode worker does (`EpisodeDownloadEdgesImpl`): asked before
 * and after the server's answer, told of the progress, and the transfer stopping once the episode is no longer running
 * (review6 9.19 R16).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class EpisodeLimitTransferTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
    private val dao = db.podcastDao()
    private val storage = EpisodeStorage(File(context.cacheDir, "limit-transfer").apply { deleteRecursively() })
    private lateinit var server: MockWebServer

    private val limit = EpisodeStorageLimit(
        dao,
        limitBytes = { LIMIT },
        loadedBookId = { null },
        remove = {},
        partBytes = { storage.partFileFor(it).length() },
    )

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.close()
        db.close()
    }

    @Test
    fun `an automatic download without a size stops once it outgrows the limit`() = runBlocking {
        episode(TrackDownload.DONE, size = 600_000)
        val chunked = episode(TrackDownload.QUEUED)
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "audio/mpeg")
                // No Content-Length: the size shows only while it is written.
                .chunkedBody(Buffer().write(ByteArray(2_000_000)), 16_384)
                .throttleBody(200_000, 250, TimeUnit.MILLISECONDS)
                .build(),
        )

        val outcome = download(chunked)

        assertEquals(TransferResult.Cancelled, outcome)
        assertEquals(TrackDownload.NONE, dao.trackOf(chunked)?.downloadState)
        // It stopped near the limit (checked at the pace of the progress, every half second) instead of loading all 2 MB; the
        // partial file stays for the next attempt.
        val written = storage.partFileFor(chunked).length()
        assertTrue("written $written", written in 400_001 until 2_000_000)
    }

    @Test
    fun `a download the limit stopped keeps its partial file and continues there once there is room`() = runBlocking {
        // Only 100 000 bytes left: it stops at the first progress report.
        val played = episode(TrackDownload.DONE, size = 900_000)
        val chunked = episode(TrackDownload.QUEUED)
        val audio = ByteArray(900_000) { (it % 251).toByte() }
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "audio/mpeg")
                .addHeader("ETag", "\"v1\"")
                .chunkedBody(Buffer().write(audio), 16_384)
                // Slow enough that the check after the refusal (progress every half second) comes before the end.
                .throttleBody(100_000, 250, TimeUnit.MILLISECONDS)
                .build(),
        )
        assertEquals(TransferResult.Cancelled, download(chunked))
        val kept = storage.partFileFor(chunked).length()
        assertTrue("kept $kept", kept in 1 until audio.size)

        // Room again (the played episode goes), and the automation queues it again after the next sync.
        dao.markDownloadRemoved(played)
        assertEquals(1, dao.queueLatestUnheard("feed", 5))
        server.enqueue(
            MockResponse.Builder()
                .code(206)
                .addHeader("Content-Type", "audio/mpeg")
                .addHeader("ETag", "\"v1\"")
                .addHeader("Content-Range", "bytes $kept-${audio.size - 1}/*")
                .body(Buffer().write(audio.copyOfRange(kept.toInt(), audio.size)))
                .build(),
        )

        assertEquals(TransferResult.Completed("audio/mpeg"), download(chunked))
        server.takeRequest()
        assertEquals("bytes=$kept-", server.takeRequest().headers["Range"])
        assertTrue(storage.partFileFor(chunked).readBytes().contentEquals(audio))
    }

    @Test
    fun `a refused episode's partial file counts for the limit and survives the cleanup`() = runBlocking {
        val refused = episode(TrackDownload.QUEUED)
        storage.partFileFor(refused).apply { parentFile?.mkdirs() }.writeBytes(ByteArray(300_000))
        assertEquals(1, dao.unqueueAutomaticDownload(refused, refusedBytes = 300_000))

        assertEquals(listOf(refused), dao.refusedEpisodeDownloadIds())
        // 300 000 of the partial file + 800 000 > 1 000 000.
        val next = episode(TrackDownload.QUEUED)
        assertEquals(false, limit.admit(next, automatic = true, bytes = 800_000))
        assertEquals(0, storage.deleteOrphans(emptyList(), dao.refusedEpisodeDownloadIds()))
        assertTrue(storage.partFileFor(refused).isFile)
    }

    @Test
    fun `a manual download without a size goes on to the end`() = runBlocking {
        episode(TrackDownload.DONE, size = 600_000)
        val manual = episode(TrackDownload.QUEUED, automatic = false)
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "audio/mpeg")
                .chunkedBody(Buffer().write(ByteArray(1_500_000)), 16_384)
                .throttleBody(500_000, 250, TimeUnit.MILLISECONDS)
                .build(),
        )

        assertEquals(TransferResult.Completed("audio/mpeg"), download(manual))
    }

    private suspend fun download(bookId: Long): TransferResult {
        val automatic = dao.trackOf(bookId)!!.autoDownload
        check(limit.admit(bookId, automatic, bytes = null))
        dao.markDownloadRunning(bookId)
        return try {
            ResumableTransfer(OkHttpClient(), storage).run(
                Request.Builder().url(server.url("/episode.mp3")).build(),
                bookId,
                trackIndex = 0,
                onProgress = { done, _ -> limit.progress(bookId, automatic, done) },
                stillWanted = { dao.trackOf(bookId)?.downloadState == TrackDownload.RUNNING },
                admit = { bytes -> limit.admit(bookId, automatic, bytes) },
                resumeWithoutSize = true,
            )
        } finally {
            limit.release(bookId)
        }
    }

    private var nextId = 0

    private suspend fun episode(state: TrackDownload, size: Long? = null, automatic: Boolean = true): Long {
        nextId++
        val bookId = db.bookDao().insertBook(
            BookEntity(
                serverId = "feed",
                kind = BookKind.EPISODE,
                remoteId = "guid-$nextId",
                title = "Episode $nextId",
                normTitle = "episode $nextId",
                author = "Host",
                durationMs = 60_000,
                addedAt = nextId.toLong(),
            ),
        )
        db.bookDao().insertTracks(
            listOf(
                BookTrackEntity(
                    bookId = bookId,
                    trackIndex = 0,
                    remoteFileId = "https://feed.example/$bookId.mp3",
                    startMs = 0,
                    durationMs = 60_000,
                    mimeType = "audio/mpeg",
                    downloadState = state,
                    autoDownload = automatic,
                    fileSize = size ?: 0,
                    filePath = size?.let { File(storage.directory, "done-$bookId.mp3").absolutePath },
                ),
            ),
        )
        return bookId
    }

    private companion object {
        const val LIMIT = 1_000_000L
    }
}
