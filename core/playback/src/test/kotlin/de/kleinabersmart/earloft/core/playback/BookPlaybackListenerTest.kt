package de.kleinabersmart.earloft.core.playback

import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import android.content.Context
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Format
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.extractor.metadata.id3.ChapterFrame
import androidx.media3.extractor.metadata.id3.Id3Frame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import de.kleinabersmart.earloft.core.data.repository.PlaybackPolicy
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.data.podcast.AdoptedChapters
import de.kleinabersmart.earloft.core.data.spoken.AbsSessionReporter
import de.kleinabersmart.earloft.core.data.spoken.AbsTokenRenewal
import de.kleinabersmart.earloft.core.data.spoken.ArdBooks
import de.kleinabersmart.earloft.core.data.spoken.ArdUploadAdoption
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import de.kleinabersmart.earloft.core.data.spoken.BookProgressSync
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.data.spoken.BookSyncer
import de.kleinabersmart.earloft.core.data.spoken.Bookmarks
import de.kleinabersmart.earloft.core.data.spoken.LocalBooks
import de.kleinabersmart.earloft.core.data.spoken.PreparedBook
import de.kleinabersmart.earloft.core.data.spoken.ResumeRule
import de.kleinabersmart.earloft.core.data.spoken.SpokenEffectsRepository
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.data.spoken.WebDavBookServers
import de.kleinabersmart.earloft.core.data.spoken.WebDavBooks
import de.kleinabersmart.earloft.core.data.stats.StatsRepository
import de.kleinabersmart.earloft.core.data.sync.LongScans
import de.kleinabersmart.earloft.core.data.sync.SweepGuard
import de.kleinabersmart.earloft.core.data.wear.CredentialsStamps
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.BookChapterEntity
import de.kleinabersmart.earloft.core.database.entity.BookEntity
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.datasource.local.LocalBookChapter
import de.kleinabersmart.earloft.core.datasource.local.LocalBookScanner
import de.kleinabersmart.earloft.core.datasource.tags.RemoteTagReader
import de.kleinabersmart.earloft.core.datasource.webdav.WebDavBookScannerFactory
import de.kleinabersmart.earloft.core.model.BookChapter
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.BookTimeline
import de.kleinabersmart.earloft.core.model.ChapterSource
import de.kleinabersmart.earloft.core.model.LOCAL_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsApi
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsAuthApi
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsServerRegistry
import de.kleinabersmart.earloft.core.network.podcast.PodcastFeedApi
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ArdSoundsApi
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ArdSoundsBooks
import de.kleinabersmart.earloft.core.network.webdav.WebDavClient
import de.kleinabersmart.earloft.core.network.webdav.WebDavServerRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * What the player does with books and episodes beyond playing them: which state it records, when it follows another
 * device, how it rewinds after a pause, chapters, speed and the end of an episode. Real repositories on an in-memory
 * database (books from the device, so no network); the player is a [SimpleBasePlayer] whose position the test moves.
 */
