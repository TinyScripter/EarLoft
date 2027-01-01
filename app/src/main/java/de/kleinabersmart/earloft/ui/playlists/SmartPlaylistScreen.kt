package de.kleinabersmart.earloft.ui.playlists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import de.kleinabersmart.earloft.core.data.mix.MixSeed
import de.kleinabersmart.earloft.ui.components.MixMenuItem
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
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
import de.kleinabersmart.earloft.core.download.DownloadEstimate
import de.kleinabersmart.earloft.core.model.AlbumOfflineStatus
import de.kleinabersmart.earloft.core.model.InclusionOperator
import de.kleinabersmart.earloft.core.model.SmartPlaylist
import de.kleinabersmart.earloft.core.model.SmartPlaylistContents
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import de.kleinabersmart.earloft.core.model.SmartPlaylistSummary
import de.kleinabersmart.earloft.core.model.SongOfflineState
import de.kleinabersmart.earloft.core.model.SongOfflineStatus
import de.kleinabersmart.earloft.ui.components.LazyListFastScroller
import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import de.kleinabersmart.earloft.ui.components.NoSongActions
import de.kleinabersmart.earloft.ui.components.PreviewSong
import de.kleinabersmart.earloft.ui.components.SongActions
import de.kleinabersmart.earloft.ui.components.SongListItem
import de.kleinabersmart.earloft.ui.library.DownloadButton
import de.kleinabersmart.earloft.ui.library.DownloadStatusLine
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.DestructiveTextButton
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.LoadFailedHint
import de.kleinabersmart.earloft.core.ui.LoadState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import de.kleinabersmart.earloft.core.ui.components.GroupMargin
import de.kleinabersmart.earloft.core.ui.components.GroupedItem
import de.kleinabersmart.earloft.core.ui.settings.SwitchRow
import de.kleinabersmart.earloft.ui.formatBytes
import de.kleinabersmart.earloft.core.ui.components.groupedItemsIndexed

