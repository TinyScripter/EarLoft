package de.kleinabersmart.earloft.ui.spoken

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import kotlinx.coroutines.launch
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.DestructiveTextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Selected episodes of a list (multi-selection, concept 12.5); empty = no selection. It starts via "Select" in the
 * long-press menu; after that a tap (also a long press) adds or removes an episode.
 */
@Stable
class EpisodeSelection internal constructor(initial: Collection<Long>) {
    var ids: Set<Long> by mutableStateOf(initial.toSet())
        private set

    val active: Boolean get() = ids.isNotEmpty()

    operator fun contains(bookId: Long): Boolean = bookId in ids

    fun toggle(bookId: Long) {
        ids = if (bookId in ids) ids - bookId else ids + bookId
    }

    /** Select all [shown]; if all are already selected, none any more (then the selection ends). */
    fun toggleAll(shown: Collection<Long>) {
        ids = if (ids.containsAll(shown)) emptySet() else shown.toSet()
    }

    fun clear() {
        ids = emptySet()
    }

    /** Whatever is no longer in the list (different filter, dropped out of the queue) is no longer selected. */
    internal fun retain(shown: Collection<Long>) {
        if (!active) return
        val kept = ids.intersect(shown.toSet())
        if (kept.size != ids.size) ids = kept
    }
}

@Composable
fun rememberEpisodeSelection(): EpisodeSelection =
    rememberSaveable(saver = listSaver({ it.ids.toList() }, { EpisodeSelection(it) })) { EpisodeSelection(emptyList()) }

