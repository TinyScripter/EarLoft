package de.kleinabersmart.earloft.ui.spoken

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.spoken.ArdSubscription
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ArdBook
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ArdBookSummary
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ArdCategory
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.ArdShow
import de.kleinabersmart.earloft.ui.components.FastScrollLazyColumn
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import kotlinx.coroutines.launch
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.DestructiveTextButton
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.TwoColumnMinWidth
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import de.kleinabersmart.earloft.core.ui.components.GroupMargin
import de.kleinabersmart.earloft.core.ui.components.SectionHeader
import de.kleinabersmart.earloft.core.ui.components.groupedItems

/**
 * "ARD Sounds" page in *Books* (`books_improvements.md` M9): the title search at the top (only on the magnifier), below that the
 * shows of the categories audiobook and radio play. A show is a book in parts or a series with many books; its
 * page shows the books. The category chips stay pinned at the top while scrolling, so the category can be changed at any time.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArdSoundsScreen(
    onBack: () -> Unit,
    onShow: (ArdShow) -> Unit,
    onBook: (ArdBookSummary) -> Unit,
    onOpenBook: (Long) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ArdSoundsViewModel = hiltViewModel(),
) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val subscribed by viewModel.subscribed.collectAsStateWithLifecycle()
    val subscriptions by viewModel.subscriptions.collectAsStateWithLifecycle()
    val question = rememberUnsubscribeQuestion(subscriptions)
    val unsubscribing = question.subscription
    val category by viewModel.category.collectAsStateWithLifecycle()
    val shows by viewModel.shows.collectAsStateWithLifecycle()
    val search by viewModel.search.collectAsStateWithLifecycle()
    var term by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val startSearch = {
        focus.clearFocus()
        viewModel.search(term)
    }
    // Without a search term, back to the categories.
    LaunchedEffect(term.isBlank()) { if (term.isBlank()) viewModel.clearSearch() }
    val openBook: (ArdBookSummary) -> Unit = { book -> library[book.key]?.let(onOpenBook) ?: onBook(book) }
    val noResults = search?.let { stringResource(R.string.search_no_results, it.first) }.orEmpty()

    unsubscribing?.let { subscription ->
        AlertDialog(
            onDismissRequest = question::close,
            title = { Text(stringResource(R.string.ard_books_unsubscribe)) },
            text = { Text(stringResource(R.string.ard_books_unsubscribe_confirm, subscription.title)) },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    viewModel.unsubscribe(subscription.showId)
                    question.close()
                }) { Text(stringResource(R.string.ard_books_unsubscribe)) }
            },
            dismissButton = { TextButton(onClick = question::close) { Text(stringResource(UiR.string.action_cancel)) } },
        )
    }

    Column(modifier.fillMaxSize().readableWidth(TwoColumnMinWidth)) {
        TopAppBar(
            title = { Text(stringResource(R.string.directory_ard_sounds), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { BackButton(onBack) },
        )
        FastScrollLazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "search") {
                // Built like the search on "Add podcast": magnifier in front, ✕ to clear; the magnifier and the keyboard's search key
                // start it (review6 X68).
                OutlinedTextField(
                    value = term,
                    onValueChange = { term = it },
                    placeholder = { Text(stringResource(R.string.ard_books_search_label)) },
                    leadingIcon = {
                        IconButton(onClick = { startSearch() }, enabled = term.isNotBlank()) {
                            Icon(painterResource(DesignR.drawable.ic_search), contentDescription = stringResource(R.string.ard_books_search_label))
                        }
                    },
                    trailingIcon = {
                        if (term.isNotEmpty()) {
                            IconButton(onClick = { term = "" }) {
                                Icon(painterResource(DesignR.drawable.ic_close), contentDescription = stringResource(R.string.action_clear_search))
                            }
                        }
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.extraLarge,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { if (term.isNotBlank()) startSearch() }),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = GroupMargin, vertical = 8.dp),
                )
            }
            val current = search
            if (current != null) {
                item(key = "results-header") { SectionHeader(stringResource(R.string.ard_books_results)) }
                ardBookList(
                    current.second,
                    library,
                    empty = noResults,
                    onBook = openBook,
                    keyPrefix = "hit",
                    onRetry = { viewModel.search(current.first) },
                )
            } else {
                if (subscriptions.isNotEmpty()) {
                    item(key = "mine-header") { SectionHeader(stringResource(R.string.ard_books_my_series)) }
                    groupedItems(subscriptions, key = { "mine-${it.showId}" }) { subscription ->
                        ListItem(
                            headlineContent = { Text(subscription.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            leadingContent = {
                                Icon(painterResource(DesignR.drawable.ic_notifications), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            },
                            trailingContent = {
                                IconButton(onClick = { question.ask(subscription.showId) }) {
                                    Icon(painterResource(DesignR.drawable.ic_close), contentDescription = stringResource(R.string.ard_books_unsubscribe))
                                }
                            },
                            modifier = Modifier.clickable { onShow(ArdShow(subscription.showId, subscription.title, publisher = "", imageUrl = null, itemCount = 0)) },
                        )
                    }
                }
                stickyHeader(key = CategoriesKey) {
                    // Own background, so the shows below scroll underneath instead of showing through.
                    Row(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                            .padding(horizontal = GroupMargin + 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ArdCategory.entries.forEach { entry ->
                            FilterChip(
                                selected = entry == category,
                                onClick = {
                                    viewModel.selectCategory(entry)
                                    scope.launch { listState.showCategoriesStart() }
                                },
                                label = { Text(stringResource(entry.label)) },
                            )
                        }
                    }
                }
                when (val state = shows) {
                    // As tall as the list: while loading the other category the chips stay at the top instead of the
                    // short list jumping back to the top of the page.
                    ArdLoad.Loading -> item(key = "shows-loading") { Box(Modifier.fillParentMaxHeight()) { ArdLoading() } }
                    ArdLoad.Failed -> item(key = "shows-failed") { Box(Modifier.fillParentMaxHeight()) { ArdFailed(viewModel::retry) } }
                    is ArdLoad.Done -> groupedItems(state.value, key = { "show-${it.id}" }) { show -> ArdShowRow(show, subscribed = show.id in subscribed) { onShow(show) } }
                }
            }
        }
    }
}

private const val CategoriesKey = "categories"

/** The question "End ARD subscription?" in "My series"; [subscription] the one asked about, `null` if none. */
internal class UnsubscribeQuestion(private val showId: MutableState<String?>, val subscription: ArdSubscription?) {
    fun ask(showId: String) {
        this.showId.value = showId
    }

