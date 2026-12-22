package de.kleinabersmart.earloft.ui.playlists

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.mix.MixSeed
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistRepository
import de.kleinabersmart.earloft.core.model.SmartPlaylist
import de.kleinabersmart.earloft.core.model.SmartPlaylistSummary
import de.kleinabersmart.earloft.core.model.Song
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.ui.components.MixMenuItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import javax.inject.Inject
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * Context menu of a dynamic playlist in the library (long press), like a fixed playlist's: Play next, Add to queue, Start mix,
 * Edit rules, Rename and Delete (with confirmation). Only include it while it is open.
 */
@Composable
fun SmartPlaylistRowMenu(
    playlist: SmartPlaylist,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
    viewModel: SmartPlaylistMenuViewModel = hiltViewModel(),
) {
    var menuOpen by rememberSaveable { mutableStateOf(true) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    DropdownMenu(expanded = menuOpen, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            onClick = {},
            enabled = false,
            colors = MenuDefaults.itemColors(disabledTextColor = MaterialTheme.colorScheme.primary),
        )
        HorizontalDivider()
        PlaylistQueueMenuItems(
            onPlayNext = {
                viewModel.playNext(playlist.id)
                onDismiss()
            },
            onAddToQueue = {
                viewModel.addToQueue(playlist.id)
                onDismiss()
            },
        )
        MixMenuItem(MixSeed.SmartPlaylist(playlist.id), onDismiss)
        DropdownMenuItem(
            text = { Text(stringResource(R.string.smart_playlist_edit)) },
            leadingIcon = { Icon(painterResource(DesignR.drawable.ic_auto_awesome), contentDescription = null) },
            onClick = {
                onDismiss()
                onEdit()
            },
        )
        PlaylistEditMenuItems(
            onRename = {
                menuOpen = false
                renaming = true
            },
            onDelete = {
                menuOpen = false
                confirmDelete = true
            },
        )
    }

    if (renaming) {
        PlaylistNameDialog(
            title = stringResource(R.string.playlist_rename),
            confirmLabel = stringResource(R.string.playlist_save),
            initialName = playlist.name,
            onConfirm = { name, _ ->
                viewModel.rename(playlist.id, name)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
    }
    if (confirmDelete) {
        SmartPlaylistDeleteDialog(
            playlist,
            onConfirm = {
                viewModel.delete(playlist.id)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
    }
}

/** A dynamic playlist in the list of playlists; [summary] `null` until counted. */
data class SmartPlaylistItem(val playlist: SmartPlaylist, val summary: SmartPlaylistSummary?)

/**
 * The dynamic playlists of the library's "Playlists" tab. Their numbers are counted when the tab shows, again after every full
 * sync and availability change ([SmartPlaylistRepository.recounts]), and for a playlist whose rules changed; not after every
 * played song: with many playlists over a large library that would query all of them while music plays (concept 1.4). While
 * counting again, a playlist shows its last numbers (a rename doesn't blank the list).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SmartPlaylistListViewModel @Inject constructor(repository: SmartPlaylistRepository) : ViewModel() {

    /** What the list showed last, by ID; only touched on the main thread. */
    private var shown: Map<Long, SmartPlaylistItem> = emptyMap()

    /** The recount every playlist was counted for completely. */
    private var counted: SmartPlaylistRepository.Recount? = null

    val playlists: StateFlow<List<SmartPlaylistItem>> = combine(
        repository.observeAll(),
        // The names show at once, also while the servers are still being probed.
        repository.recounts().onStart<SmartPlaylistRepository.Recount?> { emit(null) },
        ::Pair,
    )
        .transformLatest { (list, recount) ->
            val items = list.mapTo(ArrayList()) { playlist ->
                SmartPlaylistItem(playlist, shown[playlist.id]?.takeIf { it.playlist.spec == playlist.spec }?.summary)
            }
            emit(items.toList())
            if (recount == null) return@transformLatest
            val due = if (recount === counted) items.indices.filter { items[it].summary == null } else items.indices.toList()
            // One by one, so the first numbers show while the rest are still being counted.
            due.forEach { index ->
                items[index] = items[index].copy(summary = repository.summary(items[index].playlist.spec, recount.reachable))
                emit(items.toList())
            }
            counted = recount
        }
        .onEach { list -> shown = list.associateBy { it.playlist.id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}

@HiltViewModel
class SmartPlaylistMenuViewModel @Inject constructor(
    private val repository: SmartPlaylistRepository,
    private val playbackConnection: PlaybackConnection,
) : ViewModel() {

    fun playNext(id: Long) = withSongs(id, playbackConnection::playNext)

    fun addToQueue(id: Long) = withSongs(id, playbackConnection::addToQueue)

    fun rename(id: Long, name: String) {
        viewModelScope.launch { repository.rename(id, name) }
    }

    fun delete(id: Long) {
        viewModelScope.launch { repository.delete(id) }
    }

    // viewModelScope runs on the main thread, as PlaybackConnection requires.
    private fun withSongs(id: Long, action: (List<Song>) -> Unit) {
        viewModelScope.launch { repository.songsNow(id).takeIf { it.isNotEmpty() }?.let(action) }
    }
}
