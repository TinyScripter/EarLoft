package de.kleinabersmart.earloft.ui.library

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.Album
import de.kleinabersmart.earloft.core.model.AlbumOfflineStatus
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import de.kleinabersmart.earloft.core.data.mix.MixSeed
import de.kleinabersmart.earloft.core.data.share.ShareTarget
import de.kleinabersmart.earloft.ui.components.MixMenuItem
import de.kleinabersmart.earloft.ui.components.ShareMenuItem
import de.kleinabersmart.earloft.ui.components.WatchMenuItem
import de.kleinabersmart.earloft.ui.components.WatchTarget
import de.kleinabersmart.earloft.ui.playlists.AddToPlaylistDialog
import kotlinx.coroutines.launch
import de.kleinabersmart.earloft.ui.components.CollectionFavoriteMenuItem
import de.kleinabersmart.earloft.core.model.FavoriteKind
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.DestructiveTextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Context menu of an album (long press), structured like the episode menu: the title at the top, below it Play next,
 * Add to queue, Start mix, Add to favorites, Add to playlist, Share, Download, Load onto watch or Remove from watch, Remove download. Only include it while it is open; [onDismiss]
 * closes it (also after the playlist and removal dialogs).
 */
@Composable
fun AlbumMenu(
    album: Album,
    onDismiss: () -> Unit,
    viewModel: AlbumMenuViewModel = hiltViewModel(),
) {
    val offline by remember(album.id) { viewModel.offline(album.id) }.collectAsStateWithLifecycle(AlbumOfflineStatus.EMPTY)
    val scope = rememberCoroutineScope()
    var menuOpen by rememberSaveable { mutableStateOf(true) }
    // Saveable (an ArrayList of IDs): rotated with the playlist dialog open, the menu was closed but still composed, and ⋮ was
    // dead until leaving the page (review5 P56).
    var playlistSongs by rememberSaveable { mutableStateOf<List<Long>?>(null) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    // Rotated while the IDs were still loading: nothing is left to show, so close instead of staying invisible.
    LaunchedEffect(Unit) { if (!menuOpen && playlistSongs == null && !confirmRemove) onDismiss() }

    DropdownMenu(expanded = menuOpen, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(album.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            onClick = {},
            enabled = false,
            colors = MenuDefaults.itemColors(disabledTextColor = MaterialTheme.colorScheme.primary),
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_play_next)) },
            leadingIcon = { Icon(painterResource(DesignR.drawable.ic_playlist_play), contentDescription = null) },
            onClick = {
                viewModel.playNext(album.id)
                onDismiss()
            },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_add_to_queue)) },
            leadingIcon = { Icon(painterResource(DesignR.drawable.ic_playlist_add), contentDescription = null) },
            onClick = {
                viewModel.addToQueue(album.id)
                onDismiss()
            },
        )
        MixMenuItem(MixSeed.Album(album.id), onDismiss)
        CollectionFavoriteMenuItem(FavoriteKind.ALBUM, album.id, album.title, onDismiss)
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_add_to_playlist)) },
            leadingIcon = { Icon(painterResource(DesignR.drawable.ic_queue_music), contentDescription = null) },
            onClick = {
                menuOpen = false
                scope.launch { playlistSongs = ArrayList(viewModel.songIds(album.id)) }
            },
        )
        ShareMenuItem(ShareTarget.Album(album.id), onDismiss)
        // As on the album page: purely local albums need no download; a partially downloaded album offers both.
        if (offline.downloadableCount > 0) {
            if (!offline.isFullyOffline && offline.pendingCount == 0) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_download)) },
                    leadingIcon = { Icon(painterResource(DesignR.drawable.ic_download), contentDescription = null) },
                    onClick = {
                        viewModel.download(album.id)
                        onDismiss()
                    },
                )
            }
        }
        WatchMenuItem(WatchTarget.Selection(WearSelectionKind.ALBUM, album.id), onDismiss)
        if (offline.downloadableCount > 0) {
            if (offline.hasDownloads) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_remove_download)) },
                    leadingIcon = { Icon(painterResource(DesignR.drawable.ic_delete), contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        confirmRemove = true
                    },
                )
            }
        }
    }

    playlistSongs?.let { songIds ->
        // Not during composition: closing changes state (review2 J74).
        if (songIds.isEmpty()) LaunchedEffect(songIds) { onDismiss() } else AddToPlaylistDialog(songIds = songIds, onDismiss = onDismiss)
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.download_album_remove_title)) },
            text = { Text(stringResource(R.string.download_album_remove_text, album.title)) },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    viewModel.removeDownload(album.id)
                    onDismiss()
                }) { Text(stringResource(UiR.string.action_remove)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
        )
    }
}