    fun close() {
        showId.value = null
    }
}

/**
 * The question by its show, saveable: it used to go away when the screen was rotated (review5 P51). Ended elsewhere while the question
 * was open: forgotten, or it would come back with a new subscription to the show. Only once the subscription was seen: right after a
 * rotation the list may still be loading (review5 8.12).
 */
@Composable
internal fun rememberUnsubscribeQuestion(subscriptions: List<ArdSubscription>): UnsubscribeQuestion {
    val showId = rememberSaveable { mutableStateOf<String?>(null) }
    val asked = showId.value?.let { id -> subscriptions.firstOrNull { it.showId == id } }
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(asked != null) {
        if (asked != null) {
            seen = true
        } else if (seen) {
            seen = false
            showId.value = null
        }
    }
    return UnsubscribeQuestion(showId, asked)
}

/**
 * After a category change the list starts again directly below the chips if it was already scrolled past them;
 * otherwise you'd end up in the middle of the new list (or past its end).
 */
private suspend fun LazyListState.showCategoriesStart() {
    val header = layoutInfo.visibleItemsInfo.firstOrNull { it.key == CategoriesKey } ?: return
    val pastHeader = firstVisibleItemIndex > header.index || (firstVisibleItemIndex == header.index && firstVisibleItemScrollOffset > 0)
    if (pastHeader) scrollToItem(header.index)
}