/**
 * Bar instead of the header while selecting: ✕ ends the selection (like "Back"), next to it the count; on the right
 * "Select all", "Played" and "Download", in the ⋮ "Delete download", queue, "Play next" and "Star". [shown] are the episodes
 * of the list in their order; the actions apply to the selected ones among them, in this order. [inQueue]: the
 * list is the queue (there "Remove" instead of "Add to queue"). After an action the selection ends. [loaded]: the list
 * is loaded; as long as it isn't (after process death), the restored selection stays.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpisodeSelectionBar(
    selection: EpisodeSelection,
    shown: List<BookWithProgress>,
    modifier: Modifier = Modifier,
    loaded: Boolean = true,
    inQueue: Boolean = false,
    /** Below the app header ("Episodes" tab) without padding for the status bar. */
    windowInsets: WindowInsets = TopAppBarDefaults.windowInsets,
    viewModel: EpisodeMenuViewModel = hiltViewModel(),
) {
    val downloaded by viewModel.downloaded.collectAsStateWithLifecycle()
    val queued by viewModel.queued.collectAsStateWithLifecycle()
    val trialFeeds by viewModel.trialFeeds.collectAsStateWithLifecycle()
    val loadedBookId by viewModel.loadedBookId.collectAsStateWithLifecycle()
    // Subscribed, so that "Play next" knows the frontmost episode.
    viewModel.queueHead.collectAsStateWithLifecycle()
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    val selected = shown.filter { it.book.id in selection }
    val count = selected.size
    val downloadedSelected = selected.filter { it.book.id in downloaded }
    // Episodes of trial subscriptions would forget "played" right away (review2 J4): the button only acts on the others.
    val markable = selected.filter { it.book.serverId !in trialFeeds }
    val allPlayed = markable.isNotEmpty() && markable.all { it.progress?.finished == true }
    var menu by remember { mutableStateOf(false) }
    var confirmDeleteDownloads by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = selection.active) { selection.clear() }
    LaunchedEffect(shown, loaded) { if (loaded) selection.retain(shown.map { it.book.id }) }

    fun done(text: String) {
        selection.clear()
        snackbars.show(text)
    }

    TopAppBar(
        title = { Text(pluralStringResource(R.plurals.episodes_selected, count, count)) },
        navigationIcon = {
            IconButton(onClick = selection::clear) {
                Icon(painterResource(DesignR.drawable.ic_close), contentDescription = stringResource(R.string.episode_selection_end))
            }
        },
        actions = {
            IconButton(onClick = { selection.toggleAll(shown.map { it.book.id }) }) {
                Icon(painterResource(DesignR.drawable.ic_select_all), contentDescription = stringResource(R.string.episode_select_all))
            }
            if (markable.isNotEmpty()) IconButton(onClick = {
                val played = !allPlayed
                val text = quantity(resources, if (played) R.plurals.episodes_marked_played else R.plurals.episodes_marked_unplayed, markable.size)
                viewModel.setPlayed(markable, played) { restore ->
                    snackbars.show(text, SnackbarDuration.Long, resources.getString(R.string.action_undo)) { viewModel.undo(restore) }
                }
                selection.clear()
            }) {
                Icon(
                    painterResource(if (allPlayed) DesignR.drawable.ic_replay else DesignR.drawable.ic_check),
                    contentDescription = stringResource(if (allPlayed) R.string.episode_mark_unplayed else R.string.episode_mark_played),
                )
            }
            // Episodes from the device are already there.
            if (selected.any { !it.book.isLocal && it.book.id !in downloaded }) {
                IconButton(onClick = {
                    viewModel.download(selected) { snackbars.show(resources.getString(it), SnackbarDuration.Long) }
                    selection.clear()
                }) {
                    Icon(painterResource(DesignR.drawable.ic_download), contentDescription = stringResource(R.string.action_download))
                }
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(painterResource(DesignR.drawable.ic_more_vert), contentDescription = stringResource(R.string.action_more))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (downloadedSelected.isNotEmpty()) DropdownMenuItem(
                        text = { Text(stringResource(R.string.episode_delete_download)) },
                        leadingIcon = { MenuIcon(DesignR.drawable.ic_delete) },
                        onClick = {
                            menu = false
                            if (multiDownloadDeleteNeedsConfirmation(downloadedSelected.size)) {
                                confirmDeleteDownloads = true
                            } else {
                                viewModel.removeDownloads(downloadedSelected)
                                done(quantity(resources, R.plurals.episodes_downloads_removed, downloadedSelected.size))
                            }
                        },
                    )
                    if (inQueue || selected.all { it.book.id in queued }) {
                        // Keep the currently loaded episode in the queue, as "Clear" does (review5 P45).
                        val removable = selected.filter { it.book.id != loadedBookId }
                        if (removable.isNotEmpty()) DropdownMenuItem(
                            text = { Text(stringResource(R.string.episode_queue_remove)) },
                            leadingIcon = { MenuIcon(DesignR.drawable.ic_playlist_remove) },
                            onClick = {
                                menu = false
                                viewModel.removeFromQueue(removable) { removedCount, restore ->
                                    val text = quantity(resources, R.plurals.episodes_removed_from_queue, removedCount)
                                    if (restore == null) {
                                        snackbars.show(text)
                                    } else {
                                        snackbars.show(text, SnackbarDuration.Long, resources.getString(R.string.action_undo)) {
                                            viewModel.undo(restore)
                                        }
                                    }
                                }
                                selection.clear()
                            },
                        )
                    } else {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.episode_queue_add)) },
                            leadingIcon = { MenuIcon(DesignR.drawable.ic_playlist_add) },
                            onClick = {
                                menu = false
                                viewModel.append(selected) { added -> snackbars.show(quantity(resources, R.plurals.episodes_queued, added)) }
                                selection.clear()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.episode_play_next)) },
                        leadingIcon = { MenuIcon(DesignR.drawable.ic_playlist_play) },
                        onClick = {
                            menu = false
                            viewModel.playNext(selected) { moved -> snackbars.show(quantity(resources, R.plurals.episodes_play_next, moved)) }
                            selection.clear()
                        },
                    )
                    // If all are starred: unstar; episodes of trial subscriptions can't be starred.
                    val starrable = selected.filter { it.book.serverId !in trialFeeds }
                    if (starrable.isNotEmpty()) {
                        val allStarred = starrable.all { it.book.starred }
                        DropdownMenuItem(
                            text = { Text(stringResource(if (allStarred) R.string.episode_unstar else R.string.episode_star)) },
                            leadingIcon = { MenuIcon(if (allStarred) DesignR.drawable.ic_star else DesignR.drawable.ic_star_border) },
                            onClick = {
                                menu = false
                                viewModel.setStarred(starrable, !allStarred)
                                done(quantity(resources, if (allStarred) R.plurals.episodes_unstarred else R.plurals.episodes_starred, starrable.size))
                            },
                        )
                    }
                }
            }
        },
        windowInsets = windowInsets,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = modifier,
    )
    if (confirmDeleteDownloads) {
        if (downloadedSelected.isEmpty()) {
            confirmDeleteDownloads = false
        } else {
            AlertDialog(
                onDismissRequest = { confirmDeleteDownloads = false },
                title = {
                    Text(pluralStringResource(R.plurals.episodes_delete_downloads_title, downloadedSelected.size, downloadedSelected.size))
                },
                text = { Text(stringResource(R.string.podcast_remove_heard_downloads_summary)) },
                confirmButton = {
                    DestructiveTextButton(onClick = {
                        val targets = downloadedSelected
                        confirmDeleteDownloads = false
                        viewModel.removeDownloads(targets)
                        done(quantity(resources, R.plurals.episodes_downloads_removed, targets.size))
                    }) { Text(stringResource(R.string.book_download_delete_confirm)) }
                },
                dismissButton = { TextButton(onClick = { confirmDeleteDownloads = false }) { Text(stringResource(UiR.string.action_cancel)) } },
            )
        }
    }
}

/** Deleting downloads of two or more selected episodes asks with a destructive confirmation (review5 P45). */
internal fun multiDownloadDeleteNeedsConfirmation(count: Int): Boolean = count >= 2

private fun quantity(resources: android.content.res.Resources, id: Int, count: Int): String =
    resources.getQuantityString(id, count, count)

