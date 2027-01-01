package de.kleinabersmart.earloft.ui.spoken

import de.kleinabersmart.earloft.ui.components.MenuTitle
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.data.share.ShareTarget
import de.kleinabersmart.earloft.ui.components.ShareMediaMenuItem
import de.kleinabersmart.earloft.ui.components.ShareMenuItem
import de.kleinabersmart.earloft.ui.components.WatchMenuItem
import de.kleinabersmart.earloft.ui.components.WatchTarget
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.DestructiveTextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

val BookWithProgress.isEpisode: Boolean get() = book.kind == BookKind.EPISODE

/**
 * ⋮ in the header of the book or episode page and of the player: the same menu as on long press, without share and watch
 * (they are already there as buttons next to it). [actions]: what the page has no room for as a button, at the top of the menu.
 */
@Composable
internal fun EpisodeMenuButton(item: BookWithProgress, actions: List<MenuAction> = emptyList()) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(DesignR.drawable.ic_more_vert), contentDescription = stringResource(R.string.action_more))
        }
        EpisodeMenu(item, expanded, onDismiss = { expanded = false }, withShareAndWatch = false, actions = actions)
    }
}

/** An action of the page itself in [EpisodeMenuButton]. */
internal class MenuAction(@StringRes val label: Int, @DrawableRes val icon: Int, val onClick: () -> Unit)

/**
 * Star of an episode (concept 12.5, "Starred") in the header of the episode page and the player; nothing for books and episodes of
 * trial subscriptions.
 */
@Composable
fun EpisodeStarButton(item: BookWithProgress, viewModel: EpisodeMenuViewModel = hiltViewModel()) {
    val trialFeeds by viewModel.trialFeeds.collectAsStateWithLifecycle()
    if (!item.isEpisode || item.book.serverId in trialFeeds) return
    val starred = item.book.starred
    IconButton(onClick = { viewModel.setStarred(listOf(item), !starred) }) {
        Icon(
            painterResource(if (starred) DesignR.drawable.ic_star else DesignR.drawable.ic_star_border),
            contentDescription = stringResource(if (starred) R.string.episode_unstar else R.string.episode_star),
            tint = if (starred) MaterialTheme.colorScheme.primary else LocalContentColor.current,
        )
    }
}

/** Small star in an episode row: the episode is starred. */
@Composable
fun StarredMark(modifier: Modifier = Modifier) {
    Icon(
        painterResource(DesignR.drawable.ic_star),
        contentDescription = stringResource(R.string.episode_starred),
        tint = MaterialTheme.colorScheme.primary,
        modifier = modifier.size(16.dp),
    )
}

/**
 * Context menu of a podcast episode or a book (long press); the first row names the title for orientation. With
 * [onSelect], "Select" at the end starts the list's multi-selection with this episode (concept 12.5). [inRecent]: the tile stands in
 * "Recently added" on the podcast Home, which offers to remove it from there. [actions] come first.
 *
 * Every tile and row has one, so a closed menu without an open question composes nothing: otherwise each of them collected seven to
 * ten flows while scrolling a large library (review4 T45). The questions survive a rotation (T44).
 */