/** The books of a show from ARD Sounds, newest first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArdShowScreen(
    showId: String,
    title: String,
    onBack: () -> Unit,
    onBook: (ArdBookSummary) -> Unit,
    onOpenBook: (Long) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ArdShowViewModel = hiltViewModel<ArdShowViewModel, ArdShowViewModel.Factory> { it.create(showId) },
) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val books by viewModel.books.collectAsStateWithLifecycle()
    val subscribed by viewModel.subscribed.collectAsStateWithLifecycle()
    val noBooks = stringResource(R.string.ard_books_none)
    var confirmUnsubscribe by rememberSaveable { mutableStateOf(false) }
    if (confirmUnsubscribe) {
        AlertDialog(
            onDismissRequest = { confirmUnsubscribe = false },
            title = { Text(stringResource(R.string.ard_books_unsubscribe)) },
            text = { Text(stringResource(R.string.ard_books_unsubscribe_confirm, title)) },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    confirmUnsubscribe = false
                    viewModel.toggleSubscription(title)
                }) { Text(stringResource(R.string.ard_books_unsubscribe)) }
            },
            dismissButton = { TextButton(onClick = { confirmUnsubscribe = false }) { Text(stringResource(UiR.string.action_cancel)) } },
        )
    }
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    LaunchedEffect(viewModel) {
        viewModel.subscription.collect { result ->
            val message = when (result) {
                ArdShowViewModel.SubscriptionResult.SUBSCRIBED -> resources.getString(R.string.ard_books_subscribe_done, title)
                ArdShowViewModel.SubscriptionResult.UNSUBSCRIBED -> resources.getString(R.string.ard_books_unsubscribe_done)
                ArdShowViewModel.SubscriptionResult.FAILED -> resources.getString(R.string.ard_books_subscribe_failed)
            }
            snackbars.show(message, SnackbarDuration.Long)
        }
    }
    Column(modifier.fillMaxSize().readableWidth(TwoColumnMinWidth)) {
        TopAppBar(
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { BackButton(onBack) },
            actions = {
                if (subscribed) {
                    // Asks first, like ending it in the list on the ARD page (subscribing again needs the network).
                    FilledTonalButton(onClick = { confirmUnsubscribe = true }) {
                        Icon(painterResource(DesignR.drawable.ic_notifications), contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.ard_books_subscribed), modifier = Modifier.padding(start = 8.dp))
                    }
                } else {
                    OutlinedButton(onClick = { viewModel.toggleSubscription(title) }) { Text(stringResource(R.string.ard_books_subscribe)) }
                }
                Spacer(Modifier.width(8.dp))
            },
        )
        FastScrollLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
            when (val state = books) {
                ArdLoad.Failed -> item(key = "failed") { ArdFailed(viewModel::load) }
                else -> ardBookList(
                    state,
                    library,
                    empty = noBooks,
                    onBook = { book -> library[book.key]?.let(onOpenBook) ?: onBook(book) },
                    keyPrefix = "book",
                    // All from the same show: its name would appear in every row.
                    withShow = false,
                )
            }
        }
    }
}

/**
 * Preview of a book from ARD Sounds: cover, details, availability, parts. Play, download and add take it into the
 * library; then the book page replaces the preview ([onAdded]). If it is already there, the book page right away.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArdBookPreviewScreen(
    key: String,
    title: String,
    onBack: () -> Unit,
    onAdded: (bookId: Long, openPlayer: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ArdBookPreviewViewModel = hiltViewModel<ArdBookPreviewViewModel, ArdBookPreviewViewModel.Factory> { it.create(key) },
) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val book by viewModel.book.collectAsStateWithLifecycle()
    val working by viewModel.working.collectAsStateWithLifecycle()
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    // Already in the library: the book page right away. Not while play or download is running: that action adds the book
    // first and leads on itself through [ArdBookPreviewViewModel.added]; replacing the preview here would clear the
    // ViewModel before it opens the player or tells about the download (review J13).
    LaunchedEffect(library[key]) { library[key]?.let { if (!viewModel.working.value) onAdded(it, false) } }
    LaunchedEffect(viewModel) {
        viewModel.added.collect { added ->
            added.message?.let { snackbars.show(resources.getString(it), SnackbarDuration.Long) }
            onAdded(added.bookId, added.openPlayer)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.failed.collect { snackbars.show(resources.getString(R.string.ard_books_add_failed), SnackbarDuration.Long) }
    }

    Column(modifier.fillMaxSize().readableWidth(TwoColumnMinWidth)) {
        TopAppBar(
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { BackButton(onBack) },
        )
        when (val state = book) {
            ArdLoad.Loading -> ArdLoading()
            ArdLoad.Failed -> ArdFailed(viewModel::load)
            is ArdLoad.Done -> {
                val loaded = state.value
                if (loaded == null) {
                    EmptyHint(stringResource(R.string.ard_books_gone))
                } else {
                    FastScrollLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        item(key = "header") { ArdBookHeader(loaded, working, viewModel::perform) }
                        if (loaded.description.isNotBlank()) {
                            item(key = "description") {
                                Text(
                                    loaded.description,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(horizontal = GroupMargin + 16.dp, vertical = 16.dp),
                                )
                            }
                        }
                        if (loaded.parts.size > 1) {
                            item(key = "parts-header") { SectionHeader(stringResource(R.string.spoken_chapters)) }
                            groupedItems(loaded.parts, key = { "part-${it.id}" }) { part ->
                                ListItem(
                                    headlineContent = { Text(part.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                    trailingContent = { Text(formatDuration(part.durationMs), style = MaterialTheme.typography.bodySmall) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArdBookHeader(book: ArdBook, working: Boolean, onAction: (ArdBookAction) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Low (small phone, landscape): a smaller cover like on the book page, so "Play" and "Download" stay visible (review6 X65).
        val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        val coverMax = if (windowHeight < 700.dp) (windowHeight * 0.2f).coerceIn(96.dp, 240.dp) else 240.dp
        PodcastArt(book.imageUrl, Modifier.widthIn(max = coverMax).fillMaxWidth())
        Text(book.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 12.dp))
        if (book.author.isNotBlank()) {
            Text(book.author, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (book.narrator.isNotBlank()) {
            Text(stringResource(R.string.ard_books_read_by, book.narrator), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
        val facts = listOfNotNull(
            book.publisher.ifBlank { null },
            book.durationMs.takeIf { it > 0 }?.let { formatDuration(it) },
            pluralStringResource(R.plurals.ard_books_parts, book.parts.size, book.parts.size).takeIf { book.parts.size > 1 },
        )
        if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        book.availableUntil?.let { AvailabilityText(it, downloaded = false) }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { onAction(ArdBookAction.PLAY) }, enabled = !working, modifier = Modifier.weight(2f)) {
                Icon(painterResource(DesignR.drawable.ic_play), contentDescription = null)
                Text(stringResource(R.string.spoken_play), modifier = Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // Built like the download button on the book page: tonal, with its label.
            FilledTonalButton(
                onClick = { onAction(ArdBookAction.DOWNLOAD) },
                enabled = !working,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(painterResource(DesignR.drawable.ic_download), contentDescription = null)
                Text(stringResource(R.string.book_download), modifier = Modifier.padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        TextButton(onClick = { onAction(ArdBookAction.ADD) }, enabled = !working) {
            Icon(painterResource(DesignR.drawable.ic_add), contentDescription = null)
            Text(stringResource(R.string.ard_books_add), modifier = Modifier.padding(start = 8.dp))
        }
    }
}

/**
 * "Available until 08.01.2027" or "No longer available on ARD Sounds"; in red if less than a week remains and not
 * everything is downloaded. Fully downloaded books stay playable, which is then noted.
 */
