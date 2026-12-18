package de.kleinabersmart.earloft.ui.spoken

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.podcast.PodcastTranscripts
import de.kleinabersmart.earloft.core.data.podcast.TranscriptResult
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import de.kleinabersmart.earloft.core.ui.orOnError

/**
 * Transcript of an episode opened from its page (concept 12.5 "Transcripts"), also while another episode or nothing plays. Only
 * while this episode is the one in the player does the transcript follow playback; a tap on a paragraph then seeks there, otherwise
 * it starts the episode at that point.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = EpisodeTranscriptViewModel.Factory::class)
class EpisodeTranscriptViewModel @AssistedInject constructor(
    @Assisted private val bookId: Long,
    books: BookRepository,
    private val transcripts: PodcastTranscripts,
    private val playback: PlaybackConnection,
    private val launcher: BookLauncher,
) : ViewModel() {

    /** Title of the episode for the top bar; `null` while loading or if it is gone. */
    val title: StateFlow<String?> = books.book(bookId).map { it?.book?.title }.distinctUntilChanged().orOnError(null)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val attempt = MutableStateFlow(0)

    /**
     * `null` while loading; afterwards from the device cache if it was loaded before (offline too), replaced if a check finds
     * a corrected version on the server.
     */
    val transcript: StateFlow<TranscriptResult?> = attempt
        .transformLatest {
            emit(null)
            emitAll(transcripts.transcript(bookId))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun retry() {
        attempt.value++
    }

    /** This episode is the one in the player (playing or paused). */
    val current: StateFlow<Boolean> = playback.state.map { it.spoken?.bookId == bookId }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), playback.state.value.spoken?.bookId == bookId)

    /** This episode is playing right now: only then is the position polled. */
    val playing: StateFlow<Boolean> = playback.state.map { it.spoken?.bookId == bookId && it.isPlaying }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val positionJumps: Flow<Unit> = playback.positionJumps

    /** Position in the episode while it is in the player; otherwise -1, so no paragraph counts as the current one. */
    fun positionMs(): Long = if (playback.state.value.spoken?.bookId == bookId) playback.currentPositionMs else NOT_CURRENT

    /** A tap on a paragraph: seeks within the episode in the player, otherwise starts it there. */
    fun playFrom(positionMs: Long) {
        if (playback.state.value.spoken?.bookId == bookId) playback.seekTo(positionMs) else launcher.play(bookId, positionMs)
    }

    @AssistedFactory
    interface Factory {
        fun create(bookId: Long): EpisodeTranscriptViewModel
    }

    private companion object {
        const val NOT_CURRENT = -1L
    }
}
