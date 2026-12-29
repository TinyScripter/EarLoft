package de.kleinabersmart.earloft.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.core.playback.PlaybackFailure
import de.kleinabersmart.earloft.core.playback.PlaybackFailures
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class PlaybackFailureViewModel @Inject constructor(
    private val playbackConnection: PlaybackConnection,
    private val failures: PlaybackFailures,
) : ViewModel() {
    val latest: StateFlow<PlaybackFailure?> = failures.latest

    fun onShown(failure: PlaybackFailure) = failures.onShown(failure)

    fun retry() = playbackConnection.retry()
}

/**
 * Says that a title could not be played (review12 R12-16): before, the player just stood at pause. If playback stopped, the hint offers
 * to try again; if music went on with the next title, it only names the skipped one. Playback that stopped in the background is
 * reported when the app is opened again, unless something plays by then.
 */
@Composable
fun PlaybackFailureEffect(viewModel: PlaybackFailureViewModel = hiltViewModel()) {
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    val failure by viewModel.latest.collectAsStateWithLifecycle()
    LaunchedEffect(failure) {
        val shown = failure ?: return@LaunchedEffect
        snackbars.show(
            text = shown.message(resources),
            duration = SnackbarDuration.Long,
            actionLabel = if (shown.stopped) resources.getString(R.string.action_retry) else null,
            onAction = if (shown.stopped) viewModel::retry else null,
        )
        viewModel.onShown(shown)
    }
}
