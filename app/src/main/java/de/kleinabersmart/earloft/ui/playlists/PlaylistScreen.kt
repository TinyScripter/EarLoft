package de.kleinabersmart.earloft.ui.playlists

import androidx.compose.material3.SnackbarDuration
import androidx.compose.ui.platform.LocalResources
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.model.AlbumOfflineStatus
import de.kleinabersmart.earloft.core.model.Playlist
import de.kleinabersmart.earloft.core.model.PlaylistDetails
import de.kleinabersmart.earloft.core.model.PlaylistEntry
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import de.kleinabersmart.earloft.ui.components.LazyListFastScroller
import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import de.kleinabersmart.earloft.ui.components.MixMenuItem
import de.kleinabersmart.earloft.core.data.mix.MixSeed
import de.kleinabersmart.earloft.ui.components.NoSongActions
import de.kleinabersmart.earloft.ui.components.PreviewSong
import de.kleinabersmart.earloft.ui.components.SongActions
import de.kleinabersmart.earloft.ui.components.SongListItem
import de.kleinabersmart.earloft.ui.components.WatchStatusText
import de.kleinabersmart.earloft.ui.components.WatchToggleButton
import de.kleinabersmart.earloft.ui.components.formatDuration
import de.kleinabersmart.earloft.ui.library.DownloadButton
import de.kleinabersmart.earloft.ui.library.DownloadStatusLine
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.LoadFailedHint
import de.kleinabersmart.earloft.core.ui.LoadState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import de.kleinabersmart.earloft.core.ui.components.GroupMargin
import de.kleinabersmart.earloft.core.ui.components.groupedItemsIndexed

@Composable
fun PlaylistScreen(
    playlistId: Long,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PlaylistViewModel = hiltViewModel<PlaylistViewModel, PlaylistViewModel.Factory> { it.create(playlistId) },
) {
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val offline by viewModel.offline.collectAsStateWithLifecycle()
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    val undoLabel = stringResource(R.string.action_undo)
    PlaylistContent(
        state = playlist,
        offline = offline,
        onDownload = viewModel::downloadPlaylist,
        onRemoveDownload = viewModel::removePlaylistDownload,
        onBack = onBack,
        onPlay = viewModel::play,
        onShuffle = viewModel::shuffle,
        onPlayNext = viewModel::playNext,
        onAddToQueue = viewModel::addToQueue,
        onRename = viewModel::rename,
        onDelete = { viewModel.delete(onDeleted = onBack) },
        onRemoveEntry = { entryId ->
            val title = (playlist as? LoadState.Ready)?.value?.entries?.firstOrNull { it.entryId == entryId }?.song?.title.orEmpty()
            viewModel.removeEntry(entryId) { restore ->
                snackbars.show(resources.getString(R.string.playlist_entry_removed, title), SnackbarDuration.Long, undoLabel) {
                    viewModel.undo(restore)
                }
            }
        },
        onReorder = viewModel::reorder,
        actions = viewModel,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistContent(
    state: LoadState<PlaylistDetails>,
    offline: AlbumOfflineStatus,
    onDownload: () -> Unit,
    onRemoveDownload: () -> Unit,
    onBack: () -> Unit,
    onPlay: (Int) -> Unit,
    onShuffle: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    onRemoveEntry: (Long) -> Unit,
    onReorder: (entryIds: List<Long>) -> Unit,
    actions: SongActions,
    modifier: Modifier = Modifier,
    onPlayNext: () -> Unit = {},
    onAddToQueue: () -> Unit = {},
) {
    // While reordering a working copy; only "Save" applies it, Back discards it. Mode and order (as
    // `entryId`s) survive rotation and process death (review D28).
    val order = remember { mutableStateListOf<PlaylistEntry>() }
    var editing by rememberSaveable { mutableStateOf(false) }
    var savedOrder by rememberSaveable { mutableStateOf(LongArray(0)) }
    BackHandler(enabled = editing) { editing = false }
    val entries = (state as? LoadState.Ready)?.value?.entries
    LaunchedEffect(editing, entries) {
        if (!editing || entries == null) return@LaunchedEffect
        if (order.isEmpty()) {
            // After rotation: the remembered order; whatever was added in the meantime goes after it.
            val byId = entries.associateBy { it.entryId }
            val kept = savedOrder.toList().mapNotNull { byId[it] }
            val keptIds = kept.mapTo(HashSet()) { it.entryId }
            order.addAll(kept + entries.filter { it.entryId !in keptIds })
        }
        snapshotFlow { order.map { it.entryId }.toLongArray() }.collect { if (it.isNotEmpty()) savedOrder = it }
    }
    Column(modifier.fillMaxSize()) {
        if (editing) {
            TopAppBar(
                title = { Text(stringResource(R.string.playlist_reorder)) },
                navigationIcon = {
                    IconButton(onClick = { editing = false }) {
                        Icon(painterResource(DesignR.drawable.ic_close), contentDescription = stringResource(UiR.string.action_cancel))
                    }
                },
                actions = {
                    TextButton(onClick = {
                        onReorder(order.map { it.entryId })
                        editing = false
                    }) { Text(stringResource(R.string.playlist_save)) }
                },
            )
            PlaylistOrderList(order)
            return@Column
        }
        TopAppBar(
            title = {
                if (state is LoadState.Ready) {
                    Column {
                        Text(state.value.playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        WatchStatusText(WearSelectionKind.PLAYLIST, state.value.playlist.id)
                    }
                }
            },
            navigationIcon = { BackButton(onBack) },
            actions = {
                if (state is LoadState.Ready) {
                    WatchToggleButton(WearSelectionKind.PLAYLIST, state.value.playlist.id)
                    val entries = state.value.entries
                    PlaylistMenu(
                        playlist = state.value.playlist,
                        onPlayNext = onPlayNext.takeIf { entries.isNotEmpty() },
                        onAddToQueue = onAddToQueue.takeIf { entries.isNotEmpty() },
                        onRename = onRename,
                        onDelete = onDelete,
                        onReorder = if (entries.size > 1) ({
                            order.clear()
                            order.addAll(entries)
                            editing = true
                        }) else null,
                    )
                }
            },
        )
        when (state) {
            LoadState.Loading -> LoadingIndicator()
            LoadState.Missing -> EmptyHint(stringResource(R.string.item_missing))
            LoadState.Failed -> LoadFailedHint()
            is LoadState.Ready -> PlaylistEntries(state.value, offline, onPlay, onShuffle, onDownload, onRemoveDownload, onRemoveEntry, actions)
        }
    }
}

@Composable
private fun PlaylistEntries(
    details: PlaylistDetails,
    offline: AlbumOfflineStatus,
    onPlay: (Int) -> Unit,
    onShuffle: () -> Unit,
    onDownload: () -> Unit,
    onRemoveDownload: () -> Unit,
    onRemoveEntry: (Long) -> Unit,
    actions: SongActions,
) {
    val playlist = details.playlist
    val listState = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "header") {
                Column(Modifier.fillMaxWidth().padding(horizontal = GroupMargin + 16.dp)) {
                    val meta = listOf(
                        pluralStringResource(R.plurals.song_count, playlist.songCount, playlist.songCount),
                        formatDuration(playlist.durationMs),
                        playlistLocation(playlist.serverName),
                    ).joinToString(" · ")
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // Songs the library doesn't know (yet): a change here would remove them on the server (review G15).
                    val server = playlist.serverName
                    if (playlist.unknownSongs > 0 && server != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            pluralStringResource(R.plurals.playlist_unknown_songs, playlist.unknownSongs, playlist.unknownSongs, server),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    if (details.entries.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = { onPlay(0) }) {
                                Icon(painterResource(DesignR.drawable.ic_play), contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.action_play))
                            }
                            FilledTonalButton(onClick = onShuffle) {
                                Icon(painterResource(DesignR.drawable.ic_shuffle), contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.action_shuffle))
                            }
                            // Purely local playlists need no download.
                            if (offline.downloadableCount > 0) {
                                DownloadButton(
                                    removeTitle = stringResource(R.string.download_album_remove_title),
                                    removeText = stringResource(R.string.download_playlist_remove_text, playlist.name),
                                    offline = offline,
                                    onDownload = onDownload,
                                    onRemoveDownload = onRemoveDownload,
                                )
                            }
                        }
                        DownloadStatusLine(offline)
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
            if (details.entries.isEmpty()) {
                item(key = "empty") { EmptyHint(stringResource(R.string.playlist_empty)) }
            }
            // A song can occur several times – so the key is the entry, not the song.
            val serverName = playlist.serverName
            groupedItemsIndexed(details.entries, key = { _, entry -> entry.entryId }) { index, entry ->
                SongListItem(
                    song = entry.song,
                    onClick = { onPlay(index) },
                    actions = actions,
                    onRemoveFromPlaylist = { onRemoveEntry(entry.entryId) },
                    warning = if (entry.missingOnServer && serverName != null) {
                        stringResource(R.string.playlist_missing_on_server, serverName)
                    } else {
                        null
                    },
                )
            }
        }
        // Without a label: playlists have their own order.
        LazyListFastScroller(listState)
    }
}

