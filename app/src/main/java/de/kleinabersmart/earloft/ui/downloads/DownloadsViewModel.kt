package de.kleinabersmart.earloft.ui.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.podcast.FeedDownload
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.spoken.BookDownload
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.download.BookDownloadProgress
import de.kleinabersmart.earloft.core.download.BookDownloads
import de.kleinabersmart.earloft.core.download.BookTransfer
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.download.DownloadSpace
import de.kleinabersmart.earloft.core.download.EpisodeDownloads
import de.kleinabersmart.earloft.core.model.Book
import de.kleinabersmart.earloft.ui.spoken.isGoneFromArdSounds
import de.kleinabersmart.earloft.core.model.DownloadOverview
import de.kleinabersmart.earloft.core.model.DownloadedAlbum
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import de.kleinabersmart.earloft.core.ui.orOnError

/** A book that is downloaded, downloading or waiting (or whose download failed). */
data class DownloadedBook(val book: Book, val download: BookDownload) {
    /** Its source no longer has it, or some of its downloaded files: deleted, they can't be played again (review6 XN14). */
    val lostWhenRemoved: Boolean get() = book.isGoneFromArdSounds() || download.onlyHereFiles > 0
}

data class DownloadsUiState(
    val overview: DownloadOverview = DownloadOverview.EMPTY,
    val albums: List<DownloadedAlbum> = emptyList(),
    val books: List<DownloadedBook> = emptyList(),
    val podcasts: List<FeedDownload> = emptyList(),
    val isLoading: Boolean = true,
    val isFailed: Boolean = false,
    /** Downloads wait because there is not enough storage (review H7). */
    val storageShort: Boolean = false,
    /** Bytes of the downloads in hidden areas: not shown and not removed by "Remove all", but they take up space (review2 Z17). */
    val hiddenBytes: Long = 0,
)

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val downloadRepository: DownloadRepository,
    private val books: BookRepository,
    private val bookDownloads: BookDownloads,
    private val podcastRepository: PodcastRepository,
    private val episodeDownloads: EpisodeDownloads,
    bookProgress: BookDownloadProgress,
    private val spokenSettings: SpokenSettings,
    space: DownloadSpace,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) : ViewModel() {

    /** Deleting finishes in the app scope: "Back" right after "Delete all" must not stop it midway (review D13, H12). */
    private fun act(block: suspend CoroutineScope.() -> Unit) {
        applicationScope.launch(Dispatchers.Main.immediate, block = block)
    }

    val state: StateFlow<DownloadsUiState> = combine(
        downloadRepository.overview(),
        downloadRepository.downloadedAlbums(),
        books.books(),
        books.downloads(),
        podcastRepository.feedDownloads(),
    ) { overview, albums, allBooks, downloads, podcasts ->
        val shown = setOf(TrackDownload.DONE, TrackDownload.QUEUED, TrackDownload.RUNNING, TrackDownload.FAILED)
        val downloadedBooks = allBooks.mapNotNull { item ->
            downloads[item.book.id]?.takeIf { it.state in shown }?.let { DownloadedBook(item.book, it) }
        }
        // The "used" header line counts the music; the downloaded books and episodes are added.
        val used = overview.usedBytes + downloadedBooks.sumOf { it.download.bytes } + podcasts.sumOf { it.bytes }
        DownloadsUiState(
            overview = overview.copy(usedBytes = used),
            albums = albums,
            books = downloadedBooks,
            podcasts = podcasts,
            isLoading = false,
        )
    }.combine(spokenSettings.areas) { state, areas ->
        // Hidden areas (Appearance and sections) aren't shown in the overview; "used" still counts everything.
        val bookBytes = state.books.sumOf { it.download.bytes }
        val podcastBytes = state.podcasts.sumOf { it.bytes }
        val musicBytes = state.overview.usedBytes - bookBytes - podcastBytes
        state.copy(
            albums = state.albums.takeIf { SpokenMode.MUSIC in areas }.orEmpty(),
            books = state.books.takeIf { SpokenMode.BOOKS in areas }.orEmpty(),
            podcasts = state.podcasts.takeIf { SpokenMode.PODCASTS in areas }.orEmpty(),
            hiddenBytes = (if (SpokenMode.MUSIC in areas) 0 else musicBytes) +
                (if (SpokenMode.BOOKS in areas) 0 else bookBytes) +
                (if (SpokenMode.PODCASTS in areas) 0 else podcastBytes),
        )
    }.combine(space.isShort) { state, short -> state.copy(storageShort = short) }
        .orOnError(DownloadsUiState(isLoading = false, isFailed = true))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsUiState())

    /** Bytes of the books currently downloading. */
    val transfers: StateFlow<Map<Long, BookTransfer>> = bookProgress.transfers

    fun retryFailed() {
        act { downloadRepository.retryFailed() }
    }

    fun removeAlbum(albumId: Long) {
        act { downloadRepository.removeAlbum(albumId) }
    }

    fun removeBook(bookId: Long) {
        act { bookDownloads.remove(bookId) }
    }

    fun removeFeed(feedId: String) {
        act { episodeDownloads.removeFeed(feedId) }
    }

    /** All music downloads (albums, playlists, favorites). */
    fun removeAllMusic() {
        act { downloadRepository.removeAll() }
    }

    fun removeAllBooks() {
        act {
            books.downloads().first().filterValues { it.state != TrackDownload.NONE }.keys.forEach { bookDownloads.remove(it) }
        }
    }

    fun removeAllPodcasts() {
        act { episodeDownloads.removeAll() }
    }

    /** Only the areas shown: what one doesn't see shouldn't go with one tap; a hidden area is not given up (review2 Z17). */
    fun removeAll() {
        act {
            val areas = spokenSettings.areas.first()
            if (SpokenMode.MUSIC in areas) removeAllMusic()
            if (SpokenMode.BOOKS in areas) removeAllBooks()
            if (SpokenMode.PODCASTS in areas) removeAllPodcasts()
        }
    }
}
