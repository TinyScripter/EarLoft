package de.kleinabersmart.earloft.wear.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import de.kleinabersmart.earloft.wear.R

/**
 * A track of the list; [key] is the entry for playlists (duplicates stay distinguishable), the position for the phone. [notLoaded]: why
 * the watch can't play it yet.
 */
data class TrackItem(val key: Long, val title: String, val artist: String, val notLoaded: NotLoaded? = null)

/** `Loading` before the first value; `Message` if there is nothing to show (list removed, phone does not answer). */
sealed interface TrackListState {
    data object Loading : TrackListState

    data class Message(@StringRes val textRes: Int) : TrackListState

    /**
     * [loadedCount] = downloaded tracks on the watch; `null` for the phone's list (everything is playable there).
     * [truncated]: the phone sent only the first tracks. [artist]: the one of an album ([sharedArtist]), shown once below the title; the
     * tracks then only show other ones.
     */
    data class Ready(
        val title: String,
        val songCount: Int,
        val loadedCount: Int?,
        val items: List<TrackItem>,
        val truncated: Boolean = false,
        val artist: String? = null,
    ) : TrackListState {
        val canPlay: Boolean get() = if (loadedCount == null) songCount > 0 else loadedCount > 0

        /** An empty list of the phone: nothing to play or to download. */
        val isEmptyOnPhone: Boolean get() = loadedCount == null && songCount == 0
    }
}

/** The artist of more than half of an album's tracks; `null` if there is none (compilation). */
internal fun sharedArtist(artists: List<String>): String? =
    artists.groupingBy { it }.eachCount().maxByOrNull { it.value }?.takeIf { it.value * 2 > artists.size }?.key?.ifBlank { null }

/**
 * Track list (Wear concept 11, 14): play ([playLabel]), shuffle, for phone lists the "Download" button
 * ([onWatch], Wear concept 17; removal with confirmation) and the tracks. Tracks not loaded yet are grayed out, a tap says why
 * ([rememberNotLoadedDialog]); [onPlay] gets the key of the tapped track or `null` for "from the start".
 */
@Composable
fun TrackListContent(
    state: TrackListState,
    onPlay: (key: Long?, shuffle: Boolean) -> Unit,
    @StringRes playLabel: Int = R.string.selection_play,
    onWatch: OnWatchState? = null,
    onToggleWatch: (Boolean) -> Unit = {},
) {
    val columnState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    var confirmRemove by remember { mutableStateOf(false) }
    RemoveConfirmDialog(
        visible = confirmRemove,
        name = (state as? TrackListState.Ready)?.title.orEmpty(),
        onConfirm = {
            confirmRemove = false
            onToggleWatch(false)
        },
        onDismiss = { confirmRemove = false },
    )
    val explainNotLoaded = rememberNotLoadedDialog()
    ScreenScaffold(scrollState = columnState) { contentPadding ->
        if (state !is TrackListState.Ready) {
            // Loading indicator and message are in the center of the screen, not at the start of the list.
            Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.Center) {
                when (state) {
                    is TrackListState.Message -> Text(stringResource(state.textRes), textAlign = TextAlign.Center)
                    else -> CircularProgressIndicator()
                }
            }
            return@ScreenScaffold
        }
        TransformingLazyColumn(
            state = columnState,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = contentPadding,
        ) {
            if (state.title.isNotEmpty()) {
                item {
                    PageHeader(state.title, transformationSpec)
                }
            }
            item {
                val loaded = state.loadedCount
                val count = if (state.isEmptyOnPhone) {
                    stringResource(R.string.list_empty_phone)
                } else if (loaded == null || loaded >= state.songCount) {
                    pluralStringResource(R.plurals.song_count, state.songCount, state.songCount)
                } else {
                    stringResource(R.string.selection_progress, loaded, state.songCount)
                }
                ListText(
                    listOfNotNull(state.artist, count).joinToString(" · "),
                    transformationSpec,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (state.canPlay) {
                item {
                    Button(
                        onClick = { onPlay(null, false) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        label = { Text(stringResource(playLabel), textAlign = TextAlign.Start) },
                    )
                }
                item {
                    Button(
                        onClick = { onPlay(null, true) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        label = { Text(stringResource(R.string.selection_shuffle), textAlign = TextAlign.Start) },
                    )
                }
            }
            // An empty list that is on the watch can still be removed from there.
            if (onWatch != null && !(state.isEmptyOnPhone && onWatch.status == OnWatchStatus.NOT_ON_WATCH)) {
                onWatchButton(onWatch, { onToggleWatch(true) }, { confirmRemove = true }, transformationSpec)
            }
            items(state.items, key = { it.key }) { track ->
                val missing = track.notLoaded
                val secondary = if (missing != null) stringResource(R.string.selection_not_loaded) else track.artist.takeIf { it.isNotBlank() && it != state.artist }
                Button(
                    onClick = { if (missing != null) explainNotLoaded(NotLoadedItem(track.title, missing)) else onPlay(track.key, false) },
                    colors = if (missing != null) mutedButtonColors() else ButtonDefaults.buttonColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    label = { Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = secondary?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                )
            }
            if (state.truncated) {
                item {
                    ListText(stringResource(R.string.remote_truncated), transformationSpec, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