@Composable
fun AvailabilityText(until: Long, downloaded: Boolean, modifier: Modifier = Modifier) {
    val now = System.currentTimeMillis()
    val text = when {
        until <= now && downloaded -> stringResource(R.string.ard_books_expired_downloaded)
        until <= now -> stringResource(R.string.ard_books_expired)
        downloaded -> stringResource(R.string.ard_books_available_until_downloaded, formatEpisodeDay(until, withTime = false))
        else -> stringResource(R.string.ard_books_available_until, formatEpisodeDay(until, withTime = false))
    }
    val urgent = !downloaded && until - now < SOON_MS
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (urgent) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}

private const val SOON_MS = 7L * 24 * 60 * 60 * 1000

private fun LazyListScope.ardBookList(
    state: ArdLoad<List<ArdBookSummary>>,
    library: Map<String, Long>,
    empty: String,
    onBook: (ArdBookSummary) -> Unit,
    keyPrefix: String,
    withShow: Boolean = true,
    onRetry: (() -> Unit)? = null,
) {
    when (state) {
        ArdLoad.Loading -> item(key = "$keyPrefix-loading") { ArdLoading() }
        ArdLoad.Failed -> item(key = "$keyPrefix-failed") { ArdFailed(onRetry) }
        is ArdLoad.Done -> {
            if (state.value.isEmpty()) item(key = "$keyPrefix-empty") { EmptyHint(empty) }
            groupedItems(state.value, key = { "$keyPrefix-${it.key}" }) { book -> ArdBookRow(book, inLibrary = book.key in library, withShow) { onBook(book) } }
        }
    }
}

