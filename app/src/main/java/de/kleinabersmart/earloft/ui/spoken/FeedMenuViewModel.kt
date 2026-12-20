package de.kleinabersmart.earloft.ui.spoken

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.podcast.ContinueListening
import de.kleinabersmart.earloft.core.data.podcast.PodcastRefresher
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.podcast.firstUnheard
import de.kleinabersmart.earloft.core.download.EpisodeDownloads
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.core.playback.ServicePlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import de.kleinabersmart.earloft.core.model.allTags
import kotlinx.coroutines.launch
import javax.inject.Inject
import de.kleinabersmart.earloft.core.ui.orOnError

/** What a subscription's menu currently offers. */
data class FeedMenuState(
    /** The next unplayed episode in the subscription's playback order; `null` if all are played. */
    val next: BookWithProgress?,
    /** [next] is already in "Continue listening". */
    val nextQueued: Boolean,
    /** Episodes not yet fully played (for "Mark all as played"). */
    val unheard: Int,
    /** There are downloaded episodes that have been fully played. */
    val hasHeardDownloads: Boolean,
)

/** For the [FeedMenu]; as with the album menu, the query happens only on opening, not per tile. */
@HiltViewModel
class FeedMenuViewModel @Inject constructor(
    private val podcasts: PodcastRepository,
    private val continueListening: ContinueListening,
    private val downloads: EpisodeDownloads,
    private val refresher: PodcastRefresher,
    private val launcher: BookLauncher,
    private val playback: PlaybackConnection,
    private val servicePlayer: ServicePlayer,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) : ViewModel() {

    /** The menu closes at once; the action over many episodes must still finish (review D13, H12). */
    private fun act(block: suspend CoroutineScope.() -> Unit) {
        applicationScope.launch(Dispatchers.Main.immediate, block = block)
    }

    fun state(feedId: String): Flow<FeedMenuState> = combine(
        podcasts.feed(feedId),
        podcasts.episodes(feedId),
        podcasts.downloadStates(feedId),
        continueListening.episodes,
    ) { feed, episodes, downloadStates, queue ->
        val next = episodes.firstUnheard(feed?.newestFirst ?: false)
        FeedMenuState(
            next = next,
            nextQueued = next != null && queue.any { it.book.id == next.book.id },
            unheard = episodes.count { it.progress?.finished != true },
            hasHeardDownloads = episodes.any { it.progress?.finished == true && downloadStates[it.book.id] == TrackDownload.DONE },
        )
    }
        // A database error used to end the app (review2 J49); then the menu offers no episode actions.
        .orOnError(FeedMenuState(next = null, nextQueued = false, unheard = 0, hasHeardDownloads = false))

    /** Like [PodcastViewModel.playOrPause], just without pause: if the episode is already loaded, it continues there. */
    fun play(bookId: Long) {
        val state = playback.state.value
        when {
            state.spoken?.bookId != bookId -> launcher.play(bookId)
            !state.isPlaying -> playback.togglePlayPause()
        }
    }

    /** Appends the episode to the end of "Continue listening". */
    fun queue(bookId: Long) {
        act { continueListening.append(bookId) }
    }

    fun refresh(feedId: String) = refresher.refreshFeed(feedId)

    /** Pauses "Keep up to date" or resumes it (catching up if the last sync is older than the interval). */
    fun setKeepUpdated(feedId: String, keepUpdated: Boolean) = refresher.setKeepUpdated(feedId, keepUpdated)

    /** All tags of the subscriptions, offered in the tags dialog. */
    val allTags: Flow<List<String>> = podcasts.feeds.map { it.allTags() }.orOnError(emptyList())

    /** The subscription's tags; an empty list removes all of them. */
    fun setTags(feedId: String, tags: List<String>) {
        act { podcasts.setTags(feedId, tags) }
    }

    /** Own title of the subscription; `null` brings back the feed's. */
    fun setCustomTitle(feedId: String, title: String?) {
        act { podcasts.setCustomTitle(feedId, title) }
    }

    fun markAllPlayed(feedId: String) {
        act {
            // The loaded episode through the player, as from its own menu: otherwise its next save would set it back to unplayed
            // (review6 X61). Any episode of the subscription, trailers and hidden ones too: all of them are marked.
            val loadedId = playback.state.value.spoken?.bookId
            if (loadedId != null && podcasts.isEpisodeOf(loadedId, feedId)) {
                servicePlayer.markFinished(loadedId, playNext = false)
            }
            podcasts.setAllPlayed(feedId)
        }
    }

    fun removeHeardDownloads(feedId: String) {
        act { downloads.removeHeard(feedId) }
    }
}
