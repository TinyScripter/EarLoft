package de.kleinabersmart.earloft.core.download

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.TrackDownload
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** [EpisodeStorageLimit] with the real database and files; removing a download is [PodcastDao.markDownloadRemoved] plus the file. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class EpisodeStorageLimitTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
    private val dao = db.podcastDao()
    private val dir = File(context.cacheDir, "episodes").apply { mkdirs() }

    private val day = 24 * 60 * 60 * 1000L
    private val now = 100 * day
    private var limitBytes: Long? = 1_000L
    private var loaded: Long? = null
    private val removed = mutableListOf<Long>()

    /** Partial files left by earlier attempts, by episode. */
    private val parts = mutableMapOf<Long, Long>()

    private val limit = EpisodeStorageLimit(
        dao,
        limitBytes = { limitBytes },
        loadedBookId = { loaded },
        remove = { bookId ->
            removed += bookId
            val path = db.bookDao().tracks(bookId).single().filePath
            dao.markDownloadRemoved(bookId)
            path?.let(::File)?.delete()
        },
        partBytes = { parts[it] ?: 0 },
        now = { now },
    )

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `an automatic download makes room by deleting the episode played longest ago`() = runTest {
        val playedLongAgo = downloaded(size = 400, finishedDaysAgo = 9)
        val playedRecently = downloaded(size = 400, finishedDaysAgo = 1)
        val unplayed = downloaded(size = 100)
        val next = queued(automatic = true)

        assertTrue(limit.admit(next, automatic = true, bytes = 200))

        assertEquals(listOf(playedLongAgo), removed)
        assertEquals(TrackDownload.DONE, state(playedRecently))
        assertEquals(TrackDownload.DONE, state(unplayed))
        assertEquals(TrackDownload.QUEUED, state(next))
    }

    @Test
    fun `an automatic download that doesn't fit goes back to never downloaded, unplayed episodes stay`() = runTest {
        val unplayed = downloaded(size = 900)
        val starred = downloaded(size = 50, finishedDaysAgo = 5, starred = true)
        val next = queued(automatic = true)

        assertFalse(limit.admit(next, automatic = true, bytes = 200))

        assertEquals(emptyList<Long>(), removed)
        assertEquals(TrackDownload.DONE, state(unplayed))
        assertEquals(TrackDownload.DONE, state(starred))
        assertEquals(TrackDownload.NONE, state(next))
    }

    @Test
    fun `played episodes stay if deleting them would not make the download fit`() = runTest {
        val played = downloaded(size = 100, finishedDaysAgo = 9)
        downloaded(size = 850)
        val next = queued(automatic = true)

        // 850 + 300 > 1000 even without the played episode.
        assertFalse(limit.admit(next, automatic = true, bytes = 300))

        assertEquals(emptyList<Long>(), removed)
        assertEquals(TrackDownload.DONE, state(played))
        assertEquals(TrackDownload.NONE, state(next))
    }

    @Test
    fun `a refused episode queued again stays back without a request until it fits`() = runTest {
        downloaded(size = 900)
        val next = queued(automatic = true)
        assertFalse(limit.admit(next, automatic = true, bytes = 300))

        // The next sync queues it again: still too large, so back right away (the worker would ask the server again).
        assertEquals(1, dao.queueLatestUnheard("feed", 5))
        assertEquals(1, limit.dropStillRefused())
        assertEquals(TrackDownload.NONE, state(next))

        limitBytes = 2_000
        assertEquals(1, dao.queueLatestUnheard("feed", 5))
        assertEquals(0, limit.dropStillRefused())
        assertEquals(TrackDownload.QUEUED, state(next))
    }

    @Test
    fun `an episode admitted after a refusal and interrupted doesn't count as refused again`() = runTest {
        val next = queued(automatic = true)
        assertFalse(limit.admit(next, automatic = true, bytes = 2_000))
        limitBytes = 3_000
        assertEquals(1, dao.queueLatestUnheard("feed", 5))
        assertTrue(limit.admit(next, automatic = true, bytes = 2_000))
        dao.markDownloadRunning(next)

        // The network drops: queued again with its partial file (review6 9.19 recheck).
        dao.requeueDownload(next)
        limit.release(next)
        limitBytes = 1_000

        assertEquals(0, limit.dropStillRefused())
        assertEquals(TrackDownload.QUEUED, state(next))
    }

    @Test
    fun `two refused episodes that fit only one at a time are not both kept`() = runTest {
        downloaded(size = 300)
        val first = queued(automatic = true)
        val second = queued(automatic = true)
        assertFalse(limit.admit(first, automatic = true, bytes = 800))
        assertFalse(limit.admit(second, automatic = true, bytes = 800))
        limitBytes = 1_100

        assertEquals(2, dao.queueLatestUnheard("feed", 5))

        assertEquals(1, limit.dropStillRefused())
    }

    @Test
    fun `a refused episode queued again is refused before its request`() = runTest {
        downloaded(size = 300)
        val next = queued(automatic = true)
        assertFalse(limit.admit(next, automatic = true, bytes = 900))
        // Queued again while a worker runs, before dropStillRefused: it asks without a size.
        assertEquals(1, dao.queueLatestUnheard("feed", 5))

        assertFalse(limit.admit(next, automatic = true, bytes = null))
        assertEquals(TrackDownload.NONE, state(next))
    }

    @Test
    fun `played episodes go only once the server has said the size`() = runTest {
        val played = downloaded(size = 400, finishedDaysAgo = 9)
        downloaded(size = 300)
        val next = queued(automatic = true)
        // Stopped earlier at 500 bytes without a size (a lower bound), then queued again by the next sync.
        assertEquals(1, dao.unqueueAutomaticDownload(next, refusedBytes = 500))
        assertEquals(1, dao.queueLatestUnheard("feed", 5))

        // Before the request it would fit once the played episode goes, but nothing is deleted for the estimate.
        assertTrue(limit.admit(next, automatic = true, bytes = null))
        assertEquals(emptyList<Long>(), removed)
        // The real file is larger than that even without the played one: refused, and the played episode stays.
        assertFalse(limit.admit(next, automatic = true, bytes = 900))
        assertEquals(emptyList<Long>(), removed)
        assertEquals(TrackDownload.DONE, state(played))
    }

    @Test
    fun `a manual download of an episode the automation already queued counts as manual`() = runTest {
        downloaded(size = 900)
        val next = queued(automatic = true)

        assertEquals(1, dao.queueDownload(next))

        val track = db.bookDao().tracks(next).single()
        assertFalse(track.autoDownload)
        assertTrue(limit.admit(next, automatic = track.autoDownload, bytes = 300))
        assertEquals(TrackDownload.QUEUED, state(next))
    }

    @Test
    fun `without a size an automatic download starts only while there is room left`() = runTest {
        downloaded(size = 1_000)
        val next = queued(automatic = true)

        assertFalse(limit.admit(next, automatic = true, bytes = null))
        assertEquals(TrackDownload.NONE, state(next))
    }

    @Test
    fun `a manual download always loads and keeps its room from a parallel automatic one`() = runTest {
        downloaded(size = 500)
        val manual = queued(automatic = false)
        val automatic = queued(automatic = true)

        assertTrue(limit.admit(manual, automatic = false, bytes = 400))
        assertFalse(limit.admit(automatic, automatic = true, bytes = 200))

        limit.release(manual)
        assertTrue(limit.admit(queued(automatic = true), automatic = true, bytes = 200))
    }

    @Test
    fun `the partial file of a waiting episode takes room`() = runTest {
        downloaded(size = 500)
        val interrupted = queued(automatic = true)
        parts[interrupted] = 300

        // 500 downloaded, 300 partial: 300 more don't fit into 1000 (review6 9.19 R16).
        assertFalse(limit.admit(queued(automatic = true), automatic = true, bytes = 300))
        // Resumed, the episode counts with its whole file instead of its partial one.
        assertTrue(limit.admit(interrupted, automatic = true, bytes = 500))
    }

    @Test
    fun `a finished download is not counted twice before its claim ends`() = runTest {
        downloaded(size = 500)
        val manual = queued(automatic = false)
        assertTrue(limit.admit(manual, automatic = false, bytes = 400))
        // Recorded as downloaded; the worker releases the claim only afterwards.
        dao.markDownloadRunning(manual)
        dao.markDownloadDone(manual, File(dir, "$manual.mp3").apply { writeBytes(ByteArray(400)) }.absolutePath, 400)

        assertTrue(limit.admit(queued(automatic = true), automatic = true, bytes = 100))
    }

    @Test
    fun `a download of unknown size claims what it has written and stops once that no longer fits`() = runTest {
        downloaded(size = 600)
        val chunked = queued(automatic = true)
        assertTrue(limit.admit(chunked, automatic = true, bytes = null))
        dao.markDownloadRunning(chunked)

        limit.progress(chunked, automatic = true, bytesDone = 300)
        // 600 + 300 written: a parallel one of 200 no longer fits.
        assertFalse(limit.admit(queued(automatic = true), automatic = true, bytes = 200))
        assertEquals(TrackDownload.RUNNING, state(chunked))

        limit.progress(chunked, automatic = true, bytesDone = 500)
        assertEquals(TrackDownload.NONE, state(chunked))
    }

    @Test
    fun `a manual download of unknown size goes on beyond the limit`() = runTest {
        downloaded(size = 600)
        val manual = queued(automatic = false)
        assertTrue(limit.admit(manual, automatic = false, bytes = null))
        dao.markDownloadRunning(manual)

        limit.progress(manual, automatic = false, bytesDone = 900)

        assertEquals(TrackDownload.RUNNING, state(manual))
        assertFalse(limit.admit(queued(automatic = true), automatic = true, bytes = 1))
    }

    @Test
    fun `the episode in the player and one played just now keep their files`() = runTest {
        val inPlayer = downloaded(size = 600, finishedDaysAgo = 9)
        val justNow = downloaded(size = 600, finishedAt = now - 1_000)
        loaded = inPlayer

        assertEquals(0, limit.enforce())

        assertEquals(TrackDownload.DONE, state(inPlayer))
        assertEquals(TrackDownload.DONE, state(justNow))
    }

    @Test
    fun `a lower limit deletes played episodes until the rest fits`() = runTest {
        val first = downloaded(size = 300, finishedDaysAgo = 8)
        val second = downloaded(size = 300, finishedDaysAgo = 4)
        val third = downloaded(size = 300, finishedDaysAgo = 2)
        limitBytes = 500

        assertEquals(2, limit.enforce())

        assertEquals(listOf(first, second), removed)
        assertEquals(TrackDownload.DONE, state(third))
    }

    @Test
    fun `without a limit nothing is deleted or refused`() = runTest {
        downloaded(size = 5_000, finishedDaysAgo = 9)
        limitBytes = null

        assertEquals(0, limit.enforce())
        assertTrue(limit.admit(queued(automatic = true), automatic = true, bytes = 5_000))
        assertEquals(emptyList<Long>(), removed)
    }

    private var nextId = 0

    private suspend fun episode(starred: Boolean = false, track: (Long) -> BookTrackEntity): Long {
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
                starredAt = if (starred) 1L else null,
            ),
        )
        db.bookDao().insertTracks(listOf(track(bookId)))
        return bookId
    }

    /** A finished download of [size] bytes; played to the end [finishedDaysAgo] days ago (or at [finishedAt]), unplayed without either. */
    private suspend fun downloaded(
        size: Int,
        finishedDaysAgo: Long? = null,
        finishedAt: Long? = finishedDaysAgo?.let { now - it * day },
        starred: Boolean = false,
    ): Long {
        val bookId = episode(starred) { id ->
            val file = File(dir, "$id.mp3").apply {
                writeBytes(ByteArray(size))
                // Downloaded before it was played.
                setLastModified(1_000)
            }
            track(id, TrackDownload.DONE, automatic = true).copy(filePath = file.absolutePath, fileSize = size.toLong())
        }
        if (finishedAt != null) {
            db.bookDao().upsertProgress(
                BookProgressEntity(bookId, positionMs = 60_000, durationMs = 60_000, finished = true, updatedAt = finishedAt, finishedAt = finishedAt),
            )
        }
        return bookId
    }

    private suspend fun queued(automatic: Boolean): Long = episode { id -> track(id, TrackDownload.QUEUED, automatic) }

    private fun track(bookId: Long, state: TrackDownload, automatic: Boolean) = BookTrackEntity(
        bookId = bookId,
        trackIndex = 0,
        remoteFileId = "https://feed.example/$bookId.mp3",
        startMs = 0,
        durationMs = 60_000,
        mimeType = "audio/mpeg",
        downloadState = state,
        autoDownload = automatic,
    )

    private suspend fun state(bookId: Long) = db.bookDao().tracks(bookId).single().downloadState
}
