package de.kleinabersmart.earloft.ui.layout

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.GroupedItem
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.core.ui.settings.areaTitle
import de.kleinabersmart.earloft.ui.components.FixedListFooter
import de.kleinabersmart.earloft.ui.components.rememberReorderState
import de.kleinabersmart.earloft.ui.components.reorderActions
import de.kleinabersmart.earloft.ui.components.reorderHandle
import de.kleinabersmart.earloft.ui.components.reorderableItem
import de.kleinabersmart.earloft.ui.library.LibraryTabRow
import de.kleinabersmart.earloft.ui.player.ShowMiniPlayerOnPageChange
import kotlinx.coroutines.launch

/**
 * Order and visibility of the shelves on Home and the tabs of the library of [area], opened from its settings or by a long press
 * on a shelf title or tab, then on the [page] it belongs to. Changes apply at once.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomizeLayoutScreen(
    area: SpokenMode,
    page: LayoutPage,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CustomizeLayoutViewModel = hiltViewModel(),
) {
    val layouts by viewModel.layouts.collectAsStateWithLifecycle()
    // Tapping and swiping between Home and Library, as in the library itself.
    val pagerState = rememberPagerState(initialPage = page.ordinal) { LayoutPage.entries.size }
    val scope = rememberCoroutineScope()
    Column(modifier.fillMaxSize().readableWidth()) {
        TopAppBar(
            title = {
                Column {
                    Text(stringResource(R.string.customize_title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        stringResource(areaTitle(area)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            navigationIcon = { BackButton(onBack) },
        )
        LibraryTabRow(
            labels = listOf(stringResource(R.string.nav_home), stringResource(R.string.nav_library)),
            selected = pagerState.currentPage,
            onSelect = { index -> scope.launch { pagerState.animateScrollToPage(index) } },
        )
        ShowMiniPlayerOnPageChange(pagerState.currentPage)
        layouts?.let { loaded ->
            HorizontalPager(state = pagerState, modifier = Modifier.weight(1f).fillMaxWidth(), key = { LayoutPage.entries[it].name }) { index ->
                val shownPage = LayoutPage.entries[index]
                val list = LayoutList.of(area, shownPage)
                LayoutEntryList(
                    layout = loaded[list],
                    hint = if (shownPage == LayoutPage.HOME) R.string.customize_home_hint else R.string.customize_library_hint,
                    onReorder = { viewModel.setOrder(list, it) },
                    onShownChange = { name, shown -> viewModel.setShown(list, name, shown) },
                    onReset = { viewModel.reset(list) },
                )
            }
        }
    }
}

/** One list: per entry the drag handle, the name and the switch; below them [hint] and the way back to the default. */
@Composable
private fun LayoutEntryList(
    layout: Layout<*>,
    hint: Int,
    onReorder: (names: List<String>) -> Unit,
    onShownChange: (name: String, shown: Boolean) -> Unit,
    onReset: () -> Unit,
) {
    val listState = rememberLazyListState()
    val reorder = rememberReorderState(listState)
    // A copy that follows the finger; stored on release.
    val rows = remember { mutableStateListOf<LayoutEntry>().apply { addAll(layout.order) } }
    LaunchedEffect(layout.order) {
        if (reorder.draggedKey == null && rows.toList() != layout.order) {
            rows.clear()
            rows.addAll(layout.order)
        }
    }
    val hidden = layout.hidden.mapTo(HashSet<String>()) { it.name }
    LazyColumn(
        Modifier.fillMaxSize().navigationBarsPadding(),
        state = listState,
        contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
    ) {
        itemsIndexed(rows, key = { _, entry -> entry.name }) { index, entry ->
            val name = entry.name
            val shown = name !in hidden
            GroupedItem(index, rows.size, Modifier.reorderableItem(this, reorder, name)) {
                ListItem(
                    headlineContent = { Text(stringResource(entry.label)) },
                    supportingContent = entry.note?.let { { Text(stringResource(it)) } },
                    leadingContent = {
                        Icon(
                            painterResource(DesignR.drawable.ic_drag_handle),
                            contentDescription = stringResource(R.string.action_reorder_queue_item),
                            modifier = Modifier
                                .size(40.dp)
                                .padding(8.dp)
                                .reorderHandle(
                                    reorder,
                                    name,
                                    index = { rows.indexOfFirst { it.name == name } },
                                    onMove = { from, to -> rows.add(to, rows.removeAt(from)) },
                                    onDragEnd = { moved -> if (moved) onReorder(rows.map { it.name }) },
                                ),
                        )
                    },
                    trailingContent = { Switch(checked = shown, onCheckedChange = null, enabled = !shown || hidden.size < rows.size - 1) },
                    modifier = Modifier
                        .toggleable(
                            value = shown,
                            // The last visible one stays.
                            enabled = !shown || hidden.size < rows.size - 1,
                            role = Role.Switch,
                            onValueChange = { onShownChange(name, it) },
                        )
                        .reorderActions(index, rows.size) { from, to ->
                            rows.add(to, rows.removeAt(from))
                            onReorder(rows.map { it.name })
                        },
                )
            }
        }
        item(key = "footer", contentType = FixedListFooter) {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text(
                    stringResource(hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onReset, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.customize_reset)) }
            }
        }
    }
}
