package de.kleinabersmart.earloft.ui.playlists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.model.AgeMode
import de.kleinabersmart.earloft.core.model.Genre
import de.kleinabersmart.earloft.core.model.InclusionOperator
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.ui.components.minTouchSize
import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** "Add rule": which kind. */
@Composable
internal fun RuleTypeDialog(onPick: (SmartRuleType) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.smart_editor_add_rule)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SmartRuleType.entries.forEach { type ->
                    ListItem(
                        headlineContent = { Text(stringResource(type.label)) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.selectable(selected = false, role = Role.Button) { onPick(type) },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

/**
 * Edits a rule of [type]; [initial] `null` starts a new one. [genres] and [artists] are only needed for those kinds (`null` while
 * loading).
 */
@Composable
internal fun RuleDialog(
    type: SmartRuleType,
    initial: SmartPlaylistRule?,
    genres: List<Genre>?,
    artists: List<ArtistChoice>?,
    onConfirm: (SmartPlaylistRule) -> Unit,
    onDismiss: () -> Unit,
) {
    when (type) {
        SmartRuleType.GENRE -> {
            val rule = initial as? SmartPlaylistRule.Genre
            ChoicesRuleDialog(
                title = stringResource(type.label),
                initialOperator = rule?.operator ?: InclusionOperator.IS,
                initial = rule?.genreKeys.orEmpty().zip(rule?.labels.orEmpty()),
                options = genres?.map { it.key to it.name },
                onConfirm = { operator, chosen -> onConfirm(SmartPlaylistRule.Genre(operator, chosen.map { it.first }, chosen.map { it.second })) },
                onDismiss = onDismiss,
            )
        }
        SmartRuleType.ARTIST -> {
            val rule = initial as? SmartPlaylistRule.Artist
            ChoicesRuleDialog(
                title = stringResource(type.label),
                initialOperator = rule?.operator ?: InclusionOperator.IS,
                initial = rule?.normNames.orEmpty().zip(rule?.labels.orEmpty()),
                options = artists?.map { it.key to it.name },
                onConfirm = { operator, chosen -> onConfirm(SmartPlaylistRule.Artist(operator, chosen.map { it.first }, chosen.map { it.second })) },
                onDismiss = onDismiss,
            )
        }
        SmartRuleType.YEAR -> {
            val rule = initial as? SmartPlaylistRule.Year
            RangeRuleDialog(
                title = stringResource(type.label),
                fromLabel = stringResource(R.string.smart_rule_from),
                toLabel = stringResource(R.string.smart_rule_to),
                initialFrom = rule?.from,
                initialTo = rule?.to,
                maxValue = MAX_YEAR,
                onConfirm = { from, to -> onConfirm(SmartPlaylistRule.Year(from, to)) },
                onDismiss = onDismiss,
            )
        }
        SmartRuleType.PLAY_COUNT -> {
            val rule = initial as? SmartPlaylistRule.PlayCount
            RangeRuleDialog(
                title = stringResource(type.label),
                fromLabel = stringResource(R.string.smart_rule_at_least),
                toLabel = stringResource(R.string.smart_rule_at_most),
                initialFrom = rule?.min,
                initialTo = rule?.max,
                maxValue = MAX_COUNT,
                hint = stringResource(R.string.smart_rule_play_count_hint),
                onConfirm = { min, max -> onConfirm(SmartPlaylistRule.PlayCount(min, max)) },
                onDismiss = onDismiss,
            )
        }
        SmartRuleType.FAVORITE -> {
            val rule = initial as? SmartPlaylistRule.Favorite
            var favorite by rememberSaveable { mutableStateOf(rule?.isFavorite ?: true) }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(type.label)) },
                text = {
                    Column(Modifier.selectableGroup()) {
                        RadioRow(stringResource(R.string.smart_rule_favorite), favorite) { favorite = true }
                        RadioRow(stringResource(R.string.smart_rule_not_favorite), !favorite) { favorite = false }
                    }
                },
                confirmButton = { TextButton(onClick = { onConfirm(SmartPlaylistRule.Favorite(favorite)) }) { Text(stringResource(R.string.action_ok)) } },
                dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
            )
        }
        SmartRuleType.LAST_PLAYED -> {
            val rule = initial as? SmartPlaylistRule.LastPlayed
            AgeRuleDialog(
                title = stringResource(type.label),
                withinLabel = { pluralStringResource(R.plurals.smart_rule_played_within, it, it) },
                olderLabel = { pluralStringResource(R.plurals.smart_rule_not_played_for, it, it) },
                initialMode = rule?.mode ?: AgeMode.OLDER_THAN_DAYS,
                initialDays = rule?.days ?: DEFAULT_DAYS,
                hint = stringResource(R.string.smart_rule_last_played_hint),
                onConfirm = { mode, days -> onConfirm(SmartPlaylistRule.LastPlayed(mode, days)) },
                onDismiss = onDismiss,
            )
        }
        SmartRuleType.DATE_ADDED -> {
            val rule = initial as? SmartPlaylistRule.DateAdded
            AgeRuleDialog(
                title = stringResource(type.label),
                withinLabel = { pluralStringResource(R.plurals.smart_rule_added_within, it, it) },
                olderLabel = { pluralStringResource(R.plurals.smart_rule_added_before, it, it) },
                initialMode = rule?.mode ?: AgeMode.WITHIN_DAYS,
                initialDays = rule?.days ?: DEFAULT_DAYS,
                hint = stringResource(R.string.smart_editor_added_hint),
                onConfirm = { mode, days -> onConfirm(SmartPlaylistRule.DateAdded(mode, days)) },
                onDismiss = onDismiss,
            )
        }
    }
}

