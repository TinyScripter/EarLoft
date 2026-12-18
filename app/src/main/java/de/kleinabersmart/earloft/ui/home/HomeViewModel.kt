package de.kleinabersmart.earloft.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.sync.LibrarySyncer
import de.kleinabersmart.earloft.core.model.Album
import de.kleinabersmart.earloft.core.model.Artist
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import de.kleinabersmart.earloft.core.ui.orOnError

data class HomeUiState(
    val recentlyAdded: List<Album> = emptyList(),
    val rediscover: List<Album> = emptyList(),
    val recentlyPlayed: List<Album> = emptyList(),
    val mostPlayed: List<Album> = emptyList(),
    val randomArtists: List<Artist> = emptyList(),
    val randomAlbums: List<Album> = emptyList(),
    /** A sync someone waits for: the progress bar. */
    val isSyncing: Boolean = false,
    /** Only a long scan of a file share runs; it shows in its server row and notification, Home only says so while still empty. */
    val isScanning: Boolean = false,
    val isLoading: Boolean = true,
    val isFailed: Boolean = false,
) {
    val isEmpty: Boolean get() = !isLoading && !isFailed && recentlyAdded.isEmpty() && randomAlbums.isEmpty()
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    libraryRepository: LibraryRepository,
    librarySyncer: LibrarySyncer,
) : ViewModel() {

    // Nested instead of the array combine: that way a swapped order is caught at compile time.
    val state: StateFlow<HomeUiState> = combine(
        combine(
            libraryRepository.recentlyAddedAlbums(),
            libraryRepository.rediscoverAlbums(),
            libraryRepository.recentlyPlayedAlbums(),
            ::Triple,
        ),
        combine(libraryRepository.mostPlayedAlbums(), libraryRepository.randomArtists(), libraryRepository.randomAlbums(), ::Triple),
        combine(librarySyncer.activeSyncs, librarySyncer.shortSyncs, ::Pair),
    ) { (added, rediscover, played), (mostPlayed, artists, albums), (syncs, shortSyncs) ->
        HomeUiState(
            recentlyAdded = added,
            rediscover = rediscover,
            recentlyPlayed = played,
            mostPlayed = mostPlayed,
            randomArtists = artists,
            randomAlbums = albums,
            isSyncing = shortSyncs > 0,
            isScanning = syncs > shortSyncs,
            isLoading = false,
        )
    }
        .orOnError(HomeUiState(isLoading = false, isFailed = true))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())
}
