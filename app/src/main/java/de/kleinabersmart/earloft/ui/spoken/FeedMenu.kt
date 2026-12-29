package de.kleinabersmart.earloft.ui.spoken

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.share.ShareTarget
import de.kleinabersmart.earloft.core.model.PodcastFeed
import de.kleinabersmart.earloft.ui.components.ShareMenuItem
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.DestructiveTextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Own title of a subscription: the current title is selected for typing over; below the field the feed's own title, and with an own
 * title a button that brings the feed's back. An empty field or the feed's title saves no own title.
 */
@Composable
private fun FeedTitleDialog(feed: PodcastFeed, onConfirm: (String?) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(feed.title, TextRange(0, feed.title.length)))
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    val confirm = { onConfirm(name.text.trim().takeIf { it.isNotEmpty() && it != feed.ownTitle }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcast_rename)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.playlist_name)) },
                    supportingText = { Text(stringResource(R.string.podcast_rename_feed_title, feed.ownTitle)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { confirm() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                )
                // Below the field, so the three buttons don't wrap into two rows.
                if (feed.customTitle != null) {
                    TextButton(onClick = { onConfirm(null) }) {
                        Icon(painterResource(DesignR.drawable.ic_restart), contentDescription = null)
                        Text(stringResource(R.string.podcast_rename_reset), modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = confirm) { Text(stringResource(R.string.playlist_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

/** Asks before deleting the downloads of all heard episodes of a subscription (menu and subscription settings). */
@Composable
internal fun RemoveHeardDownloadsDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcast_remove_heard_downloads)) },
        text = { Text(stringResource(R.string.podcast_remove_heard_downloads_summary)) },
        confirmButton = { DestructiveTextButton(onClick = onConfirm) { Text(stringResource(R.string.book_download_delete_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

/**
 * Context menu of a subscription (long press, and ⋮ on its page), built like the one for albums: the title at the top, below it play next episode,
 * add next episode to the queue, refresh, pause or resume "Keep up to date", mark all as played (with confirmation), delete downloads of played episodes,
 * share and the subscription's settings. "Unsubscribe" is deliberately only in the settings. Podcasts from the device have
 * no feed and no downloads; those entries are missing there. A trial subscription (only its own page has the ⋮) offers
 * subscribing instead of playing the next episode, "mark all as played" and the settings: its progress is tidied away when the
 * page closes, and the settings belong to a subscription (concept 12.10, review H10). Queueing the next episode and sharing stay,
 * like the queue button on its episodes. Only include it when it is open.
 */
@Composable
fun FeedMenu(
    feed: PodcastFeed,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
    /** Off on the subscription's own page: its title is right there, and refreshing has its own button. */
    withTitle: Boolean = true,
    withRefresh: Boolean = true,
    /** Offered while [feed] is a trial subscription. */
    onSubscribe: () -> Unit = {},
    viewModel: FeedMenuViewModel = hiltViewModel(),
) {
    val state by remember(feed.id) { viewModel.state(feed.id) }.collectAsStateWithLifecycle(null)
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    var menuOpen by rememberSaveable { mutableStateOf(true) }
    var confirmAllPlayed by rememberSaveable { mutableStateOf(false) }
    var confirmRemoveHeard by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var tagging by rememberSaveable { mutableStateOf(false) }
    val current = state
    val trial = !feed.subscribed

    DropdownMenu(expanded = menuOpen, onDismissRequest = onDismiss) {
        if (withTitle) {
            DropdownMenuItem(
                text = { Text(feed.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                onClick = {},
                enabled = false,
                colors = MenuDefaults.itemColors(disabledTextColor = MaterialTheme.colorScheme.primary),
            )
            HorizontalDivider()
        }
        if (trial) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.podcast_add_confirm)) },
                leadingIcon = { Icon(painterResource(DesignR.drawable.ic_add), contentDescription = null) },
                onClick = {
                    onDismiss()
                    onSubscribe()
                },
            )
        }
        current?.next?.let { next ->
            if (!trial) DropdownMenuItem(
                text = {
                    // Which episode it will be is shown below.
                    Column {
                        Text(stringResource(R.string.feed_menu_play_next))
                        Text(
                            next.book.title,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                leadingIcon = { Icon(painterResource(DesignR.drawable.ic_play), contentDescription = null) },
                onClick = {
                    viewModel.play(next.book.id)
                    onDismiss()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.feed_menu_queue_next)) },
                leadingIcon = { Icon(painterResource(DesignR.drawable.ic_playlist_add), contentDescription = null) },
                onClick = {
                    val message = if (current.nextQueued) R.string.feed_menu_already_queued else R.string.queue_added_at_end
                    if (!current.nextQueued) viewModel.queue(next.book.id)
                    snackbars.show(resources.getString(message, next.book.title))
                    onDismiss()
                },
            )
        }
        if (!feed.isLocal && withRefresh) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.podcast_refresh_feed)) },
                leadingIcon = { Icon(painterResource(DesignR.drawable.ic_sync), contentDescription = null) },
                onClick = {
                    viewModel.refresh(feed.id)
                    onDismiss()
                },
            )
        }
        // "Keep up to date" as a toggle: what it would do now, depending on the current state.
        if (!trial && !feed.isLocal) {
            val paused = feed.isPaused
            DropdownMenuItem(
                text = { Text(stringResource(if (paused) R.string.podcast_keep_updated_resume else R.string.podcast_keep_updated_pause)) },
                leadingIcon = {
                    Icon(painterResource(if (paused) DesignR.drawable.ic_sync else DesignR.drawable.ic_sync_disabled), contentDescription = null)
                },
                onClick = {
                    viewModel.setKeepUpdated(feed.id, keepUpdated = paused)
                    val message = if (paused) R.string.podcast_keep_updated_resumed else R.string.podcast_keep_updated_paused
                    snackbars.show(resources.getString(message, feed.title))
                    onDismiss()
                },
            )
        }
        if (!trial && current != null && current.unheard > 0) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.feed_menu_mark_all_played)) },
                leadingIcon = { Icon(painterResource(DesignR.drawable.ic_done_all), contentDescription = null) },
                onClick = {
                    menuOpen = false
                    confirmAllPlayed = true
                },
            )
        }
        if (!feed.isLocal && current?.hasHeardDownloads == true) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.podcast_remove_heard_downloads)) },
                leadingIcon = { Icon(painterResource(DesignR.drawable.ic_delete), contentDescription = null) },
                // Touches several episodes at once: asks first (single changes have "Undo" instead).
                onClick = {
                    menuOpen = false
                    confirmRemoveHeard = true
                },
            )
        }
        if (!feed.isLocal) ShareMenuItem(ShareTarget.Feed(feed.id), onDismiss)
        // An own title (concept 12.10): shown everywhere instead of the feed's, which stays one tap away in the dialog.
        if (!trial) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.podcast_rename)) },
                leadingIcon = { Icon(painterResource(DesignR.drawable.ic_edit), contentDescription = null) },
                onClick = {
                    menuOpen = false
                    renaming = true
                },
            )
            // Tags group subscriptions; Home and the "Subscriptions" tab filter by them.
            DropdownMenuItem(
                text = { Text(stringResource(R.string.podcast_tags)) },
                leadingIcon = { Icon(painterResource(DesignR.drawable.ic_label), contentDescription = null) },
                onClick = {
                    menuOpen = false
                    tagging = true
                },
            )
        }
        if (!trial) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.podcast_settings)) },
                leadingIcon = { Icon(painterResource(DesignR.drawable.ic_settings), contentDescription = null) },
                onClick = {
                    onDismiss()
                    onSettings()
                },
            )
        }
    }

    if (tagging) {
        val known by viewModel.allTags.collectAsStateWithLifecycle(emptyList())
        FeedTagsDialog(
            feed = feed,
            known = known,
            onConfirm = { tags ->
                viewModel.setTags(feed.id, tags)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
    }
    if (renaming) {
        FeedTitleDialog(
            feed = feed,
            onConfirm = { title ->
                viewModel.setCustomTitle(feed.id, title)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
    }
    if (confirmRemoveHeard) {
        RemoveHeardDownloadsDialog(
            onConfirm = {
                viewModel.removeHeardDownloads(feed.id)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
    }
    if (confirmAllPlayed && current != null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.feed_menu_mark_all_title)) },
            text = { Text(pluralStringResource(R.plurals.feed_menu_mark_all_text, current.unheard, current.unheard, feed.title)) },
            // Changes many episodes at once without "Undo": red like the other collective actions (review H43).
            confirmButton = {
                DestructiveTextButton(onClick = {
                    viewModel.markAllPlayed(feed.id)
                    onDismiss()
                }) { Text(stringResource(R.string.feed_menu_mark_all_confirm)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
        )
    }
}