/**
 * Is / is not one of the chosen genres or artists. The list can be long (thousands of artists), hence the search field, and a
 * page of its own instead of an alert: there, the open keyboard left no room for the list. What was chosen before but isn't in the
 * library anymore (another device's backup) stays chosen and is listed first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoicesRuleDialog(
    title: String,
    initialOperator: InclusionOperator,
    initial: List<Pair<String, String>>,
    options: List<Pair<String, String>>?,
    onConfirm: (InclusionOperator, List<Pair<String, String>>) -> Unit,
    onDismiss: () -> Unit,
) {
    var operator by rememberSaveable { mutableStateOf(initialOperator) }
    var chosenKeys by rememberSaveable { mutableStateOf(initial.map { it.first }) }
    var query by rememberSaveable { mutableStateOf("") }
    val all = remember(options, initial) {
        val known = options.orEmpty().mapTo(HashSet()) { it.first }
        initial.filter { it.first !in known } + options.orEmpty()
    }
    val shown = remember(all, query) { if (query.isBlank()) all else all.filter { it.second.contains(query.trim(), ignoreCase = true) } }
    val focusManager = LocalFocusManager.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // The dialog's own window draws behind the system bars: their icons have to match the page, not the dimmed app.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val lightBars = MaterialTheme.colorScheme.surface.luminance() > 0.5f
        SideEffect {
            window?.let {
                WindowCompat.getInsetsController(it, it.decorView).apply {
                    isAppearanceLightStatusBars = lightBars
                    isAppearanceLightNavigationBars = lightBars
                }
            }
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().readableWidth()) {
                TopAppBar(
                    title = { Text(title) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(painterResource(DesignR.drawable.ic_close), contentDescription = stringResource(UiR.string.action_cancel))
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                val labels = all.toMap()
                                onConfirm(operator, chosenKeys.map { it to (labels[it] ?: it) })
                            },
                            enabled = chosenKeys.isNotEmpty(),
                        ) { Text(stringResource(R.string.action_ok)) }
                    },
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    InclusionOperator.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = operator == option,
                            onClick = { operator = option },
                            shape = SegmentedButtonDefaults.itemShape(index, InclusionOperator.entries.size),
                        ) {
                            Text(stringResource(if (option == InclusionOperator.IS) R.string.smart_rule_is else R.string.smart_rule_is_not))
                        }
                    }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.smart_rule_search)) },
                    singleLine = true,
                    // The list filters while typing; "Search" only closes the keyboard.
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
                if (options == null) {
                    LoadingIndicator()
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        items(shown, key = { it.first }) { (key, label) ->
                            val checked = key in chosenKeys
                            ListItem(
                                headlineContent = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingContent = { Checkbox(checked = checked, onCheckedChange = null) },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier.toggleable(value = checked, role = Role.Checkbox) { on ->
                                    chosenKeys = if (on) chosenKeys + key else chosenKeys - key
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** From / to (or at least / at most); one of them may stay empty, both not. */
@Composable
private fun RangeRuleDialog(
    title: String,
    fromLabel: String,
    toLabel: String,
    initialFrom: Int?,
    initialTo: Int?,
    maxValue: Int,
    onConfirm: (Int?, Int?) -> Unit,
    onDismiss: () -> Unit,
    hint: String? = null,
) {
    var from by rememberSaveable { mutableStateOf(initialFrom?.toString().orEmpty()) }
    var to by rememberSaveable { mutableStateOf(initialTo?.toString().orEmpty()) }
    val fromValue = from.toIntOrNull()?.takeIf { it in 0..maxValue }
    val toValue = to.toIntOrNull()?.takeIf { it in 0..maxValue }
    val valid = (from.isEmpty() || fromValue != null) && (to.isEmpty() || toValue != null) &&
        (fromValue != null || toValue != null) && (fromValue == null || toValue == null || fromValue <= toValue)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    NumberField(from, { from = it }, fromLabel, Modifier.weight(1f))
                    NumberField(to, { to = it }, toLabel, Modifier.weight(1f))
                }
                hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(fromValue, toValue) }, enabled = valid) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