@Composable
private fun ArdShowRow(show: ArdShow, subscribed: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(show.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(
                listOfNotNull(show.publisher.ifBlank { null }, pluralStringResource(R.plurals.ard_books_titles, show.itemCount, show.itemCount))
                    .joinToString(" · "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingContent = { PodcastArt(show.imageUrl, Modifier.size(56.dp)) },
        trailingContent = if (subscribed) {
            {
                Icon(
                    painterResource(DesignR.drawable.ic_notifications),
                    contentDescription = stringResource(R.string.ard_books_subscribed),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            null
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun ArdBookRow(book: ArdBookSummary, inLibrary: Boolean, withShow: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                val people = listOfNotNull(book.author.ifBlank { null }, book.narrator.ifBlank { null }?.let { stringResource(R.string.ard_books_read_by, it) })
                if (people.isNotEmpty()) Text(people.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                val facts = listOfNotNull(
                    pluralStringResource(R.plurals.ard_books_parts, book.parts, book.parts).takeIf { book.parts > 1 },
                    book.durationMs?.takeIf { it > 0 }?.let { formatDuration(it) },
                    book.showTitle.ifBlank { null }?.takeIf { withShow },
                )
                Text(
                    facts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        leadingContent = { PodcastArt(book.imageUrl, Modifier.size(56.dp)) },
        trailingContent = if (inLibrary) {
            {
                Icon(
                    painterResource(DesignR.drawable.ic_check),
                    contentDescription = stringResource(R.string.ard_books_in_library),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            null
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun ArdLoading() {
    Row(Modifier.padding(horizontal = GroupMargin + 16.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(stringResource(R.string.ard_books_loading), modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun ArdFailed(onRetry: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = GroupMargin + 16.dp, vertical = 16.dp)) {
        Text(stringResource(R.string.ard_books_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        if (onRetry != null) TextButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
    }
}

private val ArdCategory.label: Int
    get() = when (this) {
        ArdCategory.AUDIOBOOK -> R.string.ard_books_category_audiobook
        ArdCategory.RADIO_PLAY -> R.string.ard_books_category_radio_play
    }