/** [BookArt] with a check mark over it if the episode is selected. */
@Composable
fun SelectableArt(bookId: Long, selected: Boolean, modifier: Modifier = Modifier, shape: Shape = MaterialTheme.shapes.small) {
    Box(modifier) {
        BookArt(bookId, Modifier.fillMaxSize(), shape)
        SelectedMark(selected, shape, Modifier.matchParentSize())
    }
}

/** Darkened area with a check mark over an image, as long as [selected]. */
@Composable
fun SelectedMark(selected: Boolean, shape: Shape, modifier: Modifier = Modifier) {
    if (!selected) return
    Box(
        modifier.clip(shape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(DesignR.drawable.ic_check), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary)
    }
}

/**
 * Swiping on an episode row (concept 12.5, can be turned off under Settings → Podcasts → Appearance): to the right into the
 * queue (if it is already in it: out), to the left "played" (if it already is: "unplayed"). The row slides
 * back afterwards; "Played" can be undone in the snackbar. The episode loaded in the player would pause, without
 * that being reversible; for it the snackbar asks first.
 */
@Composable
fun EpisodeSwipeBox(
    item: BookWithProgress,
    enabled: Boolean,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        content()
        return
    }
    val viewModel: EpisodeMenuViewModel = hiltViewModel()
    val queued by viewModel.queued.collectAsStateWithLifecycle()
    val loadedBookId by viewModel.loadedBookId.collectAsStateWithLifecycle()
    val trialFeeds by viewModel.trialFeeds.collectAsStateWithLifecycle()
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val state = rememberSwipeToDismissBoxState()
    val inQueue = item.book.id in queued
    val played = item.progress?.finished == true
    val loaded = item.book.id == loadedBookId
    val handle by rememberUpdatedState { direction: SwipeToDismissBoxValue ->
        when (direction) {
            SwipeToDismissBoxValue.StartToEnd -> if (inQueue) {
                // Undo as from the menu (review2 J50): back to its old place. Not for a trial subscription: it loses download and
                // progress a second later, maybe the subscription itself, and undo would bring back an empty entry (review3 Q24).
                val text = resources.getString(R.string.queue_removed, item.book.title)
                val trial = item.book.serverId in trialFeeds
                viewModel.setQueued(item.book.id, false) { restore ->
                    if (trial) {
                        snackbars.show(text)
                    } else {
                        snackbars.show(text, SnackbarDuration.Long, resources.getString(R.string.action_undo)) { viewModel.undo(restore) }
                    }
                }
            } else {
                viewModel.append(listOf(item))
                snackbars.show(resources.getString(R.string.queue_added_at_end, item.book.title))
            }
            SwipeToDismissBoxValue.EndToStart -> if (loaded && !played) {
                // Paused, nothing would be stopped (review G60); either way there is no undo for the loaded episode.
                val hint = if (viewModel.isPlaying()) R.string.episode_swipe_loaded else R.string.episode_swipe_loaded_paused
                snackbars.show(
                    resources.getString(hint, item.book.title),
                    SnackbarDuration.Long,
                    resources.getString(R.string.episode_mark_played),
                ) { viewModel.setPlayed(item, true) }
            } else {
                val text = resources.getString(if (played) R.string.episode_marked_unplayed else R.string.episode_marked_played, item.book.title)
                viewModel.setPlayed(listOf(item), !played) { restore ->
                    snackbars.show(text, SnackbarDuration.Long, resources.getString(R.string.action_undo)) { viewModel.undo(restore) }
                }
            }
            SwipeToDismissBoxValue.Settled -> Unit
        }
        scope.launch { state.reset() }
        Unit
    }
    // Stable: the box calls a new lambda again as long as it hasn't slid back – and the action
    // itself changes the row (queue, played).
    val onDismiss: (SwipeToDismissBoxValue) -> Unit = remember { { direction -> handle(direction) } }
    SwipeToDismissBox(
        state = state,
        onDismiss = onDismiss,
        // "Played" on a trial subscription would be forgotten right away (review2 J4); the queue swipe stays.
        enableDismissFromEndToStart = item.book.serverId !in trialFeeds,
        backgroundContent = {
            val direction = state.dismissDirection
            if (direction == SwipeToDismissBoxValue.Settled) return@SwipeToDismissBox
            val start = direction == SwipeToDismissBoxValue.StartToEnd
            Box(
                Modifier
                    .fillMaxSize()
                    .background(if (start) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.tertiaryContainer)
                    .padding(horizontal = 24.dp),
                contentAlignment = if (start) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                val (icon, label) = when {
                    start && inQueue -> DesignR.drawable.ic_playlist_remove to R.string.episode_queue_remove
                    start -> DesignR.drawable.ic_playlist_add to R.string.episode_queue_add
                    played -> DesignR.drawable.ic_replay to R.string.episode_mark_unplayed
                    else -> DesignR.drawable.ic_check to R.string.episode_mark_played
                }
                Icon(
                    painterResource(icon),
                    contentDescription = stringResource(label),
                    tint = if (start) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        },
    ) {
        content()
    }
}
