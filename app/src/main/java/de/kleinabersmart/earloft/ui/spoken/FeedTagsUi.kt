package de.kleinabersmart.earloft.ui.spoken

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.FeedTags
import de.kleinabersmart.earloft.core.model.PodcastFeed
import de.kleinabersmart.earloft.core.ui.components.DestructiveTextButton
import de.kleinabersmart.earloft.core.ui.components.minTouchSize
import de.kleinabersmart.earloft.ui.components.keepHorizontalScroll
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR

/**
 * Tags of a subscription (menu of the subscription): every tag the subscriptions have as a checkbox row, this one's ticked, and a
 * field for a new one. A new tag typed but not added yet is saved along with the others.
 */
@Composable
internal fun FeedTagsDialog(feed: PodcastFeed, known: List<String>, onConfirm: (List<String>) -> Unit, onDismiss: () -> Unit) {
    // Only the tags added here are state; [known] arrives after the first frame (it is collected from the database).
    // Both lists are kept in their stored form (FeedTags.encode), which survives a configuration change as it is.
    var addedText by rememberSaveable { mutableStateOf("") }
    var chosenText by rememberSaveable { mutableStateOf(FeedTags.encode(feed.tags)) }
    var newTag by rememberSaveable { mutableStateOf("") }
    val added = FeedTags.decode(addedText)
    val chosen = FeedTags.decode(chosenText)
    val offered = FeedTags.normalize(known + feed.tags + added)
    // A typed tag that only differs in case from a known one takes the known spelling.
    fun withTyped(tags: List<String>): List<String> {
        val typed = FeedTags.normalize(listOf(newTag)).firstOrNull() ?: return tags
        val tag = offered.firstOrNull { it.equals(typed, ignoreCase = true) } ?: typed
        return FeedTags.normalize(tags + tag)
    }
    val add = {
        if (newTag.isNotBlank()) {
            addedText = FeedTags.encode(withTyped(added))
            chosenText = FeedTags.encode(withTyped(chosen))
            newTag = ""
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcast_tags)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (offered.isEmpty()) {
                    Text(
                        stringResource(R.string.podcast_tags_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                offered.forEach { tag ->
                    val checked = chosen.any { it.equals(tag, ignoreCase = true) }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = minTouchSize())
                            .toggleable(checked, role = Role.Checkbox) { on ->
                                chosenText = FeedTags.encode(if (on) chosen + tag else chosen.filterNot { it.equals(tag, ignoreCase = true) })
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Text(tag, modifier = Modifier.padding(start = 12.dp))
                    }
                }
                OutlinedTextField(
                    value = newTag,
                    onValueChange = { newTag = it.replace('\n', ' ') },
                    label = { Text(stringResource(R.string.podcast_tags_new)) },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = add, enabled = newTag.isNotBlank()) {
                            Icon(painterResource(DesignR.drawable.ic_add), contentDescription = stringResource(R.string.podcast_tags_add))
                        }
                    },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(withTyped(chosen)) }) { Text(stringResource(R.string.playlist_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

/**
 * The tags as filter chips above the subscriptions, "All" first; nothing while no subscription has a tag. Tapping the selected tag
 * opens a small menu to rename it or remove it from all subscriptions.
 */
@Composable
internal fun FeedTagFilter(
    tags: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
    onRename: (old: String, new: String) -> Unit,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 16.dp,
) {
    if (tags.isEmpty()) return
    var menuFor by rememberSaveable { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    Row(
        modifier.keepHorizontalScroll(scroll).horizontalScroll(scroll).padding(horizontal = horizontalPadding, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(selected = selected == null, onClick = { onSelect(null) }, label = { Text(stringResource(R.string.podcast_tags_all)) })
        tags.forEach { tag ->
            val isSelected = tag == selected
            Box {
                FilterChip(
                    selected = isSelected,
                    onClick = { if (isSelected) menuFor = tag else onSelect(tag) },
                    label = { Text(tag) },
                    // The selected tag offers renaming and removing.
                    trailingIcon = if (isSelected) {
                        { Icon(painterResource(DesignR.drawable.ic_expand_more), contentDescription = stringResource(R.string.action_more)) }
                    } else null,
                )
                DropdownMenu(expanded = menuFor == tag, onDismissRequest = { menuFor = null }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.podcast_tags_rename)) },
                        leadingIcon = { Icon(painterResource(DesignR.drawable.ic_edit), contentDescription = null) },
                        onClick = {
                            menuFor = null
                            renaming = tag
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.podcast_tags_remove)) },
                        leadingIcon = { Icon(painterResource(DesignR.drawable.ic_delete), contentDescription = null) },
                        onClick = {
                            menuFor = null
                            removing = tag
                        },
                    )
                }
            }
        }
    }
    renaming?.let { tag ->
        RenameTagDialog(
            tag,
            onConfirm = { name ->
                renaming = null
                if (name != tag) onRename(tag, name)
            },
            onDismiss = { renaming = null },
        )
    }
    removing?.let { tag ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.podcast_tags_remove_title, tag)) },
            text = { Text(stringResource(R.string.podcast_tags_remove_text)) },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    removing = null
                    onRemove(tag)
                }) { Text(stringResource(R.string.podcast_tags_remove)) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(UiR.string.action_cancel)) } },
        )
    }
}

@Composable
private fun RenameTagDialog(tag: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(tag) }
    val normalized = FeedTags.normalize(listOf(name)).firstOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcast_tags_rename)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.replace('\n', ' ') },
                label = { Text(stringResource(R.string.playlist_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { normalized?.let(onConfirm) }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { normalized?.let(onConfirm) }, enabled = normalized != null) { Text(stringResource(R.string.playlist_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}
