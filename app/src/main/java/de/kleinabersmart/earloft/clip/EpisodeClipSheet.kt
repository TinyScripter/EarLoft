package de.kleinabersmart.earloft.clip

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.ui.components.RangeSlider
import de.kleinabersmart.earloft.ui.components.shareText
import de.kleinabersmart.earloft.ui.spoken.formatClock
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR

/**
 * Making a clip of episode [bookId] from [positionMs] (concept 13): choose the part with the slider or in 5-second steps, listen to
 * it, then share it as an audio file or as a link.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpisodeClipSheet(
    bookId: Long,
    positionMs: Long,
    durationMs: Long,
    onDismiss: () -> Unit,
    viewModel: EpisodeClipViewModel = hiltViewModel(),
) {
    LaunchedEffect(bookId) { viewModel.open(bookId, positionMs, durationMs) }
    val context = LocalContext.current
    LaunchedEffect(viewModel, context) { viewModel.shareRequests.collect { context.startClipShare(it) } }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val close = {
        viewModel.close()
        onDismiss()
    }
    val latestClose by rememberUpdatedState(close)
    LaunchedEffect(viewModel, context) {
        viewModel.gone.collect {
            Toast.makeText(context, R.string.clip_failed, Toast.LENGTH_LONG).show()
            latestClose()
        }
    }
    ModalBottomSheet(onDismissRequest = close) {
        val current = state
        if (current == null || current.bookId != bookId) {
            Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            ClipEditor(current, viewModel)
        }
    }
}

@Composable
private fun ClipEditor(state: ClipUiState, viewModel: EpisodeClipViewModel) {
    val range = state.range
    val exporting = state.exportProgress != null
    // The slider shows only the surroundings of the clip. They stay put while a thumb is dragged and follow when it is let go.
    var window by remember { mutableStateOf(range.sliderWindow()) }
    val latestRange by rememberUpdatedState(range)
    val step = { moved: ClipRange -> if (!moved.isWithin(window)) window = moved.sliderWindow() }
    Column(
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
    ) {
        Text(stringResource(R.string.clip_title), style = MaterialTheme.typography.titleLarge)
        Text(
            state.source.title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        RangeSlider(
            value = range.startMs.toFloat()..range.endMs.toFloat(),
            valueRange = window.first.toFloat()..window.last.toFloat(),
            enabled = !exporting,
            onValueChangeFinished = { window = latestRange.sliderWindow() },
            onValueChange = { chosen ->
                val start = chosen.start.toLong()
                val end = chosen.endInclusive.toLong()
                if (start != range.startMs) viewModel.setStart(start) else if (end != range.endMs) viewModel.setEnd(end)
            },
            modifier = Modifier.padding(top = 16.dp),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(window.first, window.last).forEach { edge ->
                Text(formatClock(edge), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        ClipTimeRow(
            label = stringResource(R.string.clip_start),
            ms = range.startMs,
            enabled = !exporting,
            onStep = { by ->
                viewModel.setStart(range.startMs + by)
                step(range.withStart(range.startMs + by))
            },
        )
        ClipTimeRow(
            label = stringResource(R.string.clip_end),
            ms = range.endMs,
            enabled = !exporting,
            onStep = { by ->
                viewModel.setEnd(range.endMs + by)
                step(range.withEnd(range.endMs + by))
            },
        )
        Text(
            stringResource(R.string.clip_length, formatClock(range.lengthMs), formatClock(ClipRange.MAX_MS)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (exporting) {
            Text(stringResource(R.string.clip_exporting), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator(progress = { state.exportProgress }, modifier = Modifier.weight(1f))
                TextButton(onClick = viewModel::cancelExport) { Text(stringResource(UiR.string.action_cancel)) }
            }
        } else if (state.failed) {
            Text(
                stringResource(R.string.clip_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
        // Wraps: with a link there are three buttons, which do not fit next to each other in most languages.
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = viewModel::togglePreview, enabled = !exporting) {
                Icon(
                    painterResource(if (state.previewing) DesignR.drawable.ic_pause else DesignR.drawable.ic_play),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (state.previewing) R.string.clip_stop else R.string.clip_listen))
            }
            Spacer(Modifier.weight(1f))
            if (state.linkable) {
                TextButton(onClick = viewModel::shareLink, enabled = !exporting) { Text(stringResource(R.string.clip_share_link)) }
            }
            Button(onClick = viewModel::shareAudio, enabled = !exporting) { Text(stringResource(R.string.clip_share_audio)) }
        }
    }
}

/** One end of the clip: its time and buttons to move it 5 seconds earlier or later. */
@Composable
private fun ClipTimeRow(label: String, ms: Long, enabled: Boolean, onStep: (Long) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(formatClock(ms), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(end = 8.dp))
        val earlier = stringResource(R.string.clip_earlier, label)
        TextButton(onClick = { onStep(-STEP_MS) }, enabled = enabled, modifier = Modifier.semantics { contentDescription = earlier }) {
            Text(stringResource(R.string.clip_step_back))
        }
        val later = stringResource(R.string.clip_later, label)
        TextButton(onClick = { onStep(STEP_MS) }, enabled = enabled, modifier = Modifier.semantics { contentDescription = later }) {
            Text(stringResource(R.string.clip_step_forward))
        }
    }
}

private const val STEP_MS = 5_000L

private fun Context.startClipShare(share: ClipShare) = when (share) {
    is ClipShare.Link -> shareText(share.subject, share.text)
    is ClipShare.Audio -> {
        val send = Intent(Intent.ACTION_SEND)
            .setType("audio/mp4")
            .putExtra(Intent.EXTRA_STREAM, share.uri)
            .putExtra(Intent.EXTRA_SUBJECT, share.subject)
            .putExtra(Intent.EXTRA_TITLE, share.subject)
            .apply { share.text?.let { putExtra(Intent.EXTRA_TEXT, it) } }
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, null))
    }
}