/** Page of a dynamic playlist (concept `music_additions.md` 1.5): built like a playlist's, without editing the songs. */
@Composable
fun SmartPlaylistScreen(
    smartPlaylistId: Long,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SmartPlaylistViewModel = hiltViewModel<SmartPlaylistViewModel, SmartPlaylistViewModel.Factory> { it.create(smartPlaylistId) },
) {
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val contents by viewModel.contents.collectAsStateWithLifecycle()
    val offline by viewModel.offline.collectAsStateWithLifecycle()
    val keepConfirmation by viewModel.keepConfirmation.collectAsStateWithLifecycle()
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    SmartPlaylistContent(
        state = playlist,
        contents = contents,
        offline = offline,
        onBack = onBack,
        onEdit = onEdit,
        onPlay = viewModel::play,
        onShuffle = viewModel::shuffle,
        onPlayNext = viewModel::playNext,
        onAddToQueue = viewModel::addToQueue,
        onDownload = viewModel::download,
        onRemoveDownload = viewModel::removeDownload,
        onKeepDownloaded = viewModel::setKeepDownloaded,
        onRename = viewModel::rename,
        onDelete = { viewModel.delete(onDeleted = onBack) },
        onSaveAsFixed = { name, serverSourceId ->
            viewModel.saveAsFixed(name, serverSourceId)
            snackbars.show(resources.getString(R.string.smart_playlist_saved_fixed, name))
        },
        actions = viewModel,
        modifier = modifier,
    )
    keepConfirmation?.let { KeepDownloadedDialog(it, onAnswer = viewModel::answerKeepConfirmation) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SmartPlaylistContent(
    state: LoadState<SmartPlaylist>,
    contents: SmartPlaylistContents?,
    offline: AlbumOfflineStatus,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onPlay: (Int) -> Unit,
    onShuffle: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onDownload: () -> Unit,
    onRemoveDownload: () -> Unit,
    onKeepDownloaded: (Boolean) -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    onSaveAsFixed: (name: String, serverSourceId: String?) -> Unit,
    actions: SongActions,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                if (state is LoadState.Ready) Text(state.value.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            navigationIcon = { BackButton(onBack) },
            actions = {
                if (state is LoadState.Ready) {
                    IconButton(onClick = onEdit) {
                        Icon(painterResource(DesignR.drawable.ic_edit), contentDescription = stringResource(R.string.smart_playlist_edit))
                    }
                    val hasSongs = !contents?.songs.isNullOrEmpty()
                    SmartPlaylistMenu(
                        playlist = state.value,
                        onPlayNext = onPlayNext.takeIf { hasSongs },
                        onAddToQueue = onAddToQueue.takeIf { hasSongs },
                        onSaveAsFixed = onSaveAsFixed.takeIf { hasSongs },
                        onRename = onRename,
                        onDelete = onDelete,
                    )
                }
            },
        )
        when (state) {
            LoadState.Loading -> LoadingIndicator()
            LoadState.Missing -> EmptyHint(stringResource(R.string.item_missing))
            LoadState.Failed -> LoadFailedHint()
            is LoadState.Ready -> SmartPlaylistSongs(
                playlist = state.value,
                contents = contents,
                offline = offline,
                onEdit = onEdit,
                onPlay = onPlay,
                onShuffle = onShuffle,
                onDownload = onDownload,
                onRemoveDownload = onRemoveDownload,
                onKeepDownloaded = onKeepDownloaded,
                actions = actions,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SmartPlaylistSongs(
    playlist: SmartPlaylist,
    contents: SmartPlaylistContents?,
    offline: AlbumOfflineStatus,
    onEdit: () -> Unit,
    onPlay: (Int) -> Unit,
    onShuffle: () -> Unit,
    onDownload: () -> Unit,
    onRemoveDownload: () -> Unit,
    onKeepDownloaded: (Boolean) -> Unit,
    actions: SongActions,
) {
    val listState = rememberLazyListState()
    val songs = contents?.songs.orEmpty()
    // Not for a random order (it would never be complete), nor if everything is on the device anyway. Also when nothing can play
    // right now (mobile data without the setting): that is when downloading helps.
    val downloadable = playlist.spec.canDownload && offline.downloadableCount > 0
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "header") {
                Column(Modifier.fillMaxWidth().padding(horizontal = GroupMargin + 16.dp)) {
                    Text(
                        smartPlaylistSubtitle(contents?.let { SmartPlaylistSummary(songs.size, songs.sumOf { it.durationMs }) }, withDuration = true),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (contents?.restricted == true) {
                        Text(
                            stringResource(R.string.smart_playlist_restricted),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // The rules at a glance; a tap opens the editor.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                        specChips(playlist.spec).forEach { chip ->
                            AssistChip(onClick = onEdit, label = { Text(chip, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                        }
                    }
                    if (songs.isNotEmpty() || downloadable) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (songs.isNotEmpty()) {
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
                            }
                            if (downloadable) {
                                DownloadButton(
                                    removeTitle = stringResource(R.string.download_album_remove_title),
                                    removeText = stringResource(
                                        if (playlist.keepDownloaded) R.string.smart_playlist_keep_remove_text else R.string.smart_playlist_download_remove_text,
                                        playlist.name,
                                    ),
                                    offline = offline,
                                    onDownload = onDownload,
                                    onRemoveDownload = onRemoveDownload,
                                )
                            }
                        }
                        if (playlist.spec.canDownload) DownloadStatusLine(offline)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            // Switched on it stays, also while no song matches: otherwise it couldn't be switched off.
            if (downloadable || playlist.keepDownloaded) {
                item(key = "keep") {
                    GroupedItem(index = 0, count = 1, modifier = Modifier.padding(bottom = 8.dp)) {
                        SwitchRow(
                            title = stringResource(R.string.smart_playlist_keep),
                            summary = stringResource(R.string.smart_playlist_keep_summary),
                            icon = DesignR.drawable.ic_sync,
                            checked = playlist.keepDownloaded,
                            onCheckedChange = onKeepDownloaded,
                        )
                    }
                }
            }
            when {
                contents == null -> item(key = "loading") { LoadingIndicator() }
                playlist.spec.hasUnknownRules && playlist.spec.knownRules.isEmpty() && playlist.spec.limit == null ->
                    item(key = "unknown") { EmptyHint(stringResource(R.string.smart_editor_unknown_rules)) }
                songs.isEmpty() -> item(key = "empty") { EmptyHint(stringResource(R.string.smart_playlist_empty)) }
            }
            groupedItemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
                SongListItem(song = song, onClick = { onPlay(index) }, actions = actions)
            }
        }
        LazyListFastScroller(listState)
    }
}

@Composable
private fun SmartPlaylistMenu(
    playlist: SmartPlaylist,
    onPlayNext: (() -> Unit)?,
    onAddToQueue: (() -> Unit)?,
    onSaveAsFixed: ((String, String?) -> Unit)?,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var savingFixed by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    Box {
        IconButton(onClick = { menuOpen = true }) {
            Icon(painterResource(DesignR.drawable.ic_more_vert), contentDescription = stringResource(R.string.action_more))
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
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
                MixMenuItem(MixSeed.SmartPlaylist(playlist.id), onDismiss = { menuOpen = false })
            }
            if (onSaveAsFixed != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.smart_playlist_save_fixed)) },
                    leadingIcon = { Icon(painterResource(DesignR.drawable.ic_library_music), contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        savingFixed = true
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
    if (savingFixed && onSaveAsFixed != null) {
        SaveAsFixedDialog(
            initialName = playlist.name,
            onConfirm = { name, serverSourceId ->
                savingFixed = false
                onSaveAsFixed(name, serverSourceId)
            },
            onDismiss = { savingFixed = false },
        )
    }
    if (confirmDelete) {
        SmartPlaylistDeleteDialog(
            playlist,
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/** Name and place (device or a server) of the fixed copy; the servers come from the same source as "Add to playlist". */
@Composable
private fun SaveAsFixedDialog(
    initialName: String,
    onConfirm: (String, String?) -> Unit,
    onDismiss: () -> Unit,
    viewModel: AddToPlaylistViewModel = hiltViewModel(),
) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val current = servers ?: return
    PlaylistNameDialog(
        title = stringResource(R.string.smart_playlist_save_fixed),
        confirmLabel = stringResource(R.string.playlist_create),
        initialName = initialName,
        servers = current,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

/** Asks before keeping a playlist without a limit downloaded (switched on, or its limit removed): how much that is right now. */
@Composable
internal fun KeepDownloadedDialog(estimate: DownloadEstimate, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text(stringResource(R.string.smart_playlist_keep_confirm_title)) },
        text = {
            Text(
                stringResource(
                    R.string.smart_playlist_keep_confirm_text,
                    pluralStringResource(R.plurals.song_count, estimate.songCount, estimate.songCount),
                    formatBytes(estimate.bytes),
                ),
            )
        },
        confirmButton = { TextButton(onClick = { onAnswer(true) }) { Text(stringResource(R.string.action_download)) } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

/** Asks before deleting; what its download fetched stays on the device (as manual downloads). */
@Composable
internal fun SmartPlaylistDeleteDialog(playlist: SmartPlaylist, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.smart_playlist_delete_title)) },
        text = { Text(stringResource(R.string.smart_playlist_delete_text, playlist.name)) },
        confirmButton = {
            DestructiveTextButton(onClick = onConfirm) { Text(stringResource(R.string.playlist_delete)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

@Preview(showBackground = true)
@Composable
private fun SmartPlaylistContentPreview() {
    val songs = List(3) { PreviewSong.copy(id = it.toLong()) }
    val spec = SmartPlaylistSpec(
        rules = listOf(
            SmartPlaylistRule.Genre(InclusionOperator.IS, listOf("rock", "indie"), listOf("Rock", "Indie")),
            SmartPlaylistRule.Year(1990, 1999),
        ),
        sort = SmartPlaylistSort.LAST_PLAYED_ASC,
        limit = 100,
    )
    EarLoftTheme {
        SmartPlaylistContent(
            state = LoadState.Ready(SmartPlaylist(1, "90s Rock", spec, 0, keepDownloaded = true)),
            contents = SmartPlaylistContents(songs, songs.map { it.id }),
            offline = AlbumOfflineStatus(songs.associate { it.id to SongOfflineStatus(SongOfflineState.DOWNLOADED) }),
            onBack = {},
            onEdit = {},
            onPlay = {},
            onShuffle = {},
            onPlayNext = {},
            onAddToQueue = {},
            onDownload = {},
            onRemoveDownload = {},
            onKeepDownloaded = {},
            onRename = {},
            onDelete = {},
            onSaveAsFixed = { _, _ -> },
            actions = NoSongActions,
        )
    }
}
