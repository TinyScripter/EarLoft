package de.kleinabersmart.earloft.ui.settings

import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.groupedItems
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.ui.components.LocalWatchController
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/** Search in the settings by name, description and page; a hit opens its page at the row ([onOpen]). */
@Composable
fun SettingsSearchScreen(
    onBack: () -> Unit,
    onOpen: (SettingsEntry) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val mobileData = rememberHasMobileData()
    val watch = LocalWatchController.current?.isAvailable == true
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val joined = stringResource(R.string.summary_joined)
    val items = remember(state, mobileData, watch, configuration) {
        settingsEntries(SettingsAvailability(state, mobileData, watch)).map { entry ->
            SettingsSearchItem(
                entry = entry,
                title = resources.getString(entry.title),
                summary = entry.summary?.let(resources::getString),
                path = entry.path.map(resources::getString).reduceOrNull { path, part -> joined.format(path, part) }.orEmpty(),
                words = entry.words.joinToString(" ", transform = resources::getString),
            )
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    val hits = remember(items, query) { items.search(query) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val browser = LocalUriHandler.current
    val helpUrl = stringResource(R.string.about_help_url)
    // Only on first open, as in the other searches: coming back from a hit, the keyboard would cover half the hits.
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }

    Column(modifier.fillMaxSize().readableWidth()) {
        Row(Modifier.statusBarsPadding().padding(end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BackButton(onBack)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.settings_search), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(painterResource(DesignR.drawable.ic_close), contentDescription = stringResource(R.string.action_clear_search))
                        }
                    }
                },
                singleLine = true,
                shape = MaterialTheme.shapes.extraLarge,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                // The hits follow the typing; the search key only closes the keyboard, as in the global search.
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                modifier = Modifier.weight(1f).focusRequester(focus),
            )
        }
        when {
            query.isBlank() -> EmptyHint(stringResource(R.string.settings_search_empty))
            hits.isEmpty() -> Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                EmptyHint(stringResource(R.string.search_no_results, query.trim()))
                FilledTonalButton(onClick = { browser.openUri(helpUrl) }) { Text(stringResource(R.string.settings_help)) }
            }
            else -> {
                val listState = rememberLazyListState()
                // Other hits start at the top again (not when coming back from one); scrolling makes room by closing the keyboard.
                LaunchedEffect(listState) { snapshotFlow { query }.drop(1).collect { listState.scrollToItem(0) } }
                LaunchedEffect(listState) {
                    snapshotFlow { listState.isScrollInProgress }.distinctUntilChanged().filter { it }.collect { keyboard?.hide() }
                }
                LazyColumn(
                    Modifier.navigationBarsPadding().imePadding(),
                    state = listState,
                    contentPadding = PaddingValues(top = 12.dp, bottom = 16.dp),
                ) {
                    groupedItems(hits) { hit ->
                        ListItem(
                            overlineContent = hit.path.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
                            headlineContent = { Text(hit.title) },
                            supportingContent = hit.summary?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
                            modifier = Modifier.clickable {
                                keyboard?.hide()
                                val link = hit.entry.link
                                if (link != null) browser.openUri(resources.getString(link)) else onOpen(hit.entry)
                            },
                        )
                    }
                }
            }
        }
    }
}
