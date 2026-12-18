package de.kleinabersmart.earloft.ui.spoken

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.stats.StatsRepository
import de.kleinabersmart.earloft.core.model.PodcastStats
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.asLoadState

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PodcastStatsViewModel @Inject constructor(repository: StatsRepository) : ViewModel() {
    /** The selected period: a year, the last days, or neither ("Total"). */
    private data class Period(val year: Int? = null, val recentDays: Int? = null)

    private val period = MutableStateFlow(Period())

    val stats: StateFlow<LoadState<PodcastStats>> = period
        // Inside, so that a failed query doesn't end the year selection; a database error used to end the app (review2 J49), and
        // then left the page loading for good (review6 X64).
        .flatMapLatest { repository.podcastStats(year = it.year, recentDays = it.recentDays).asLoadState() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LoadState.Loading)

    /** Shows this year's numbers; `null` for "Total". */
    fun selectYear(value: Int?) {
        period.value = Period(year = value)
    }

    /** Shows the numbers of the last [days] days up to today. */
    fun selectRecentDays(days: Int) {
        period.value = Period(recentDays = days)
    }

    companion object {
        /** The selectable "last N days" next to "Total" and the years. */
        val RECENT_DAYS = listOf(7, 30)
    }
}
