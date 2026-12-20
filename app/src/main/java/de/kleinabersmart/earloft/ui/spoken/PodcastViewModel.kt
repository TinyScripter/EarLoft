package de.kleinabersmart.earloft.ui.spoken

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.podcast.ContinueListening
import de.kleinabersmart.earloft.core.data.podcast.PodcastRefresher
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.podcast.PodcastSettings
import de.kleinabersmart.earloft.core.data.podcast.RecentlyAdded
import de.kleinabersmart.earloft.core.model.FeedSort
import de.kleinabersmart.earloft.core.model.sortedFeeds
import de.kleinabersmart.earloft.core.model.allTags
import de.kleinabersmart.earloft.core.model.withTag
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.core.model.PodcastFeed
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.asLoadState
import de.kleinabersmart.earloft.core.ui.orOnError

@HiltViewModel
class PodcastViewModel @Inject constructor(
    private val podcasts: PodcastRepository,
    private val refresher: PodcastRefresher,
    private val launcher: BookLauncher,
    private val playback: PlaybackConnection,
    continueListening: ContinueListening,
    private val recentlyAdded: RecentlyAdded,
    private val settings: PodcastSettings,
) : ViewModel() {

    /** Just a row above the subscriptions; without its own hint, it simply disappears on error. */
    val continueListening: StateFlow<List<BookWithProgress>> = continueListening.episodes
        .orOnError(emptyList())
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** "Recently added" on start; like "Continue listening" without its own hint on error. */
    val recent: StateFlow<List<BookWithProgress>> = recentlyAdded.episodes
        .orOnError(emptyList())
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Empties "Recently added" until newer episodes arrive (after the confirmation on the shelf). */
    fun clearRecent() {
        viewModelScope.launch { recentlyAdded.clear() }
    }

    /** How the subscriptions are ordered (start and "Subscriptions" tab). */
    val feedSort: StateFlow<FeedSort> = settings.feedSort
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FeedSort.NAME)

    private val feedStats = podcasts.feedStats().orOnError(emptyMap())

    /** Number of new episodes per subscription for the tiles. */
    val newEpisodeCounts: StateFlow<Map<String, Int>> = feedStats
        .map { stats -> stats.mapValues { it.value.newEpisodes } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val allFeeds = podcasts.feeds.orOnError(emptyList())

    /** All tags of the subscriptions, for the filter chips (none: no chips). */
    val tags: StateFlow<List<String>> = allFeeds.map { it.allTags() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The tag the subscriptions are filtered by, in its current spelling; `null` = all, also once no subscription has it anymore. */
    val feedTag: StateFlow<String?> = combine(tags, settings.feedTag) { tags, chosen ->
        chosen?.let { tag -> tags.firstOrNull { it.equals(tag, ignoreCase = true) } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val feeds: StateFlow<LoadState<List<PodcastFeed>>> =
        combine(podcasts.feeds, settings.feedSort, feedStats, settings.feedTag) { feeds, sort, stats, tag ->
            // A tag no subscription has anymore filters nothing (withTag would leave the list empty).
            val shownTag = tag?.takeIf { chosen -> feeds.any { feed -> feed.tags.any { it.equals(chosen, ignoreCase = true) } } }
            feeds.withTag(shownTag).sortedFeeds(sort, stats)
        }
            .asLoadState()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LoadState.Loading)

    fun setFeedSort(sort: FeedSort) {
        viewModelScope.launch { settings.setFeedSort(sort) }
    }

    fun setFeedTag(tag: String?) {
        viewModelScope.launch { settings.setFeedTag(tag) }
    }

    /** Renames a tag on all subscriptions; the filter follows it. */
    fun renameTag(old: String, new: String) {
        viewModelScope.launch {
            podcasts.renameTag(old, new)
            if (feedTag.value.equals(old, ignoreCase = true)) settings.setFeedTag(new)
        }
    }

    /** Removes a tag from all subscriptions; the filter then shows all of them again. */
    fun removeTag(tag: String) {
        viewModelScope.launch {
            podcasts.renameTag(tag, null)
            if (feedTag.value.equals(tag, ignoreCase = true)) settings.setFeedTag(null)
        }
    }

    fun refreshAll() = refresher.refreshAll()

    /** The episode currently playing (not: paused). */
    val playingBookId: StateFlow<Long?> = playback.state
        .map { if (it.isPlaying) it.spoken?.bookId else null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * If the episode is playing, it pauses; if it is loaded and paused, it continues; otherwise it starts or resumes
     * (and is then at the very front of "Continue listening").
     */
    fun playOrPause(bookId: Long) {
        if (playback.state.value.spoken?.bookId == bookId) playback.togglePlayPause() else launcher.play(bookId)
    }
}
