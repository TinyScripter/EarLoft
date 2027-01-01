package de.kleinabersmart.earloft.wear.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.ButtonColors
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.model.SongOfflineState
import de.kleinabersmart.earloft.core.model.TrackDownload
import de.kleinabersmart.earloft.core.wearsync.WearDownloadError
import de.kleinabersmart.earloft.wear.R
import de.kleinabersmart.earloft.wear.download.DownloadsState
import de.kleinabersmart.earloft.wear.download.WatchDownloads
import de.kleinabersmart.earloft.wear.download.textRes
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Where the download of an entry stands that can't be played on the watch yet. [NOT_QUEUED]: left out, e.g. for want of space. */
enum class NotLoaded { LOADING, WAITING, FAILED, NOT_QUEUED }

/** `null` if the song can be played. */
internal fun SongOfflineState.notLoaded(): NotLoaded? = when (this) {
    SongOfflineState.DOWNLOADED -> null
    SongOfflineState.DOWNLOADING -> NotLoaded.LOADING
    SongOfflineState.QUEUED -> NotLoaded.WAITING
    SongOfflineState.FAILED -> NotLoaded.FAILED
    SongOfflineState.LOCAL, SongOfflineState.NONE -> NotLoaded.NOT_QUEUED
}

/** The same for an episode or book; `null` state: no download known. */
internal fun TrackDownload?.notLoaded(): NotLoaded? = when (this) {
    TrackDownload.DONE -> null
    TrackDownload.RUNNING -> NotLoaded.LOADING
    TrackDownload.QUEUED -> NotLoaded.WAITING
    TrackDownload.FAILED -> NotLoaded.FAILED
    TrackDownload.NONE, TrackDownload.REMOVED, null -> NotLoaded.NOT_QUEUED
}

/** An entry that was tapped although it isn't loaded. */
data class NotLoadedItem(val title: String, val state: NotLoaded)

internal enum class LoadAction { LOAD_NOW, RETRY }

/** Why the entry isn't there ([textRes]) and what helps, if the watch can do something about it. */
internal data class LoadHold(@param:StringRes val textRes: Int, val action: LoadAction? = null)

/** The reason from the state of the entry and of all downloads ([downloads]); what Android or the phone's setting holds back first. */
internal fun loadHold(item: NotLoadedItem, downloads: DownloadsState): LoadHold {
    val error = downloads.lastError
    return when {
        item.state == NotLoaded.LOADING -> LoadHold(R.string.remote_downloading)
        // The last error may be about another title.
        item.state == NotLoaded.FAILED ->
            LoadHold(error?.takeIf { it.title == item.title }?.error?.textRes ?: R.string.remote_download_failed, LoadAction.RETRY)
        error?.error == WearDownloadError.STORAGE_FULL || (item.state == NotLoaded.NOT_QUEUED && downloads.missingForStorage > 0) ->
            LoadHold(R.string.download_error_storage_full)
        downloads.waitingForHomeNetwork -> LoadHold(R.string.start_home_network_waiting)
        downloads.waitingForBattery -> LoadHold(R.string.storage_waiting_battery)
        downloads.waitingForCharger -> LoadHold(R.string.storage_waiting_charger, LoadAction.LOAD_NOW)
        downloads.waitingForWifi -> LoadHold(R.string.storage_waiting_wifi, LoadAction.LOAD_NOW)
        downloads.waitingForPhone -> LoadHold(R.string.download_error_phone_unreachable, LoadAction.LOAD_NOW)
        else -> LoadHold(R.string.not_loaded_next)
    }
}

@HiltViewModel
class NotLoadedViewModel @Inject constructor(private val watchDownloads: WatchDownloads) : ViewModel() {
    val state: StateFlow<DownloadsState> = watchDownloads.state.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsState())

    internal fun run(action: LoadAction) {
        viewModelScope.launch {
            when (action) {
                LoadAction.LOAD_NOW -> watchDownloads.loadNow()
                LoadAction.RETRY -> watchDownloads.retryFailed()
            }
        }
    }
}

/**
 * Why a grayed-out entry can't be played yet, with "Load now" or "Try again" where that helps (U4, U5): before, a tap on it did
 * nothing. @return shows the explanation for an entry.
 */
@Composable
internal fun rememberNotLoadedDialog(): (NotLoadedItem) -> Unit {
    // Stays while the dialog fades out.
    var item by remember { mutableStateOf<NotLoadedItem?>(null) }
    var visible by remember { mutableStateOf(false) }
    item?.let { NotLoadedDialog(visible, it, onDismiss = { visible = false }) }
    return remember {
        {
            item = it
            visible = true
        }
    }
}

@Composable
private fun NotLoadedDialog(visible: Boolean, item: NotLoadedItem, onDismiss: () -> Unit, viewModel: NotLoadedViewModel = hiltViewModel()) {
    val downloads by viewModel.state.collectAsStateWithLifecycle()
    val hold = loadHold(item, downloads)
    ExplanationDialog(
        visible = visible,
        title = item.title,
        text = stringResource(hold.textRes),
        action = when (hold.action) {
            LoadAction.LOAD_NOW -> stringResource(R.string.storage_load_now)
            LoadAction.RETRY -> stringResource(R.string.storage_retry)
            null -> null
        },
        onAction = { hold.action?.let(viewModel::run) },
        onDismiss = onDismiss,
    )
}

/** A short explanation: below it a button for [action] or, without one, just a check mark to close it. */
@Composable
internal fun ExplanationDialog(
    visible: Boolean,
    title: String,
    text: String,
    onDismiss: () -> Unit,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    val label: (@Composable RowScope.() -> Unit)? = action?.let { { Text(it, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis) } }
    val onClick = {
        onDismiss()
        onAction()
    }
    val edgeButton: @Composable BoxScope.() -> Unit = {
        if (label != null) AlertDialogDefaults.EdgeButton(onClick = onClick, content = label) else AlertDialogDefaults.EdgeButton(onClick = onDismiss)
    }
    AlertDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        edgeButton = edgeButton,
        title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = { Text(text) },
    )
}

/**
 * Dark like a disabled button, but takes taps: they explain why there is nothing yet. That is why text and icon keep a readable
 * contrast, unlike those of a disabled one.
 */
@Composable
internal fun mutedButtonColors(): ButtonColors {
    val content = MaterialTheme.colorScheme.onSurfaceVariant
    return ButtonDefaults.buttonColors(
        containerColor = ButtonDefaults.buttonColors().disabledContainerColor,
        contentColor = content,
        secondaryContentColor = content,
        iconColor = content,
    )
}