/** Within the last N days or longer ago; the two choices read as the rule will ("Played in the last 30 days"). */
@Composable
private fun AgeRuleDialog(
    title: String,
    withinLabel: @Composable (Int) -> String,
    olderLabel: @Composable (Int) -> String,
    initialMode: AgeMode,
    initialDays: Int,
    hint: String,
    onConfirm: (AgeMode, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var mode by rememberSaveable { mutableStateOf(initialMode) }
    var days by rememberSaveable { mutableStateOf(initialDays.toString()) }
    val value = days.toIntOrNull()?.takeIf { it in 1..MAX_DAYS }
    val shown = value ?: initialDays
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField(days, { days = it }, stringResource(R.string.smart_rule_days), Modifier.fillMaxWidth())
                Column(Modifier.selectableGroup()) {
                    RadioRow(withinLabel(shown), mode == AgeMode.WITHIN_DAYS) { mode = AgeMode.WITHIN_DAYS }
                    RadioRow(olderLabel(shown), mode == AgeMode.OLDER_THAN_DAYS) { mode = AgeMode.OLDER_THAN_DAYS }
                }
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = { value?.let { onConfirm(mode, it) } }, enabled = value != null) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

/** All songs, a fixed choice or any number. */
@Composable
internal fun LimitDialog(initial: Int?, onConfirm: (Int?) -> Unit, onDismiss: () -> Unit) {
    var custom by rememberSaveable { mutableStateOf(initial?.takeIf { it !in LIMIT_CHOICES }?.toString().orEmpty()) }
    var customChosen by rememberSaveable { mutableStateOf(initial != null && initial !in LIMIT_CHOICES) }
    val customValue = custom.toIntOrNull()?.takeIf { it in 1..MAX_LIMIT }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.smart_editor_limit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                (listOf<Int?>(null) + LIMIT_CHOICES).forEach { option ->
                    RadioRow(limitText(option), !customChosen && option == initial) { onConfirm(option) }
                }
                RadioRow(stringResource(R.string.smart_limit_custom), customChosen) { customChosen = true }
                if (customChosen) {
                    NumberField(custom, { custom = it }, stringResource(R.string.smart_rule_songs), Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
        },
        confirmButton = {
            if (customChosen) {
                TextButton(onClick = { onConfirm(customValue) }, enabled = customValue != null) { Text(stringResource(R.string.action_ok)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minTouchSize())
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
    }
}

/** Digits only. */
@Composable
private fun NumberField(value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { text -> onValueChange(text.filter(Char::isDigit).take(MAX_DIGITS)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        modifier = modifier,
    )
}

private val LIMIT_CHOICES = listOf(25, 50, 100, 250)
private const val MAX_LIMIT = 100_000
private const val MAX_YEAR = 9999
private const val MAX_COUNT = 100_000
private const val MAX_DAYS = 36_500
private const val MAX_DIGITS = 6
private const val DEFAULT_DAYS = 30

@Preview
@Composable
private fun RuleDialogPreview() {
    EarLoftTheme {
        RuleDialog(
            type = SmartRuleType.GENRE,
            initial = SmartPlaylistRule.Genre(InclusionOperator.IS, listOf("rock"), listOf("Rock")),
            genres = listOf(Genre("Rock", 3, 30), Genre("Indie", 2, 20)),
            artists = null,
            onConfirm = {},
            onDismiss = {},
        )
    }
}
