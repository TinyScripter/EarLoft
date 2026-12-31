package de.kleinabersmart.earloft.ui.playlists

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.repository.PlaylistRepository
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistRepository
import de.kleinabersmart.earloft.core.download.DownloadEstimate
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.model.AlbumOfflineStatus
import de.kleinabersmart.earloft.core.model.SmartPlaylist
import de.kleinabersmart.earloft.core.model.SmartPlaylistContents
import de.kleinabersmart.earloft.core.model.Song
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.ui.components.SongActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.random.Random
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.asLoadStateOrMissing

/** The page of a dynamic playlist: its songs right now, playing, downloading, saving as a fixed playlist. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = SmartPlaylistViewModel.Factory::class)
class SmartPlaylistViewModel @AssistedInject constructor(
    @Assisted private val smartPlaylistId: Long,
    private val repository: SmartPlaylistRepository,
    private val playlistRepository: PlaylistRepository,
    private val favoritesRepository: FavoritesRepository,
    private val playbackConnection: PlaybackConnection,
    private val downloadRepository: DownloadRepository,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
    savedStateHandle: SavedStateHandle,
) : ViewModel(), SongActions {

    /**
     * A random order stays as it is while the page is open, also across rotation: the list doesn't jump under the finger when a song
     * is played or becomes a favorite (concept 1.4). "Shuffle" plays it anew anyway.
     */
    private val seed: Long = savedStateHandle.get<Long>(SEED_KEY) ?: Random.nextLong().also { savedStateHandle[SEED_KEY] = it }

    val playlist: StateFlow<LoadState<SmartPlaylist>> = repository.observe(smartPlaylistId)
        .asLoadStateOrMissing()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LoadState.Loading)

    /** `null` until counted. Again whenever the rules change. */
    val contents: StateFlow<SmartPlaylistContents?> = repository.observe(smartPlaylistId)
        .filterNotNull()
        .map { it.spec }
        .distinctUntilChanged()
        .flatMapLatest { repository.contents(it, seed) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Against all current matches: that's what a download fetches (concept 1.6). While the playlist is kept up to date, against the
     * songs chosen for that: the matches already change when one of them is played, the downloads only about once a day.
     */
    val offline: StateFlow<AlbumOfflineStatus> = combine(
        contents.filterNotNull(),
        repository.observeSelection(smartPlaylistId),
        downloadRepository.songStatuses(),
    ) { contents, kept, lookup ->
        lookup.statusOf(kept ?: contents.matchingSongIds)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlbumOfflineStatus.EMPTY)

    private val _keepConfirmation = MutableStateFlow<DownloadEstimate?>(null)

    /** Set while the page asks whether to keep a playlist without a limit downloaded: what that takes right now. */
    val keepConfirmation: StateFlow<DownloadEstimate?> = _keepConfirmation.asStateFlow()

    fun play(startIndex: Int = 0) {
        songs()?.let { playbackConnection.play(it, startIndex) }
    }

    fun shuffle() {
        songs()?.let { playbackConnection.play(it, shuffle = true) }
    }

    fun playNext() {
        songs()?.let(playbackConnection::playNext)
    }

    fun addToQueue() {
        songs()?.let(playbackConnection::addToQueue)
    }

    fun download() {
        viewModelScope.launch { downloadRepository.downloadSmartPlaylist(smartPlaylistId) }
    }

    fun removeDownload() {
        viewModelScope.launch { downloadRepository.removeSmartPlaylist(smartPlaylistId) }
    }

    /**
     * Keeps the playlist downloaded and up to date, or no longer. Without a limit in its rules that can be the whole library, so
     * this asks first ([keepConfirmation]), unless nothing has to be downloaded.
     */
    fun setKeepDownloaded(keep: Boolean) {
        viewModelScope.launch {
            val unlimited = keep && repository.get(smartPlaylistId)?.spec?.limit == null
            val estimate = if (unlimited) repository.songIdsToDownload(smartPlaylistId)?.let { downloadRepository.estimate(it) } else null
            if (estimate != null && estimate.songCount > 0) {
                _keepConfirmation.value = estimate
            } else {
                repository.setKeepDownloaded(smartPlaylistId, keep)
            }
        }
    }

    /** The answer to [keepConfirmation]. */
    fun answerKeepConfirmation(keep: Boolean) {
        _keepConfirmation.value = null
        if (keep) viewModelScope.launch { repository.setKeepDownloaded(smartPlaylistId, true) }
    }

    fun rename(name: String) {
        viewModelScope.launch { repository.rename(smartPlaylistId, name) }
    }

    /** [onDeleted] only afterwards – navigating back ends the `viewModelScope`. */
    fun delete(onDeleted: () -> Unit) {
        viewModelScope.launch {
            repository.delete(smartPlaylistId)
            onDeleted()
        }
    }

    /**
     * A fixed playlist with the songs as shown, in their order, on the device or on a server. In the app scope: on a server it
     * takes a moment, and the page may be left right away.
     */
    fun saveAsFixed(name: String, serverSourceId: String?) {
        val songIds = songs()?.map { it.id } ?: return
        applicationScope.launch { playlistRepository.create(name, serverSourceId, songIds) }
    }

    override fun playNext(song: Song) = playbackConnection.playNext(listOf(song))

    override fun addToQueue(song: Song) = playbackConnection.addToQueue(listOf(song))

    override fun toggleFavorite(song: Song) {
        viewModelScope.launch { favoritesRepository.setFavorite(song.id, !song.isFavorite) }
    }

    private fun songs(): List<Song>? = contents.value?.songs?.takeIf { it.isNotEmpty() }

    @AssistedFactory
    interface Factory {
        fun create(smartPlaylistId: Long): SmartPlaylistViewModel
    }

    private companion object {
        const val SEED_KEY = "seed"
    }
}
