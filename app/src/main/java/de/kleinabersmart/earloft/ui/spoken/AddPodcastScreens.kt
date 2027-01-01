package de.kleinabersmart.earloft.ui.spoken

import android.net.Uri
import androidx.annotation.StringRes
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import de.kleinabersmart.earloft.core.data.share.IncomingFeed
import de.kleinabersmart.earloft.core.data.podcast.SubscribeResult
import de.kleinabersmart.earloft.core.network.podcast.directory.guidKey
import de.kleinabersmart.earloft.core.network.podcast.directory.titleKey
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.network.podcast.directory.DirectoryPodcast
import de.kleinabersmart.earloft.core.network.podcast.directory.PodcastCategory
import de.kleinabersmart.earloft.core.network.podcast.directory.PodcastDirectory
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import de.kleinabersmart.earloft.ui.components.keepHorizontalScroll
import de.kleinabersmart.earloft.core.network.podcast.directory.feedKey
import de.kleinabersmart.earloft.core.network.podcast.normalizeFeedUrl
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkBlockedHint
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkError
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.permission.rememberHomeNetworkError
import de.kleinabersmart.earloft.core.ui.permission.rememberHomeNetworkRequester
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import de.kleinabersmart.earloft.core.ui.components.GroupedItem
import de.kleinabersmart.earloft.core.ui.components.GroupMargin
import de.kleinabersmart.earloft.core.ui.components.CardGap
import de.kleinabersmart.earloft.core.ui.components.SectionHeader
import de.kleinabersmart.earloft.core.ui.components.cardItems
import de.kleinabersmart.earloft.core.ui.components.launchOrHint

