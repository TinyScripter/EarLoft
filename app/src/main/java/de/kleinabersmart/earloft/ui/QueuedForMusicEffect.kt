package de.kleinabersmart.earloft.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.core.playback.QueueLimitNotice
import de.kleinabersmart.earloft.core.playback.QueueLimitNotices
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

@HiltViewModel
class QueuedForMusicViewModel @Inject constructor(
    private val playbackConnection: PlaybackConnection,
    queueLimitNotices: QueueLimitNotices,
) : ViewModel() {
    val queued: Flow<Int> = playbackConnection.queuedForMusic

    /** "Play next"/"Add to queue" met the limit of the music queue (review7 O3). */
    val limited: Flow<QueueLimitNotice> = queueLimitNotices.notices

    fun resumeMusic() = playbackConnection.resumeMusic()
}

/**
 * "Play next"/"Add to queue" for songs while a book or episode was playing: the songs go into the saved
 * music queue. The hint says so and offers to play the music right away (replacing the spoken content). At the limit of the music
 * queue a hint says how many songs went in, or how many left its end for "Play next".
 */
@Composable
fun QueuedForMusicEffect(viewModel: QueuedForMusicViewModel = hiltViewModel()) {
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    LaunchedEffect(viewModel) {
        viewModel.limited.collect { notice ->
            snackbars.show(
                text = if (notice.displaced > 0) {
                    resources.getQuantityString(R.plurals.queue_full_displaced, notice.displaced, notice.displaced)
                } else {
                    resources.getQuantityString(R.plurals.queue_full_added, notice.requested, notice.added, notice.requested)
                },
                duration = SnackbarDuration.Long,
            )
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.queued.collect { count ->
            snackbars.show(
                text = resources.getQuantityString(R.plurals.queued_for_music, count, count),
                duration = SnackbarDuration.Long,
                actionLabel = resources.getString(R.string.queued_for_music_play),
                onAction = viewModel::resumeMusic,
            )
        }
    }
}
