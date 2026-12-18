package de.kleinabersmart.earloft.ui.spoken

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.stats.StatsRepository
import de.kleinabersmart.earloft.core.model.PodcastYearReview
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.asLoadStateOrMissing

/** The podcast year review of [year] (concept 12.2 "Statistics"); read once when the page opens. */
@HiltViewModel(assistedFactory = PodcastYearReviewViewModel.Factory::class)
class PodcastYearReviewViewModel @AssistedInject constructor(
    @Assisted private val year: Int,
    repository: StatsRepository,
) : ViewModel() {

    /** [LoadState.Missing] if nothing was counted in the year (any more: the statistics were reset since). */
    val review: StateFlow<LoadState<PodcastYearReview>> = flow { emit(repository.podcastYearReview(year)) }
        .asLoadStateOrMissing()
        .stateIn(viewModelScope, SharingStarted.Eagerly, LoadState.Loading)

    @AssistedFactory
    interface Factory {
        fun create(year: Int): PodcastYearReviewViewModel
    }
}