@Composable
internal fun EpisodeMenu(
    item: BookWithProgress,
    expanded: Boolean,
    onDismiss: () -> Unit,
    withShareAndWatch: Boolean = true,
    onSelect: (() -> Unit)? = null,
    inRecent: Boolean = false,
    actions: List<MenuAction> = emptyList(),
    viewModel: EpisodeMenuViewModel? = null,
) {
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var confirmDeleteDownload by rememberSaveable { mutableStateOf(false) }
    if (!expanded && !confirmRemove && !confirmDeleteDownload) return
    val viewModel = viewModel ?: hiltViewModel<EpisodeMenuViewModel>()
    // Opens once everything is known, not with defaults for a moment (review4 Y20).
    val facts by viewModel.facts.collectAsStateWithLifecycle()
    val known = facts
    val (queued, downloaded, downloadedEpisodes, queueHead, queueSecond, trialFeeds, loadedBookId) = known ?: NO_FACTS
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    val showMessage = rememberShowMessage()
    val id = item.book.id
    val inQueue = id in queued
    val played = item.progress?.finished == true
    // An episode of a trial subscription keeps its progress only while it is in the queue: "played", "unplayed" and "reset"
    // would be forgotten right away, as with "Mark all as played" (H10, review2 J4).
    val trial = item.isEpisode && item.book.serverId in trialFeeds
    val undoLabel = stringResource(R.string.action_undo)
    // Single changes happen right away and can be undone from the snackbar (as when swiping); only "all" asks first.
    val offerUndo: (Int) -> (suspend () -> Unit) -> Unit = { text ->
        { restore ->
            snackbars.show(resources.getString(text, item.book.title), SnackbarDuration.Long, undoLabel) { viewModel.undo(restore) }
        }
    }

    DropdownMenu(expanded = expanded && known != null, onDismissRequest = onDismiss) {
        MenuTitle(item.book.title)
        actions.forEach { action ->
            DropdownMenuItem(
                text = { Text(stringResource(action.label)) },
                leadingIcon = { MenuIcon(action.icon) },
                onClick = {
                    onDismiss()
                    action.onClick()
                },
            )
        }
        if (item.isEpisode) DropdownMenuItem(
            text = { Text(stringResource(if (inQueue) R.string.episode_queue_remove else R.string.episode_queue_add)) },
            leadingIcon = { MenuIcon(if (inQueue) DesignR.drawable.ic_playlist_remove else DesignR.drawable.ic_playlist_add) },
            onClick = {
                // A trial episode loses download and progress right after leaving the queue: no undo (review3 Q24).
                val onRemoved: (suspend () -> Unit) -> Unit = if (trial) {
                    { _ -> snackbars.show(resources.getString(R.string.queue_removed, item.book.title)) }
                } else {
                    offerUndo(R.string.queue_removed)
                }
                viewModel.setQueued(id, !inQueue, onRemoved)
                // Appended at the end; with a long queue you wouldn't see it otherwise.
                if (!inQueue) snackbars.show(resources.getString(R.string.queue_added_at_end, item.book.title))
                onDismiss()
            },
        )
        // Directly after the current episode; not for that one itself and not if it is already there.
        if (item.isEpisode && id != queueHead && id != queueSecond) DropdownMenuItem(
            text = { Text(stringResource(R.string.episode_play_next)) },
            leadingIcon = { MenuIcon(DesignR.drawable.ic_playlist_play) },
            onClick = {
                viewModel.playNext(id)
                onDismiss()
            },
        )
        if (item.isEpisode && !trial) DropdownMenuItem(
            text = { Text(stringResource(if (item.book.starred) R.string.episode_unstar else R.string.episode_star)) },
            leadingIcon = { MenuIcon(if (item.book.starred) DesignR.drawable.ic_star else DesignR.drawable.ic_star_border) },
            onClick = {
                viewModel.setStarred(listOf(item), !item.book.starred)
                onDismiss()
            },
        )
        if (inRecent && item.isEpisode) DropdownMenuItem(
            text = { Text(stringResource(R.string.recent_remove)) },
            leadingIcon = { MenuIcon(DesignR.drawable.ic_visibility_off) },
            onClick = {
                viewModel.hideFromRecent(id, offerUndo(R.string.recent_removed))
                onDismiss()
            },
        )
        // Books in "Continue listening": remove without losing the progress (episodes: "Remove from queue").
        // Not for the currently loaded book: playback writes it back on the next save tick (review5 P7).
        val progress = item.progress
        if (canHideBookFromContinueListening(item, loadedBookId)) DropdownMenuItem(
            text = { Text(stringResource(R.string.episode_queue_remove)) },
            leadingIcon = { MenuIcon(DesignR.drawable.ic_playlist_remove) },
            onClick = {
                viewModel.hideFromContinueListening(item)
                onDismiss()
            },
        )
        if (!trial) DropdownMenuItem(
            text = { Text(stringResource(markPlayedLabel(item.isEpisode, played))) },
            leadingIcon = { MenuIcon(if (played) DesignR.drawable.ic_replay else DesignR.drawable.ic_check) },
            onClick = {
                viewModel.setPlayed(item, !played, offerUndo(markedPlayedText(item.isEpisode, !played)))
                onDismiss()
            },
        )
        // Only if another episode is still in the queue.
        if (item.isEpisode && !trial && !played && (queued - id).isNotEmpty()) DropdownMenuItem(
            text = { Text(stringResource(R.string.episode_mark_played_play_next)) },
            leadingIcon = { MenuIcon(DesignR.drawable.ic_skip_next) },
            onClick = {
                viewModel.setPlayedAndPlayNext(item)
                onDismiss()
            },
        )
        // Only with something to reset: on a book never started it did nothing (review4 T43).
        if (!trial && progress != null && (progress.positionMs > 0 || progress.finished)) DropdownMenuItem(
            text = { Text(stringResource(R.string.episode_reset_position)) },
            leadingIcon = { MenuIcon(DesignR.drawable.ic_restart) },
            onClick = {
                viewModel.resetPosition(item, offerUndo(R.string.episode_position_reset))
                onDismiss()
            },
        )
        // Podcasts from the device have no public address; books from the device can be found via the Open Library search.
        if (withShareAndWatch) {
            if (!item.isEpisode || !item.book.isLocal) ShareMenuItem(ShareTarget.Book(id), onDismiss)
            WatchMenuItem(WatchTarget.Spoken(id), onDismiss)
        }
        // The fully downloaded audio file instead of the link; episodes from the device are already with the user.
        if (item.isEpisode && !item.book.isLocal && id in downloadedEpisodes) ShareMediaMenuItem(id, item.book.title, onDismiss)
        // Files from the device are already there.
        if (!item.book.isLocal) {
            if (id in downloaded) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.episode_delete_download)) },
                    leadingIcon = { MenuIcon(DesignR.drawable.ic_delete) },
                    onClick = {
                        // A book is often several gigabytes: ask with its size, as the book page does (review G61).
                        if (item.isEpisode) viewModel.removeDownload(item) else confirmDeleteDownload = true
                        onDismiss()
                    },
                )
            } else {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_download)) },
                    leadingIcon = { MenuIcon(DesignR.drawable.ic_download) },
                    onClick = {
                        viewModel.download(item, showMessage)
                        onDismiss()
                    },
                )
            }
        }
        // Books from ARD Sounds were added to the library by hand and leave it the same way (not while they are in the player).
        if (item.book.isArdSounds && loadedBookId != id) DropdownMenuItem(
            text = { Text(stringResource(R.string.ard_books_remove)) },
            leadingIcon = { MenuIcon(DesignR.drawable.ic_close) },
            onClick = {
                confirmRemove = true
                onDismiss()
            },
        )
        if (onSelect != null) DropdownMenuItem(
            text = { Text(stringResource(R.string.episode_select)) },
            leadingIcon = { MenuIcon(DesignR.drawable.ic_checklist) },
            onClick = {
                onSelect()
                onDismiss()
            },
        )
    }
    if (confirmDeleteDownload) {
        val removal by remember(id) { viewModel.bookDownloadRemoval(id) }.collectAsStateWithLifecycle(null)
        // The dialog once the size is known; with nothing on disk yet (only waiting) there is nothing to ask about (review6 X60).
        removal?.let { (bytes, partlyGone) ->
            if (!bookRemovalNeedsConfirmation(item.book.kind, bytes)) {
                LaunchedEffect(id) {
                    confirmDeleteDownload = false
                    viewModel.removeDownload(item)
                }
            } else {
                AlertDialog(
                    onDismissRequest = { confirmDeleteDownload = false },
                    title = { Text(stringResource(R.string.book_download_delete_title)) },
                    text = { BookDownloadDeleteText(item.book, bytes, partlyGone) },
                    confirmButton = {
                        DestructiveTextButton(onClick = {
                            confirmDeleteDownload = false
                            viewModel.removeDownload(item)
                        }) { Text(stringResource(R.string.book_download_delete_confirm)) }
                    },
                    dismissButton = { TextButton(onClick = { confirmDeleteDownload = false }) { Text(stringResource(UiR.string.action_cancel)) } },
                )
            }
        }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.ard_books_remove_title, item.book.title)) },
            text = { Text(stringResource(R.string.ard_books_remove_message)) },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    confirmRemove = false
                    viewModel.removeFromLibrary(item)
                }) { Text(stringResource(R.string.ard_books_remove)) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(UiR.string.action_cancel)) } },
        )
    }
}

