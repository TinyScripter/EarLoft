package de.kleinabersmart.earloft.core.download

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.podcast.ContinueListening
import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.FavoriteSizeRow
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.model.BookWithProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Optional
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The automatic downloads under a [SharedDownloadLimit] (car, concept 18.8): [planSharedLimit] picks from the first episodes and
 * books of "Continue listening" and the favorites, newest first; exactly these are downloaded, everything else goes – a finished
 * episode or book as soon as it leaves "Continue listening", an unfavorited song with its favorite, the oldest favorites when
 * "Continue listening" needs the room. Only what is loaded in the player keeps its files. Downloads run on Wi-Fi as their own
 * jobs say; with anything waiting, a job for Garage Mode follows ([GarageDownloadWorker]).
 *
 * Without the binding (phone, watch) nothing runs.
 */
@Singleton
class SharedLimitDownloads @Inject constructor(
    @param:ApplicationContext private val context: Context,
    limit: Optional<SharedDownloadLimit>,
    private val settings: SharedLimitSettings,
    private val continueListening: ContinueListening,
    private val books: BookRepository,
    private val queue: EpisodeQueue,
    private val bookDao: BookDao,
    private val podcastDao: PodcastDao,
    private val episodeStorage: EpisodeStorage,
    private val bookStorage: BookStorage,
    private val episodeDownloads: EpisodeDownloads,
    private val bookDownloads: BookDownloads,
    private val music: DownloadRepository,
    private val bookCovers: BookCovers,
) {
    private val rules: SharedDownloadLimit? = limit.orElse(null)
    private val started = AtomicBoolean(false)
    private val lock = Mutex()

    /** Counts up when a book's file list couldn't be fetched, to try again a while later without another change. */
    private val retries = MutableStateFlow(0)

    /** Episodes and books whose image is on the device ([cacheCovers]); only touched under [lock]. */
    private val coversCached = HashSet<Long>()

    /** What the downloads in this app take: songs, episodes and books. */
    val usedBytes: Flow<Long> =
        combine(music.overview().map { it.usedBytes }, bookDao.observeTrackTotals().map { it.doneBytes }) { songs, spoken -> songs + spoken }
            .distinctUntilChanged()

    /** Once at app start; [loadedBookId] is what the player has loaded. */
    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope, loadedBookId: Flow<Long?>) {
        val rules = rules ?: return
        if (!started.compareAndSet(false, true)) return
        // Positions change every few seconds while listening; only the chosen ones and their durations matter.
        val episodes = continueListening.episodes.map { it.firstServed(rules.episodes) }.distinctUntilChanged()
        val books = books.continueListening(startOrder = queue.order).map { it.firstServed(rules.books) }.distinctUntilChanged()
        // A finished file turns its estimate into its size, which changes the room left for the others.
        val finished = bookDao.observeTrackTotals().map { it.doneBytes }.distinctUntilChanged()
        val player = combine(loadedBookId, finished, retries, ::Player)
        scope.launch {
            combine(settings.choice, episodes, books, music.favoritesNewestFirst().distinctUntilChanged(), player, ::Input)
                .sample(SAMPLE_MS)
                .distinctUntilChanged()
                // One after the other, never cancelled halfway: a cancelled cleanup left entries without their files before.
                .collect { input -> lock.withLock { apply(input, scope) } }
        }
    }

    /** "Delete all" in the car: every download goes; what is switched on downloads again on the next Wi-Fi. */
    suspend fun deleteAll() = lock.withLock {
        bookDao.bookIdsWithDownload().forEach { reset(it) }
        music.removeAllUnexcluded()
    }

    /** Whether files wait for or are in their download (songs, episodes, books). */
    internal suspend fun hasPending(): Boolean =
        podcastDao.countPendingDownloads() > 0 || bookDao.countPendingBookDownloads() > 0 || music.hasPending()

    /** Starts the download jobs of what is waiting again, in case they were lost ([GarageDownloadWorker]). */
    internal suspend fun resumeJobs() {
        music.resumePending()
        episodeDownloads.resume()
        if (bookDao.countPendingBookDownloads() > 0) bookDownloads.continueOnWifi()
    }

    private suspend fun apply(input: Input, scope: CoroutineScope) {
        val choice = input.choice
        val episodes = if (choice.episodes) input.episodes else emptyList()
        val books = if (choice.books) input.books else emptyList()
        val songs = if (choice.music) input.favorites else emptyList()
        val candidateIds = (episodes + books).map { it.id }
        val files = bookDao.fileTotals(candidateIds).associateBy { it.bookId }
        val known = settings.knownSizes()
        val sized = { item: Spoken ->
            val row = files[item.id]
            val bytes = spokenBytes(item.durationMs, row?.total ?: 0, row?.done ?: 0, row?.doneBytes ?: 0, known[item.id] ?: 0)
            SizedCandidate(item.id, bytes)
        }
        val sizedEpisodes = episodes.map(sized)
        val sizedBooks = books.map(sized)
        val plan = planSharedLimit(
            episodes = sizedEpisodes,
            books = sizedBooks,
            songs = songs.map { SizedCandidate(it.songId, songBytes(it.durationMs, it.sizeBytes, it.bitRate)) },
            limitBytes = choice.limitGb * BYTES_PER_GB,
        )
        // Before the files go: what a candidate really took, so the next plan doesn't estimate it small and fetch it again.
        val learned = sizesToRemember(sizedEpisodes + sizedBooks, plan.bookIds, { files[it]?.doneBytes ?: 0 }, known)
        if (learned.isNotEmpty() || known.keys.any { it !in candidateIds }) settings.updateKnownSizes(learned, candidateIds.toSet())
        val keep = plan.bookIds + listOfNotNull(input.player.loaded)
        val dropped = bookDao.bookIdsWithDownload().filter { it !in keep }
        dropped.forEach { reset(it) }
        if (plan.episodes.sumOf { bookDao.queueWanted(it) } > 0) episodeDownloads.resume()
        if (plan.books.isNotEmpty() && !bookDownloads.queueWanted(plan.books)) {
            // A file list the server didn't deliver: once more later, even if nothing else changes.
            scope.launch {
                delay(DETAILS_RETRY_MS)
                retries.value++
            }
        }
        music.reconcileSelection(plan.songs)
        cacheCovers(plan.bookIds, scope)
        Log.i(TAG, "Planned ${plan.episodes.size} episodes, ${plan.books.size} books, ${plan.songs.size} songs; dropped ${dropped.size}")
        if (hasPending()) GarageDownloadWorker.schedule(context)
    }

    /**
     * The images of the chosen episodes and books, so they show without a network like their audio plays: the car's media app
     * only asks for an image once the title is on screen, and one downloaded overnight was never there. The covers of
     * downloaded albums come with the song downloads ([DownloadWorker]). Beside the planning: an image may take a while.
     */
    private fun cacheCovers(bookIds: Set<Long>, scope: CoroutineScope) {
        coversCached.retainAll(bookIds)
        val missing = bookIds - coversCached
        if (missing.isEmpty()) return
        // Once per app start, also for one without an image or with a server that doesn't answer: the plan runs on every change.
        coversCached += missing
        scope.launch {
            for (bookId in missing) {
                try {
                    bookCovers.ensureCached(bookId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Image of $bookId not loadable", e)
                }
            }
        }
    }

    /** Back to "never downloaded" with all files gone; not cancellable, so the entry and its files stay in step. */
    private suspend fun reset(bookId: Long) = withContext(NonCancellable + Dispatchers.IO) {
        val paths = bookDao.otherTrackFiles(bookId, trackIndex = NO_TRACK)
        bookDao.resetDownload(bookId)
        paths.forEach { File(it).delete() }
        episodeStorage.delete(bookId, filePath = null)
        bookStorage.delete(bookId)
    }

    private fun List<BookWithProgress>.firstServed(count: Int): List<Spoken> =
        filter { !it.book.isLocal }.take(count).map { Spoken(it.book.id, it.book.durationMs) }

    private data class Spoken(val id: Long, val durationMs: Long)

    private data class Input(
        val choice: SharedLimitChoice,
        val episodes: List<Spoken>,
        val books: List<Spoken>,
        val favorites: List<FavoriteSizeRow>,
        val player: Player,
    )

    /** [loaded] in the player; [finishedBytes] and [retry] only to plan again when they change. */
    private data class Player(val loaded: Long?, val finishedBytes: Long, val retry: Int)

    private companion object {
        const val TAG = "SharedLimitDownloads"
        const val SAMPLE_MS = 5_000L
        const val DETAILS_RETRY_MS = 10 * 60 * 1000L

        /** No file has this index: [BookDao.otherTrackFiles] then returns all of them. */
        const val NO_TRACK = -1
    }
}
