package de.kleinabersmart.earloft.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.stats.MusicStatsRepository
import de.kleinabersmart.earloft.core.model.MusicYearReview
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.asLoadStateOrMissing

/** The year review of [year] (concept 8 "Music statistics"); read once when the page opens. */
@HiltViewModel(assistedFactory = MusicYearReviewViewModel.Factory::class)
class MusicYearReviewViewModel @AssistedInject constructor(
    @Assisted private val year: Int,
    repository: MusicStatsRepository,
    private val libraryRepository: LibraryRepository,
    private val playbackConnection: PlaybackConnection,
) : ViewModel() {

    /** [LoadState.Missing] if nothing was played in the year (any more: a server was switched off since). */
    val review: StateFlow<LoadState<MusicYearReview>> = flow { emit(repository.yearReview(year)) }
        .asLoadStateOrMissing()
        .stateIn(viewModelScope, SharingStarted.Eagerly, LoadState.Loading)

    /** Plays the year's top songs starting from [songId]. */
    fun playTopSongs(songId: Long) {
        val songIds = (review.value as? LoadState.Ready)?.value?.topSongs?.mapNotNull { it.id } ?: return
        playSongs(songIds, songId)
    }

    /** Plays a single song (the year's first). */
    fun playSong(songId: Long) = playSongs(listOf(songId), songId)

    private fun playSongs(songIds: List<Long>, songId: Long) {
        viewModelScope.launch {
            val songs = libraryRepository.songs(songIds)
            val index = songs.indexOfFirst { it.id == songId }
            if (index >= 0) playbackConnection.play(songs, startIndex = index)
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(year: Int): MusicYearReviewViewModel
    }
}
