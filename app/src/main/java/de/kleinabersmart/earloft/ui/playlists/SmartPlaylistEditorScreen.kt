package de.kleinabersmart.earloft.ui.playlists

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.model.AgeMode
import de.kleinabersmart.earloft.core.model.SmartMatchMode
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import de.kleinabersmart.earloft.core.model.SmartPlaylistSummary
import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import de.kleinabersmart.earloft.ui.components.formatDuration
import de.kleinabersmart.earloft.ui.settings.ChoiceDialog
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.components.AddRow
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.core.ui.components.rememberDiscardGuard
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Creates ([smartPlaylistId] `null`) or edits a dynamic playlist (concept `music_additions.md` 1.5): name, how the rules combine,
 * the rules, order and limit; at the bottom the songs matching right now and "Save". [onSaved] gets the playlist's ID, `null` if it
 * was deleted meanwhile.
 */
@Composable
fun SmartPlaylistEditorScreen(
    smartPlaylistId: Long?,
    onBack: () -> Unit,
    onSaved: (Long?) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SmartPlaylistEditorViewModel =
        hiltViewModel<SmartPlaylistEditorViewModel, SmartPlaylistEditorViewModel.Factory> { it.create(smartPlaylistId) },
) {
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val original by viewModel.original.collectAsStateWithLifecycle()
    val missing by viewModel.missing.collectAsStateWithLifecycle()
    val preview by viewModel.preview.collectAsStateWithLifecycle()
    val restricted by viewModel.restricted.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val keepConfirmation by viewModel.keepConfirmation.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    SmartPlaylistEditorContent(
        isNew = viewModel.isNew,
        draft = draft,
        dirty = draft != null && draft != original,
        missing = missing,
        preview = preview,
        restricted = restricted,
        saving = saving,
        onBack = onBack,
        onNameChange = viewModel::setName,
        onMatchModeChange = viewModel::setMatchMode,
        onPutRule = viewModel::putRule,
        onRemoveRule = viewModel::removeRule,
        onSortChange = viewModel::setSort,
        onLimitChange = viewModel::setLimit,
        onTemplate = { viewModel.applyTemplate(it, resources.getString(it.label)) },
        onSave = { viewModel.save(onSaved) },
        ruleDialog = { type, initial, onConfirm, onDismiss ->
            // The lists are only loaded while a dialog needing them is open.
            when (type) {
                SmartRuleType.GENRE -> {
                    val genres by viewModel.genres.collectAsStateWithLifecycle()
                    RuleDialog(type, initial, genres, null, onConfirm, onDismiss)
                }
                SmartRuleType.ARTIST -> {
                    val artists by viewModel.artists.collectAsStateWithLifecycle()
                    RuleDialog(type, initial, null, artists, onConfirm, onDismiss)
                }
                else -> RuleDialog(type, initial, null, null, onConfirm, onDismiss)
            }
        },
        modifier = modifier,
    )
    keepConfirmation?.let { estimate -> KeepDownloadedDialog(estimate, onAnswer = { viewModel.answerKeepConfirmation(it, onSaved) }) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SmartPlaylistEditorContent(
    isNew: Boolean,
    draft: SmartPlaylistDraft?,
    dirty: Boolean,
    missing: Boolean,
    preview: SmartPlaylistSummary?,
    restricted: Boolean,
    saving: Boolean,
    onBack: () -> Unit,
    onNameChange: (String) -> Unit,
    onMatchModeChange: (SmartMatchMode) -> Unit,
    onPutRule: (Int?, SmartPlaylistRule) -> Unit,
    onRemoveRule: (Int) -> Unit,
    onSortChange: (SmartPlaylistSort) -> Unit,
    onLimitChange: (Int?) -> Unit,
    onTemplate: (SmartPlaylistTemplate) -> Unit,
    onSave: () -> Unit,
    ruleDialog: @Composable (SmartRuleType, SmartPlaylistRule?, (SmartPlaylistRule) -> Unit, () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    val close = rememberDiscardGuard(dirty = dirty, onClose = onBack)
    var pickingType by rememberSaveable { mutableStateOf(false) }
    // The rule being edited: its index, or -1 for a new one of [editingType].
    var editingIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var editingType by rememberSaveable { mutableStateOf<SmartRuleType?>(null) }
    var choosingSort by rememberSaveable { mutableStateOf(false) }
    var choosingLimit by rememberSaveable { mutableStateOf(false) }

    Column(modifier.fillMaxSize().readableWidth()) {
        TopAppBar(
            title = { Text(stringResource(if (isNew) R.string.smart_playlist_new else R.string.smart_playlist_edit)) },
            navigationIcon = { BackButton(close) },
        )
        when {
            missing -> {
                EmptyHint(stringResource(R.string.item_missing))
                return@Column
            }
            draft == null -> {
                LoadingIndicator()
                return@Column
            }
        }
        val spec = draft.spec
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            if (isNew) {
                item(key = "templates") {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        SectionTitle(stringResource(R.string.smart_editor_templates))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmartPlaylistTemplate.entries.forEach { template ->
                                SuggestionChip(onClick = { onTemplate(template) }, label = { Text(stringResource(template.label)) })
                            }
                        }
                    }
                }
            }
            item(key = "name") {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = onNameChange,
                    label = { Text(stringResource(R.string.playlist_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            item(key = "rules-title") { SectionTitle(stringResource(R.string.smart_editor_rules), Modifier.padding(horizontal = 16.dp)) }
            // Only with a choice to make.
            if (spec.rules.size > 1) {
                item(key = "match") {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        SmartMatchMode.entries.forEachIndexed { index, mode ->
                            SegmentedButton(
                                selected = spec.matchMode == mode,
                                onClick = { onMatchModeChange(mode) },
                                shape = SegmentedButtonDefaults.itemShape(index, SmartMatchMode.entries.size),
                            ) { Text(stringResource(mode.label)) }
                        }
                    }
                }
            }
            itemsIndexed(spec.rules, key = { index, _ -> "rule-$index" }) { index, rule ->
                val type = rule.type
                ListItem(
                    headlineContent = { Text(ruleText(rule)) },
                    overlineContent = type?.let { { Text(stringResource(it.label)) } },
                    trailingContent = {
                        IconButton(onClick = { onRemoveRule(index) }) {
                            Icon(painterResource(DesignR.drawable.ic_close), contentDescription = stringResource(R.string.smart_editor_remove_rule))
                        }
                    },
                    // A rule of a newer version can only be removed.
                    modifier = if (type != null) {
                        Modifier.clickable {
                            editingType = type
                            editingIndex = index
                        }
                    } else {
                        Modifier
                    },
                )
            }
            item(key = "add-rule") { AddRow(stringResource(R.string.smart_editor_add_rule)) { pickingType = true } }
            if (spec.hasUnknownRules) item(key = "unknown-hint") { Hint(stringResource(R.string.smart_editor_unknown_rules)) }
            if (spec.rules.any { it is SmartPlaylistRule.DateAdded }) item(key = "added-hint") { Hint(stringResource(R.string.smart_editor_added_hint)) }
            item(key = "output") {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                ListItem(
                    headlineContent = { Text(stringResource(R.string.smart_editor_sort)) },
                    supportingContent = { Text(stringResource(spec.sort.label)) },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_sort), contentDescription = null) },
                    modifier = Modifier.clickable { choosingSort = true },
                )
                ListItem(
                    headlineContent = { Text(stringResource(R.string.smart_editor_limit)) },
                    supportingContent = { Text(limitText(spec.limit)) },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_music_note), contentDescription = null) },
                    modifier = Modifier.clickable { choosingLimit = true },
                )
            }
        }
        // Pinned at the bottom, above the keyboard: what would be in it right now, and saving.
        Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            !spec.isComplete -> stringResource(R.string.smart_editor_needs_rule)
                            preview == null -> stringResource(R.string.smart_editor_counting)
                            else -> listOfNotNull(
                                pluralStringResource(R.plurals.song_count, preview.songCount, preview.songCount),
                                preview.takeIf { it.songCount > 0 }?.let { formatDuration(it.durationMs) },
                            ).joinToString(" · ")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    // Otherwise "0 songs" on mobile data looks like rules that match nothing (decision E4).
                    if (restricted && spec.isComplete) {
                        Text(
                            stringResource(R.string.smart_playlist_restricted),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Button(onClick = onSave, enabled = draft.canSave && !saving) { Text(stringResource(R.string.playlist_save)) }
            }
        }
    }

    if (pickingType) {
        RuleTypeDialog(
            onPick = {
                pickingType = false
                editingType = it
                editingIndex = -1
            },
            onDismiss = { pickingType = false },
        )
    }
    val type = editingType
    val index = editingIndex
    if (type != null && index != null && draft != null) {
        val dismiss = {
            editingType = null
            editingIndex = null
        }
        ruleDialog(type, draft.spec.rules.getOrNull(index), { rule ->
            onPutRule(index.takeIf { it >= 0 }, rule)
            dismiss()
        }, dismiss)
    }
    if (choosingSort && draft != null) {
        ChoiceDialog(
            title = stringResource(R.string.smart_editor_sort),
            options = SmartPlaylistSort.entries,
            selected = draft.spec.sort,
            label = { stringResource(it.label) },
            summary = { if (it == SmartPlaylistSort.RANDOM) stringResource(R.string.smart_sort_random_summary) else null },
            onSelect = {
                choosingSort = false
                onSortChange(it)
            },
            onDismiss = { choosingSort = false },
        )
    }
    if (choosingLimit && draft != null) {
        LimitDialog(
            initial = draft.spec.limit,
            onConfirm = {
                choosingLimit = false
                onLimitChange(it)
            },
            onDismiss = { choosingLimit = false },
        )
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 16.dp, bottom = 8.dp).semantics { heading() },
    )
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Preview(showBackground = true)
@Composable
private fun SmartPlaylistEditorPreview() {
    EarLoftTheme {
        SmartPlaylistEditorContent(
            isNew = true,
            draft = SmartPlaylistDraft(
                "Rediscover",
                SmartPlaylistSpec(
                    rules = listOf(SmartPlaylistRule.LastPlayed(AgeMode.OLDER_THAN_DAYS, 90), SmartPlaylistRule.Favorite(true)),
                    sort = SmartPlaylistSort.LAST_PLAYED_ASC,
                    limit = 100,
                ),
            ),
            dirty = true,
            missing = false,
            preview = SmartPlaylistSummary(42, 10_080_000),
            restricted = true,
            saving = false,
            onBack = {},
            onNameChange = {},
            onMatchModeChange = {},
            onPutRule = { _, _ -> },
            onRemoveRule = {},
            onSortChange = {},
            onLimitChange = {},
            onTemplate = {},
            onSave = {},
            ruleDialog = { _, _, _, _ -> },
        )
    }
}
