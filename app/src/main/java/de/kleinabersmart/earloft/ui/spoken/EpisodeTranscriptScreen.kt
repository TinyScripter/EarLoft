package de.kleinabersmart.earloft.ui.spoken

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.ui.player.rememberPlaybackPosition
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.TwoColumnMinWidth
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import androidx.compose.runtime.getValue

/**
 * The transcript of an episode as its own page, opened from the episode page (concept 12.5 "Transcripts"): the same view as in
 * the player, with search. It follows playback only while this episode is in the player; a tap on a paragraph plays from there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpisodeTranscriptScreen(
    bookId: Long,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: EpisodeTranscriptViewModel = hiltViewModel<EpisodeTranscriptViewModel, EpisodeTranscriptViewModel.Factory>(
        key = "transcript-$bookId",
    ) { it.create(bookId) },
) {
    val title by viewModel.title.collectAsStateWithLifecycle()
    val transcript by viewModel.transcript.collectAsStateWithLifecycle()
    val current by viewModel.current.collectAsStateWithLifecycle()
    val playing by viewModel.playing.collectAsStateWithLifecycle()
    val position = rememberPlaybackPosition(playing, viewModel.positionJumps, current) { viewModel.positionMs() }
    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text(stringResource(R.string.spoken_transcript), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    title?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            navigationIcon = { BackButton(onBack) },
        )
        TranscriptPane(
            transcript,
            positionMs = { position.value },
            onSeek = viewModel::playFrom,
            onRetry = viewModel::retry,
            modifier = Modifier.weight(1f).fillMaxWidth().readableWidth(TwoColumnMinWidth),
        )
    }
}
