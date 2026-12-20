package de.kleinabersmart.earloft.ui.spoken

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.stats.BookYearReviews
import de.kleinabersmart.earloft.core.model.BookYearReview
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.asLoadStateOrMissing
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn

/** The audiobook year review of [year] (concept 12.2 "Statistics"); read once when the page opens. */
@HiltViewModel(assistedFactory = BookYearReviewViewModel.Factory::class)
class BookYearReviewViewModel @AssistedInject constructor(
    @Assisted private val year: Int,
    reviews: BookYearReviews,
) : ViewModel() {

    /** [LoadState.Missing] if nothing was finished or heard in the year. */
    val review: StateFlow<LoadState<BookYearReview>> = flow { emit(reviews.review(year)) }
        .asLoadStateOrMissing()
        .stateIn(viewModelScope, SharingStarted.Eagerly, LoadState.Loading)

    @AssistedFactory
    interface Factory {
        fun create(year: Int): BookYearReviewViewModel
    }
}
