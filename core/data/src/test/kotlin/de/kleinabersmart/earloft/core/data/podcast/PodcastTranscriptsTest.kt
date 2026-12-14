package de.kleinabersmart.earloft.core.data.podcast

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class PodcastTranscriptsTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: EarLoftDatabase
    private lateinit var transcripts: PodcastTranscripts
    private var episode = 0L

    /** What the "server" is currently serving; `null` = unreachable. */
    private var served: String? = null

    /** HTTP status of the "server"'s answers. */
    private var status = 200
    private var requests = 0

    @Before
    fun setUp() {
        File(context.cacheDir, "transcripts").deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests++
                val body = served ?: throw IOException("offline")
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("Status $status")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        transcripts = PodcastTranscripts(context, db.bookDao(), PodcastFeedApi(client))
        episode = kotlinx.coroutines.runBlocking {
            db.bookDao().upsertBook(
                BookEntity(
                    serverId = "feed", kind = BookKind.EPISODE, remoteId = "guid", title = "Episode", normTitle = "episode",
                    author = "Podcast", durationMs = 600_000, transcriptUrl = "https://example.com/1.json",
                    transcriptType = "application/json",
                ),
            )
        }
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a broken transcript is not cached, so trying again fetches it anew`() = runTest {
        served = """{"version":"1.0.0","segments":[{"speaker":"Anna","startTime":0.5,"""
        assertEquals(TranscriptResult.Unavailable, load(episode))

        served = GOOD
        val ready = load(episode)
        assertTrue(ready is TranscriptResult.Ready)
        assertEquals(2, requests)

        // Now it's in the cache and available even without a connection.
        served = null
        assertEquals(ready, load(episode))
        assertEquals(2, requests)
    }

    @Test
    fun `prefetch keeps only a readable transcript and an unreadable cached one is replaced`() = runTest {
        served = "{\"segments\":["
        transcripts.prefetch(episode)
        served = null
        assertEquals(TranscriptResult.Unavailable, load(episode))

        // An unreadable state in the cache (from an older version) is dropped and reloaded.
        val cache = File(context.cacheDir, "transcripts")
        served = GOOD
        transcripts.prefetch(episode)
        cache.listFiles()!!.single().writeText("{\"segments\":[")
        assertTrue(load(episode) is TranscriptResult.Ready)
        served = null
        assertTrue(load(episode) is TranscriptResult.Ready)
    }

    @Test
    fun `a transcript with a time of NaN opens without crashing`() = runTest {
        // review6 X11: NaN.roundToLong() threw an IllegalArgumentException that nobody caught.
        served = "<cite>Anna:</cite><time>NaN:NaN</time><p>Hello there.</p>"

        val result = load(episode)

        assertTrue(result is TranscriptResult.Ready)
    }

    @Test
    fun `a transcript that can't be stored is still shown`() = runTest {
        // review6 X11: `store` was outside any try, a full storage crashed the screen and the download worker.
        File(context.cacheDir, "transcripts").writeText("not a directory")
        served = GOOD

        assertTrue(load(episode) is TranscriptResult.Ready)
        transcripts.prefetch(episode)
    }

    @Test
    fun `a stale copy of a recent episode is shown first and then replaced by the corrected one`() = runTest {
        // The publisher first named the speakers by their recording tracks and corrected them days later; the URL stayed the same.
        val recent = episode(addedAt = System.currentTimeMillis() - 5 * DAY)
        served = TRACKS
        load(recent)
        ageCache(2 * DAY)
        served = NAMED
        requests = 0

        val results = transcripts.transcript(recent).toList()

        assertEquals(listOf(listOf("Track 1"), listOf("Anna")), results.map { speakers(it) })
        assertEquals(1, requests)
        // The corrected one is in the cache now, also without a connection, and is not checked again today.
        served = null
        assertEquals(listOf(listOf("Anna")), transcripts.transcript(recent).toList().map { speakers(it) })
        assertEquals(1, requests)
    }

    @Test
    fun `an unchanged transcript is shown once and counts as checked for another day`() = runTest {
        val recent = episode(addedAt = System.currentTimeMillis() - 5 * DAY)
        served = NAMED
        load(recent)
        ageCache(2 * DAY)
        requests = 0

        assertEquals(1, transcripts.transcript(recent).toList().size)
        assertEquals(1, transcripts.transcript(recent).toList().size)
        assertEquals(1, requests)
    }

    @Test
    fun `without a connection the stale copy stays and is checked at the next display`() = runTest {
        val recent = episode(addedAt = System.currentTimeMillis() - 5 * DAY)
        served = TRACKS
        load(recent)
        ageCache(2 * DAY)
        served = null

        assertEquals(listOf(listOf("Track 1")), transcripts.transcript(recent).toList().map { speakers(it) })

        served = NAMED
        assertEquals(listOf("Anna"), speakers(load(recent)))
    }

    @Test
    fun `a transcript that is gone from the server keeps the copy and counts as checked`() = runTest {
        val recent = episode(addedAt = System.currentTimeMillis() - 5 * DAY)
        served = TRACKS
        load(recent)
        ageCache(2 * DAY)
        status = 404
        requests = 0

        assertEquals(listOf(listOf("Track 1")), transcripts.transcript(recent).toList().map { speakers(it) })
        assertEquals(listOf(listOf("Track 1")), transcripts.transcript(recent).toList().map { speakers(it) })
        assertEquals(1, requests)
    }

    @Test
    fun `after a server error the stale copy is checked again at the next display`() = runTest {
        val recent = episode(addedAt = System.currentTimeMillis() - 5 * DAY)
        served = TRACKS
        load(recent)
        ageCache(2 * DAY)
        status = 503

        assertEquals(listOf(listOf("Track 1")), transcripts.transcript(recent).toList().map { speakers(it) })

        status = 200
        served = NAMED
        assertEquals(listOf("Anna"), speakers(load(recent)))
    }

    @Test
    fun `a corrected version that can't be read keeps the cached copy`() = runTest {
        val recent = episode(addedAt = System.currentTimeMillis() - 5 * DAY)
        served = TRACKS
        load(recent)
        ageCache(2 * DAY)
        served = "{\"segments\":["

        assertEquals(listOf(listOf("Track 1")), transcripts.transcript(recent).toList().map { speakers(it) })
        served = null
        assertEquals(listOf("Track 1"), speakers(load(recent)))
    }

    @Test
    fun `a copy younger than a day and the transcript of an old episode are not loaded again`() = runTest {
        val recent = episode(addedAt = System.currentTimeMillis() - 5 * DAY)
        val old = episode(addedAt = System.currentTimeMillis() - 60 * DAY)
        served = TRACKS
        load(recent)
        load(old)
        ageCache(DAY / 2)
        served = NAMED
        requests = 0

        assertEquals(listOf("Track 1"), speakers(load(recent)))
        ageCache(30 * DAY)
        assertEquals(listOf("Track 1"), speakers(load(old)))
        assertEquals(0, requests)
    }

    @Test
    fun `prefetch after a download checks a stale copy`() = runTest {
        val recent = episode(addedAt = System.currentTimeMillis() - 5 * DAY)
        served = TRACKS
        load(recent)
        ageCache(2 * DAY)
        served = NAMED

        transcripts.prefetch(recent)

        served = null
        assertEquals(listOf("Anna"), speakers(load(recent)))
    }

    /** The last (most up-to-date) result, as the screen ends up showing it. */
    private suspend fun load(bookId: Long): TranscriptResult = transcripts.transcript(bookId).last()

    private fun speakers(result: TranscriptResult): List<String?> =
        (result as TranscriptResult.Ready).transcript.segments.map { it.speaker }

    private suspend fun episode(addedAt: Long): Long = db.bookDao().upsertBook(
        BookEntity(
            serverId = "feed", kind = BookKind.EPISODE, remoteId = "guid-$addedAt", title = "Episode", normTitle = "episode",
            author = "Podcast", durationMs = 600_000, addedAt = addedAt, transcriptUrl = "https://example.com/$addedAt.json",
            transcriptType = "application/json",
        ),
    )

    /** Dates every cached transcript back as if it had been stored [ageMs] ago. */
    private fun ageCache(ageMs: Long) {
        File(context.cacheDir, "transcripts").listFiles()!!.forEach { it.setLastModified(System.currentTimeMillis() - ageMs) }
    }

    private companion object {
        const val DAY = 24 * 60 * 60 * 1000L
        const val GOOD = """{"version":"1.0.0","segments":[
            {"speaker":"Anna","startTime":0.5,"endTime":0.9,"body":"Hello"},
            {"speaker":"Anna","startTime":0.9,"endTime":1.6,"body":"world."}]}"""
        const val TRACKS = """{"version":"1.0.0","segments":[
            {"speaker":"Track 1","startTime":0.5,"endTime":0.9,"body":"Hello"}]}"""
        const val NAMED = """{"version":"1.0.0","segments":[
            {"speaker":"Anna","startTime":0.5,"endTime":0.9,"body":"Hello"}]}"""
    }
}