/** "Mark as played" or "unplayed" for an episode, "finished" or "not finished" for a book; [played] is the state now. */
@StringRes
internal fun markPlayedLabel(isEpisode: Boolean, played: Boolean): Int = when {
    isEpisode -> if (played) R.string.episode_mark_unplayed else R.string.episode_mark_played
    else -> if (played) R.string.book_mark_unfinished else R.string.book_mark_finished
}

/** The message after [markPlayedLabel]; [played] is the state from now on. */
@StringRes
internal fun markedPlayedText(isEpisode: Boolean, played: Boolean): Int = when {
    isEpisode -> if (played) R.string.episode_marked_played else R.string.episode_marked_unplayed
    else -> if (played) R.string.book_marked_finished else R.string.book_marked_unfinished
}

/** Leading icon of an entry in the episode menus. */
@Composable
internal fun MenuIcon(@DrawableRes icon: Int) {
    Icon(painterResource(icon), contentDescription = null)
}

/** A book in "Continue listening" can be hidden only while it isn't the currently loaded book (review5 P7). */
internal fun canHideBookFromContinueListening(item: BookWithProgress, loadedBookId: Long?): Boolean {
    val progress = item.progress
    return !item.isEpisode && progress != null && !progress.finished && !progress.hidden && loadedBookId != item.book.id
}

private val NO_FACTS = EpisodeMenuFacts(emptySet(), emptySet(), emptySet(), null, null, emptySet(), null)