@RunWith(RobolectricTestRunner::class)
class BookPlaybackListenerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: EarLoftDatabase
    private lateinit var books: BookRepository
    private lateinit var effects: SpokenEffectsRepository
    private lateinit var listener: BookPlaybackListener
    private lateinit var progressSync: BookProgressSync
    private val settings = SpokenSettings(context)
    private val player = BookPlayer()

    /** What the listener controls: [player], whose seeks can be held back as while casting. */
    private val holding = HoldingPlayer(player)

    private val mainScope = CoroutineScope(Dispatchers.Main + Job())
    private val persistScope = CoroutineScope(Dispatchers.IO + Job())

    private val endedEpisodes = mutableListOf<Long>()

    /** Episodes that reached their outro while casting. */
    private val remoteOutros = mutableListOf<Long>()
    private val chapters = mutableListOf<BookChapter?>()

    /** What storing the file's chapters does (`PodcastRepository.adoptFileChapters`). */
    private var adopt: suspend (Long, List<LocalBookChapter>) -> AdoptedChapters? = { _, _ -> null }

    /** Jumps to a file outside the player's window (book, track index, offset). */
    private val outsideWindow = mutableListOf<Triple<Long, Int, Long>>()

    /** A window load is still on its way (as `PlaybackService.bookWindowJob`), and how many were stopped. */
    private var windowPending = false
    private var cancelledWindows = 0

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        val dao = db.bookDao()
        val client = OkHttpClient()
        val api = AbsApi(client)
        val secrets = object : SecretStore {
            override suspend fun get(key: String): String? = null
            override suspend fun put(key: String, value: String) = Unit
            override suspend fun remove(key: String) = Unit
        }
        val registry = AbsServerRegistry()
        val authApi = AbsAuthApi(client)
        val servers = AudiobookshelfServers(dao, secrets, api, authApi, AbsTokenRenewal(secrets, registry, authApi), registry, CredentialsStamps(secrets))
        val policy = PlaybackPolicy()
        progressSync = BookProgressSync(context, dao, servers, api, policy)
        val scanner = LocalBookScanner(context)
        val webDavServers = WebDavBookServers(
            dao, secrets, WebDavClient(client), WebDavServerRegistry(), LongScans(context), SweepGuard(context), CredentialsStamps(secrets),
        )
        val covers = BookCovers(context, dao, db.podcastDao(), servers, api, PodcastFeedApi(client), scanner, webDavServers, RemoteTagReader(context, client))
        val bookmarks = Bookmarks(context, dao, servers, api, policy)
        val sessions = AbsSessionReporter(context, db.absSessionDao(), dao, servers, api, policy)
        val webDavBooks = WebDavBooks(
            dao, webDavServers, WebDavBookScannerFactory(WebDavClient(client), RemoteTagReader(context, client)), covers, SweepGuard(context),
            LongScans(context),
        )
        val syncer = BookSyncer(
            dao, servers, api, progressSync, sessions, covers, bookmarks, LocalBooks(dao, scanner, settings, covers, SweepGuard(context)),
            ArdBooks(dao, ArdSoundsBooks(ArdSoundsApi(client)), settings, covers) { _, _ -> },
            ArdUploadAdoption(context, dao, progressSync, bookmarks),
            webDavBooks,
        )
        books = BookRepository(dao, syncer)
        effects = SpokenEffectsRepository(dao, db.podcastDao(), settings)
        settings.setBookResume(ResumeRule(ResumeRule.DEFAULT_AFTER_S, ResumeRule.DEFAULT_REWIND_S))
        listener = BookPlaybackListener(
            holding, books, progressSync, settings, StatsRepository(db.statsDao(), dao, db.podcastDao(), EpisodeQueue(context, dao)),
            sessions, mainScope, persistScope,
            onEpisodeEnded = { endedEpisodes += it },
            onRemoteOutro = { remoteOutros += it },
            onChapterChanged = { chapters += it },
            effects = effects,
            seekOutsideWindow = { bookId, trackIndex, offsetMs ->
                outsideWindow += Triple(bookId, trackIndex, offsetMs)
                windowPending = true
                true
            },
            cancelWindowLoad = {
                val pending = windowPending
                if (pending) cancelledWindows++
                windowPending = false
                pending
            },
            adoptFileChapters = { bookId, chapters -> adopt(bookId, chapters) },
        )
        // SimpleBasePlayer reads its first state on first access without events: that has to be the empty one.
        player.mediaItemCount
        player.addListener(listener)
    }

    @After
    fun tearDown() {
        mainScope.cancel()
        persistScope.cancel()
        db.close()
    }

    // --- Library ---

    /** A book from the device with two files of 10 minutes and a chapter every 5 minutes. */
    private suspend fun book(title: String = "Book", kind: BookKind = BookKind.BOOK, files: Int = 2): Long {
        val dao = db.bookDao()
        val bookId = dao.upsertBook(
            BookEntity(
                serverId = if (kind == BookKind.EPISODE) "local:podcast" else LOCAL_BOOK_SERVER_ID, kind = kind, remoteId = title,
                title = title, normTitle = title.lowercase(), author = "Author", durationMs = files * FILE_MS, detailsLoaded = true,
            ),
        )
        val tracks = (0 until files).map { BookTrackEntity(bookId, it, "content://media/$title/$it", it * FILE_MS, FILE_MS, "audio/mpeg") }
        val chapters = if (kind == BookKind.EPISODE) emptyList() else (0 until files * 2).map {
            BookChapterEntity(bookId, it, "Chapter ${it + 1}", it * CHAPTER_MS, (it + 1) * CHAPTER_MS)
        }
        dao.replaceDetails(bookId, tracks, chapters)
        return bookId
    }

    /**
     * Puts [bookId] into the player, paused at [positionMs] in the book, as the service does; from file [windowStart] on only
     * (while casting the player holds a window of a long book).
     */
    private suspend fun load(bookId: Long, positionMs: Long = 0, unavailable: Set<Int> = emptySet(), windowStart: Int = 0, storedAt: Long? = null, startId: Long? = null) {
        val timeline = books.timeline(bookId)!!
        val prepared = PreparedBook(
            book = books.bookNow(bookId)!!,
            timeline = BookTimeline(timeline.durationMs, timeline.tracks.map { it.copy(unavailable = it.index in unavailable) }, timeline.chapters),
            trackUrls = timeline.tracks.map { it.remoteFileId },
            startPositionMs = positionMs,
            resumedFromServer = false,
            speed = 1f,
            storedAt = storedAt,
            startId = startId,
        )
        val located = timeline.locate(positionMs)
        player.load(prepared.toMediaItems().drop(windowStart), located.trackIndex - windowStart, located.offsetMs)
        // The listener has its timeline once it knows where in the book the player is.
        eventually { assertTrue(listener.sleepSpot() != null) }
    }

    private suspend fun progress(bookId: Long) = db.bookDao().progress(bookId)

    // --- Waiting ---

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Lets the player thread and the database work until [check] holds (at most 5 s). */
    private fun eventually(check: () -> Unit) {
        val until = System.currentTimeMillis() + 5_000
        while (true) {
            idle()
            try {
                check()
                return
            } catch (e: AssertionError) {
                if (System.currentTimeMillis() > until) throw e
                Thread.sleep(10)
            }
        }
    }

    /** Lets everything settle that is not supposed to change anything. */
    private fun quiet() {
        repeat(20) {
            idle()
            Thread.sleep(10)
        }
    }

    // --- Tests ---

    @Test
    fun `the chapters in the file of an episode apply as soon as the player has read them`() = runBlocking {
        val bookId = book("Episode", BookKind.EPISODE, files = 1)
        adopt = { id, found ->
            db.bookDao().replaceChapters(
                id, found.mapIndexed { index, it -> BookChapterEntity(id, index, it.title, it.startMs, it.endMs) }, ChapterSource.FILE,
            )
            AdoptedChapters()
        }
        load(bookId, positionMs = 90_000)

        listener.onTracksChanged(tracksWithChapters())

        eventually { assertEquals("Topic", chapters.lastOrNull()?.title) }
        assertTrue(listener.skipChapter(forward = false))
        assertEquals(60_000L, player.currentPosition)
    }

    /** What the player reports for a file with the chapters "Intro" and, from 1:00, "Topic". */
    private fun tracksWithChapters(): Tracks {
        fun chapter(id: String, start: Int, end: Int, title: String) =
            ChapterFrame(id, start, end, 0, 0, arrayOf<Id3Frame>(TextInformationFrame("TIT2", null, listOf(title))))
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_MPEG)
            .setMetadata(Metadata(chapter("a", 0, 60_000, "Intro"), chapter("b", 60_000, 600_000, "Topic"))).build()
        return Tracks(listOf(Tracks.Group(TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))))
    }

    @Test
    fun `in another version of the file the player goes to the same spot`() = runBlocking {
        val bookId = book("Episode", BookKind.EPISODE, files = 1)
        adopt = { _, _ -> AdoptedChapters(shift = { it + 70_000 }) }
        load(bookId, positionMs = 90_000)

        listener.onTracksChanged(tracksWithChapters())

        eventually { assertEquals(160_000L, player.currentPosition) }
        // Paused, that is no state of this device: the repository has moved the saved one, with its time.
        quiet()
        assertNull(progress(bookId))

        // Playing on, it is saved from there.
        adopt = { _, _ -> null }
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(160_000L, runBlocking { progress(bookId) }?.positionMs) }
    }

    @Test
    fun `while playing the corrected position is saved with the length of this file`() = runBlocking {
        val bookId = book("Episode", BookKind.EPISODE, files = 1)
        adopt = { id, _ ->
            db.bookDao().setSingleFileDuration(id, FILE_MS + 70_000)
            AdoptedChapters(shift = { it + 70_000 })
        }
        load(bookId, positionMs = 90_000)
        player.play()
        idle()
        // The jump interrupts playback at once (buffering), which saves the state.
        player.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) = player.pause()
        })

        listener.onTracksChanged(tracksWithChapters())

        eventually {
            val saved = runBlocking { progress(bookId) }
            assertEquals(160_000L to FILE_MS + 70_000, saved?.positionMs to saved?.durationMs)
        }
    }

    @Test
    fun `a book that was only loaded never writes its state`() = runBlocking {
        val first = book("First")
        val second = book("Second")
        load(first, positionMs = 90_000)
        quiet()

        load(second)
        listener.finish()
        quiet()

        assertNull(progress(first))
        assertNull(progress(second))
    }

    @Test
    fun `playing and pausing stores the position in the whole book`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = FILE_MS + 30_000)
        player.play()
        idle()
        player.moveTo(90_000)

        player.pause()

        eventually { assertEquals(FILE_MS + 90_000, runBlocking { progress(bookId) }?.positionMs) }
    }

    @Test
    fun `a newer state from another device moves the paused player and is not overwritten`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 60_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(60_000L, runBlocking { progress(bookId) }?.positionMs) }

        // The watch saved a later position.
        val foreign = BookProgressEntity(bookId, positionMs = FILE_MS + 120_000, durationMs = 2 * FILE_MS, updatedAt = System.currentTimeMillis() + 1_000)
        db.bookDao().upsertProgress(foreign)

        eventually {
            assertEquals(1, player.currentMediaItemIndex)
            assertEquals(120_000L, player.currentPosition)
        }
        listener.finish()
        quiet()
        assertEquals(foreign.positionMs, progress(bookId)!!.positionMs)
        assertEquals(foreign.updatedAt, progress(bookId)!!.updatedAt)
    }

    @Test
    fun `a paused book that another device finished meanwhile is not written back when the player moves on`() = runBlocking {
        val bookId = book()
        val other = book("Other")
        load(bookId, positionMs = 60_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(60_000L, runBlocking { progress(bookId) }?.positionMs) }

        // The tablet listened to the end: finished, a later time. The paused player doesn't jump there (finished).
        val finished = BookProgressEntity(bookId, positionMs = 2 * FILE_MS, durationMs = 2 * FILE_MS, finished = true, updatedAt = System.currentTimeMillis() + 5_000)
        db.bookDao().upsertProgress(finished)
        quiet()

        // Something else starts, then the service ends: neither writes the old position over it.
        load(other)
        listener.finish()
        quiet()

        assertEquals(finished.updatedAt, progress(bookId)!!.updatedAt)
        assertTrue(progress(bookId)!!.finished)
    }

    @Test
    fun `a scrubbed paused book that another device removed from Continue listening stays removed`() = runBlocking {
        val bookId = book()
        val other = book("Other")
        load(bookId, positionMs = 60_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(60_000L, runBlocking { progress(bookId) }?.positionMs) }
        player.seekTo(0, 90_000)
        eventually { assertEquals(90_000L, runBlocking { progress(bookId) }?.positionMs) }

        // The tablet removed it; it holds the same spot, so the paused player has nothing to jump to.
        val hidden = progress(bookId)!!.copy(hidden = true, updatedAt = System.currentTimeMillis() + 60_000)
        db.bookDao().upsertProgress(hidden)
        quiet()

        load(other)
        listener.finish()
        quiet()

        assertEquals(hidden.updatedAt, progress(bookId)!!.updatedAt)
        assertTrue(progress(bookId)!!.hidden)
    }

    @Test
    fun `the end of the service still writes what is queued and then leaves nothing running on the app scope`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 60_000)
        player.play()
        idle()
        player.moveTo(90_000)

        listener.finish()

        eventually { assertEquals(90_000L, runBlocking { progress(bookId) }?.positionMs) }
        // The queue's consumer held the listener and with it the ended service, once per service start.
        eventually { assertTrue(persistScope.coroutineContext[Job]!!.children.none { it.isActive }) }
    }

    @Test
    fun `a paused book scrubbed here is not written again when the player moves on`() = runBlocking {
        val bookId = book()
        val other = book("Other")
        load(bookId, positionMs = 60_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(60_000L, runBlocking { progress(bookId) }?.positionMs) }
        player.seekTo(0, 50_000)
        eventually { assertEquals(50_000L, runBlocking { progress(bookId) }?.positionMs) }
        val saved = progress(bookId)!!.updatedAt
        Thread.sleep(5)

        // The tablet's later state hasn't arrived yet. Switching away and the service ending must not put a newer time on 50 s.
        load(other)
        listener.finish()
        quiet()

        assertEquals(saved, progress(bookId)!!.updatedAt)
    }

    @Test
    fun `a state that another device saved while the book was being prepared is adopted once it is loaded`() = runBlocking {
        val bookId = book()
        val older = 1_000L
        db.bookDao().upsertProgress(BookProgressEntity(bookId, positionMs = 60_000, durationMs = 2 * FILE_MS, updatedAt = older))
        // The start position was read at the older state; meanwhile the tablet saved 120 s.
        db.bookDao().upsertProgress(BookProgressEntity(bookId, positionMs = 120_000, durationMs = 2 * FILE_MS, updatedAt = older + 5_000))

        load(bookId, positionMs = 60_000, storedAt = older)

        eventually { assertEquals(120_000L, player.currentPosition) }
        listener.finish()
        quiet()
        assertEquals(120_000L, progress(bookId)!!.positionMs)
        assertEquals(older + 5_000, progress(bookId)!!.updatedAt)
    }

    @Test
    fun `a book loaded with the state that is saved stays where it is`() = runBlocking {
        val bookId = book()
        db.bookDao().upsertProgress(BookProgressEntity(bookId, positionMs = 60_000, durationMs = 2 * FILE_MS, updatedAt = 1_000))

        load(bookId, positionMs = 60_000, storedAt = 1_000)
        quiet()

        assertEquals(60_000L, player.currentPosition)
    }

    @Test
    fun `quick seeks while paused are saved in their order`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 300_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(300_000L, runBlocking { progress(bookId) }?.positionMs) }

        player.seekTo(0, 290_000)
        player.seekTo(0, 280_000)
        player.seekTo(0, 270_000)

        eventually { assertEquals(270_000L, runBlocking { progress(bookId) }?.positionMs) }
        quiet()
        assertEquals(270_000L, progress(bookId)!!.positionMs)
    }

    @Test
    fun `scrubbing a paused book is stored and a change of its effects does not move it back`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 300_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(300_000L, runBlocking { progress(bookId) }?.positionMs) }

        // Two minutes back while paused: this is the new state at once, not only when the playback stops.
        player.seekTo(0, 180_000)
        eventually { assertEquals(180_000L, runBlocking { progress(bookId) }?.positionMs) }

        // The speed changes the row but moves no position; neither does the sending that marks it as sent.
        val before = progress(bookId)!!
        db.bookDao().setEffects(bookId, speed = 1.5f, skipSilence = null, volumeBoostDb = null)
        db.bookDao().markClean(bookId, before.updatedAt)
        quiet()

        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(180_000L, player.currentPosition)
        assertEquals(180_000L, progress(bookId)!!.positionMs)
    }

    @Test
    fun `an earlier own save that lands last does not pull the paused player back`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 300_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(300_000L, runBlocking { progress(bookId) }?.positionMs) }
        player.seekTo(0, 240_000)
        eventually { assertEquals(240_000L, runBlocking { progress(bookId) }?.positionMs) }
        player.seekTo(0, 180_000)
        eventually { assertEquals(180_000L, runBlocking { progress(bookId) }?.positionMs) }

        // The save of the first seek is written last: the row holds its position with the newest timestamp.
        db.bookDao().upsertProgress(progress(bookId)!!.copy(positionMs = 240_000, updatedAt = System.currentTimeMillis() + 1_000))
        quiet()

        assertEquals(180_000L, player.currentPosition)
    }

    @Test
    fun `a later foreign state at the spot of an earlier own save is adopted`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 300_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(300_000L, runBlocking { progress(bookId) }?.positionMs) }
        // Here: to the start of the first chapter and on to 180 s.
        player.seekTo(0, 0)
        eventually { assertEquals(0L, runBlocking { progress(bookId) }?.positionMs) }
        player.seekTo(0, 180_000)
        eventually { assertEquals(180_000L, runBlocking { progress(bookId) }?.positionMs) }

        // A minute later the watch jumps to the start as well: that is its state, not a late own save.
        db.bookDao().upsertProgress(progress(bookId)!!.copy(positionMs = 0, updatedAt = System.currentTimeMillis() + 60_000))

        eventually { assertEquals(0L, player.currentPosition) }
    }

    @Test
    fun `a held-back jump to a foreign state is not saved as a state of this device when it is carried out`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 300_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(300_000L, runBlocking { progress(bookId) }?.positionMs) }

        // Casting, the receiver's queue is being refilled: the player holds seeks back. The watch saves 120 s meanwhile.
        holding.holdSeeks = true
        val foreignAt = System.currentTimeMillis() + 1_000
        db.bookDao().upsertProgress(progress(bookId)!!.copy(positionMs = 120_000, updatedAt = foreignAt))
        eventually { assertEquals(1, holding.held.size) }
        holding.releaseSeeks()

        eventually { assertEquals(120_000L, player.currentPosition) }
        quiet()
        // The row still holds the watch's state, not a copy with a new timestamp of this device.
        assertEquals(foreignAt, progress(bookId)!!.updatedAt)
        // Switching away later doesn't write it again either: the book wasn't touched here.
        player.load(emptyList(), 0, 0)
        quiet()
        assertEquals(foreignAt, progress(bookId)!!.updatedAt)
    }

    @Test
    fun `a held-back jump that arrives only after play is saved again when playback stops`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 300_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(300_000L, runBlocking { progress(bookId) }?.positionMs) }

        holding.holdSeeks = true
        Thread.sleep(20)
        val foreignAt = System.currentTimeMillis()
        db.bookDao().upsertProgress(progress(bookId)!!.copy(positionMs = 120_000, updatedAt = foreignAt))
        eventually { assertEquals(1, holding.held.size) }
        Thread.sleep(20)
        // "Play" before the receiver carries out the jump (review5 P16).
        player.play()
        idle()
        holding.releaseSeeks()
        eventually { assertEquals(120_000L, player.currentPosition) }

        player.pause()
        eventually { assertTrue(runBlocking { progress(bookId) }!!.updatedAt > foreignAt) }
        assertEquals(120_000L, progress(bookId)!!.positionMs)
    }

    @Test
    fun `scrubbing a paused book close to the end does not finish it`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 300_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(300_000L, runBlocking { progress(bookId) }?.positionMs) }

        // Ten seconds before the end: within the tolerance for a stopped book, but a seek is no stop.
        player.seekTo(1, FILE_MS - 10_000)
        eventually { assertEquals(2 * FILE_MS - 10_000, runBlocking { progress(bookId) }?.positionMs) }
        assertFalse(progress(bookId)!!.finished)
    }

    @Test
    fun `unplayed on the loaded paused book keeps it out of continue listening`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 300_000)
        player.play()
        idle()
        player.pause()
        eventually { assertEquals(300_000L, runBlocking { progress(bookId) }?.positionMs) }

        // What the menu does: first the state at the start and hidden, then the loaded player to the start.
        progressSync.record(bookId, 0, 2 * FILE_MS, finished = false, force = true, hidden = true)
        player.seekTo(0, 0)
        quiet()

        assertEquals(0L, progress(bookId)!!.positionMs)
        assertTrue(progress(bookId)!!.hidden)

        // Playing brings it back.
        player.play()
        idle()
        player.pause()
        eventually { assertFalse(runBlocking { progress(bookId) }!!.hidden) }
    }

    @Test
    fun `after a long pause playback rewinds, after a short one it does not`() = runBlocking {
        val bookId = book()
        val longAgo = System.currentTimeMillis() - 3_600_000
        listener.restoredPaused(bookId, longAgo)
        load(bookId, positionMs = 200_000)

        player.play()
        eventually { assertEquals(200_000L - ResumeRule.DEFAULT_REWIND_S * 1000, player.currentPosition) }

        // Paused and played again right away: no further rewind.
        player.pause()
        idle()
        player.play()
        quiet()
        assertEquals(200_000L - ResumeRule.DEFAULT_REWIND_S * 1000, player.currentPosition)
    }

    @Test
    fun `after a long pause playback starts exactly where the user seeked to`() = runBlocking {
        settings.setRestartChapter(true)
        try {
            val bookId = book()
            listener.restoredPaused(bookId, System.currentTimeMillis() - 3_600_000)
            load(bookId, positionMs = 200_000)
            quiet()

            // 20 s into the second chapter: neither 10 s earlier nor at the start of the chapter.
            player.seekTo(CHAPTER_MS + 20_000)
            idle()
            player.play()
            quiet()
            assertEquals(CHAPTER_MS + 20_000, player.currentPosition)
        } finally {
            settings.setRestartChapter(false)
        }
    }

    @Test
    fun `a paused book started again at a chosen spot plays exactly there`() = runBlocking {
        settings.setRestartChapter(true)
        try {
            val bookId = book()
            load(bookId, positionMs = 200_000, startId = 1)
            listener.restoredPaused(bookId, System.currentTimeMillis() - 3_600_000)

            // A bookmark 20 s into the second chapter.
            load(bookId, positionMs = CHAPTER_MS + 20_000, startId = 2)
            player.play()
            quiet()
            assertEquals(CHAPTER_MS + 20_000, player.currentPosition)
        } finally {
            settings.setRestartChapter(false)
        }
    }

    @Test
    fun `the same queue coming again keeps a long pause`() = runBlocking {
        // The cast handover brings the items of the last start, another window of a long book rebuilt ones without a start.
        for (again in listOf(1L, null)) {
            val bookId = book("Book $again")
            load(bookId, positionMs = 200_000, startId = 1)
            listener.restoredPaused(bookId, System.currentTimeMillis() - 3_600_000)

            load(bookId, positionMs = 200_000, startId = again)
            player.play()
            eventually { assertEquals(200_000L - ResumeRule.DEFAULT_REWIND_S * 1000, player.currentPosition) }
            player.pause()
            idle()
        }
    }

    @Test
    fun `a jump outside the cast window ends a long pause too`() = runBlocking {
        val bookId = book(files = 3)
        listener.restoredPaused(bookId, System.currentTimeMillis() - 3_600_000)
        load(bookId, positionMs = FILE_MS + 60_000, windowStart = 1)

        assertTrue(listener.seekToTrack(0, 30_000))
        load(bookId, positionMs = 30_000)
        player.play()
        quiet()
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(30_000L, player.currentPosition)
    }

    @Test
    fun `a position adopted from another device keeps its pause`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 100_000)

        // Listened on elsewhere until an hour ago.
        db.bookDao().upsertProgress(
            BookProgressEntity(bookId, 200_000, 2 * FILE_MS, finished = false, updatedAt = System.currentTimeMillis() - 3_600_000),
        )
        eventually { assertEquals(200_000L, player.currentPosition) }

        player.play()
        eventually { assertEquals(200_000L - ResumeRule.DEFAULT_REWIND_S * 1000, player.currentPosition) }
    }

    @Test
    fun `a chapter jump into a file before the cast window loads a window there`() = runBlocking {
        val bookId = book(files = 3)
        // The player holds files 1 and 2; it stands 10 s into the third chapter (file 1).
        load(bookId, positionMs = FILE_MS + 10_000, windowStart = 1)

        // Back to the chapter start: in the window, no reload.
        assertTrue(listener.skipChapter(forward = false))
        idle()
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(0L, player.currentPosition)
        assertTrue(outsideWindow.isEmpty())

        // Once more: chapter 2 lies in file 0, outside the window.
        assertTrue(listener.skipChapter(forward = false))
        assertEquals(listOf(Triple(bookId, 0, CHAPTER_MS)), outsideWindow)

        // Directly by track index (chapter list, slider): in the window by its place there, not by its index.
        assertTrue(listener.seekToTrack(2, 30_000))
        idle()
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(30_000L, player.currentPosition)
    }

    @Test
    fun `a jump inside the cast window stops a window still loading for an earlier jump outside`() = runBlocking {
        // review4 rest (A3): chapter 12 (outside), then quickly chapter 2 (inside): the late window took the receiver back to 12.
        val bookId = book(files = 3)
        load(bookId, positionMs = FILE_MS + 10_000, windowStart = 1)

        assertTrue(listener.seekToTrack(0, 30_000))
        assertTrue(listener.seekToTrack(2, 10_000))

        assertEquals(1, cancelledWindows)
        idle()
        assertEquals(1, player.currentMediaItemIndex)
        eventually { assertEquals(2 * FILE_MS + 10_000, runBlocking { progress(bookId) }?.positionMs) }
    }

    @Test
    fun `a paused jump outside the cast window is saved`() = runBlocking {
        val bookId = book(files = 3)
        load(bookId, positionMs = FILE_MS + 10_000, windowStart = 1)

        // The new window comes without a seek; the jump is the new state all the same.
        assertTrue(listener.seekToTrack(0, 30_000))
        assertEquals(listOf(Triple(bookId, 0, 30_000L)), outsideWindow)
        eventually { assertEquals(30_000L, runBlocking { progress(bookId) }?.positionMs) }

        // As the receiver does: first an empty queue, then the new window. The old position must not come back.
        player.load(emptyList(), 0, 0)
        load(bookId, positionMs = 30_000)
        quiet()
        assertEquals(30_000L, progress(bookId)!!.positionMs)
    }

    @Test
    fun `a jump outside the cast window while playing saves the jump, not the old position or the end`() = runBlocking {
        val bookId = book(files = 3)
        // Five seconds before the end, within the tolerance of a stopped book.
        load(bookId, positionMs = 3 * FILE_MS - 5_000, windowStart = 1)
        player.play()
        idle()

        assertTrue(listener.seekToTrack(0, 30_000))
        assertEquals(listOf(Triple(bookId, 0, 30_000L)), outsideWindow)
        eventually { assertEquals(30_000L, runBlocking { progress(bookId) }?.positionMs) }

        // The receiver empties its queue, then the new window plays.
        player.load(emptyList(), 0, 0)
        load(bookId, positionMs = 30_000)
        quiet()
        assertEquals(30_000L, progress(bookId)!!.positionMs)
        assertFalse(progress(bookId)!!.finished)
    }

    @Test
    fun `the current chapter is reported and follows a seek`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 10_000)
        eventually { assertEquals("Chapter 1", chapters.lastOrNull()?.title) }

        player.seekTo(1, CHAPTER_MS + 10_000)
        eventually { assertEquals("Chapter 4", chapters.lastOrNull()?.title) }

        // Back: to the start of the chapter, which lies in the second file.
        assertTrue(listener.skipChapter(forward = false))
        idle()
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(CHAPTER_MS, player.currentPosition)
        // Within the first seconds of a chapter, back goes to the previous one, across the file boundary.
        assertTrue(listener.skipChapter(forward = false))
        idle()
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(0L, player.currentPosition)
        assertTrue(listener.skipChapter(forward = false))
        idle()
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(CHAPTER_MS, player.currentPosition)
    }

    @Test
    fun `the outro is skipped while casting although the phone slept most of the time`() = runBlocking {
        db.podcastDao().upsertFeed(PodcastFeedEntity("local:podcast", url = "https://example.org/feed", title = "Podcast", skipOutroS = 60))
        val episodeId = book("Episode", kind = BookKind.EPISODE, files = 1)
        player.remote = true
        load(episodeId, positionMs = 60_000)
        player.play()
        quiet()

        // The receiver is still before the outro.
        player.driftTo(FILE_MS - 120_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertTrue(remoteOutros.isEmpty())

        // Seven minutes of the episode, but the CPU was awake for twelve seconds only.
        player.driftTo(FILE_MS - 55_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertEquals(listOf(episodeId), remoteOutros)
        // No jump to the end of the file, where the receiver may stall; the episode counts as played nevertheless.
        assertEquals(FILE_MS - 55_000, player.currentPosition)
        eventually { assertTrue(runBlocking { progress(episodeId) }?.finished == true) }

        // Nothing follows: the service pauses, and that doesn't take the state back.
        player.pause()
        quiet()
        assertTrue(progress(episodeId)!!.finished)
        assertEquals(FILE_MS, progress(episodeId)!!.positionMs)
        assertEquals(listOf(episodeId), remoteOutros)
        assertTrue(endedEpisodes.isEmpty())
    }

    @Test
    fun `on the phone itself the outro is skipped with a jump to the end`() = runBlocking {
        db.podcastDao().upsertFeed(PodcastFeedEntity("local:podcast", url = "https://example.org/feed", title = "Podcast", skipOutroS = 60))
        val episodeId = book("Episode", kind = BookKind.EPISODE, files = 1)
        load(episodeId, positionMs = FILE_MS - 70_000)
        player.play()
        quiet()

        player.driftTo(FILE_MS - 60_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))

        assertTrue("jumped to the end", player.currentPosition >= FILE_MS)
        assertTrue(remoteOutros.isEmpty())
    }

    @Test
    fun `the chapter changes while casting although the phone slept most of the time`() = runBlocking {
        val bookId = book()
        player.remote = true
        load(bookId, positionMs = 10_000)
        player.play()
        eventually { assertEquals("Chapter 1", chapters.lastOrNull()?.title) }

        player.driftTo(CHAPTER_MS + 10_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))

        assertEquals("Chapter 2", chapters.lastOrNull()?.title)
    }

    @Test
    fun `mark as played stays even when the player pauses afterwards`() = runBlocking {
        val bookId = book()
        load(bookId, positionMs = 60_000)
        player.play()
        idle()

        assertTrue(listener.markFinished(bookId))
        player.pause()

        eventually { assertTrue(runBlocking { progress(bookId) }?.finished == true) }
        quiet()
        assertEquals(2 * FILE_MS, progress(bookId)!!.positionMs)
        assertTrue(progress(bookId)!!.finished)
    }

    @Test
    fun `an episode that plays to its end moves on`() = runBlocking {
        val episodeId = book("Episode", kind = BookKind.EPISODE, files = 1)
        load(episodeId, positionMs = FILE_MS - 5_000)
        player.play()
        idle()

        player.end()

        eventually { assertEquals(listOf(episodeId), endedEpisodes) }
        eventually { assertTrue(runBlocking { progress(episodeId) }?.finished == true) }
    }

    @Test
    fun `the book plays at its own speed, music at normal speed`() = runBlocking {
        val bookId = book()
        effects.setSpeed(bookId, 1.5f)
        load(bookId)
        eventually { assertEquals(1.5f, player.playbackParameters.speed) }

        player.load(listOf(MediaItem.Builder().setMediaId(MediaIds.song(7)).build()), 0, 0)
        eventually { assertEquals(1f, player.playbackParameters.speed) }
        assertNull(chapters.last())
    }

    @Test
    fun `a file that is no longer available is skipped`() = runBlocking {
        val bookId = book(files = 3)
        load(bookId, positionMs = 0, unavailable = setOf(0, 1))

        eventually { assertEquals(2, player.currentMediaItemIndex) }
        assertEquals(0L, player.currentPosition)
    }

    @Test
    fun `the device sync learns which book plays, also while it buffers, and none once it pauses, ends or music plays`() = runBlocking {
        // review6 X27: the sync leaves the state of exactly this book alone.
        val playing = progressSync.playing
        val bookId = book()
        load(bookId, positionMs = 60_000)
        assertFalse("only loaded", playing.isPlaying(bookId))

        player.play()
        eventually { assertTrue(playing.isPlaying(bookId)) }
        player.buffer()
        assertTrue("buffering with play requested", playing.isPlaying(bookId))
        player.ready()

        player.pause()
        eventually { assertFalse(playing.isPlaying(bookId)) }

        player.play()
        eventually { assertTrue(playing.isPlaying(bookId)) }
        player.end()
        eventually { assertFalse("ended", playing.isPlaying(bookId)) }

        load(bookId, positionMs = 60_000)
        player.play()
        eventually { assertTrue(playing.isPlaying(bookId)) }
        player.load(listOf(MediaItem.Builder().setMediaId(MediaIds.song(7)).build()), 0, 0)
        eventually { assertFalse("music", playing.isPlaying(bookId)) }

        load(bookId, positionMs = 60_000)
        player.play()
        eventually { assertTrue(playing.isPlaying(bookId)) }
        listener.finish()
        assertFalse("service ended", playing.isPlaying(bookId))
    }

    /** Holds seeks back while [holdSeeks], as the cast player does while it refills the receiver's queue; [releaseSeeks] carries them out. */
    private class HoldingPlayer(player: Player) : ForwardingPlayer(player) {
        var holdSeeks = false
        val held = mutableListOf<Pair<Int, Long>>()

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            if (holdSeeks) held += mediaItemIndex to positionMs else super.seekTo(mediaItemIndex, positionMs)
        }

        fun releaseSeeks() {
            holdSeeks = false
            held.toList().also { held.clear() }.forEach { (index, position) -> super.seekTo(index, position) }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** Holds a queue and a position the test sets; plays nothing by itself. */
    private class BookPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        private var items: List<MediaItem> = emptyList()

        /** Every load brings new entries, also for the same files, as in ExoPlayer and on the receiver. */
        private var loads = 0
        private var index = 0
        private var positionMs = 0L
        private var playWhenReady = false
        private var state = Player.STATE_IDLE
        private var speed = 1f

        /** Plays on a cast receiver: the position runs on there by itself ([driftTo]). */
        var remote = false

        fun load(items: List<MediaItem>, index: Int, positionMs: Long) {
            this.items = items
            loads++
            this.index = index
            this.positionMs = positionMs
            state = Player.STATE_READY
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }

        /** Playback went on to [positionMs] in the current file. */
        fun moveTo(positionMs: Long) {
            this.positionMs = positionMs
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }

        /** The receiver went on to [positionMs]; as with the cast player, that is no event ([remote]). */
        fun driftTo(positionMs: Long) {
            this.positionMs = positionMs
        }

        /** Waits for data, as a stream does. */
        fun buffer() {
            state = Player.STATE_BUFFERING
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun ready() {
            state = Player.STATE_READY
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }

        /** Played to the end of the last file. */
        fun end() {
            positionMs = FILE_MS
            state = Player.STATE_ENDED
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(items.map { MediaItemData.Builder(loads to it.mediaId).setMediaItem(it).setDurationUs(FILE_MS * 1_000).build() })
            .setCurrentMediaItemIndex(if (items.isEmpty()) C.INDEX_UNSET else index)
            .apply { if (remote) setContentPositionMs { positionMs } else setContentPositionMs(positionMs) }
            .setDeviceInfo(DeviceInfo.Builder(if (remote) DeviceInfo.PLAYBACK_TYPE_REMOTE else DeviceInfo.PLAYBACK_TYPE_LOCAL).build())
            .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (items.isEmpty()) Player.STATE_IDLE else state)
            .setPlaybackParameters(PlaybackParameters(speed))
            .build()

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            this.playWhenReady = playWhenReady
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            if (mediaItemIndex != C.INDEX_UNSET) index = mediaItemIndex
            this.positionMs = positionMs.coerceAtLeast(0)
            if (state == Player.STATE_ENDED) state = Player.STATE_READY
            return Futures.immediateVoidFuture()
        }

        override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
            speed = playbackParameters.speed
            return Futures.immediateVoidFuture()
        }
    }

    private companion object {
        const val FILE_MS = 600_000L
        const val CHAPTER_MS = 300_000L
    }
}