/**
 * "Add podcast" page (concept 12.10): one field at the top, for a search in the enabled directories or a feed address
 * ([looksLikeFeedAddress]; then a card to subscribe instead of results). Nothing is asked while typing: the row "Search for …"
 * below the field, the magnifier or the keyboard's search key start the search. As long as nothing has been searched, the popular podcasts of the directories with charts
 * ("Discover") are shown below, with categories as chips. The OPML import is in the menu at the top right.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPodcastScreen(
    onBack: () -> Unit,
    onFeedAdded: (feedId: String, existing: Boolean) -> Unit,
    onOpenFeed: (String) -> Unit,
    onPreview: (DirectoryPodcast) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AddPodcastViewModel = hiltViewModel(),
) {
    val add by viewModel.add.collectAsStateWithLifecycle()
    val directories by viewModel.directories.collectAsStateWithLifecycle()
    val subscribed by viewModel.subscribed.collectAsStateWithLifecycle()
    val search by viewModel.search.collectAsStateWithLifecycle()
    val discoverable by viewModel.discoverable.collectAsStateWithLifecycle()
    val country by viewModel.country.collectAsStateWithLifecycle()
    val discover by viewModel.discover.collectAsStateWithLifecycle()
    var term by rememberSaveable { mutableStateOf("") }
    var opmlToImport by rememberSaveable { mutableStateOf<Uri?>(null) }
    /** Result (by [feedKey]) for which the user is currently choosing whether the subscription runs via the feed or via ARD Sounds. */
    var choosingSource by rememberSaveable { mutableStateOf<String?>(null) }
    var choosingDirectories by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { opmlToImport = it }
    val focus = LocalFocusManager.current
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(add) {
        val state = add
        if (state is AddPodcastState.Done) {
            viewModel.resetAdd()
            onFeedAdded(state.feedId, state.existing)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.opmlResults.collect { snackbars.show(opmlImportMessage(resources, it), SnackbarDuration.Long) }
    }
    val startSearch = {
        focus.clearFocus()
        viewModel.search(term)
    }
    // Without a search term, back to the popular podcasts; they load as soon as a directory with charts is enabled.
    LaunchedEffect(term.isBlank()) { if (term.isBlank()) viewModel.clearSearch() }
    // Also when the Apple country is changed in the settings while this page stays on the back stack.
    LaunchedEffect(discoverable, country) {
        val directories = discoverable ?: return@LaunchedEffect
        if (PodcastDirectory.APPLE in directories && country == null) return@LaunchedEffect // not read yet
        viewModel.discover(viewModel.discover.value?.category, directories, country)
    }
    val openHit: (DirectoryPodcast) -> Unit = { hit ->
        // The result counts as subscribed if it is one of the two sources or has its guid; then it opens the subscription right away.
        val feedId = hit.subscribedFeedId(subscribed)
        when {
            feedId != null -> onOpenFeed(feedId)
            hit.ardSoundsUrl != null -> choosingSource = feedKey(hit.feedUrl)
            else -> onPreview(hit)
        }
    }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.podcast_add), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { BackButton(onBack) },
            // OPML is a one-off when switching apps; it waits in the menu instead of taking room on the page.
            actions = {
                Box {
                    var menuOpen by remember { mutableStateOf(false) }
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(painterResource(DesignR.drawable.ic_more_vert), contentDescription = stringResource(R.string.action_more))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.settings_opml_import)) },
                            leadingIcon = { Icon(painterResource(DesignR.drawable.ic_download), contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                importLauncher.launchOrHint(arrayOf("*/*"), context)
                            },
                        )
                    }
                }
            },
        )
        val enabled = directories
        // One field for both (user, 2026-11-21): a feed address subscribes, anything else searches the directories.
        val address = term.takeIf(::looksLikeFeedAddress)?.trim()
        // A feed on the home network needs the permission from Android 17 on; only then it is asked for (review5 P4).
        val subscribe = rememberHomeNetworkRequester { viewModel.subscribe(it) }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
            // With search results, the field stays pinned at the top while scrolling (user, 2026-11-21); while discovering,
            // only the categories are pinned ([DiscoverHeader]). Same key in both cases, so the field keeps its state.
            val searchField: @Composable () -> Unit = {
                SearchOrAddressField(
                    term = term,
                    onTermChange = {
                        term = it
                        if (add is AddPodcastState.Failed) viewModel.resetAdd()
                    },
                    address = address,
                    searchedTerm = search.term,
                    canSearch = !enabled.isNullOrEmpty(),
                    directories = enabled.orEmpty(),
                    onSearch = startSearch,
                    onSubscribe = { address?.let { subscribe(IncomingFeed.fromLink(it) ?: it) } },
                    onChooseDirectories = { choosingDirectories = true },
                )
            }
            if (search == DirectorySearchState.Idle || address != null) {
                item(key = SearchFieldKey) { searchField() }
            } else {
                stickyHeader(key = SearchFieldKey) { searchField() }
            }
            when {
                address != null -> item(key = "address") {
                    FeedAddressCard(address, add, onSubscribe = { subscribe(IncomingFeed.fromLink(address) ?: address) })
                }
                enabled == null -> Unit
                enabled.isEmpty() -> item(key = "no-directory") {
                    TrialNotice(
                        text = stringResource(R.string.podcast_directory_none),
                        modifier = Modifier.padding(horizontal = GroupMargin, vertical = 8.dp),
                    ) {
                        FilledTonalButton(onClick = { choosingDirectories = true }) { Text(stringResource(R.string.podcast_directories_choose)) }
                    }
                }
                else -> when (val state = search) {
                    DirectorySearchState.Idle -> discoverable?.takeIf { it.isNotEmpty() }?.let { directories ->
                        stickyHeader(key = DiscoverHeaderKey) {
                            DiscoverHeader(directories, country, discover?.category) {
                                viewModel.discover(it, directories, country)
                                scope.launch { listState.showDiscoverStart() }
                            }
                        }
                        discoverSection(directories, discover, subscribed, onHit = openHit)
                    }
                    is DirectorySearchState.Searching -> item(key = "searching") {
                        Row(Modifier.padding(horizontal = GroupMargin + 16.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(stringResource(R.string.podcast_directory_searching), modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                    is DirectorySearchState.Done -> {
                        if (state.failed.isNotEmpty()) {
                            item(key = "failed") {
                                Text(
                                    stringResource(
                                        R.string.podcast_directory_failed,
                                        state.failed.sorted().joinToString(", ") { resources.getString(it.label) },
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(horizontal = GroupMargin + 16.dp, vertical = 8.dp),
                                )
                            }
                        }
                        if (state.hits.isEmpty() && state.failed.size < enabled.size) {
                            item(key = "empty") { EmptyHint(stringResource(R.string.search_no_results, state.term)) }
                        }
                        cardItems(state.hits, key = { "hit-${feedKey(it.feedUrl)}" }, gap = CardGap) { hit ->
                            DirectoryHitRow(hit, subscribed = hit.isSubscribed(subscribed), showDirectories = enabled.size > 1) { openHit(hit) }
                        }
                    }
                }
            }
        }
    }

    opmlToImport?.let { uri ->
        OpmlImportDialog(
            countRemovals = { viewModel.opmlReplaceRemovals(uri) },
            onImport = { replace ->
                viewModel.importOpml(uri, replace)
                opmlToImport = null
            },
            onDismiss = { opmlToImport = null },
        )
    }
    if (choosingDirectories) {
        DirectoriesDialog(
            available = viewModel.availableDirectories,
            enabled = directories.orEmpty(),
            onToggle = viewModel::setDirectory,
            onOpenSettings = {
                choosingDirectories = false
                onOpenSettings()
            },
            onDismiss = { choosingDirectories = false },
        )
    }
    choosingSource?.let { key ->
        // A new search replaces the results; if the selected one is gone, the dialog stays closed.
        val shown = (search as? DirectorySearchState.Done)?.hits ?: (discover as? DiscoverState.Done)?.hits
        shown?.firstOrNull { feedKey(it.feedUrl) == key }?.let { hit ->
            SourceDialog(
                hit,
                onChoose = { url ->
                    choosingSource = null
                    onPreview(hit.copy(feedUrl = url))
                },
                onDismiss = { choosingSource = null },
            )
        }
    }
    (add as? AddPodcastState.Archived)?.let { archived ->
        ReactivateDialog(archived.title, onReactivate = { viewModel.reactivate(archived.feedId) }, onDismiss = viewModel::resetAdd)
    }
    (add as? AddPodcastState.SamePodcast)?.let { state ->
        SamePodcastDialog(
            state.same,
            anyway = R.string.podcast_same_add_anyway,
            onOpen = { viewModel.openExisting(state.same.feedId) },
            onReactivate = { viewModel.reactivate(state.same.feedId) },
            onAnyway = { viewModel.subscribe(state.input, state.credentials, askSamePodcast = false) },
            onDismiss = viewModel::resetAdd,
        )
    }
    (add as? AddPodcastState.NeedsCredentials)?.let { needed ->
        FeedCredentialsDialog(
            feedUrl = needed.input,
            rejected = needed.rejected,
            initialUsername = needed.username,
            onConfirm = { viewModel.subscribe(needed.input, it) },
            onDismiss = viewModel::resetAdd,
        )
    }
}

/**
 * The subscription of this hit: under its address, its ARD Sounds address or – from Podcast Index – its `podcast:guid` under
 * another address (concept 12.10), or a subscription via ARD Sounds with the same title (its show's RSS feed is mostly known
 * to the directories under another address); `null` if there is none.
 */
internal fun DirectoryPodcast.subscribedFeedId(subscribed: Map<String, String>): String? =
    subscribed[feedKey(feedUrl)] ?: ardSoundsUrl?.let { subscribed[feedKey(it)] } ?: podcastGuid?.let { subscribed[guidKey(it)] }
        ?: subscribed[titleKey(title)]

/** Marked as subscribed; a tap then opens the subscription ([subscribedFeedId]). */
internal fun DirectoryPodcast.isSubscribed(subscribed: Map<String, String>): Boolean = subscribedFeedId(subscribed) != null

/** Search field of the directory search; pinned at the top once something has been searched. */
private const val SearchFieldKey = "search"

private const val DiscoverHeaderKey = "discover-header"

/**
 * After a category change the list starts again directly below the chips if it was already scrolled past them;
 * otherwise you'd end up in the middle of the new list (or past its end).
 */
private suspend fun LazyListState.showDiscoverStart() {
    val header = layoutInfo.visibleItemsInfo.firstOrNull { it.key == DiscoverHeaderKey } ?: return
    val pastHeader = firstVisibleItemIndex > header.index || (firstVisibleItemIndex == header.index && firstVisibleItemScrollOffset > 0)
    if (pastHeader) scrollToItem(header.index)
}

/**
 * Heading and categories of "Discover" below the empty search field (concept 12.10): "Popular in <country>" (with Apple,
 * otherwise "Trending" from Podcast Index) and the categories as chips. Pinned at the top while scrolling, so the category
 * can be changed at any time.
 */
@Composable
private fun DiscoverHeader(
    directories: List<PodcastDirectory>,
    country: String?,
    selected: PodcastCategory?,
    onCategory: (PodcastCategory?) -> Unit,
) {
    val title = if (PodcastDirectory.APPLE in directories && country != null) {
        stringResource(R.string.podcast_discover_popular, countryName(country))
    } else {
        stringResource(R.string.podcast_discover_trending)
    }
    // Own background, so the results below scroll underneath instead of showing through.
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(bottom = 8.dp)) {
        SectionHeader(title)
        val scroll = rememberScrollState()
        Row(
            Modifier.keepHorizontalScroll(scroll).horizontalScroll(scroll).padding(horizontal = GroupMargin + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(selected = selected == null, onClick = { onCategory(null) }, label = { Text(stringResource(R.string.podcast_category_all)) })
            PodcastCategory.entries.forEach { category ->
                FilterChip(selected = selected == category, onClick = { onCategory(category) }, label = { Text(stringResource(category.label)) })
            }
        }
    }
}

/** Results of "Discover" (the popular podcasts of the selected category) as in the search; the header is [DiscoverHeader]. */
private fun LazyListScope.discoverSection(
    directories: List<PodcastDirectory>,
    state: DiscoverState?,
    subscribed: Map<String, String>,
    onHit: (DirectoryPodcast) -> Unit,
) {
    when (state) {
        // As tall as the list: after a category change the chips stay at the top instead of the short list
        // jumping back to the top of the page while loading.
        null, is DiscoverState.Loading -> item(key = "discover-loading") {
            Box(Modifier.fillParentMaxHeight()) {
                Row(Modifier.padding(horizontal = GroupMargin + 16.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.podcast_discover_loading), modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
        is DiscoverState.Done -> {
            if (state.failed.isNotEmpty()) {
                item(key = "discover-failed") {
                    val resources = LocalResources.current
                    Text(
                        stringResource(R.string.podcast_directory_failed, state.failed.sorted().joinToString(", ") { resources.getString(it.label) }),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = GroupMargin + 16.dp, vertical = 8.dp),
                    )
                }
            }
            if (state.hits.isEmpty() && state.failed.size < directories.size) {
                item(key = "discover-empty") { EmptyHint(stringResource(R.string.podcast_discover_empty)) }
            }
            cardItems(state.hits, key = { "popular-${feedKey(it.feedUrl)}" }, gap = CardGap) { hit ->
                DirectoryHitRow(hit, subscribed = hit.isSubscribed(subscribed), showDirectories = directories.size > 1) { onHit(hit) }
            }
        }
    }
}

private val PodcastCategory.label: Int
    get() = when (this) {
        PodcastCategory.NEWS -> R.string.podcast_category_news
        PodcastCategory.SOCIETY -> R.string.podcast_category_society
        PodcastCategory.COMEDY -> R.string.podcast_category_comedy
        PodcastCategory.HISTORY -> R.string.podcast_category_history
        PodcastCategory.TRUE_CRIME -> R.string.podcast_category_true_crime
        PodcastCategory.SCIENCE -> R.string.podcast_category_science
        PodcastCategory.TECHNOLOGY -> R.string.podcast_category_technology
        PodcastCategory.BUSINESS -> R.string.podcast_category_business
        PodcastCategory.GOVERNMENT -> R.string.podcast_category_government
        PodcastCategory.EDUCATION -> R.string.podcast_category_education
        PodcastCategory.HEALTH -> R.string.podcast_category_health
        PodcastCategory.SPORTS -> R.string.podcast_category_sports
        PodcastCategory.ARTS -> R.string.podcast_category_arts
        PodcastCategory.FICTION -> R.string.podcast_category_fiction
        PodcastCategory.MUSIC -> R.string.podcast_category_music
        PodcastCategory.TV_FILM -> R.string.podcast_category_tv_film
        PodcastCategory.LEISURE -> R.string.podcast_category_leisure
        PodcastCategory.KIDS -> R.string.podcast_category_kids
        PodcastCategory.RELIGION -> R.string.podcast_category_religion
    }

/** Confirmation when subscribing to a podcast whose subscription already exists but is archived. */
@Composable
private fun ReactivateDialog(title: String, onReactivate: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcast_archived_title)) },
        text = { Text(stringResource(R.string.podcast_archived_message, title)) },
        confirmButton = { TextButton(onClick = onReactivate) { Text(stringResource(R.string.podcast_reactivate)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

/**
 * The podcast is already stored under another address (concept 12.10): go to the stored one (archived: reactivate it) or
 * take this address [anyway] – paid feeds partly carry the ID of the free one, so both stay possible. Back or a tap outside cancels.
 */
@Composable
private fun SamePodcastDialog(
    same: SubscribeResult.SamePodcast,
    @StringRes anyway: Int,
    onOpen: () -> Unit,
    onReactivate: () -> Unit,
    onAnyway: () -> Unit,
    onDismiss: () -> Unit,
) {
    val message = when {
        same.archived -> R.string.podcast_same_message_archived
        !same.subscribed -> R.string.podcast_same_message_trial
        else -> R.string.podcast_same_message
    }
    val open = when {
        same.archived -> R.string.podcast_reactivate
        !same.subscribed -> R.string.podcast_same_open_trial
        else -> R.string.podcast_same_open
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcast_same_title)) },
        text = { Text(stringResource(message, same.title, same.source) + "\n\n" + stringResource(R.string.podcast_same_hint)) },
        confirmButton = { TextButton(onClick = if (same.archived) onReactivate else onOpen) { Text(stringResource(open)) } },
        dismissButton = { TextButton(onClick = onAnyway) { Text(stringResource(anyway)) } },
    )
}

/**
 * Turn directories on and off directly on the page, without a detour through the settings (the same setting as
 * Settings → Podcasts → Sources). The country for Apple is only available there.
 */
@Composable
private fun DirectoriesDialog(
    available: List<PodcastDirectory>,
    enabled: List<PodcastDirectory>,
    onToggle: (PodcastDirectory, Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_section_directories)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                available.forEach { directory ->
                    val checked = directory in enabled
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(value = checked, role = Role.Switch, onValueChange = { onToggle(directory, it) })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(stringResource(directory.label), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(directory.summary),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = checked, onCheckedChange = null)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.spoken_close)) } },
        dismissButton = { TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.podcast_directory_open_settings)) } },
    )
}