@Composable
private fun PlaylistMenu(
    playlist: Playlist,
    onPlayNext: (() -> Unit)?,
    onAddToQueue: (() -> Unit)?,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    onReorder: (() -> Unit)?,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    Box {
        IconButton(onClick = { menuOpen = true }) {
            Icon(painterResource(DesignR.drawable.ic_more_vert), contentDescription = stringResource(R.string.action_more))
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            // The same entries as the long press on the playlist in the library.
            if (onPlayNext != null && onAddToQueue != null) {
                PlaylistQueueMenuItems(
                    onPlayNext = {
                        menuOpen = false
                        onPlayNext()
                    },
                    onAddToQueue = {
                        menuOpen = false
                        onAddToQueue()
                    },
                )
                MixMenuItem(MixSeed.Playlist(playlist.id), onDismiss = { menuOpen = false })
            }
            if (onReorder != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.playlist_reorder)) },
                    leadingIcon = { Icon(painterResource(DesignR.drawable.ic_drag_handle), contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onReorder()
                    },
                )
            }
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
    }

    if (renaming) {
        PlaylistNameDialog(
            title = stringResource(R.string.playlist_rename),
            confirmLabel = stringResource(R.string.playlist_save),
            initialName = playlist.name,
            onConfirm = { name, _ ->
                renaming = false
                onRename(name)
            },
            onDismiss = { renaming = false },
        )
    }
    if (confirmDelete) {
        PlaylistDeleteDialog(
            playlist,
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun PlaylistContentPreview() {
    val entries = List(3) { PlaylistEntry(it.toLong(), PreviewSong.copy(id = it.toLong()), missingOnServer = it == 2) }
    EarLoftTheme {
        PlaylistContent(
            state = LoadState.Ready(
                PlaylistDetails(Playlist(1, "Summer", 3, 645_000, serverName = "Navidrome"), entries),
            ),
            offline = AlbumOfflineStatus.EMPTY,
            onDownload = {},
            onRemoveDownload = {},
            onBack = {},
            onPlay = {},
            onShuffle = {},
            onRename = {},
            onDelete = {},
            onRemoveEntry = {},
            onReorder = {},
            actions = NoSongActions,
        )
    }
}