/**
 * Choice of where a result comes from that both ARD Sounds and its RSS feed provide (concept 12.10): the feed (as in
 * other apps, with the directories that know it) or ARD Sounds (own images and episode list).
 */
@Composable
private fun SourceDialog(hit: DirectoryPodcast, onChoose: (String) -> Unit, onDismiss: () -> Unit) {
    val resources = LocalResources.current
    val ardSoundsUrl = hit.ardSoundsUrl ?: return
    val host = normalizeFeedUrl(hit.feedUrl)?.host?.removePrefix("www.") ?: hit.feedUrl
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcast_source_title)) },
        text = {
            Column {
                Text(stringResource(R.string.podcast_source_message, hit.title), modifier = Modifier.padding(bottom = 8.dp))
                ListItem(
                    headlineContent = { Text(stringResource(R.string.podcast_source_feed, host)) },
                    supportingContent = {
                        Text(
                            stringResource(
                                R.string.podcast_source_feed_summary,
                                hit.directories.sorted().joinToString(", ") { resources.getString(it.label) },
                            ),
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { onChoose(hit.feedUrl) },
                )
                ListItem(
                    headlineContent = { Text(stringResource(R.string.directory_ard_sounds)) },
                    supportingContent = { Text(stringResource(R.string.podcast_source_ard_sounds_summary)) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { onChoose(ardSoundsUrl) },
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

/**
 * The one field of the page: a search term or a feed address ([address], then the keyboard's action subscribes instead of
 * searching). Below it "Search for …" as long as the results don't belong to the term ([searchedTerm]), and where the search goes
 * ("Search in Podcast Index · Apple"); a tap there chooses the directories.
 */
@Composable
private fun SearchOrAddressField(
    term: String,
    onTermChange: (String) -> Unit,
    address: String?,
    searchedTerm: String?,
    canSearch: Boolean,
    directories: List<PodcastDirectory>,
    onSearch: () -> Unit,
    onSubscribe: () -> Unit,
    onChooseDirectories: () -> Unit,
) {
    val resources = LocalResources.current
    // Own background, so the results below scroll underneath instead of showing through when pinned.
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(horizontal = GroupMargin)) {
        OutlinedTextField(
            value = term,
            onValueChange = onTermChange,
            placeholder = { Text(stringResource(R.string.podcast_add_search_field), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            // The magnifier starts the search like the keyboard's key (review6 X68).
            leadingIcon = {
                IconButton(onClick = onSearch, enabled = term.isNotBlank() && canSearch && address == null) {
                    Icon(painterResource(DesignR.drawable.ic_search), contentDescription = stringResource(R.string.search_in_podcasts))
                }
            },
            trailingIcon = {
                // Clearing the term also brings back "Discover" (see clearSearch above).
                if (term.isNotEmpty()) {
                    IconButton(onClick = { onTermChange("") }) {
                        Icon(painterResource(DesignR.drawable.ic_close), contentDescription = stringResource(R.string.action_clear_search))
                    }
                }
            },
            singleLine = true,
            shape = CircleShape,
            keyboardOptions = KeyboardOptions(imeAction = if (address != null) ImeAction.Done else ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = { if (term.isNotBlank() && canSearch) onSearch() },
                onDone = { onSubscribe() },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        val wanted = term.trim()
        if (wanted.isNotEmpty() && wanted != searchedTerm && canSearch && address == null) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onSearch).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(DesignR.drawable.ic_search), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    stringResource(R.string.podcast_search_for, wanted),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 16.dp),
                )
            }
        }
        // With an address nothing is searched, so where the search would go doesn't matter then.
        if (directories.isNotEmpty() && address == null) {
            Row(
                Modifier
                    .padding(top = 4.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onChooseDirectories)
                    .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.podcast_search_in, directories.joinToString(" · ") { resources.getString(it.label) }),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    painterResource(DesignR.drawable.ic_chevron_right),
                    contentDescription = stringResource(R.string.podcast_directories_choose),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/** Instead of results while the field holds a feed address: the address, a hint for `http://`, errors and "Subscribe". */
@Composable
private fun FeedAddressCard(address: String, state: AddPodcastState, onSubscribe: () -> Unit) {
    val working = state == AddPodcastState.Working
    GroupedItem(0, 1, Modifier.padding(top = 8.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(stringResource(R.string.podcast_add_url), style = MaterialTheme.typography.titleMedium)
            Text(
                address,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (isUnencrypted(IncomingFeed.fromLink(address) ?: address)) {
                Text(
                    stringResource(R.string.podcast_add_http_hint),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (state is AddPodcastState.Failed) {
                val feedAddress = IncomingFeed.fromLink(address) ?: address
                when (rememberHomeNetworkError(state, state.message == R.string.podcast_error_unreachable, feedAddress)) {
                    HomeNetworkError.BLOCKED -> HomeNetworkBlockedHint(Modifier.padding(top = 8.dp))
                    HomeNetworkError.GRANTED_SINCE -> Unit
                    HomeNetworkError.NONE -> Text(
                        stringResource(state.message),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
            SubscribeButton(working, onClick = onSubscribe, modifier = Modifier.align(Alignment.End).padding(top = 12.dp))
        }
    }
}

private val ADDRESS_SCHEME = Regex("^(https?|feed|itpc|pcast|podcast):", RegexOption.IGNORE_CASE)

/**
 * Whether the field holds a feed address rather than a search term: one word that starts with a scheme (`https:`, `feed:`,
 * `itpc:` …) or `www.`, or a host with a path (`example.com/feed.xml`). A bare `example.com` stays a search term.
 */
internal fun looksLikeFeedAddress(input: String): Boolean {
    val text = input.trim()
    if (text.isEmpty() || text.any { it.isWhitespace() }) return false
    if (ADDRESS_SCHEME.containsMatchIn(text) || text.startsWith("www.", ignoreCase = true)) return true
    return '/' in text && normalizeFeedUrl(text) != null
}

/** "Subscribe"; while loading, a spinner instead of text. */
@Composable
private fun SubscribeButton(working: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalButton(onClick = onClick, enabled = !working, modifier = modifier) {
        if (working) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.podcast_adding), modifier = Modifier.padding(start = 8.dp))
        } else {
            Text(stringResource(R.string.podcast_add_confirm))
        }
    }
}

/**
 * A result: image, title, author and – with several directories switched on ([showDirectories]) – those that know it; subscribed ones
 * with a check mark.
 */
@Composable
private fun DirectoryHitRow(hit: DirectoryPodcast, subscribed: Boolean, showDirectories: Boolean, onClick: () -> Unit) {
    val resources = LocalResources.current
    ListItem(
        headlineContent = { Text(hit.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                if (hit.author.isNotBlank()) Text(hit.author, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (showDirectories) {
                    Text(
                        hit.directories.sorted().joinToString(" · ") { resources.getString(it.label) },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        leadingContent = { PodcastArt(hit.imageUrl, Modifier.size(56.dp)) },
        trailingContent = if (subscribed) {
            {
                Icon(
                    painterResource(DesignR.drawable.ic_check),
                    contentDescription = stringResource(R.string.podcast_directory_subscribed),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            null
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/**
 * Preview of a result (concept 12.10): loads the feed as a trial subscription and then hands over to the regular podcast page
 * ([onOpened] with the id, even if it is already subscribed). Until then, the header with the directory's details.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastPreviewScreen(
    feedUrl: String,
    title: String,
    author: String,
    imageUrl: String?,
    onBack: () -> Unit,
    onOpened: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PodcastPreviewViewModel = hiltViewModel<PodcastPreviewViewModel, PodcastPreviewViewModel.Factory> { it.create(feedUrl, imageUrl) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(state) {
        val opened = state
        if (opened is PreviewState.Opened) onOpened(opened.feedId)
    }

    Column(modifier.fillMaxSize()) {
        TopAppBar(title = {}, navigationIcon = { BackButton(onBack) })
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            PodcastArt(imageUrl, Modifier.size(PREVIEW_ART_SIZE))
            Box(Modifier.weight(1f).height(PREVIEW_ART_SIZE).padding(start = 16.dp)) {
                Column(Modifier.align(Alignment.Center).fillMaxWidth()) {
                    Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (author.isNotBlank()) {
                        Text(
                            author,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        when (val current = state) {
            is PreviewState.Failed -> Column(Modifier.fillMaxWidth().padding(16.dp)) {
                // A shared link to a feed on the home network: the hint instead of a bare error, and retrying asks (review5 P4).
                val retry = rememberHomeNetworkRequester { viewModel.load() }
                when (rememberHomeNetworkError(current, current.message == R.string.podcast_error_unreachable, feedUrl)) {
                    HomeNetworkError.BLOCKED -> HomeNetworkBlockedHint()
                    HomeNetworkError.GRANTED_SINCE -> Unit
                    HomeNetworkError.NONE ->
                        Text(stringResource(current.message), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = { retry(feedUrl) }) { Text(stringResource(R.string.podcast_preview_retry)) }
            }
            // Cancel leads back to the results.
            is PreviewState.Archived -> ReactivateDialog(
                current.title,
                onReactivate = { viewModel.reactivate(current.feedId) },
                onDismiss = onBack,
            )
            is PreviewState.SamePodcast -> SamePodcastDialog(
                current.same,
                anyway = R.string.podcast_same_preview_anyway,
                onOpen = { viewModel.openExisting(current.same.feedId) },
                onReactivate = { viewModel.reactivate(current.same.feedId) },
                onAnyway = { viewModel.load(askSamePodcast = false) },
                onDismiss = onBack,
            )
            else -> Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.podcast_adding), modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
}

private val PREVIEW_ART_SIZE = 144.dp
